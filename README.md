# FFX Dual

**Final Fantasy X on a dual-screen Android handheld:** the game on the top screen, a touch companion on the lower screen.
It was made for the AYN Thor. The game isn't emulated: its code is recompiled to native ARM64 by
[ps2-native-recomp](docs/ps2-native-recomp.md), and the app plays your own disc image of the US version.

![The Tower of the Dead on the top screen, the live menu on the lower screen](docs/screenshots/dual-field.jpg)

## The lower screen

The lower screen shows the party and the game's menu all the time, drawn by the app in the game's style. Most of it works
without pausing the game: the top screen keeps playing while you look things up or change them below.

- **Live menu:** party cards with HP, MP, Sphere Level and the Overdrive gauge, the ten menu commands, play time, gil and
  the name of the place you are in.
- **Item, Ability, Equip, Status, Overdrive, Aeons, Formation and Config pages** read the game's own data as you play.
  - Use an item or cast an ability (Cure, for example) on someone right there.
  - Change weapons and armor, set an Overdrive mode, swap the party's battle order, or change the game's settings.
  - Help still opens the game's own menu.
- **Sphere Grid:** each character's place on the grid, drawn with the game's own grid art, plus how many Power, Mana,
  Speed and Ability spheres you have. Drag, pinch or double tap to look around, and tap a node to see what it gives.
  Activate it or move there with the spheres you have, or open the game's own grid with *Game's grid*.
- **Map:** the area you are in, from above, with where you are and where to go next. It can follow you or show the
  whole area.
- **Battle panel:** in battle the lower screen shows the active character's commands as buttons. Lists such as Skill or
  Black Magic and the target choice come down there too, so you can fight by touch. Above them are the party's HP and MP
  and each enemy's HP, with the elements it absorbs, is immune to, halves or is weak to.
- **Airship:** talk to Cid on the bridge and the lower screen shows Spira with every destination. Tap one and the game's
  own destination screen moves to it; tap it again (or *Fly*) to go. *Password* and *Search* are a tap away too.
- **Checklist** (on the Airship page): what's still out there and where to find it, with the airship destination for
  each place.
  - The Celestial weapons, the optional aeons and the Al Bhed Primers.
  - The Jecht Spheres (with a count) and the Monster Arena's captures.
- **Blitzball:** during a match, the pool from above with all twelve players (name and HP), the ball, the score and the
  clock. Beside it are the numbers of the player with the ball, or any player you tap, and the nearest opponents.
- **Cutscenes and films:** a quiet night-sky page instead of a menu you can't use. If you put a `logo.png` of your own in
  the app's folder, it shows over the sky.

![The game's airship destinations on top, the app's map of Spira below](docs/screenshots/dual-airship.jpg)

![The Sphere Grid on the lower screen](docs/screenshots/dual-sphere-grid.jpg)

