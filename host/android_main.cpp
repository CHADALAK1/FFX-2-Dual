// Android entry point. SDL's Java side (org.libsdl.app.SDLActivity) loads libmain.so and calls SDL_main with no useful
// arguments, so this builds the command line the desktop runner gets from port.sh and hands it to the normal main()
// (host/main.cpp, compiled with -Dmain=ps2_host_main for Android).
//
// Everything lives in the app's own external files folder, which needs no storage permission and which adb can write:
//   /sdcard/Android/data/<package>/files/disc.iso    the player's own disc image, when it was copied there (adb push)
// Otherwise the disc is the image the player chose in the app's setup screen (SetupActivity): DualActivity opens it and passes
// PS2_DISC=fd:<n>, as the app may read that file through the descriptor Android gave it but not open it by its path.
//   /sdcard/Android/data/<package>/files/game.ps2    the memory card
//   /sdcard/Android/data/<package>/files/logs/       the runner's logs (window runs keep a log in the game folder)

#ifdef __ANDROID__

#include <SDL.h>
#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <signal.h>
#include <spawn.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <string>
#include <vector>

int ps2_host_main(int argc, char **argv);

namespace {

bool exists(const std::string &path) {
    struct stat st {};
    return stat(path.c_str(), &st) == 0;
}

// A missing or unreadable disc image: say where it goes instead of failing quietly.
void explain_missing_disc(const std::string &files) {
    const std::string text =
        "No disc image found.\n\nOpen the app from its icon and choose your disc image, or copy it to:\n" + files + "/disc.iso\n\n"
        "From a PC with adb:\nadb push disc.iso " + files + "/disc.iso";
    __android_log_print(ANDROID_LOG_ERROR, "ps2run", "%s", text.c_str());
    SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, "FFX Dual", text.c_str(), nullptr);
}

std::string g_files;  // the external files folder, for load_game_code

}  // namespace

