// A miss the interpreter runs meanwhile must get its library while an upgrade (a quick library's code again with the normal flags) is
// being made.
//
// The worker makes one library at a time, and an upgrade starts no more compilers while a build the game may need waits. FFX-2 on an
// AYN Thor: the upgrade of the loader image was under way when the battle missed, the battle's build waited for the worker and the
// upgrade waited for the battle's build, and the battle's library never came. The upgrade must make way and be made again afterwards.
//
// No game and no disc. A made-up program and two made-up blocks of loaded code. The first holds a function at the start of each of its
// 16 KiB units (so its library is several files, each a few seconds to compile with the normal flags), the second one function D. Misses are run by the interpreter meanwhile
// (PS2_MISS_INTERP) and one compiler runs at a time (PS2_EE_LIVE_JOBS=1). The game misses B in the first block; once its quick library
// is in and its upgrade is being compiled, it misses D. D's library must come, and then the first block's optimised one. It needs a C++
// compiler the live translator can find (clang++ on the PATH) and takes a minute or two.
//
//   ninja -C build/tests ps2eeliveyieldtest && build/tests/ps2eeliveyieldtest
#include "ps2/ee_live.hpp"
#include "ps2/generated.hpp"
#include "ps2/memory.hpp"
#include "ps2/system.hpp"

#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <string>
#include <thread>
#include <vector>

namespace fs = std::filesystem;

namespace {
constexpr std::uint32_t kBase = 0x00300000;        // the first block of loaded code
constexpr std::uint32_t kUnits = 8;                // its 16 KiB units, each starting with a function
constexpr std::uint32_t kLong = 3000;              // instructions of each of its functions: the normal flags take a while on them
constexpr std::uint32_t kA = kBase + 0x008, kB = kBase + 0x3F00;
constexpr std::uint32_t kOther = 0x00380000;       // the second block, far enough away to be an image of its own
constexpr std::uint32_t kD = kOther + 0x100;

void put(std::vector<std::uint8_t> &out, std::size_t at, std::uint32_t v) {
    if (out.size() < at + 4) out.resize(at + 4);
    std::memcpy(out.data() + at, &v, 4);
}

// The smallest MIPS executable: one executable segment at 0x00100000 holding "jr ra; nop".
std::vector<std::uint8_t> tiny_program() {
    std::vector<std::uint8_t> e(0x200, 0);
    const std::uint8_t ident[] = {0x7F, 'E', 'L', 'F', 1, 1, 1};
    std::memcpy(e.data(), ident, sizeof ident);
    const auto h16 = [&](std::size_t at, std::uint16_t v) { std::memcpy(e.data() + at, &v, 2); };
    h16(16, 2); h16(18, 8);                 // executable, MIPS
    put(e, 20, 1);                          // version
    put(e, 24, 0x00100000);                 // entry
    put(e, 28, 52);                         // program header at 52
    h16(40, 52); h16(42, 32); h16(44, 1);   // header size, program header size, one header
    put(e, 52 + 0, 1);                      // PT_LOAD
    put(e, 52 + 4, 0x100);                  // file offset
    put(e, 52 + 8, 0x00100000);             // virtual address
    put(e, 52 + 12, 0x00100000);
    put(e, 52 + 16, 8);                     // file size
    put(e, 52 + 20, 8);                     // memory size
    put(e, 52 + 24, 5);                     // read + execute
    put(e, 0x100, 0x03E00008);              // jr ra
    put(e, 0x104, 0);                       // nop
    return e;
}

void set_env(const char *name, const char *value) {
#ifdef _WIN32
    _putenv_s(name, value);
#else
    setenv(name, value, 1);
#endif
}
}

