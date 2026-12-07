# Third-party software in the Android app

This project is under the MIT License ([LICENSE](LICENSE)). The Android app (`android/build_apk.ps1`) also carries the
software below, each under its own license. Every APK has the license texts in `assets/licenses`.

## In every APK

| What | Where in the APK | License | Text |
| --- | --- | --- | --- |
| [SDL](https://www.libsdl.org/) 2.32.10, with its Java glue | `lib/arm64-v8a/libSDL2.so`, `classes.dex` | zlib License | `assets/licenses/SDL2.txt` |
| [wgpu-native](https://github.com/gfx-rs/wgpu-native) v29.0.1.1 | linked into `libmain.so` | MIT or Apache 2.0, used under Apache 2.0 | `assets/licenses/wgpu-native.txt` |
| The Rust crates wgpu-native is built from (wgpu, naga and others) | linked into `libmain.so` | their own, mostly MIT or Apache 2.0 | not listed yet |
| puff (Mark Adler, zlib contrib), rewritten in C++ for the texture decoder | `libmain.so` (`runtime/src/gs/gpu/gpu.cpp`) | zlib-style, see the source | in the source |

## In the disc-only APK (`-ExtraLibs`, `-CompilerFiles`)

The disc-only build carries no code of the game. It compiles the game's code on the device from the player's disc, with
a compiler that comes with the app. `android/make_compiler.py` makes that compiler from the Termux packages and the Android
NDK below. Its license texts go to `assets/licenses/compiler`, together with a README.txt that says which text covers
which file.

| What | Where in the APK | From | License |
| --- | --- | --- | --- |
| clang, lld and LLVM 21.1.8 | `libffxcc_clang.so`, `libffxcc_lld.so`, `libLLVM.so`, `libclang-cpp.so` | Termux packages clang, lld, libllvm 21.1.8-3 | Apache 2.0 with LLVM Exceptions |
| clang's headers | `assets/ffxbuild.tar` (`cc/resource/include`) | Termux package clang | Apache 2.0 with LLVM Exceptions |
| libc++ | `libc++_shared.so` | Termux package libc++ 30 (the NDK's) | Apache 2.0 with LLVM Exceptions |
| compiler-rt builtins, libunwind | `assets/ffxbuild.tar` (`cc/resource/lib`) | Android NDK 30.0.16248370 | see the NDK toolchain NOTICE |
| bionic and kernel headers, crt files, libc/libdl/libm stubs (API 33) | `assets/ffxbuild.tar` (`cc/sysroot`) | Android NDK 30.0.16248370 | see the NDK sysroot NOTICE |
| libffi | `libffi.so` | Termux package libffi 3.8.3 | MIT |
| libxml2 | `libxml2.so` | Termux package libxml2 2.15.4-1 | MIT |
| zlib | `libzz.so` | Termux package zlib 1.4 | zlib License |
| Zstandard | `libzstd.so` | Termux package zstd 1.6.0 | BSD or GPLv2, used under BSD |
| GNU libiconv | `libiconv.so` | Termux package libiconv 1.19.1 | GNU LGPL 2.1 or later |

The Termux packages are built from each project's sources by [termux-packages](https://github.com/termux/termux-packages),
which also holds the patches Termux applies. GNU libiconv's source is at https://www.gnu.org/software/libiconv/. The LGPL
asks that its source be offered with the binary, so a release of the APK should carry it.

The texts of `android/licenses` (zstd, libiconv, wgpu-native) are there because the packages do not carry them.

## Game data

`games/ffx/toggles.txt`, which goes into the disc-only APK, holds the widescreen patch: six instruction words from PCSX2's
`SLUS-20312_BB3D833A.pnach`, made by nemesis2000. `games/ffx/entries.txt` holds addresses of the game's program, no code.
The app icon is the Final Fantasy X logo, which belongs to Square Enix.

For FFX-2 Dual, `games/ffx2/toggles.txt` holds five instruction words of the widescreen patch in PCSX2's
`SLUS-20672_48FE0C71.pnach`, also made by nemesis2000.