#ifdef PS2_GAME_CODE_EXTERNAL
namespace {

double seconds() {
    timespec ts {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec * 1e-9;
}

// The APK's native library folder (where libmain.so is). A test build carries clang and lld there as libffxcc_clang.so and
// libffxcc_lld.so with the libraries they need, as an app may run programs from that folder but not from its own storage.
std::string native_lib_dir() {
    Dl_info info {};
    if (!dladdr(reinterpret_cast<void *>(&native_lib_dir), &info) || !info.dli_fname) return {};
    const std::string path = info.dli_fname;
    const std::size_t slash = path.rfind('/');
    return slash == std::string::npos ? std::string() : path.substr(0, slash);
}

// Starts one compiler or linker run: its libraries come from the native library folder, its output and errors go to log.
pid_t spawn(const std::string &exe, const std::vector<std::string> &args, const std::string &libdir, const std::string &tmp,
            const std::string &log) {
    std::vector<char *> argv;
    for (const std::string &a : args) argv.push_back(const_cast<char *>(a.c_str()));
    argv.push_back(nullptr);
    std::string ld = "LD_LIBRARY_PATH=" + libdir, td = "TMPDIR=" + tmp;
    char *envp[] = {ld.data(), td.data(), nullptr};
    posix_spawn_file_actions_t files;
    posix_spawn_file_actions_init(&files);
    posix_spawn_file_actions_addopen(&files, 0, "/dev/null", O_RDONLY, 0);
    posix_spawn_file_actions_addopen(&files, 1, log.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    posix_spawn_file_actions_adddup2(&files, 1, 2);
    posix_spawnattr_t attr;
    posix_spawnattr_init(&attr);
    sigset_t none;
    sigemptyset(&none);
    posix_spawnattr_setsigmask(&attr, &none);  // no signal blocked that the app's thread blocks
    posix_spawnattr_setflags(&attr, POSIX_SPAWN_SETSIGMASK);
    pid_t pid = -1;
    const int rc = posix_spawn(&pid, exe.c_str(), &files, &attr, argv.data(), envp);
    posix_spawnattr_destroy(&attr);
    posix_spawn_file_actions_destroy(&files);
    return rc == 0 ? pid : -1;
}

std::string exit_text(int status) {
    if (WIFEXITED(status)) return "exit " + std::to_string(WEXITSTATUS(status));
    if (WIFSIGNALED(status)) return "signal " + std::to_string(WTERMSIG(status));
    return "status " + std::to_string(status);
}

std::string head_of(const std::string &path, int lines) {
    std::string text;
    if (std::FILE *f = std::fopen(path.c_str(), "r")) {
        char line[512];
        while (lines-- > 0 && std::fgets(line, sizeof line, f)) text += line;
        std::fclose(f);
    }
    return text;
}

// Compiles the generated game code in dir/src/gen (with dir/src/include, the runtime's headers) and links it against this libmain.so
// into lib, with the compiler this build carries. dir/cc holds what the compiler reads: resource/ (clang's own headers and runtime
// libraries) and sysroot/ (the NDK's headers and, in usr/lib/aarch64-linux-android/33, crt*_so.o and libc, libdl, libm). The objects
// go to <internal>/gamebuild, each run's messages to dir/logs; both are removed once linked. Returns what went wrong, or nothing.
std::string build_game_code(const std::string &dir, const std::string &internal, const std::string &lib) {
    const std::string libdir = native_lib_dir();
    const std::string clang = libdir + "/libffxcc_clang.so", lld = libdir + "/libffxcc_lld.so";
    if (libdir.empty() || !exists(clang) || !exists(lld)) return "this build carries no compiler (libffxcc_clang.so, libffxcc_lld.so)";
    const std::string cc = dir + "/cc", gen = dir + "/src/gen", include = dir + "/src/include";
    const std::string res = cc + "/resource", sysroot = cc + "/sysroot", crt = sysroot + "/usr/lib/aarch64-linux-android/33";
    for (const std::string &need : {gen, include, res, crt + "/crtbegin_so.o"})
        if (!exists(need)) return "missing " + need;
    const std::string work = internal + "/gamebuild", logs = dir + "/logs";  // the logs where adb and the player can read them
    mkdir(work.c_str(), 0700);
    mkdir(logs.c_str(), 0775);
    std::vector<std::string> units;
    if (DIR *d = opendir(gen.c_str())) {
        while (dirent *e = readdir(d)) {
            const std::string name = e->d_name;
            if (name.size() > 4 && name.compare(name.size() - 4, 4, ".cpp") == 0) units.push_back(name.substr(0, name.size() - 4));
        }
        closedir(d);
    }
    if (units.empty()) return "no generated code in " + gen;
    std::sort(units.begin(), units.end());

    const long cores = sysconf(_SC_NPROCESSORS_ONLN);
    int jobs = std::max(1L, std::min(6L, cores - 2));
    if (const char *j = std::getenv("PS2_BUILD_JOBS"); j && std::atoi(j) > 0) jobs = std::atoi(j);
    std::fprintf(stderr, "[game] compiling %zu files from %s, %d at a time\n", units.size(), gen.c_str(), jobs);
    const std::vector<std::string> flags = {
        "--driver-mode=g++", "--target=aarch64-none-linux-android33", "--sysroot=" + sysroot, "-resource-dir", res,
        "-DPS2_GPU", "-I" + gen, "-I" + include, "-DANDROID", "-fdata-sections", "-ffunction-sections", "-funwind-tables",
        "-fstack-protector-strong", "-no-canonical-prefixes", "-D_FORTIFY_SOURCE=2", "-Wformat", "-Werror=format-security",
        "-DNDEBUG", "-std=gnu++20", "-fPIC", "-Wno-unused-label", "-Wno-unused-variable", "-O3", "-g0"};
    const double t0 = seconds();
    std::map<pid_t, std::string> running;
    std::size_t next = 0, done = 0;
    std::string failed;
    while ((failed.empty() && next < units.size()) || !running.empty()) {
        if (failed.empty() && next < units.size() && running.size() < static_cast<std::size_t>(jobs)) {
            const std::string &u = units[next++];
            std::vector<std::string> args = {"clang++"};
            args.insert(args.end(), flags.begin(), flags.end());
            for (const std::string &a : {std::string("-c"), gen + "/" + u + ".cpp", std::string("-o"), work + "/" + u + ".o"}) args.push_back(a);
            const pid_t pid = spawn(clang, args, libdir, work, logs + "/" + u + ".log");
            if (pid < 0) failed = "cannot start the compiler: " + std::string(std::strerror(errno));
            else running[pid] = u;
            continue;
        }
        int status = 0;
        const pid_t pid = waitpid(-1, &status, 0);
        if (pid < 0) {
            if (errno == EINTR) continue;
            return "waitpid: " + std::string(std::strerror(errno));
        }
        auto it = running.find(pid);
        if (it == running.end()) continue;
        const std::string u = it->second;
        running.erase(it);
        if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
            if (failed.empty()) failed = u + ".cpp did not compile (" + exit_text(status) + "):\n" + head_of(logs + "/" + u + ".log", 12);
            continue;
        }
        if (++done % 50 == 0) std::fprintf(stderr, "[game] %zu of %zu compiled, %.1f s\n", done, units.size(), seconds() - t0);
    }
    if (!failed.empty()) return failed;
    const double t1 = seconds();

    // The link line the clang driver itself makes for clang++ -shared -nostdlib++ -fuse-ld=lld (clang++ -###), without its -rpath.
    const std::string rt = res + "/lib/linux", builtins = rt + "/libclang_rt.builtins-aarch64-android.a";
    std::vector<std::string> args = {"ld.lld", "-EL", "--fix-cortex-a53-843419", "-z", "now", "-z", "relro", "-z", "max-page-size=16384",
                                     "--use-android-relr-tags", "--pack-dyn-relocs=relr", "--hash-style=gnu", "--eh-frame-hdr",
                                     "-m", "aarch64linux", "-shared", "-o", lib + ".part", crt + "/crtbegin_so.o", "-L" + rt + "/aarch64",
                                     "-L" + crt, "-soname", "libffxgame.so", "--no-undefined", "-s"};
    for (const std::string &u : units) args.push_back(work + "/" + u + ".o");
    for (const std::string &a : {libdir + "/libmain.so", builtins, std::string("-l:libunwind.a"), std::string("-ldl"), std::string("-lm"),
                                 std::string("-lc"), builtins, std::string("-l:libunwind.a"), std::string("-ldl"), crt + "/crtend_so.o"})
        args.push_back(a);
    const std::string link_log = logs + "/link.log";
    const pid_t pid = spawn(lld, args, libdir, work, link_log);
    if (pid < 0) return "cannot start the linker: " + std::string(std::strerror(errno));
    int status = 0;
    while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {}
    if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) return "the game code did not link (" + exit_text(status) + "):\n" + head_of(link_log, 12);
    if (std::rename((lib + ".part").c_str(), lib.c_str()) != 0) return "cannot write " + lib;
    const double t2 = seconds();
    for (const std::string &u : units) {
        unlink((work + "/" + u + ".o").c_str());
        unlink((logs + "/" + u + ".log").c_str());
    }
    unlink(link_log.c_str());
    rmdir(work.c_str());
    rmdir(logs.c_str());
    std::fprintf(stderr, "[game] built %s: %zu files compiled in %.1f s, linked in %.1f s\n", lib.c_str(), units.size(), t1 - t0, t2 - t1);
    return {};
}

}  // namespace

