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
#include <elf.h>
#include <fcntl.h>
#include <ftw.h>
#include <jni.h>
#include <link.h>
#include <signal.h>
#include <spawn.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <string>
#include <vector>

#ifdef PS2_GAME_CODE_EXTERNAL
#include "eerecomp_gen.hpp"  // recomp/: the translator, which the runtime carries for its live translation (ee_live.cpp)
#include "live_build.hpp"    // runtime/src/: how the live translators start their compiler
#include <filesystem>
#endif

int ps2_host_main(int argc, char **argv);

namespace {

bool exists(const std::string &path) {
    struct stat st {};
    return stat(path.c_str(), &st) == 0;
}

// Which app this is: the same code makes FFX Dual (com.ps2native.ffx) and FFX-2 Dual (com.ps2native.ffx2; android/build_apk.ps1
// -Game, Game.java on the Java side). An app's process is named after its package.
bool is_ffx2() {
    static const bool ffx2 = [] {
        char name[128] = {};
        if (std::FILE *f = std::fopen("/proc/self/cmdline", "rb")) {
            std::fread(name, 1, sizeof name - 1, f);
            std::fclose(f);
        }
        return std::strcmp(name, "com.ps2native.ffx2") == 0;
    }();
    return ffx2;
}

const char *app_name() { return is_ffx2() ? "FFX-2 Dual" : "FFX Dual"; }

// A missing or unreadable disc image: say where it goes instead of failing quietly.
void explain_missing_disc(const std::string &files) {
    const std::string text =
        "No disc image found.\n\nOpen the app from its icon and choose your disc image, or copy it to:\n" + files + "/disc.iso\n\n"
        "From a PC with adb:\nadb push disc.iso " + files + "/disc.iso";
    __android_log_print(ANDROID_LOG_ERROR, "ps2run", "%s", text.c_str());
    SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, app_name(), text.c_str(), nullptr);
}

std::string g_files;  // the external files folder, for load_game_code

// What the game-code build is doing, for the app's build page (DualActivity polls nativeBuildState and shows BuildPage while it
// compiles or links). A normal build has its game code linked in and never builds.
namespace build_state {
enum : int { kNever = -1, kWaiting = 0, kCompiling = 1, kLinking = 2, kReady = 3, kFailed = 4, kUnpacking = 5, kTranslating = 6 };
#ifdef PS2_GAME_CODE_EXTERNAL
std::atomic<int> phase{kWaiting};
#else
std::atomic<int> phase{kNever};
#endif
std::atomic<int> files_done{0}, files_total{0};
std::atomic<long long> bytes_done{0}, bytes_total{0};  // compile progress counts the source bytes of the files done
std::atomic<long long> start_ms{0}, end_ms{0};

long long now_ms() {
    timespec ts {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000LL + ts.tv_nsec / 1000000;
}
}  // namespace build_state

}  // namespace

// out: phase (build_state above), files done, files in all, source bytes done, source bytes in all, milliseconds since the build began.
extern "C" JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativeBuildState(JNIEnv *env, jclass, jlongArray out) {
    using namespace build_state;
    const long long start = start_ms.load(), end = end_ms.load();
    const jlong v[6] = {phase.load(), files_done.load(), files_total.load(), bytes_done.load(), bytes_total.load(),
                        start == 0 ? 0 : (end != 0 ? end : now_ms()) - start};
    env->SetLongArrayRegion(out, 0, std::min<jsize>(6, env->GetArrayLength(out)), v);
}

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

