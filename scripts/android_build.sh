#!/usr/bin/env bash
# Cross-compiles one game's runner for ARM64 Android (headless: no SDL2, so no window yet).
#   bash scripts/android_build.sh <game name>        e.g. ffx  ->  build/android-ffx/ps2run
# Needs: ANDROID_NDK (or F:/Android/Sdk/ndk/<version>), the portable cmake + ninja on the PATH,
# third_party/wgpu-android (wgpu-native's android-aarch64 release) and generated/<game> from scripts/port.sh.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
name="${1:?game name}"
ndk="${ANDROID_NDK:-$(ls -d /f/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -1)}"
[ -f "$ndk/build/cmake/android.toolchain.cmake" ] || { echo "no Android NDK found (set ANDROID_NDK)" >&2; exit 1; }
[ -d "$ROOT/generated/$name" ] || { echo "generated/$name missing: run scripts/port.sh first" >&2; exit 1; }
out="$ROOT/build/android-$name"
cmake -S "$ROOT" -B "$out" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DPS2_GENERATED="$ROOT/generated/$name" \
  -DPS2_WGPU_DIR="$ROOT/third_party/wgpu-android" > "$out.cmake.log" 2>&1 || { mkdir -p "$out"; tail -40 "$out.cmake.log"; exit 1; }
ninja -C "$out" ps2run
echo "built $out/ps2run"