![A battle in the Calm Lands: the game's command menu on top, the battle panel below](docs/screenshots/dual-battle.jpg)

![A blitzball match: the game's breakthrough menu on top, the pool from above below](docs/screenshots/dual-blitzball.jpg)

| | |
|:---:|:---:|
| ![Items](docs/screenshots/lower-items.jpg) | ![Equip](docs/screenshots/lower-equip.jpg) |
| **Items:** tap an item, then who to use it on | **Equip:** tap Weapon or Armor to change it |
| ![Status](docs/screenshots/lower-status.jpg) | ![Map](docs/screenshots/lower-map.jpg) |
| **Status:** all of a character's numbers | **Map:** where you are and where to go next |
| ![Checklist](docs/screenshots/lower-checklist.jpg) | ![First start](docs/screenshots/setup.jpg) |
| **Checklist:** the Celestial weapons and more | **First start:** choose your disc image once |

On a phone or tablet with one screen the game plays full screen, without the lower screen's menu.

## What you need

- An Android 13 or newer device with an ARM64 processor and a Vulkan driver. Two screens are best: it was made and tested on
  the AYN Thor (1920x1080 on top, 1240x1080 below).
- Your own copy of Final Fantasy X, **the US version (SLUS-20312)**, as a disc image (`.iso`) made from your disc. PAL and
  International discs are told apart and refused, as the build is made from the US disc's code.
- The app: the disc-only APK on the [Releases](https://github.com/CHADALAK1/FFX-Dual/releases) page. It holds no code of
  the game: on its first start it makes the game's code on the device from your disc (about 2½ minutes on the AYN Thor).
  Or build the app yourself on a Windows PC (see below).

## Build it

The app is built on Windows from your disc image, with the tools of ps2-native-recomp (its
[*Get started on Windows*](docs/ps2-native-recomp.md#get-started-on-windows) section sets them up).

1. Recompile the game from your disc: `port.sh ffx` makes `generated/ffx`.
2. Configure the Android build: `bash scripts/android_build.sh ffx` makes `build/android-ffx`. Configure it again with
   `-DPS2_SDL2_SOURCE=<SDL2 source folder>`.
3. Build: `ninja -C build/android-ffx main SDL2`.
4. Package: `powershell -ExecutionPolicy Bypass -File android\build_apk.ps1` makes `build\ffx-dual.apk`.
5. Install: `adb install build\ffx-dual.apk`. The app is called **FFX Dual** on the device.

Keep this APK (`build\ffx-dual.apk`) on your own devices: like the generated C++, it holds a translation of the game's code,
which belongs to the game's owners.

The APK's version comes from git: the number of commits and the commit, such as `0.2.87-1a2b3c4` (`-modified` when tracked
files were changed). `-VersionCode` and `-VersionName` set it by hand.

### The disc-only APK

The [Releases](https://github.com/CHADALAK1/FFX-Dual/releases) page has this APK ready-made, together with the source of GNU
libiconv, which its compiler uses (LGPL). This APK holds no code of the game. On its first start the app translates the game's
program from the player's disc and compiles it on the device, with a compiler it carries (about 2½ minutes on the AYN Thor).
Code that the game loads later, such as battle code, is translated while the game runs. To make the list of entry points it
carries, the build still needs the `games\ffx` folder of step 1. The list is only addresses; the APK also carries the
widescreen patch's instruction words (`android\games\ffx\toggles.txt`).

1. The compiler, from nine Termux packages and the Android NDK (r30, clang 21):
   `python android\make_compiler.py --debs <folder for the packages> --out build\compiler --download`.
   `--download` fetches the packages the folder lacks from packages.termux.dev, checked against their SHA-256. Termux keeps
   only the newest version of each package, so keep those files.
2. Configure a second build: the cmake line of `scripts/android_build.sh`, with `-B build/android-ffx-ext`,
   `-DPS2_SDL2_SOURCE=<SDL2 source folder>` and `-DPS2_GAME_CODE_EXTERNAL=ON`.
3. Build: `ninja -C build/android-ffx-ext main SDL2`. The translator `build\tools\eerecomp.exe` from step 1 must be there.
4. Package: `powershell -ExecutionPolicy Bypass -File android\build_apk.ps1 -Game ffx-ext -ExtraLibs build\compiler\libs
   -CompilerFiles build\compiler\files -Translate` makes `build\ps2native-ffx-ext.apk` (75 MB). It is the same app as the
   other APK (FFX Dual), so it installs over it.

The compiler and the libraries the app uses come from other projects: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) lists
them with their licenses, and every APK carries the license texts in `assets/licenses`.

## First start

Copy your disc image to the device, for example into Download. The first time FFX Dual starts, it asks for it: press
*Choose your disc image* and pick the file. The app checks that it is the US disc, then plays it from where it is, without
copying it, and remembers it. From then on the app goes straight into the game. Leave the file where it is: if it is moved,
renamed or deleted, the app asks for it again.

With a PC and adb the image can also go into the app's own folder, which the app looks in first:

```
adb push disc.iso /sdcard/Android/data/com.ps2native.ffx/files/disc.iso
```

## The app's folder

Everything the app keeps is in `/sdcard/Android/data/com.ps2native.ffx/files`. It needs no storage permission, and adb can
read and write it:

- `game.ps2`: the memory card with your saves (keep a copy before you try things).
- `keys.ini`: the controls, and settings such as `scale = 2` for twice the resolution.
- `stderr.txt` and `logs/`: what the game reported, if something goes wrong.
- `disc.iso` (optional): a disc image put there with adb.
- `logo.png` (optional): your own logo for the cutscene page.

Uninstalling the app or clearing its storage deletes this folder, saves included.

## No game data in this repo

This repo holds no game code or data, and never will: no disc images, extracted files, generated C++, built programs or
saves. The pictures in `docs/screenshots` are screenshots of the app running. The lower screen's portraits and Sphere Grid
art are copied from the game as it runs on your device, not shipped. Please don't ask for disc images, or for builds that hold
the game's code, here.

## How it works

ps2-native-recomp translates the code of the PS2's main processor to C++ ahead of time and emulates the rest of the console:
the graphics chip on Vulkan, the vector units, sound and films. [Its README](docs/ps2-native-recomp.md) explains it all,
from the disc to the picture. FFX Dual adds:

- the Android app around it (`android/`, `host/android_main.cpp`), built without Gradle;
- the second screen: a `Presentation` on the lower display that reads the game's memory each frame (the party, items, the
  Sphere Grid, the map, battle and blitzball state) and calls the game's own routines where it changes something, as the
  game's menus do;
- the game's own menu moved to the lower screen when it opens, while the top screen keeps the game's picture.

## Credits and license

MIT, see [LICENSE](LICENSE).

- The recompiler and runtime started as [ps2-web-recomp](https://github.com/snuri00/ps2-web-recomp) by Samir Nuri.
- They were carried on as [ps2-native-recomp](https://github.com/exoteric33/ps2-native-recomp) by exoteric33.
- The Android app and its lower screen are FFX Dual's own work, under the same license.
- Names of the game's script functions come from Karifean's FFXDataParser.
- Where each Checklist item is comes from community guides.

Much of the code was written with the help of an AI coding assistant (Claude Code), and tested on an AYN Thor with a disc
image of the US release.

Final Fantasy X is a trademark of Square Enix. PlayStation and PS2 are trademarks of Sony Interactive Entertainment. This
project is not affiliated with or endorsed by Square Enix, Sony or AYN.