// This libmain.so's build ID (the NT_GNU_BUILD_ID note the linker writes, new with every change to it), in hex; without one, its
// size and time. A library built against another libmain.so is built again.
std::string own_build_id() {
    struct Find {
        std::uintptr_t self;
        std::string id;
    } find {reinterpret_cast<std::uintptr_t>(&own_build_id), {}};
    dl_iterate_phdr(
        [](dl_phdr_info *info, size_t, void *data) -> int {
            auto *f = static_cast<Find *>(data);
            bool mine = false;
            for (int i = 0; i < info->dlpi_phnum; ++i) {
                const ElfW(Phdr) &p = info->dlpi_phdr[i];
                const std::uintptr_t at = info->dlpi_addr + p.p_vaddr;
                if (p.p_type == PT_LOAD && f->self >= at && f->self < at + p.p_memsz) mine = true;
            }
            if (!mine) return 0;
            for (int i = 0; i < info->dlpi_phnum; ++i) {
                const ElfW(Phdr) &p = info->dlpi_phdr[i];
                if (p.p_type != PT_NOTE) continue;
                const char *at = reinterpret_cast<const char *>(info->dlpi_addr + p.p_vaddr), *end = at + p.p_memsz;
                while (at + sizeof(ElfW(Nhdr)) <= end) {
                    const auto *n = reinterpret_cast<const ElfW(Nhdr) *>(at);
                    const char *name = at + sizeof(ElfW(Nhdr)), *desc = name + ((n->n_namesz + 3) & ~3u);
                    if (n->n_type == NT_GNU_BUILD_ID && n->n_namesz == 4 && std::memcmp(name, "GNU", 4) == 0) {
                        static const char hex[] = "0123456789abcdef";
                        for (unsigned k = 0; k < n->n_descsz; ++k) {
                            f->id += hex[static_cast<unsigned char>(desc[k]) >> 4];
                            f->id += hex[static_cast<unsigned char>(desc[k]) & 15];
                        }
                        return 1;
                    }
                    at = desc + ((n->n_descsz + 3) & ~3u);
                }
            }
            return 1;
        },
        &find);
    if (find.id.empty()) {
        struct stat st {};
        if (stat((native_lib_dir() + "/libmain.so").c_str(), &st) == 0)
            find.id = "file " + std::to_string(st.st_size) + " " + std::to_string(st.st_mtime);
    }
    return find.id;
}

// The generated code a build would compile: how many files, their bytes and the newest change ("" when there is none).
std::string inputs_stamp(const std::string &dir) {
    const std::string gen = dir + "/src/gen";
    long long count = 0, bytes = 0, newest = 0;
    if (DIR *d = opendir(gen.c_str())) {
        while (dirent *e = readdir(d)) {
            if (e->d_name[0] == '.') continue;
            struct stat st {};
            if (stat((gen + "/" + e->d_name).c_str(), &st) != 0 || !S_ISREG(st.st_mode)) continue;
            ++count;
            bytes += st.st_size;
            newest = std::max<long long>(newest, st.st_mtime);
        }
        closedir(d);
    }
    return count == 0 ? std::string() : std::to_string(count) + " files " + std::to_string(bytes) + " bytes " + std::to_string(newest);
}

// Makes a folder and the folders above it.
void make_dirs(const std::string &path) {
    for (std::size_t at = 1; (at = path.find('/', at)) != std::string::npos; ++at) mkdir(path.substr(0, at).c_str(), 0700);
    mkdir(path.c_str(), 0700);
}

// Deletes a folder with all in it (for the app's own working folders only).
void remove_tree(const std::string &path) {
    nftw(path.c_str(), [](const char *p, const struct stat *, int, FTW *) { return remove(p); }, 16, FTW_DEPTH | FTW_PHYS);
}

bool read_full(SDL_RWops *in, void *to, std::size_t n) {
    auto *p = static_cast<char *>(to);
    while (n > 0) {
        const std::size_t got = SDL_RWread(in, p, 1, n);
        if (got == 0) return false;
        p += got;
        n -= got;
    }
    return true;
}