int main() {
    set_env("PS2_MISS_INTERP", "1");       // misses go to the background, as on Android
    set_env("PS2_EE_LIVE_JOBS", "1");      // one compiler at a time: the upgrade has files left to start when D misses
    set_env("PS2_EE_LIVE_VERBOSE", "1");
    const fs::path cache = fs::temp_directory_path() / "ps2-ee-live-yield-test";
    std::error_code error;
    fs::remove_all(cache, error);

    const std::vector<std::uint8_t> program = tiny_program();
    ps2::ee::live::start(program, cache.string(), "");
    if (!ps2::ee::live::active()) {
        std::printf("ee live yield: SKIP, no C++ compiler found for the live translator\n");
        return 77;
    }

    // B and D: addiu v0, zero, n; jr ra; nop. Each unit of the first block starts with a return and its delay slot, then a long function
    // the search of the image finds (it follows a return): addiu v0, zero, n, then kLong times addiu v0, v0, 1, then jr ra; nop. B and
    // D sit after a word that is neither a return nor padding: only the miss names them.
    const auto word = [&](std::uint32_t at, std::uint32_t v) { std::memcpy(ps2::g_ram + at, &v, 4); };
    const auto function = [&](std::uint32_t at, std::uint32_t n) { word(at, 0x24020000u | n); word(at + 4, 0x03E00008); word(at + 8, 0); };
    for (std::uint32_t u = 0; u < kUnits; ++u) {
        std::uint32_t at = kBase + u * 0x4000;
        word(at, 0x03E00008); word(at + 4, 0);
        word(at += 8, 0x24020010u + u);
        for (std::uint32_t k = 0; k < kLong; ++k) word(at += 4, 0x24420001u);
        word(at + 4, 0x03E00008); word(at + 8, 0);
    }
    word(kB - 4, 0x7C0F1234);   // junk
    function(kB, 2);
    word(kD - 4, 0x7C0F1234);
    function(kD, 4);

    if (ps2::has_code(kA) || ps2::has_code(kB) || ps2::has_code(kD)) {
        std::printf("ee live yield: FAIL, code is there before anything was translated\n");
        return 1;
    }
    using Clock = std::chrono::steady_clock;
    const auto began = Clock::now();
    const auto waited = [&] { return std::chrono::duration<double>(Clock::now() - began).count(); };
    const auto until = [&](double limit, auto done) {
        for (; waited() < limit; std::this_thread::sleep_for(std::chrono::milliseconds(20))) {
            ps2::ee::live::frame_tick();
            if (done()) return true;
        }
        return false;
    };

    ps2::ee::live::translate_missing(kB);
    if (!until(120, [] { return ps2::has_code(kB); })) {
        std::printf("ee live yield: FAIL, the quick library of the first block never came\n");
        std::fflush(stdout);
        std::_Exit(1);
    }
    std::printf("quick library of the first block in use after %.1f s (rank of A %d)\n", waited(), ps2::serving_rank(kA));
    // The upgrade is queued at the frame the quick library came in; give the worker a moment to start compiling it.
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    const double missed = waited();
    ps2::ee::live::translate_missing(kD);
    const bool d = until(missed + 120, [] { return ps2::has_code(kD); });
    const double d_after = waited() - missed;
    const bool upgraded = d && until(300, [] { return ps2::serving_rank(kA) == 1; });
    std::printf("D %s %.1f s after its miss; the first block's optimised library %s (%.1f s)\n", d ? "served" : "still not served", d_after,
                upgraded ? "came after it" : "did not come", waited());
    int failed = 0;
    if (!d) { std::printf("  FAIL the miss at D never got its library (the upgrade under way did not make way)\n"); ++failed; }
    if (d && !upgraded) { std::printf("  FAIL the upgrade that made way was not made again\n"); ++failed; }
    if (upgraded && (ps2::serving_rank(kB) != 1 || ps2::serving_rank(kA + 0x4000) != 1)) {
        std::printf("  FAIL the optimised library does not serve all of the first block (ranks B %d, second unit %d)\n", ps2::serving_rank(kB), ps2::serving_rank(kA + 0x4000));
        ++failed;
    }
    std::printf(failed ? "ee live yield: %d checks FAILED\n" : "ee live yield: PASS\n", failed);
    std::fflush(stdout);
    std::_Exit(failed ? 1 : 0);   // a build that is still under way must not hold the test up
}
