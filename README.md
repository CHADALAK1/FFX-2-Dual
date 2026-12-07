# FFX-2 Dual

**Final Fantasy X-2 on a dual-screen Android handheld:** the game on the top screen, a touch companion on the lower screen.
It's made for the AYN Thor and is the sister app of [FFX Dual](https://github.com/CHADALAK1/FFX-Dual), sharing its code.
The game isn't emulated: its code is recompiled to native ARM64 by [ps2-native-recomp](docs/ps2-native-recomp.md), and the app
plays your own disc image of the US version.

## Where it is

Early: there is nothing to download yet.

- **On a PC,** the recompiled game boots and plays the opening film and the first battle (tested without a window so far).
- **The Android app builds** as FFX-2 Dual (`com.ps2native.ffx2`), next to FFX Dual, from the same code. It hasn't been
  tested on the Thor yet.
- **The lower screen** shows a quiet night-sky page for now. The plan for it:
  - the party with their dresspheres, gil, play time, the chapter and the story completion %;
  - Item, Accessories, Status and Config pages, and the Garment Grids;
  - a battle panel made for real-time battles;
  - the Celsius's destinations;
  - a completion tracker: which story scenes count toward 100%, and which you can still get this chapter.

## What you need

- An Android 13 or newer device with an ARM64 processor and a Vulkan driver. It's made for the AYN Thor (1920x1080 on
  top, 1240x1080 below). On a device with one screen the game plays full screen.
- Your own copy of Final Fantasy X-2, **the US version (SLUS-20672)**, as a disc image (`.iso`) made from your disc. Other
  versions are refused, as the build is made from the US disc's code.

## Build it

The app is built on Windows from your disc image, with the tools of ps2-native-recomp (its
[*Get started on Windows*](docs/ps2-native-recomp.md#get-started-on-windows) section sets them up).

1. Recompile the game from your disc: `port.sh ffx2 <disc image> --native-only` makes `generated/ffx2` and a PC build to
   play in `build/native-ffx2`.
2. Configure the Android build: `bash scripts/android_build.sh ffx2` makes `build/android-ffx2`. Configure it again with
   `-DPS2_SDL2_SOURCE=<SDL2 source folder>`.
3. Build: `ninja -C build/android-ffx2 main SDL2`.
4. Package: `powershell -ExecutionPolicy Bypass -File android\build_apk.ps1 -Game ffx2` makes `build\ffx2-dual.apk`.
5. Install: `adb install build\ffx2-dual.apk`. The app is called **FFX-2 Dual** on the device.

`port.sh`'s test runs stop early in FFX-2, at code the game loads from the disc, so they record few of the game's graphics
programs. For a faster build, run the PC build without a window with `PS2_EE_LIVE=1 PS2_VU_LIVE=0 PS2_VU_RECORD=vu1` from
`games/ffx2` for a few minutes of play, then run `port.sh ffx2 <disc image> --native-only --no-explore` again: it compiles
the recorded programs in.

Keep this APK on your own devices: like the generated C++, it holds a translation of the game's code, which belongs to the
game's owners.

`-Game ffx` in the same steps still builds FFX Dual (see its repo).

## First start

Copy your disc image to the device, for example into Download. The first time FFX-2 Dual starts, it asks for it: press
*Choose your disc image* and pick the file. The app checks that it is the US disc, then plays it from where it is and
remembers it. With adb, the image can also go into the app's own folder, which the app looks in first:

```
adb push disc.iso /sdcard/Android/data/com.ps2native.ffx2/files/disc.iso
```

Everything the app keeps is in that folder: `game.ps2` is the memory card with your saves. FFX-2 Dual's folder, saves and
settings are its own, apart from FFX Dual's. Uninstalling the app or clearing its storage deletes the folder, saves included.

## No game data in this repo

This repo holds no game code or data, and never will: no disc images, extracted files, generated C++, built programs or
saves. Please don't ask for disc images, or for builds that hold the game's code, here.

## Credits and license

MIT, see [LICENSE](LICENSE). The libraries the app uses come from other projects:
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) lists them with their licenses.

- The recompiler and runtime started as [ps2-web-recomp](https://github.com/snuri00/ps2-web-recomp) by Samir Nuri.
- They were carried on as [ps2-native-recomp](https://github.com/exoteric33/ps2-native-recomp) by exoteric33.
- The Android app comes from [FFX Dual](https://github.com/CHADALAK1/FFX-Dual), under the same license.

Much of the code was written with the help of an AI coding assistant (Claude Code).

Final Fantasy X-2 is a trademark of Square Enix. PlayStation and PS2 are trademarks of Sony Interactive Entertainment. This
project is not affiliated with or endorsed by Square Enix, Sony or AYN.