// Unpacks the APK's assets/ffxbuild.tar (android/build_apk.ps1 -CompilerFiles: cc/, what the compiler reads, and src/include, the
// runtime's headers) into dir. A plain ustar archive: files and folders, names up to 255 characters, nothing else. Returns what went
// wrong, or nothing.
std::string unpack_build_kit(SDL_RWops *in, const std::string &dir) {
    const Sint64 total = SDL_RWsize(in);
    build_state::bytes_total = total > 0 ? total : 1;
    build_state::bytes_done = 0;
    build_state::phase = build_state::kUnpacking;
    std::vector<char> buf(1 << 20);
    char h[512];
    long long at = 0, files = 0;
    while (read_full(in, h, sizeof h)) {
        at += sizeof h;
        if (h[0] == 0) return files > 0 ? std::string() : "assets/ffxbuild.tar is empty";  // the end: blocks of zeros
        std::string name(h, strnlen(h, 100));
        const std::string prefix(h + 345, strnlen(h + 345, 155));
        if (!prefix.empty()) name = prefix + "/" + name;
        while (name.rfind("./", 0) == 0) name.erase(0, 2);
        const long long size = std::strtoll(std::string(h + 124, 12).c_str(), nullptr, 8);
        const char type = h[156];
        if (name.empty() || name[0] == '/' || name.find("..") != std::string::npos || size < 0) return "assets/ffxbuild.tar: bad entry " + name;
        const std::string path = dir + "/" + name;
        std::FILE *out = nullptr;
        if (type == '5') {
            make_dirs(path);
        } else if (type == '0' || type == 0) {
            make_dirs(path.substr(0, path.rfind('/')));
            if (!(out = std::fopen(path.c_str(), "wb"))) return "cannot write " + path;
            ++files;
        }
        // the file's data, padded to whole blocks (skipped for other kinds of entry)
        for (long long left = (size + 511) / 512 * 512, data = size; left > 0;) {
            const std::size_t n = static_cast<std::size_t>(std::min<long long>(left, static_cast<long long>(buf.size())));
            if (!read_full(in, buf.data(), n)) {
                if (out) std::fclose(out);
                return "assets/ffxbuild.tar is cut short at " + name;
            }
            if (out && data > 0) {
                const std::size_t keep = static_cast<std::size_t>(std::min<long long>(data, static_cast<long long>(n)));
                if (std::fwrite(buf.data(), 1, keep, out) != keep) {
                    std::fclose(out);
                    return "cannot write " + path;
                }
                data -= keep;
            }
            left -= n;
            at += n;
            build_state::bytes_done = at;
        }
        if (out && std::fclose(out) != 0) return "cannot write " + path;
    }
    return "assets/ffxbuild.tar has no end";
}

// Where a build reads from: cc holds what the compiler reads (resource/: clang's own headers and runtime libraries; sysroot/: the NDK's
// headers and, in usr/lib/aarch64-linux-android/33, crt*_so.o and libc, libdl, libm), include the runtime's headers, gen the generated
// game code; logs gets each compiler run's messages.
struct BuildInputs {
    std::string cc, include, gen, logs;
};

// The linker's command line (after its name) for a library of objects linked against this libmain.so, the one the clang driver itself
// makes for clang++ -shared -nostdlib++ -fuse-ld=lld (clang++ -###) without its -rpath. cc as in BuildInputs.
std::vector<std::string> link_args(const std::string &cc, const std::string &out, const std::string &soname, const std::vector<std::string> &objects) {
    const std::string res = cc + "/resource", crt = cc + "/sysroot/usr/lib/aarch64-linux-android/33", rt = res + "/lib/linux";
    const std::string builtins = rt + "/libclang_rt.builtins-aarch64-android.a";
    std::vector<std::string> args = {"-EL", "--fix-cortex-a53-843419", "-z", "now", "-z", "relro", "-z", "max-page-size=16384",
                                     "--use-android-relr-tags", "--pack-dyn-relocs=relr", "--hash-style=gnu", "--eh-frame-hdr",
                                     "-m", "aarch64linux", "-shared", "-o", out, crt + "/crtbegin_so.o", "-L" + rt + "/aarch64",
                                     "-L" + crt, "-soname", soname, "--no-undefined", "-s"};
    args.insert(args.end(), objects.begin(), objects.end());
    for (const std::string &a : {native_lib_dir() + "/libmain.so", builtins, std::string("-l:libunwind.a"), std::string("-ldl"),
                                 std::string("-lm"), std::string("-lc"), builtins, std::string("-l:libunwind.a"), std::string("-ldl"),
                                 crt + "/crtend_so.o"})
        args.push_back(a);
    return args;
}

