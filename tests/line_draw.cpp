// Random lines drawn by the drawing program (runtime/src/gs/gpu: tiles.cpp's lists, gs.wgsl's raster loop and shade_at), no game needed:
// ninja ps2linedrawtest. Each case fills 1 MiB of graphics memory with a known pattern, draws a few thousand lines into it (fans of rays from
// one point out past the edges as FFX's battle transition draws them, short and long slanting lines, flat, upright and zero-length ones, ends
// at sixteenths of a pixel, blended or not, flat or smooth colour) and prints a checksum of the memory. A change that must not alter what lines
// draw gives the same lines before and after it; run it with PS2_SCALE=1 to 4 and PS2_GPU_NONATOMIC=1 (as on Android).
// `ps2linedrawtest N` runs N cases (6 by default).
#include "gs/gif.hpp"
#include "gs/gs.hpp"
#include "gs/queue.hpp"
#include "ps2/memory.hpp"
#include "ps2/system.hpp"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <random>
#include <thread>
#include <vector>

using namespace ps2;

namespace {

constexpr std::uint32_t kPackets = 0x00100000;        // main memory for the GIF packets
constexpr std::uint32_t kRead = 0x00400000;           // where the memory is read back to
constexpr std::uint32_t kWidth = 512, kHeight = 512;  // the frame: 32-bit pixels from block 0 (1 MiB)
constexpr int kOffset = 1024;                         // XYOFFSET in pixels, so that ends left of and above the frame can be sent

std::uint32_t g_at = kPackets;

std::uint8_t *ram(std::uint32_t a) { return g_ram + a; }

std::uint8_t *room(std::size_t n) {
    if (g_at + n > kPackets + 0x200000) g_at = kPackets;
    std::uint8_t *p = ram(g_at);
    g_at += static_cast<std::uint32_t>((n + 15) & ~std::size_t(15));
    return p;
}

void send_ad(const std::vector<std::uint64_t> &regs) {  // pairs of register and value
    const std::uint32_t n = static_cast<std::uint32_t>(regs.size() / 2);
    std::uint8_t *at = room((n + 1) * 16);
    const std::uint64_t tag[2] = {n | (1ull << 15) | (1ull << 60), 0xE};
    std::memcpy(at, tag, 16);
    for (std::uint32_t i = 0; i < n; ++i) {
        const std::uint64_t q[2] = {regs[i * 2 + 1], regs[i * 2]};
        std::memcpy(at + 16 + i * 16, q, 16);
    }
    gif::transfer(3, at, n + 1);
}

std::uint64_t bitbltbuf(std::uint32_t sbp, std::uint32_t sbw, std::uint32_t spsm, std::uint32_t dbp, std::uint32_t dbw, std::uint32_t dpsm) {
    return sbp | static_cast<std::uint64_t>(sbw) << 16 | static_cast<std::uint64_t>(spsm) << 24 | static_cast<std::uint64_t>(dbp) << 32 |
           static_cast<std::uint64_t>(dbw) << 48 | static_cast<std::uint64_t>(dpsm) << 56;
}

void fill(std::mt19937 &rng) {  // the known pattern under the lines
    send_ad({0x50, bitbltbuf(0, 0, 0, 0, kWidth / 64, gs::PSMCT32), 0x51, 0, 0x52, kWidth | static_cast<std::uint64_t>(kHeight) << 32, 0x53, 0});
    const std::uint32_t qwc = kWidth * kHeight * 4 / 16;
    for (std::uint32_t done = 0; done < qwc;) {
        const std::uint32_t n = std::min(qwc - done, 8192u);
        std::uint8_t *at = room((n + 1) * 16);
        const std::uint64_t tag[2] = {n | (1ull << 15) | (2ull << 58), 0};
        std::memcpy(at, tag, 16);
        for (std::uint32_t b = 0; b < n * 16; ++b) at[16 + b] = static_cast<std::uint8_t>(rng());
        gif::transfer(3, at, n + 1);
        done += n;
    }
}

std::uint64_t fnv(const std::uint8_t *p, std::size_t n) {
    std::uint64_t h = 1469598103934665603ull;
    for (std::size_t i = 0; i < n; ++i) h = (h ^ p[i]) * 1099511628211ull;
    return h;
}

std::uint64_t memory_sum() {  // read as 32-bit depth, as tests/upload_words.cpp does (memory as it is now)
    send_ad({0x50, bitbltbuf(0, kWidth / 64, gs::PSMZ32, 0, 0, 0), 0x51, 0, 0x52, kWidth | static_cast<std::uint64_t>(kHeight) << 32, 0x53, 1});
    const std::uint32_t qwc = kWidth * kHeight * 4 / 16;
    gs::read_image(ram(kRead), qwc);
    return fnv(ram(kRead), static_cast<std::size_t>(qwc) * 16);
}

std::uint64_t xyz(float x, float y, std::uint32_t z) {
    const auto fixed = [](float v) { return static_cast<std::uint64_t>(std::clamp(static_cast<int>(std::lround((v + kOffset) * 16.0f)), 0, 65535)); };
    return fixed(x) | fixed(y) << 16 | static_cast<std::uint64_t>(z) << 32;
}

std::uint64_t rgbaq(std::mt19937 &rng) {
    const float q = 1.0f;
    std::uint32_t qbits;
    std::memcpy(&qbits, &q, 4);
    return (rng() & 0xFFu) | (rng() & 0xFFu) << 8 | (rng() & 0xFFu) << 16 | static_cast<std::uint64_t>(rng() % 0x81u) << 24 |
           static_cast<std::uint64_t>(qbits) << 32;
}

std::uint64_t run_case(std::uint32_t seed, std::uint32_t lines) {
    std::mt19937 rng(seed);
    fill(rng);
    send_ad({0x4C, static_cast<std::uint64_t>(kWidth / 64) << 16,                               // FRAME_1: block 0, 32-bit
             0x4E, 128u | (1ull << 32),                                                          // ZBUF_1: 1 MiB on, not written
             0x40, static_cast<std::uint64_t>(kWidth - 1) << 16 | static_cast<std::uint64_t>(kHeight - 1) << 48,  // SCISSOR_1: the frame
             0x18, static_cast<std::uint64_t>(kOffset * 16) | static_cast<std::uint64_t>(kOffset * 16) << 32,     // XYOFFSET_1
             0x1A, 1,                                                                            // PRMODECONT: PRIM's own settings
             0x47, (1u << 16) | (1u << 17),                                                      // TEST_1: depth test, always passes
             0x42, 0x44});                                                                       // ALPHA_1: (Cs - Cd) * As + Cd
    const auto sixteenths = [&](float lo, float hi) { return lo + static_cast<float>(rng() % static_cast<std::uint32_t>((hi - lo) * 16.0f)) / 16.0f; };
    float cx = sixteenths(200, 312), cy = sixteenths(200, 312);
    for (std::uint32_t i = 0; i < lines; ++i) {
        float x0, y0, x1, y1;
        const std::uint32_t shape = rng() % 20;
        if (shape < 8) {  // a ray of the fan
            const float angle = static_cast<float>(rng() % 36000) * 0.000174533f, length = static_cast<float>(250 + rng() % 600);
            x0 = cx + static_cast<float>(rng() % 33) / 16.0f, y0 = cy + static_cast<float>(rng() % 33) / 16.0f;
            x1 = std::round((x0 + std::cos(angle) * length) * 16.0f) / 16.0f, y1 = std::round((y0 + std::sin(angle) * length) * 16.0f) / 16.0f;
        } else if (shape < 12) {  // short
            x0 = sixteenths(-20, 532), y0 = sixteenths(-20, 532);
            x1 = x0 + sixteenths(-20, 20), y1 = y0 + sixteenths(-20, 20);
        } else if (shape < 15) {  // long
            x0 = sixteenths(-200, 712), y0 = sixteenths(-200, 712), x1 = sixteenths(-200, 712), y1 = sixteenths(-200, 712);
        } else if (shape < 17) {  // flat or almost
            x0 = sixteenths(-50, 562), y0 = sixteenths(-5, 517), x1 = sixteenths(-50, 562), y1 = y0 + static_cast<float>(static_cast<int>(rng() % 9) - 4) / 16.0f;
        } else if (shape < 19) {  // upright or almost
            x0 = sixteenths(-5, 517), y0 = sixteenths(-50, 562), y1 = sixteenths(-50, 562), x1 = x0 + static_cast<float>(static_cast<int>(rng() % 9) - 4) / 16.0f;
        } else {  // a point
            x0 = x1 = sixteenths(0, 512), y0 = y1 = sixteenths(0, 512);
        }
        if (rng() % 64 == 0) cx = sixteenths(150, 362), cy = sixteenths(150, 362);  // a new fan
        const std::uint64_t prim = 1u | (rng() % 2 ? 1u << 3 : 0u) | (rng() % 4 ? 1u << 6 : 0u);  // line, smooth or flat, mostly blended
        send_ad({0x00, prim, 0x01, rgbaq(rng), 0x05, xyz(x0, y0, rng()), 0x01, rgbaq(rng), 0x05, xyz(x1, y1, rng())});
    }
    return memory_sum();
}

}  // namespace

int main(int argc, char **argv) {
    const std::uint32_t cases = argc > 1 ? static_cast<std::uint32_t>(std::max(1, std::atoi(argv[1]))) : 6u;
#ifdef _WIN32
    _putenv_s("PS2_DEPTH_TRIP", "0");
#else
    setenv("PS2_DEPTH_TRIP", "0", 1);
#endif
    gs::init();
    gs::start_thread();
    std::atomic<bool> stop{false};
    std::thread render([&] {
        while (!stop.load())
            if (gs::render_pending([](const gs::DisplayRegs &) {}, 8.0) == Rendered::idle) gs::queue::render().wait_for_work(4);
    });
    for (std::uint32_t c = 1; c <= cases; ++c) {
        const std::uint32_t lines = c % 3 == 0 ? 6000u : c % 3 == 1 ? 2000u : 300u;
        std::printf("case %u: %u lines, memory %016llx\n", c, lines, static_cast<unsigned long long>(run_case(c * 7919u, lines)));
    }
    std::fflush(stdout);
    stop = true;
    gs::queue::render().wake();
    render.join();
    return 0;
}