// A build made with -DPS2_GAME_CODE_EXTERNAL=ON has no game code in libmain.so. It loads libffxgame.so from the app's internal storage
// instead (Android loads no code from shared storage): the generated code compiled on the device and linked against this libmain.so.
// With PS2_BUILD_GAME in env.txt the app compiles it first, with the compiler a test build carries (build_game_code above), from the
// folder PS2_BUILD_GAME names or else <files>/ffxbuild; without, it copies <files>/libffxgame.so in. Its two registration functions are
// the register_generated_code() and register_generated_vu() that a normal build links in (generated table.cpp and vu1_table.cpp).
bool load_game_code() {
    const char *internal = SDL_AndroidGetInternalStoragePath();
    auto fail = [](const std::string &what) {
        const std::string text = "The game code could not be loaded.\n\n" + what;
        std::fprintf(stderr, "[game] %s\n", what.c_str());
        __android_log_print(ANDROID_LOG_ERROR, "ps2run", "%s", text.c_str());
        SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, "FFX Dual", text.c_str(), nullptr);
        return false;
    };
    if (!internal) return fail(std::string("no internal storage folder: ") + SDL_GetError());
    const std::string to = std::string(internal) + "/libffxgame.so";
    if (const char *build = std::getenv("PS2_BUILD_GAME")) {
        const std::string dir = build[0] == '/' ? std::string(build) : g_files + "/ffxbuild";
        if (const std::string error = build_game_code(dir, internal, to); !error.empty()) return fail(error);
    } else {
        const std::string from = g_files + "/libffxgame.so";
        std::FILE *in = std::fopen(from.c_str(), "rb");
        if (!in) return fail("missing " + from);
        std::FILE *out = std::fopen((to + ".part").c_str(), "wb");
        if (!out) {
            std::fclose(in);
            return fail("cannot write " + to);
        }
        std::vector<char> buf(1 << 20);
        std::size_t n, total = 0;
        while ((n = std::fread(buf.data(), 1, buf.size(), in)) > 0) total += std::fwrite(buf.data(), 1, n, out);
        std::fclose(in);
        if (std::fclose(out) != 0 || std::rename((to + ".part").c_str(), to.c_str()) != 0) return fail("cannot write " + to);
        std::fprintf(stderr, "[game] copied %s (%zu bytes)\n", from.c_str(), total);
    }
    void *lib = dlopen(to.c_str(), RTLD_NOW);
    if (!lib) return fail(std::string("dlopen: ") + dlerror());
    auto code = reinterpret_cast<void (*)()>(dlsym(lib, "_Z23register_generated_codev"));
    auto vu = reinterpret_cast<void (*)()>(dlsym(lib, "_Z21register_generated_vuv"));
    if (!code || !vu) return fail("libffxgame.so has no register_generated_code/register_generated_vu");
    std::fprintf(stderr, "[game] loaded %s\n", to.c_str());
    code();
    vu();
    return true;
}
#endif

