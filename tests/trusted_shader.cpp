// No game data, no graphics: the default of PS2_GPU_TRUSTED per platform and graphics vendor.
#include "gs/gpu/trusted.hpp"

#include <cstdio>

using ps2::gs::gpu::trusted_shader;

static int failed = 0;
static void check(bool got, bool want, const char *what) {
    if (got != want) { std::printf("FAIL %s\n", what); ++failed; }
}

int main() {
    check(trusted_shader(0x8086, true, false, ""), true, "Intel on Windows defaults on");
    check(trusted_shader(0x8086, false, false, ""), false, "Intel on Linux defaults off");
    check(trusted_shader(0x10de, true, false, ""), false, "NVIDIA on Windows defaults off");
    check(trusted_shader(0x1002, true, false, ""), false, "AMD on Windows defaults off");
    check(trusted_shader(0, true, false, ""), false, "unknown vendor defaults off");
    check(trusted_shader(0x8086, true, false, "0"), false, "0 turns Intel on Windows off");
    check(trusted_shader(0x10de, false, false, "1"), true, "1 turns NVIDIA on Linux on");
    check(trusted_shader(0x8086, false, false, "1"), true, "1 turns Intel on Linux on");
    check(trusted_shader(0x8086, true, false, "yes"), true, "other text keeps the default (on)");
    check(trusted_shader(0x10de, true, false, "yes"), false, "other text keeps the default (off)");
    check(trusted_shader(0x5143, false, true, ""), true, "Adreno on Android defaults on");
    check(trusted_shader(0x5143, true, false, ""), false, "Adreno on Windows defaults off");
    check(trusted_shader(0x13b5, false, true, ""), false, "Mali on Android defaults off");
    check(trusted_shader(0x8086, false, true, ""), false, "Intel on Android defaults off");
    check(trusted_shader(0x5143, false, true, "0"), false, "0 turns Adreno on Android off");
    std::printf(failed ? "trusted_shader: %d failed\n" : "trusted_shader: all passed\n", failed);
    return failed != 0;
}
