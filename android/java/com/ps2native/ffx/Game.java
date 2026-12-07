package com.ps2native.ffx;

import android.content.Context;

/**
 * Which game this app plays. The same code makes two apps (android/build_apk.ps1 -Game): FFX Dual (com.ps2native.ffx) and
 * FFX-2 Dual (com.ps2native.ffx2). They differ in the app's package name, which tells them apart here, and each has its own files
 * folder, saves and settings. The lower screen's live menu (FfxMenu and its pages) is FFX's: FFX-2 Dual shows the logo page there,
 * with the display settings over it (DisplayPanel), until it has a menu of its own.
 */
final class Game {
    private Game() {
    }

    /** True in FFX-2 Dual. Set by init() before anything else reads it. */
    static boolean ffx2;

    static void init(Context c) {
        ffx2 = c.getPackageName().equals("com.ps2native.ffx2");
    }

    /** The boot program SYSTEM.CNF names on the US disc, the only one the build's code is of. */
    static String program() {
        return ffx2 ? "SLUS_206.72" : "SLUS_203.12";
    }

    /** The disc's serial as the box prints it. */
    static String serial() {
        return ffx2 ? "SLUS-20672" : "SLUS-20312";
    }

    static String title() {
        return ffx2 ? "Final Fantasy X-2" : "Final Fantasy X";
    }

    /** The app's name on the device, as the manifest's label gives it (android/build_apk.ps1). */
    static String appName() {
        return ffx2 ? "FFX-2 Dual" : "FFX Dual";
    }

    /** Whether the lower screen has a live menu for this game (FfxMenu); without one it shows the logo page. */
    static boolean hasLiveMenu() {
        return !ffx2;
    }
}
