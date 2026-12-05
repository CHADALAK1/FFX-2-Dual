// The second screen of a dual-screen Android handheld (the AYN Thor's lower screen), native side of
// android/java/com/ps2native/ffx/DualActivity.java:
//  - its surface: the game's own menu is shown there while the menu rule below says the menu is open (runtime: set_second_window)
//  - buttons held on its touch panel go to controller port 1 (host/window.cpp, poll_port)
//  - reads of the game's memory for the live menu (party, gil, ...); which addresses mean what lives in the Java side and its
//    config file, so a game is described without rebuilding this
//  - the menu rule: the game's menu is open while (u8/u16/u32 at addr) & mask == value

#ifdef __ANDROID__

#include "ps2/memory.hpp"
#include "ps2/system.hpp"
#include "ps2/video.hpp"
#include "window.hpp"

#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <vector>

namespace {

std::atomic<std::uint16_t> g_touch{0};

std::mutex g_window_mutex;
ANativeWindow *g_window = nullptr;  // our reference to the window last handed to the runtime

struct MenuRule {
    std::uint32_t addr = 0, size = 0, mask = 0, value = 0;
};
std::atomic<bool> g_rule_on{false};
MenuRule g_rule;  // written only while g_rule_on is false
std::atomic<bool> g_route_enabled{true};

std::uint32_t peek(std::uint32_t addr, std::uint32_t size) {
    addr &= 0x1FFFFFFFu;  // kseg0/kseg1 and the uncached mirror all reach the same RAM
    if (addr >= ps2::kRamSize || addr + size > ps2::kRamSize) return 0;
    std::uint32_t v = 0;
    std::memcpy(&v, ps2::g_ram + addr, size);  // little endian, as the console
    return v;
}

bool menu_open() {
    if (!g_rule_on.load(std::memory_order_acquire)) return false;
    return (peek(g_rule.addr, g_rule.size) & g_rule.mask) == g_rule.value;
}

bool route_to_second() { return g_route_enabled.load(std::memory_order_relaxed) && menu_open(); }

}  // namespace

extern "C" std::uint16_t ps2_touch_buttons() { return g_touch.load(std::memory_order_relaxed); }

extern "C" {

// surface: the lower screen's Surface, or null when it went away.
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativeSecondSurface(JNIEnv *env, jclass, jobject surface, jint width, jint height) {
    ANativeWindow *window = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    std::lock_guard<std::mutex> lock(g_window_mutex);
    ps2::set_second_route(route_to_second);
    // The runtime takes its own reference when it takes the window over; after this call it can no longer take the old one, so ours goes.
    ps2::set_second_window(window, static_cast<std::uint32_t>(width), static_cast<std::uint32_t>(height));
    if (g_window) ANativeWindow_release(g_window);
    g_window = window;
    __android_log_print(ANDROID_LOG_INFO, "ps2run", "second screen surface %s (%dx%d)", window ? "set" : "gone", width, height);
}

// mask: PS2 pad bits (bit 0 select, 3 start, 4 up, 5 right, 6 down, 7 left, 10 L1, 11 R1, 12 triangle, 13 circle, 14 cross, 15 square).
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativeTouchButtons(JNIEnv *, jclass, jint mask) {
    g_touch.store(static_cast<std::uint16_t>(mask), std::memory_order_relaxed);
}

// Reads size (1, 2 or 4) bytes at each address; 0 for an address outside RAM.
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativePeek(JNIEnv *env, jclass, jintArray addrs, jintArray sizes, jintArray out) {
    const jsize n = env->GetArrayLength(addrs);
    if (env->GetArrayLength(sizes) < n || env->GetArrayLength(out) < n) return;
    jint *a = env->GetIntArrayElements(addrs, nullptr);
    jint *s = env->GetIntArrayElements(sizes, nullptr);
    jint *o = env->GetIntArrayElements(out, nullptr);
    for (jsize i = 0; i < n; ++i) {
        const std::uint32_t size = static_cast<std::uint32_t>(s[i]);
        o[i] = static_cast<jint>(size == 1 || size == 2 || size == 4 ? peek(static_cast<std::uint32_t>(a[i]), size) : 0);
    }
    env->ReleaseIntArrayElements(addrs, a, JNI_ABORT);
    env->ReleaseIntArrayElements(sizes, s, JNI_ABORT);
    env->ReleaseIntArrayElements(out, o, 0);
}

// Reads count bytes from addr (names, text).
JNIEXPORT jbyteArray JNICALL Java_com_ps2native_ffx_DualActivity_nativePeekBytes(JNIEnv *env, jclass, jint addr, jint count) {
    const std::uint32_t a = static_cast<std::uint32_t>(addr) & 0x1FFFFFFFu;
    const std::uint32_t n = count > 0 && count <= 4096 && a < ps2::kRamSize ? std::min<std::uint32_t>(static_cast<std::uint32_t>(count), ps2::kRamSize - a) : 0;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(n));
    if (n) env->SetByteArrayRegion(out, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte *>(ps2::g_ram + a));
    return out;
}

