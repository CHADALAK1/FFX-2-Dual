// Uploads into graphics memory (LoadImage) in every pixel format, no game needed: ninja ps2uploadwordstest, then python tests/upload_words.py.
//
// The drawing program writes the 16-, 8- and 4-bit pixels of an upload a word of memory per thread (upload_words in runtime/src/gs/gpu/gs.wgsl,
// PS2_GPU_UPLOAD_WORDS), and puts uploads into different buffers in one command when no block of memory has pixels of both (PS2_GPU_UPLOAD_JOIN). Each case
// here fills 256 KiB of graphics memory with a known 32-bit pattern, makes a run of uploads of one format into it (random places, sizes and buffer widths,
// pictures side by side in one buffer, small pictures in other buffers within the same pages, the data sent in pieces that end inside a row), then reads
// the memory back word for word and prints its checksum. tests/upload_words.py wants the same lines from the software renderer (PS2_GS=software)
// and from the drawing program with each switch on and off, with and without atomic access to memory, and at twice the resolution.
// `ps2uploadwordstest N` makes N cases per format (3 by default).
#include "gs/gif.hpp"
#include "gs/gs.hpp"
#include "gs/queue.hpp"
#include "ps2/memory.hpp"
#include "ps2/system.hpp"

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <random>
#include <string>
#include <thread>
#include <vector>

using namespace ps2;