// The compile flags (after clang++'s name) that make clang build for this device with the files in cc.
std::vector<std::string> target_flags(const std::string &cc) {
    return {"--target=aarch64-none-linux-android33", "--sysroot=" + cc + "/sysroot", "-resource-dir", cc + "/resource", "-DANDROID",
            "-no-canonical-prefixes"};
}

// Compiles the generated game code and links it against this libmain.so into lib, with the compiler this build carries. The objects go
// to <internal>/gamebuild; they and the logs are removed once linked. Returns what went wrong, or nothing.
std::string build_game_code(const BuildInputs &in, const std::string &internal, const std::string &lib) {
    const std::string libdir = native_lib_dir();
    const std::string clang = libdir + "/libffxcc_clang.so", lld = libdir + "/libffxcc_lld.so";
    if (libdir.empty() || !exists(clang) || !exists(lld)) return "this build carries no compiler (libffxcc_clang.so, libffxcc_lld.so)";
    const std::string &cc = in.cc, &gen = in.gen, &include = in.include, &logs = in.logs;
    const std::string res = cc + "/resource", sysroot = cc + "/sysroot", crt = sysroot + "/usr/lib/aarch64-linux-android/33";
    for (const std::string &need : {gen, include, res, crt + "/crtbegin_so.o"})
        if (!exists(need)) return "missing " + need;
    const std::string work = internal + "/gamebuild";
    mkdir(work.c_str(), 0700);
    make_dirs(logs);
    chmod(logs.c_str(), 0775);
    struct Unit {
        std::string name;
        long long bytes;
    };
    std::vector<Unit> todo;
    std::vector<std::string> units;  // by name: the link order
    long long all_bytes = 0;
    if (DIR *d = opendir(gen.c_str())) {
        while (dirent *e = readdir(d)) {
            const std::string name = e->d_name;
            if (name.size() <= 4 || name.compare(name.size() - 4, 4, ".cpp") != 0) continue;
            struct stat st {};
            stat((gen + "/" + name).c_str(), &st);
            todo.push_back({name.substr(0, name.size() - 4), static_cast<long long>(st.st_size)});
            units.push_back(todo.back().name);
            all_bytes += st.st_size;
        }
        closedir(d);
    }
    if (units.empty()) return "no generated code in " + gen;
    std::sort(units.begin(), units.end());
    // the biggest files first (they take longest), so the last ones running at the end are short
    std::sort(todo.begin(), todo.end(), [](const Unit &a, const Unit &b) { return a.bytes != b.bytes ? a.bytes > b.bytes : a.name < b.name; });
    build_state::files_total = static_cast<int>(todo.size());
    build_state::bytes_total = all_bytes;
    build_state::files_done = 0;
    build_state::bytes_done = 0;
    build_state::phase = build_state::kCompiling;

    const long cores = sysconf(_SC_NPROCESSORS_ONLN);
    int jobs = std::max(1L, std::min(6L, cores - 2));
    if (const char *j = std::getenv("PS2_BUILD_JOBS"); j && std::atoi(j) > 0) jobs = std::atoi(j);
    std::fprintf(stderr, "[game] compiling %zu files (%.1f MB) from %s, %d at a time\n", units.size(), all_bytes / 1e6, gen.c_str(), jobs);
    const std::vector<std::string> flags = {
        "--driver-mode=g++", "--target=aarch64-none-linux-android33", "--sysroot=" + sysroot, "-resource-dir", res,
        "-DPS2_GPU", "-I" + gen, "-I" + include, "-DANDROID", "-fdata-sections", "-ffunction-sections", "-funwind-tables",
        "-fstack-protector-strong", "-no-canonical-prefixes", "-D_FORTIFY_SOURCE=2", "-Wformat", "-Werror=format-security",
        "-DNDEBUG", "-std=gnu++20", "-fPIC", "-Wno-unused-label", "-Wno-unused-variable", "-O3", "-g0"};
    const double t0 = seconds();
    std::map<pid_t, const Unit *> running;
    std::size_t next = 0, done = 0;
    std::string failed;
    while ((failed.empty() && next < todo.size()) || !running.empty()) {
        if (failed.empty() && next < todo.size() && running.size() < static_cast<std::size_t>(jobs)) {
            const Unit &unit = todo[next++];
            const std::string &u = unit.name;
            std::vector<std::string> args = {"clang++"};
            args.insert(args.end(), flags.begin(), flags.end());
            for (const std::string &a : {std::string("-c"), gen + "/" + u + ".cpp", std::string("-o"), work + "/" + u + ".o"}) args.push_back(a);
            const pid_t pid = spawn(clang, args, libdir, work, logs + "/" + u + ".log");
            if (pid < 0) failed = "cannot start the compiler: " + std::string(std::strerror(errno));
            else running[pid] = &unit;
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
        const Unit &unit = *it->second;
        running.erase(it);
        if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
            if (failed.empty()) {
                std::string text = head_of(logs + "/" + unit.name + ".log", 12);
                for (std::size_t at; (at = text.find(gen + "/")) != std::string::npos;) text.erase(at, gen.size() + 1);  // names alone
                failed = unit.name + ".cpp did not compile (" + exit_text(status) + "):\n" + text;
            }
            continue;
        }
        build_state::bytes_done += unit.bytes;
        build_state::files_done = static_cast<int>(++done);
        if (done % 50 == 0) std::fprintf(stderr, "[game] %zu of %zu compiled, %.1f s\n", done, units.size(), seconds() - t0);
    }
    if (!failed.empty()) return failed;
    const double t1 = seconds();
    build_state::phase = build_state::kLinking;

    std::vector<std::string> objects;
    for (const std::string &u : units) objects.push_back(work + "/" + u + ".o");
    std::vector<std::string> args = {"ld.lld"};
    for (const std::string &a : link_args(cc, lib + ".part", "libffxgame.so", objects)) args.push_back(a);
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

// The text of a small file of the APK's assets/, without the line end ("" when there is none).
std::string asset_text(const char *name) {
    std::string text;
    if (SDL_RWops *in = SDL_RWFromFile(name, "rb")) {
        char buf[256];
        for (std::size_t n; text.size() < 4096 && (n = SDL_RWread(in, buf, 1, sizeof buf)) > 0;) text.append(buf, n);
        SDL_RWclose(in);
    }
    while (!text.empty() && (text.back() == '\n' || text.back() == '\r' || text.back() == ' ')) text.pop_back();
    return text;
}

// Translates the game's program, read from the player's disc, into C++ in kit/src/gen, with the entry points and switched instructions
// the APK carries in kit/src/game (android/build_apk.ps1 -Translate): what port.sh's translation does on a PC for generated/ffx, the
// same translator (recomp::translate_program) giving the same files, less the code windows and vector programs the PC captured while
// the game ran (the battle code window, the VU1 programs). Those are the game's own code, which the APK does not carry: they run in
// the interpreters.
// Returns what went wrong, or nothing.
std::string translate_from_disc(const std::string &program, const std::vector<std::uint8_t> &elf, const std::string &kit) {
    const std::string entries = kit + "/src/game/entries.txt", toggles = kit + "/src/game/toggles.txt";
    if (!exists(entries)) return "the app carries no entry points to translate the game with (" + entries + ")";
    // The first line names the program the entries are of: the translation of another one (another region or release) would be wrong.
    std::string want = head_of(entries, 1);
    while (!want.empty() && (want.back() == '\n' || want.back() == '\r')) want.pop_back();
    if (elf.empty()) return "the game's program could not be read from the disc";
    if (want != recomp::program_line(elf))
        return std::string(is_ffx2() ? "This app is made for Final Fantasy X-2 (North America, SLUS-20672)"
                                     : "This app is made for Final Fantasy X (North America, SLUS-20312)") +
               ", and the program on this disc image is another one (" +
               program + ", " + std::to_string(elf.size()) + " bytes), so the app cannot make the game's code from it.";
    build_state::phase = build_state::kTranslating;
    recomp::ProgramRequest request;
    request.entries = entries;
    if (exists(toggles)) request.toggles = toggles;
    request.out = kit + "/src/gen";
    request.log = stderr;
    make_dirs(request.out);
    const double t0 = seconds();
    try {
        recomp::translate_program(elf, request);
    } catch (const std::exception &error) {
        return std::string("the translation of the game's program stopped: ") + error.what();
    }
    const double t1 = seconds();
    // One number for all the files (FNV-1a 64 of each name, a zero byte and its bytes, by name), to tell the translation from another:
    // the same as that of port.sh's files for the program alone (scripts/translation_digest.py).
    std::vector<std::string> names;
    if (DIR *d = opendir(request.out.c_str())) {
        while (dirent *e = readdir(d))
            if (e->d_name[0] != '.') names.push_back(e->d_name);
        closedir(d);
    }
    std::sort(names.begin(), names.end());
    std::uint64_t digest = 0xcbf29ce484222325ull;
    long long bytes = 0;
    const auto add = [&digest](const char *p, std::size_t n) {
        for (std::size_t i = 0; i < n; ++i) digest = (digest ^ static_cast<unsigned char>(p[i])) * 0x100000001b3ull;
    };
    std::vector<char> buf(1 << 20);
    for (const std::string &name : names) {
        add(name.c_str(), name.size() + 1);
        if (std::FILE *f = std::fopen((request.out + "/" + name).c_str(), "rb")) {
            for (std::size_t n; (n = std::fread(buf.data(), 1, buf.size(), f)) > 0; bytes += static_cast<long long>(n)) add(buf.data(), n);
            std::fclose(f);
        }
    }
    std::fprintf(stderr, "[game] translated %s from the disc in %.1f s: %zu files, %.1f MB, digest %016llx\n", program.c_str(), t1 - t0,
                 names.size(), bytes / 1e6, static_cast<unsigned long long>(digest));
    return {};
}

// Unpacks the APK's build files (assets/ffxbuild.tar) into kit; with always false only when kit/kit.id does not name this APK's archive
// (its length and assets/ffxbuild.id). Returns what went wrong, or nothing.
std::string unpack_kit(const std::string &kit, bool always) {
    SDL_RWops *tar = SDL_RWFromFile("ffxbuild.tar", "rb");
    if (!tar) return "the app's build files (assets/ffxbuild.tar) cannot be read";
    const std::string id = std::to_string(SDL_RWsize(tar)) + " " + asset_text("ffxbuild.id");
    if (!always && head_of(kit + "/kit.id", 1) == id + "\n") {
        SDL_RWclose(tar);
        return {};
    }
    remove_tree(kit);
    const double t0 = seconds();
    const std::string error = unpack_build_kit(tar, kit);
    SDL_RWclose(tar);
    if (!error.empty()) return error;
    if (std::FILE *f = std::fopen((kit + "/kit.id").c_str(), "w")) {
        std::fprintf(f, "%s\n", id.c_str());
        std::fclose(f);
    }
    std::fprintf(stderr, "[game] unpacked the app's build files to %s in %.1f s\n", kit.c_str(), seconds() - t0);
    return {};
}

// The live translators (runtime/src/vu_live.cpp: vector programs the game code does not have, ee_live.cpp: code the game copies into a
// window) compile with the compiler this build carries, as the game-code build does, into libraries in internal storage (Android
// loads no code from shared storage; PS2_VU_LIVE and PS2_EE_LIVE in env.txt still win). Its files are the ones load_game_code keeps
// unpacked in <internal>/ffxbuild/cc (from <files>/ffxbuild/cc without the APK's archive). Nothing without the compiler.
void use_carried_compiler(const std::string &files) {
    const std::string libdir = native_lib_dir(), clang = libdir + "/libffxcc_clang.so", lld = libdir + "/libffxcc_lld.so";
    const char *internal_path = SDL_AndroidGetInternalStoragePath();
    if (libdir.empty() || !internal_path || !exists(clang) || !exists(lld)) return;
    const std::string internal = internal_path;
    SDL_RWops *tar = SDL_RWFromFile("ffxbuild.tar", "rb");
    const std::string cc = tar ? internal + "/ffxbuild/cc" : files + "/ffxbuild/cc";
    if (tar) SDL_RWclose(tar);
    ps2::live::HostCompiler c;
    c.compiler = clang;
    c.compiler_name = "clang++";
    c.flags = target_flags(cc);
    c.linker = lld;
    c.linker_name = "ld.lld";
    c.link_args = [cc](const std::vector<std::filesystem::path> &objects, const std::filesystem::path &library) {
        std::vector<std::string> names;
        for (const std::filesystem::path &o : objects) names.push_back(o.string());
        return link_args(cc, library.string(), library.filename().string(), names);
    };
    c.environment = {"LD_LIBRARY_PATH=" + libdir, "TMPDIR=" + internal};
    ps2::live::set_host_compiler(std::move(c));
    setenv("PS2_VU_LIVE", (internal + "/vu1-live").c_str(), 0);
    setenv("PS2_EE_LIVE", (internal + "/ee-live").c_str(), 0);
}

}  // namespace