extern "C" int SDL_main(int, char **) {
    const char *external = SDL_AndroidGetExternalStoragePath();  // creates the folder when it is not there yet
    if (!external) {
        __android_log_print(ANDROID_LOG_ERROR, "ps2run", "no external files folder: %s", SDL_GetError());
        return 1;
    }
    const std::string files = external;
    g_files = files;
    std::string disc = files + "/disc.iso";
    if (!exists(disc)) {
        const char *chosen = std::getenv("PS2_DISC");  // fd:<n> from DualActivity: the image chosen in the setup screen
        if (!chosen || !*chosen) {
            explain_missing_disc(files);
            return 1;
        }
        disc = chosen;
    }
    chdir(files.c_str());  // relative paths the runner makes (logs, states) land in the files folder

    // The runner's stderr is its log; on Android it would go nowhere, so it goes to a file next to the disc as well.
    std::freopen((files + "/stderr.txt").c_str(), "w", stderr);
    std::setvbuf(stderr, nullptr, _IOLBF, 0);

    // env.txt: NAME=value lines set before the runner starts (the switches the desktop runner takes from the environment, such as
    // PS2_WATCH=addr,len for the write watch); lines starting with # are left out.
    if (std::FILE *env = std::fopen((files + "/env.txt").c_str(), "r")) {
        char line[512];
        while (std::fgets(line, sizeof line, env)) {
            std::string s = line;
            while (!s.empty() && (s.back() == '\n' || s.back() == '\r' || s.back() == ' ')) s.pop_back();
            const std::size_t eq = s.find('=');
            if (s.empty() || s[0] == '#' || eq == std::string::npos) continue;
            setenv(s.substr(0, eq).c_str(), s.substr(eq + 1).c_str(), 1);
            std::fprintf(stderr, "[env] %s\n", s.c_str());
        }
        std::fclose(env);
    }

    // PS2_MEMCARD=<file> in env.txt: another memory card than game.ps2 (a test that must leave the player's card alone, such as a replay
    // with the recording's own copy of the card, run_*.inputs.ps2). PS2_REPLAY=<file>: plays a recording back (docs/replay.md) instead of
    // taking the controller.
    const char *card = std::getenv("PS2_MEMCARD");
    // misses.txt: each address the build has no code for (it runs in the interpreter here), one a line in entries.txt's format, so the
    // next build can translate it (add the lines to games/<name>/entries.txt).
    std::vector<std::string> args = {
        "ps2run", "--disc", disc, "--fullscreen", "--game-dir", files, "--memcard", card && *card ? std::string(card) : files + "/game.ps2", "--misses", files + "/misses.txt",
    };
    if (const char *replay = std::getenv("PS2_REPLAY"); replay && *replay) {
        args.push_back("--replay");
        args.push_back(replay);
    }
    std::vector<char *> argv;
    for (std::string &a : args) argv.push_back(a.data());
    argv.push_back(nullptr);
    __android_log_print(ANDROID_LOG_INFO, "ps2run", "starting with disc %s", disc.c_str());
    return ps2_host_main(static_cast<int>(args.size()), argv.data());
}

#endif
