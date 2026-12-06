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
#include <dlfcn.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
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
// A build made with -DPS2_GAME_CODE_EXTERNAL=ON has no game code in libmain.so. It loads <files>/libffxgame.so instead: the
// generated code compiled on the device from the player's own disc and linked against this libmain.so. Android loads no code from
// shared storage, so the library is copied into the app's internal storage first. Its two registration functions are the
// register_generated_code() and register_generated_vu() that a normal build links in (generated table.cpp and vu1_table.cpp).
bool load_game_code() {
    const std::string from = g_files + "/libffxgame.so";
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
    void *lib = dlopen(to.c_str(), RTLD_NOW);
    if (!lib) return fail(std::string("dlopen: ") + dlerror());
    auto code = reinterpret_cast<void (*)()>(dlsym(lib, "_Z23register_generated_codev"));
    auto vu = reinterpret_cast<void (*)()>(dlsym(lib, "_Z21register_generated_vuv"));
    if (!code || !vu) return fail("libffxgame.so has no register_generated_code/register_generated_vu");
    std::fprintf(stderr, "[game] loaded %s (%zu bytes, copied from %s)\n", to.c_str(), total, from.c_str());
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