// A build made with -DPS2_GAME_CODE_EXTERNAL=ON has no game code in libmain.so. It loads libffxgame.so from the app's internal storage
// instead (Android loads no code from shared storage): the generated code compiled on the device and linked against this libmain.so.
// The app builds it once, with the compiler a test build carries (build_game_code above; the build page shows how far it is), and
// builds it again only when what it was built from changed (libffxgame.stamp next to the library says what that was). The game code
// comes from the generated code in <files>/ffxbuild/src/gen when that was pushed there, else from the game's program on the player's
// disc, which the app translates itself when the APK carries what that needs (translate_from_disc above; assets/ffxbuild.id names it).
// The compiler's files and the runtime's headers come from the APK (assets/ffxbuild.tar; without it, from <files>/ffxbuild/cc and
// src/include). PS2_BUILD_GAME in env.txt builds it again anyway, from the folder it names when that starts with '/'. With none of that,
// <files>/libffxgame.so is copied in (a library built elsewhere). Its registration functions are the register_generated_code() and
// register_generated_vu() that a normal build links in (generated table.cpp and vu1_table.cpp; a translation from the disc has no vector
// programs, and libmain.so's own empty register_generated_vu() stands in).
// program and elf: the game's program as main() read it from the disc (its name there and its bytes).
bool load_game_code(const std::string &program, const std::vector<std::uint8_t> &elf) {
    const char *internal = SDL_AndroidGetInternalStoragePath();
    auto fail = [](const std::string &what) {
        const int was = build_state::phase.exchange(build_state::kFailed);
        build_state::end_ms = build_state::now_ms();
        const bool building = was == build_state::kUnpacking || was == build_state::kTranslating || was == build_state::kCompiling ||
                              was == build_state::kLinking;
        const std::string text = std::string(building ? "The game code could not be built." : "The game code could not be loaded.") + "\n\n" + what;
        std::fprintf(stderr, "[game] %s\n", what.c_str());
        __android_log_print(ANDROID_LOG_ERROR, "ps2run", "%s", text.c_str());
        SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, app_name(), text.c_str(), nullptr);
        return false;
    };
    if (!internal) return fail(std::string("no internal storage folder: ") + SDL_GetError());
    const std::string to = std::string(internal) + "/libffxgame.so", stamp_path = std::string(internal) + "/libffxgame.stamp";
    const char *force = std::getenv("PS2_BUILD_GAME");
    const std::string dir = force && force[0] == '/' ? std::string(force) : g_files + "/ffxbuild";
    const std::string inputs = inputs_stamp(dir), main_id = own_build_id();
    // Pushed generated code wins; else the APK's kit, when it can translate, makes the game code from the disc.
    const std::string kit_id = inputs.empty() ? asset_text("ffxbuild.id") : std::string();
    const bool from_disc = !kit_id.empty();
    const std::string stamp = "libmain " + main_id + "\n" +
                              (from_disc ? "kit " + kit_id + "\ndisc " + recomp::program_line(elf) : "inputs " + inputs) + "\n";
    const std::string built = head_of(stamp_path, 3);
    const bool same_main = !main_id.empty() && built.rfind("libmain " + main_id + "\n", 0) == 0;
    const std::string kit = std::string(internal) + "/ffxbuild";
    if (!force && exists(to) && same_main && ((inputs.empty() && !from_disc) || built == stamp)) {
        std::fprintf(stderr, "[game] %s is up to date (libmain %s)\n", to.c_str(), main_id.c_str());
        // the live translators compile with the app's compiler files: unpacked again when they are not there, or are another APK's
        if (SDL_RWops *tar = SDL_RWFromFile("ffxbuild.tar", "rb")) {
            SDL_RWclose(tar);
            const std::string error = unpack_kit(kit, false);
            if (!error.empty()) return fail(error);
        }
    } else if (!inputs.empty() || from_disc) {
        unlink(stamp_path.c_str());  // a build that stops half way leaves no stamp behind
        build_state::end_ms = 0;
        build_state::start_ms = build_state::now_ms();
        BuildInputs in {dir + "/cc", dir + "/src/include", dir + "/src/gen", dir + "/logs"};
        // The compiler's files and the runtime's headers come with the app when it carries them (unpacked for the build; the
        // compiler's files stay for the live translators, use_carried_compiler); else from dir as well (pushed with adb).
        if (SDL_RWops *tar = SDL_RWFromFile("ffxbuild.tar", "rb")) {
            SDL_RWclose(tar);
            const std::string error = unpack_kit(kit, true);
            if (!error.empty()) return fail(error);
            in.cc = kit + "/cc";
            in.include = kit + "/src/include";
        }
        std::string error;
        if (from_disc) {
            error = translate_from_disc(program, elf, kit);
            in.gen = kit + "/src/gen";
        }
        if (error.empty()) error = build_game_code(in, internal, to);
        remove_tree(kit + "/src");  // the headers and the translation: only the build reads them
        if (from_disc) rmdir(dir.c_str());  // the logs' folder, when the build made it and left it empty
        if (!error.empty()) return fail(error);
        if (std::FILE *f = std::fopen(stamp_path.c_str(), "w")) {
            std::fputs(stamp.c_str(), f);
            std::fclose(f);
        }
    } else if (force) {
        return fail("PS2_BUILD_GAME is set, but there is no generated code in " + dir + "/src/gen, and the app cannot translate the game itself");
    } else {
        const std::string from = g_files + "/libffxgame.so";
        std::FILE *in = std::fopen(from.c_str(), "rb");
        if (!in) return fail("no game code: neither the build inputs in " + dir + " nor " + from);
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
    auto vu = reinterpret_cast<void (*)()>(dlsym(lib, "_Z21register_generated_vuv"));  // libmain.so's empty one when the library has none
    if (!code) return fail("libffxgame.so has no register_generated_code");
    std::fprintf(stderr, "[game] loaded %s\n", to.c_str());
    code();
    if (vu) vu();
    else std::fprintf(stderr, "[game] no vector programs in the game code\n");
    build_state::end_ms = build_state::now_ms();
    build_state::phase = build_state::kReady;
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
    // Final Fantasy X-2's title waits on the chip once a picture (it reads back what it drew): handing the chip the finished batches while
    // the drawing thread waits on the game takes it from about 40 to about 60 pictures a second on the AYN Thor, the pictures unchanged.
    // PS2_IDLE_SUBMIT=0 in env.txt turns it off.
    if (is_ffx2()) setenv("PS2_IDLE_SUBMIT", "8", 0);
#ifdef PS2_GAME_CODE_EXTERNAL
    use_carried_compiler(files);
#endif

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