// The game's menu is open while (value at addr, size bytes) & mask == value. size 0 turns the rule off.
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativeMenuRule(JNIEnv *, jclass, jint addr, jint size, jint mask, jint value) {
    g_rule_on.store(false, std::memory_order_release);
    if (size != 1 && size != 2 && size != 4) return;
    g_rule = {static_cast<std::uint32_t>(addr), static_cast<std::uint32_t>(size), static_cast<std::uint32_t>(mask), static_cast<std::uint32_t>(value)};
    g_rule_on.store(true, std::memory_order_release);
}

JNIEXPORT jboolean JNICALL Java_com_ps2native_ffx_DualActivity_nativeMenuOpen(JNIEnv *, jclass) { return menu_open() ? JNI_TRUE : JNI_FALSE; }

// Writes size (1, 2 or 4) bytes of value at addr (remote control's poke, for testing, such as lowering HP to try a Potion).
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativePoke(JNIEnv *, jclass, jint addr, jint size, jint value) {
    const std::uint32_t a = static_cast<std::uint32_t>(addr) & 0x1FFFFFFFu, n = static_cast<std::uint32_t>(size);
    if ((n != 1 && n != 2 && n != 4) || a + n > ps2::kRamSize) return;
    const std::uint32_t v = static_cast<std::uint32_t>(value);
    std::memcpy(ps2::g_ram + a, &v, n);
}

// The first address in from..to where pattern starts, or -1 (finding a table the game loaded, such as FFX's item names).
JNIEXPORT jint JNICALL Java_com_ps2native_ffx_DualActivity_nativeFind(JNIEnv *env, jclass, jbyteArray pattern, jint from, jint to) {
    const jsize n = env->GetArrayLength(pattern);
    const std::uint32_t lo = static_cast<std::uint32_t>(from) & 0x1FFFFFFFu, hi = std::min<std::uint32_t>(static_cast<std::uint32_t>(to) & 0x1FFFFFFFu, ps2::kRamSize);
    if (n <= 0 || lo >= hi || hi - lo < static_cast<std::uint32_t>(n)) return -1;
    jbyte *p = env->GetByteArrayElements(pattern, nullptr);
    const std::uint8_t *begin = ps2::g_ram + lo, *end = ps2::g_ram + hi;
    const std::uint8_t *at = std::search(begin, end, reinterpret_cast<const std::uint8_t *>(p), reinterpret_cast<const std::uint8_t *>(p) + n);
    env->ReleaseByteArrayElements(pattern, p, JNI_ABORT);
    return at == end ? -1 : static_cast<jint>(lo + (at - begin));
}