namespace {

constexpr std::uint32_t kPackets = 0x00100000;  // main memory for the GIF packets and the pictures' bytes
constexpr std::uint32_t kRead = 0x00400000;     // where the memory is read back to
constexpr std::uint32_t kWidth = 512, kHeight = 128;  // the area checked: 32-bit pixels from block 0, 8 pages wide, 4 page rows (256 KiB)

std::uint32_t g_at = kPackets;

std::uint8_t *ram(std::uint32_t a) { return g_ram + a; }

// Room for n bytes of packets, starting over at kPackets when the space runs out (the transfers before have been taken by then).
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

std::uint32_t bits_of(std::uint32_t psm) {
    switch (psm) {
    case gs::PSMCT24: case gs::PSMZ24: return 24;
    case gs::PSMCT16: case gs::PSMCT16S: case gs::PSMZ16: case gs::PSMZ16S: return 16;
    case gs::PSMT8: case gs::PSMT8H: return 8;
    case gs::PSMT4: case gs::PSMT4HL: case gs::PSMT4HH: return 4;
    default: return 32;
    }
}

// LoadImage of a w x h picture at (x, y) of a buffer, its bytes made by `rng`, sent as `pieces` IMAGE packets of whole quadwords (the last ones may
// end inside a row and inside a word: each piece is an upload record of its own).
void load(std::mt19937 &rng, std::uint32_t dbp, std::uint32_t dbw, std::uint32_t dpsm, std::uint32_t x, std::uint32_t y, std::uint32_t w, std::uint32_t h, int pieces) {
    send_ad({0x50, bitbltbuf(0, 0, 0, dbp, dbw, dpsm), 0x51, static_cast<std::uint64_t>(x) << 32 | static_cast<std::uint64_t>(y) << 48, 0x52,
             w | static_cast<std::uint64_t>(h) << 32, 0x53, 0});
    const std::uint32_t bytes = static_cast<std::uint32_t>((static_cast<std::uint64_t>(w) * h * bits_of(dpsm) + 7) / 8);
    const std::uint32_t qwc = (bytes + 15) / 16;
    std::vector<std::uint32_t> cut = {0, qwc};
    for (int i = 1; i < pieces && qwc > 1; ++i) cut.push_back(1 + rng() % (qwc - 1));
    std::sort(cut.begin(), cut.end());
    for (std::size_t i = 0; i + 1 < cut.size(); ++i) {
        const std::uint32_t n = cut[i + 1] - cut[i];
        if (!n) continue;
        std::uint8_t *at = room((n + 1) * 16);
        const std::uint64_t tag[2] = {n | (1ull << 15) | (2ull << 58), 0};
        std::memcpy(at, tag, 16);
        for (std::uint32_t b = 0; b < n * 16; ++b) at[16 + b] = static_cast<std::uint8_t>(rng());
        gif::transfer(3, at, n + 1);
    }
}

std::uint64_t fnv(const std::uint8_t *p, std::size_t n) {
    std::uint64_t h = 1469598103934665603ull;
    for (std::size_t i = 0; i < n; ++i) h = (h ^ p[i]) * 1099511628211ull;
    return h;
}

// The checked area as it is now, every word of it as it is whatever format wrote it: read as 32-bit depth, which is always read from memory as it
// is now (a 32-bit colour download of the same rectangle as before gets the bytes kept from that one, gs.cpp read_image), with the depth trip off.
std::uint64_t memory_sum() {
    send_ad({0x50, bitbltbuf(0, kWidth / 64, gs::PSMZ32, 0, 0, 0), 0x51, 0, 0x52, kWidth | static_cast<std::uint64_t>(kHeight) << 32, 0x53, 1});
    const std::uint32_t qwc = kWidth * kHeight * 4 / 16;
    gs::read_image(ram(kRead), qwc);
    return fnv(ram(kRead), static_cast<std::size_t>(qwc) * 16);
}

std::string run_case(std::uint32_t psm, std::uint32_t seed) {
    std::mt19937 rng(seed);
    load(rng, 0, kWidth / 64, gs::PSMCT32, 0, 0, kWidth, kHeight, 1);  // the known pattern under everything
    const std::uint32_t bits = bits_of(psm);
    for (int n = 0; n < 24; ++n) {
        const std::uint32_t kind = rng() % 4;
        const std::uint32_t bw = (bits <= 8 ? 2u : 1u) << (rng() % 3);  // 8- and 4-bit buffers are whole pages wide (128 pixels)
        const std::uint32_t dbp = (rng() % 24) * 32 + (kind == 2 ? rng() % 32 : 0);  // whole pages, or (kind 2) any block of one
        const std::uint32_t across = bw * 64;
        std::uint32_t w = 1 + rng() % std::min(across, 96u), h = 1 + rng() % 40;
        std::uint32_t x = rng() % (across - w + 1), y = rng() % 48;
        if (kind == 2) w = std::min(w, 24u), h = std::min(h, 12u);  // small pictures here and there in a page
        load(rng, dbp, bw, psm, x, y, w, h, 1 + static_cast<int>(rng() % 3));
        if (kind == 1 && x + w < across) {  // another picture right after it in the same buffer: they share blocks
            const std::uint32_t w2 = 1 + rng() % (across - x - w);
            load(rng, dbp, bw, psm, x + w, y + rng() % 3, w2, h, 1 + static_cast<int>(rng() % 2));
        }
        if (kind == 3) load(rng, dbp, bw, psm, x, y, w, h, 2);  // the same place again (the second must win)
    }
    char line[96];
    std::snprintf(line, sizeof line, "psm %02x seed %u memory %016llx", psm, seed, static_cast<unsigned long long>(memory_sum()));
    return line;
}

}  // namespace

int main(int argc, char **argv) {
    const std::uint32_t seeds = argc > 1 ? static_cast<std::uint32_t>(std::max(1, std::atoi(argv[1]))) : 3u;  // cases per format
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
    const std::uint32_t formats[] = {gs::PSMCT32, gs::PSMCT24, gs::PSMCT16, gs::PSMCT16S, gs::PSMZ16, gs::PSMZ16S, gs::PSMT8, gs::PSMT4, gs::PSMT8H, gs::PSMT4HL, gs::PSMT4HH};
    for (const std::uint32_t psm : formats)
        for (std::uint32_t seed = 1; seed <= seeds; ++seed) std::printf("%s\n", run_case(psm, seed * 7919u + psm).c_str());
    std::fflush(stdout);
    stop = true;
    gs::queue::render().wake();
    render.join();
    return 0;
}