// Writes the game's 32 MiB of main memory to path (remote control, for finding where a game keeps its values).
JNIEXPORT jboolean JNICALL Java_com_ps2native_ffx_DualActivity_nativeDumpRam(JNIEnv *env, jclass, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    std::FILE *f = std::fopen(p, "wb");
    bool ok = false;
    if (f) {
        ok = std::fwrite(ps2::g_ram, 1, ps2::kRamSize, f) == ps2::kRamSize;
        ok = std::fclose(f) == 0 && ok;
    }
    __android_log_print(ANDROID_LOG_INFO, "ps2run", "RAM dump %s: %s", p, ok ? "written" : "failed");
    env->ReleaseStringUTFChars(path, p);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// A part of the game's picture on the second screen too (the battle menu's list window): x, y, w, h in parts of the picture, drawn
// at the top of the band top..top+height of the second screen (parts of its height). on = false stops it.
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativeSecondCrop(JNIEnv *, jclass, jboolean on, jfloat x, jfloat y, jfloat w, jfloat h,
                                                                         jfloat top, jfloat height) {
    ps2::set_second_crop(on == JNI_TRUE, x, y, w, h, top, height);
}

// A game routine to run with four arguments (on the emulation thread at the next vertical blank, kernel.cpp): its number.
JNIEXPORT jint JNICALL Java_com_ps2native_ffx_DualActivity_nativeGuestCall(JNIEnv *, jclass, jint address, jint a0, jint a1, jint a2, jint a3) {
    return static_cast<jint>(ps2::queue_guest_call(static_cast<std::uint32_t>(address), static_cast<std::uint32_t>(a0), static_cast<std::uint32_t>(a1),
                                                   static_cast<std::uint32_t>(a2), static_cast<std::uint32_t>(a3)));
}

// Its return value (v0) once it has run, or -1 while it has not (the value itself as an unsigned 32-bit number).
JNIEXPORT jlong JNICALL Java_com_ps2native_ffx_DualActivity_nativeGuestResult(JNIEnv *, jclass, jint id) {
    std::uint32_t result = 0;
    return ps2::guest_call_result(static_cast<std::uint32_t>(id), result) ? static_cast<jlong>(result) : -1;
}

// Off: the game's menu stays on the main screen even when the rule says it is open.
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativeRouteMenu(JNIEnv *, jclass, jboolean on) { g_route_enabled.store(on == JNI_TRUE); }

// Widescreen. path: widescreen.txt in the app's folder, patches in the --patches format (place address bytes value, hex, and an optional
// value to put back when switched off, for a place the game sets up once from code the patch changes) that make the
// game draw 16:9; the build translates a widescreen patch's instructions both ways behind a switch word one of the lines writes
// (games/<name>/toggles.txt, eerecomp --toggles), so no patch is part of the app. On: the lines are written every vertical blank and the
// main screen shows the picture 16:9; off: the game's own values come back. False when the file is missing or has no lines.
JNIEXPORT jboolean JNICALL Java_com_ps2native_ffx_DualActivity_nativeWidescreen(JNIEnv *env, jclass, jstring path, jboolean on) {
    static std::mutex mutex;
    static bool loaded = false;
    std::lock_guard lock(mutex);
    if (!loaded) {
        const char *chars = env->GetStringUTFChars(path, nullptr);
        std::vector<ps2::Patch> patches;
        const bool read = chars && ps2::read_patches(chars, patches);
        if (chars) env->ReleaseStringUTFChars(path, chars);
        if (!read || patches.empty()) return JNI_FALSE;
        __android_log_print(ANDROID_LOG_INFO, "ps2run", "widescreen: %zu patch lines", patches.size());
        ps2::set_live_patches(std::move(patches));
        loaded = true;
    }
    ps2::switch_live_patches(on == JNI_TRUE);
    ps2::g_options.widescreen = on == JNI_TRUE;
    return JNI_TRUE;
}

// The inner resolution, 1 to 4 times the console's: set > 0 asks for it (the GPU takes it at its next picture, and the window code
// writes it to keys.ini for the next start); the one asked for last comes back.
JNIEXPORT jint JNICALL Java_com_ps2native_ffx_DualActivity_nativeVideoScale(JNIEnv *, jclass, jint set) {
    if (set >= 1 && set <= 4) ps2::set_video_scale(static_cast<std::uint32_t>(set));
    return static_cast<jint>(ps2::video_scale());
}

// The video decoder's count of pictures since the start (ps2::film_decodes): while it goes up a film is playing.
JNIEXPORT jlong JNICALL Java_com_ps2native_ffx_DualActivity_nativeFilmDecodes(JNIEnv *, jclass) { return static_cast<jlong>(ps2::film_decodes()); }

// The speed of the last second into out[6] (host/window.hpp, speed_now): frames a second, pictures a second, CPU %, GPU %, EE
// instructions and VU1 programs the interpreters ran a second.
JNIEXPORT void JNICALL Java_com_ps2native_ffx_DualActivity_nativeSpeed(JNIEnv *env, jclass, jfloatArray out) {
    float values[6];
    speed_now(values);
    env->SetFloatArrayRegion(out, 0, std::min<jsize>(6, env->GetArrayLength(out)), values);
}

}  // extern "C"

#endif
