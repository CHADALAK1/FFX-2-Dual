package com.ps2native.ffx;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.List;

/**
 * The game on the main screen (SDL) and, on a second screen (the AYN Thor's lower one), a live menu that is always there:
 * the party's HP and MP and other values read from the game's memory, plus touch buttons that press controller buttons (FfxMenu;
 * FFX-2 Dual has a page of its own, Ffx2Menu).
 * While the game's own menu is open it is shown on the second screen instead (host/android_dual.cpp routes the pictures there)
 * and the main screen keeps the last picture of the game. On the title screens, in cutscenes and while a film plays the second
 * screen shows the game's logo over a night sky instead (LogoView; the title's own menus then stay on the main screen).
 *
 * What the values are and where they live in memory comes from bottom_screen.txt in the app's files folder (see readConfig).
 */
public class DualActivity extends SDLActivity {
    private static final String TAG = "ps2dual";

    static native void nativeSecondSurface(Object surface, int width, int height);
    static native void nativeTouchButtons(int mask);
    static native void nativePeek(int[] addrs, int[] sizes, int[] out);
    static native byte[] nativePeekBytes(int addr, int count);
    static native void nativeMenuRule(int addr, int size, int mask, int value);
    static native boolean nativeMenuOpen();
    static native void nativeRouteMenu(boolean on);
    static native long nativeFilmDecodes();
    static native boolean nativeDumpRam(String path);
    static native int nativeFind(byte[] pattern, int from, int to);
    static native int nativeGuestCall(int address, int a0, int a1, int a2, int a3);
    static native long nativeGuestResult(int id);
    static native void nativePoke(int addr, int size, int value);
    static native boolean nativeWidescreen(String path, boolean on);
    static native int nativeVideoScale(int set);
    static native void nativeSecondCrop(boolean on, float x, float y, float w, float h, float top, float height);
    /** The speed of the last second: frames/s (60 is full speed), pictures/s, CPU %, GPU %, interpreted EE instructions/s and VU1 programs/s. */
    static native void nativeSpeed(float[] out);
    /** The game-code build (host/android_main.cpp, build_state): phase, files done, files in all, source bytes done, bytes in all, ms. */
    static native void nativeBuildState(long[] out);

    // nativeBuildState's phases: NEVER in a build with the game code linked in
    static final int BUILD_NEVER = -1, BUILD_WAITING = 0, BUILD_COMPILING = 1, BUILD_LINKING = 2, BUILD_READY = 3, BUILD_FAILED = 4,
            BUILD_UNPACKING = 5, BUILD_TRANSLATING = 6;

    /** One quick press for the game, as a tap of a real controller: held two frames' worth, then a short gap. */
    static void press(int mask) throws InterruptedException {
        remoteHeld = mask;
        sendButtons();
        Thread.sleep(70);
        remoteHeld = 0;
        sendButtons();
        Thread.sleep(90);
    }

    /** Buttons held down for `ms`, then let go (a short gap after, as press does). */
    static void hold(int mask, int ms) throws InterruptedException {
        remoteHeld = mask;
        sendButtons();
        Thread.sleep(ms);
        remoteHeld = 0;
        sendButtons();
        Thread.sleep(90);
    }

    static int peek1(int addr, int size) {
        int[] out = new int[1];
        nativePeek(new int[]{addr}, new int[]{size}, out);
        return out[0];
    }

    // Buttons held on the touch panel and buttons pressed by remote.txt, sent together.
    private static volatile int touchHeld = 0, remoteHeld = 0;

    static void sendButtons() {
        nativeTouchButtons(touchHeld | remoteHeld);
    }

    // PS2 pad bits (host/window.cpp)
    static final int SELECT = 1, START = 1 << 3, UP = 1 << 4, RIGHT = 1 << 5, DOWN = 1 << 6, LEFT = 1 << 7,
            L2 = 1 << 8, R2 = 1 << 9, L1 = 1 << 10, R1 = 1 << 11, TRIANGLE = 1 << 12, CIRCLE = 1 << 13, CROSS = 1 << 14, SQUARE = 1 << 15;

    private BottomScreen bottom;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean nativeReady = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Game.init(this);
        openChosenDisc();  // before SDL starts the game, which reads PS2_DISC
        super.onCreate(savedInstanceState);  // loads libSDL2.so and libmain.so: the native methods above are there from here on
        nativeReady = true;
        showOnSecondScreen();
        handler.post(buildWatch);
    }

    // ------------------------------------------------------------------------------------------------ the build page

    private BuildPage buildPage;
    private final long[] buildState = new long[6];

    /** Shows the build page over the game's screen while the game code is being built, and takes it away once the game starts. */
    private final Runnable buildWatch = new Runnable() {
        @Override
        public void run() {
            nativeBuildState(buildState);
            final int phase = (int) buildState[0];
            if (phase == BUILD_UNPACKING || phase == BUILD_TRANSLATING || phase == BUILD_COMPILING || phase == BUILD_LINKING) {
                if (buildPage == null) {
                    buildPage = new BuildPage(DualActivity.this);
                    addContentView(buildPage, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
                buildPage.update(buildState);
            } else if (phase == BUILD_FAILED) {
                if (buildPage != null) buildPage.failed();
                return;
            } else if (phase == BUILD_READY || phase == BUILD_NEVER) {
                if (buildPage != null) ((ViewGroup) buildPage.getParent()).removeView(buildPage);
                buildPage = null;
                return;
            }
            handler.postDelayed(this, 250);
        }
    };

    private static int discFd = -1;  // the chosen disc image, open for as long as the process lives

    /** With no disc.iso in the files folder, opens the image chosen in SetupActivity and hands it to the game as PS2_DISC=fd:n
     *  (host/android_main.cpp): the app may read that file through the descriptor Android gives it, not open it by its path. */
    private void openChosenDisc() {
        if (discFd >= 0 || SetupActivity.discFile(this).isFile()) return;
        final android.net.Uri uri = SetupActivity.chosenDisc(this);
        if (uri == null) return;
        try {
            final android.os.ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) return;
            discFd = pfd.detachFd();
            android.system.Os.setenv("PS2_DISC", "fd:" + discFd, true);
            Log.i(TAG, "disc image " + uri + " as fd " + discFd);
        } catch (Exception e) {
            Log.w(TAG, "can't open the chosen disc image " + uri, e);  // the game then says there is no disc
        }
    }

    private void showOnSecondScreen() {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        Display[] displays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (displays.length == 0) {
            Log.i(TAG, "no second screen");
            return;
        }
        bottom = new BottomScreen(this, displays[0]);
        bottom.show();
        handler.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (bottom != null && nativeReady) bottom.refresh();
            if (nativeReady) checkRemote();
            handler.postDelayed(this, 100);
        }
    };

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(buildWatch);
        if (bottom != null) bottom.dismiss();
        bottom = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------------------------------------------ remote control

    private volatile boolean remoteBusy = false;

    private static int buttonBits(String names) {
        int mask = 0;
        for (String n : names.toLowerCase().split("\\+")) {
            switch (n) {
                case "select": mask |= SELECT; break;
                case "start": mask |= START; break;
                case "up": mask |= UP; break;
                case "right": mask |= RIGHT; break;
                case "down": mask |= DOWN; break;
                case "left": mask |= LEFT; break;
                case "l1": mask |= L1; break;
                case "r1": mask |= R1; break;
                case "l2": mask |= L2; break;
                case "r2": mask |= R2; break;
                case "triangle": mask |= TRIANGLE; break;
                case "circle": mask |= CIRCLE; break;
                case "cross": mask |= CROSS; break;
                case "square": mask |= SQUARE; break;
                default: throw new IllegalArgumentException("unknown button " + n);
            }
        }
        return mask;
    }

    /**
     * remote.txt in the files folder (written over adb) is run once and then deleted; what happened goes to remote.log. Lines:
     *   press <button[+button...]> [ms]    hold, then let go and wait 150 ms (default hold 120 ms)
     *   wait <ms>
     *   dump <file>                        the game's main memory (32 MiB) into the files folder
     *   poke <addr> <size> <value>         write to the game's memory (testing)
     */
    private void checkRemote() {
        if (remoteBusy) return;
        final File dir = getExternalFilesDir(null);
        final File f = new File(dir, "remote.txt");
        if (!f.exists()) return;
        final List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) lines.add(line.trim());
        } catch (Exception e) {
            return;
        }
        if (!f.delete()) return;
        remoteBusy = true;
        new Thread(() -> {
            StringBuilder log = new StringBuilder();
            for (String line : lines) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\\s+");
                try {
                    switch (p[0]) {
                        case "press":
                            remoteHeld = buttonBits(p[1]);
                            sendButtons();
                            Thread.sleep(p.length > 2 ? Integer.parseInt(p[2]) : 120);
                            remoteHeld = 0;
                            sendButtons();
                            Thread.sleep(150);
                            break;
                        case "wait":
                            Thread.sleep(Integer.parseInt(p[1]));
                            break;
                        case "poke":  // poke <addr> <size> <value>: for testing
                            nativePoke(num(p[1]), num(p[2]), num(p[3]));
                            break;
                        case "dump":
                            log.append(line).append(nativeDumpRam(new File(dir, p[1]).getPath()) ? ": written\n" : ": failed\n");
                            continue;
                        case "call": {  // call <addr> [a0 [a1 [a2 [a3]]]]: runs a game routine at the next vertical blank, logs its v0
                            int[] a = new int[4];
                            for (int k = 0; k < 4 && k + 2 < p.length; ++k) a[k] = num(p[k + 2]);
                            int id = nativeGuestCall(num(p[1]), a[0], a[1], a[2], a[3]);
                            long result = -1;
                            for (int t = 0; t < 100 && (result = nativeGuestResult(id)) < 0; ++t) Thread.sleep(20);
                            log.append(line).append(result < 0 ? ": not run\n" : String.format(": v0 = 0x%08X\n", result));
                            continue;
                        }
                        default:
                            log.append(line).append(": unknown\n");
                            continue;
                    }
                    log.append(line).append(": ok\n");
                } catch (Exception e) {
                    log.append(line).append(": ").append(e).append('\n');
                }
            }
            remoteHeld = 0;
            sendButtons();
            try (java.io.FileWriter w = new java.io.FileWriter(new File(dir, "remote.log"))) {
                w.write(log.toString());
            } catch (Exception ignored) {
            }
            remoteBusy = false;
        }, "remote").start();
    }

    // ------------------------------------------------------------------------------------------------ the config file


    /**
     * A grid on one of the game's menu screens that a tap picks from (a plain list is a grid of one column). While the screen state is
     * `state` (and the condition holds, when there is one), a tap on visible row r, column c (rows from y0, `step` apart; columns share
     * x0..x1 evenly; all in parts of the game picture's width and height) moves the cursors there and confirms. The row cursor counts
     * from the top of the whole list, so the scroll position (the list's first visible row) is added to r.
     */
    static final class TapList {
        int state;
        int condAddr, condSize, condMask, condValue;  // condSize 0: no condition
        int rowAddr, rowSize, colAddr, colSize;       // size 0: that cursor does not exist (one row, or one column)
        int scrollAddr, scrollSize;                   // size 0: the list does not scroll
        int cols = 1, rows;                           // rows < 0: as many rows as party members are shown
        boolean moveOnly;                             // a list only to look at (FFX's key items): move the cursor, do not confirm
        float x0, x1, y0, step;
    }

    static final class Config {
        boolean menuRule = false;
        int tapStateAddr, tapStateSize;  // the game's menu screen state (tapStateSize 0: none)
        final List<TapList> tapLists = new ArrayList<>();
    }

    private static int num(String s) {
        s = s.trim().toLowerCase();
        return s.startsWith("0x") ? (int) Long.parseLong(s.substring(2), 16) : (int) Long.parseLong(s);
    }

    /**
     * bottom_screen.txt, one line each ('#' starts a comment; numbers are decimal or 0x hex; addresses are EE RAM addresses):
     *   title FINAL FANTASY X
     *   menu  <addr> <size 1|2|4> <mask> <value>                the game's menu is open while (value & mask) == value
     *   value <label> <addr> <size 1|2|4>                       a number in the header (Gil, ...)
     *   member <name> <hp addr> <hp max addr> <mp addr> <mp max addr> [size=4] [if=addr:size:mask:value] [name=addr:length]
     *          if=: the row shows only while the condition holds (a party member who has joined);
     *          name=: the name is read from memory (FFX text) instead, when it is not empty
     *   tap_state <addr> <size>                                  the game's menu screen state, for tap_list
     *   tap_list <state> <cursor addr> <cursor size> <count|party> <x0> <x1> <y0> <step>
     *          on screen state <state>, a tap on row n of this list moves the cursor there and confirms (see TapList)
     *   tap_grid <state> <cond addr:size:mask:value|-> <row addr:size|-> <col addr:size|-> <scroll addr:size|-> <cols> <rows|party>
     *            <x0> <x1> <y0> <step> [move]          the same for a grid; the first line that matches wins; move: no confirm
     * While the game's menu is on the second screen, a tap elsewhere confirms, a long press goes back and a swipe presses the d-pad.
     */
    Config readConfig() {
        Config c = new Config();
        File f = new File(getExternalFilesDir(null), "bottom_screen.txt");
        if (!f.exists()) return c;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                int hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                line = line.trim();
                if (line.isEmpty()) continue;
                String[] p = line.split("\\s+");
                try {
                    switch (p[0]) {
                        case "menu":
                            nativeMenuRule(num(p[1]), num(p[2]), num(p[3]), num(p[4]));
                            c.menuRule = true;
                            break;
                        case "tap_state":
                            c.tapStateAddr = num(p[1]);
                            c.tapStateSize = num(p[2]);
                            break;
                        case "tap_list": {  // tap_list <state> <cursor addr> <cursor size> <count|party> <x0> <x1> <y0> <step>
                            TapList t = new TapList();
                            t.state = num(p[1]);
                            t.rowAddr = num(p[2]);
                            t.rowSize = num(p[3]);
                            t.rows = p[4].equals("party") ? -1 : num(p[4]);
                            t.x0 = Float.parseFloat(p[5]);
                            t.x1 = Float.parseFloat(p[6]);
                            t.y0 = Float.parseFloat(p[7]);
                            t.step = Float.parseFloat(p[8]);
                            c.tapLists.add(t);
                            break;
                        }
                        case "tap_grid": {  // tap_grid <state> <cond|-> <row|-> <col|-> <scroll|-> <cols> <rows|party> <x0> <x1> <y0> <step>
                            TapList t = new TapList();
                            t.state = num(p[1]);
                            if (!p[2].equals("-")) {
                                String[] q = p[2].split(":");
                                t.condAddr = num(q[0]); t.condSize = num(q[1]); t.condMask = num(q[2]); t.condValue = num(q[3]);
                            }
                            if (!p[3].equals("-")) { String[] q = p[3].split(":"); t.rowAddr = num(q[0]); t.rowSize = num(q[1]); }
                            if (!p[4].equals("-")) { String[] q = p[4].split(":"); t.colAddr = num(q[0]); t.colSize = num(q[1]); }
                            if (!p[5].equals("-")) { String[] q = p[5].split(":"); t.scrollAddr = num(q[0]); t.scrollSize = num(q[1]); }
                            t.cols = num(p[6]);
                            t.rows = p[7].equals("party") ? -1 : num(p[7]);
                            t.x0 = Float.parseFloat(p[8]);
                            t.x1 = Float.parseFloat(p[9]);
                            t.y0 = Float.parseFloat(p[10]);
                            t.step = Float.parseFloat(p[11]);
                            t.moveOnly = p.length > 12 && p[12].equals("move");
                            c.tapLists.add(t);
                            break;
                        }
                        default:
                            Log.w(TAG, "bottom_screen.txt: unknown line: " + line);
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "bottom_screen.txt: bad line: " + line);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "bottom_screen.txt: " + e);
        }
        if (!c.menuRule) nativeMenuRule(0, 0, 0, 0);
        return c;
    }

    // ------------------------------------------------------------------------------------------------ the second screen

    static final int BG = Color.rgb(14, 20, 38), PANEL = Color.rgb(28, 40, 72), EDGE = Color.rgb(92, 112, 170),
            TEXT = Color.rgb(232, 236, 248), DIM = Color.rgb(150, 160, 190), HP = Color.rgb(96, 200, 120), MP = Color.rgb(96, 150, 230);

    private static GradientDrawable box(int fill, int edge, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(3, edge);
        return d;
    }

    final class BottomScreen extends Presentation {
        private SurfaceView gameMenu;   // the game's own menu, while it is open
        private FfxMenu live;           // the live menu (FFX), covering it otherwise; null in a game without one (Game)
        private Ffx2Menu live2;         // FFX-2's live page in its place
        private LogoView logo;          // the logo page, over both: title screens, cutscenes and films
        private DisplayPanel display;   // without FFX's live menu: the display settings, over FFX-2's page and the logo page
        private Config config;
        private final ExecutorService presses = Executors.newSingleThreadExecutor();  // one tap's button presses after another
        private float downX, downY;
        private long downTime;

        /** Touches on the game's menu while it is on this screen: tap = pick (or confirm), long press = back, swipe = d-pad. */
        private boolean onGameMenuTouch(View v, MotionEvent e) {
            if (!nativeMenuOpen() || config == null) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    downTime = e.getEventTime();
                    return true;
                case MotionEvent.ACTION_UP:
                    gesture(v.getWidth(), v.getHeight(), e.getX(), e.getY(), e.getEventTime() - downTime);
                    return true;
                default:
                    return true;
            }
        }

        private void gesture(int width, int height, float x, float y, long ms) {
            final float dx = x - downX, dy = y - downY;
            if (Math.hypot(dx, dy) > 60) {  // a swipe: one press of the d-pad in its direction
                final int dir = Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? RIGHT : LEFT) : (dy > 0 ? DOWN : UP);
                presses.execute(() -> { try { press(dir); } catch (InterruptedException ignored) { } });
                return;
            }
            if (ms >= 500) {  // a long press: back
                presses.execute(() -> { try { press(CIRCLE); } catch (InterruptedException ignored) { } });
                return;
            }
            // where in the game picture (4:3, centred as host/gpu present it) the tap is, in parts of its width and height
            final float aspect = 4f / 3f;
            final float vw = Math.min(width, height * aspect), vh = vw / aspect;
            final float u = (downX - (width - vw) / 2f) / vw, w = (downY - (height - vh) / 2f) / vh;
            final Config c = config;
            final int shownMembers = visibleMembers();
            presses.execute(() -> {
                try {
                    TapList hit = null;
                    int row = -1, col = 0;
                    if (c.tapStateSize > 0) {
                        final int state = peek1(c.tapStateAddr, c.tapStateSize);
                        for (TapList t : c.tapLists) {
                            if (t.state != state || u < t.x0 || u > t.x1) continue;
                            if (t.condSize > 0 && (peek1(t.condAddr, t.condSize) & t.condMask) != t.condValue) continue;
                            final int count = t.rows < 0 ? shownMembers : t.rows;
                            final int r = Math.round((w - t.y0) / t.step);
                            if (r < 0 || r >= count || Math.abs(w - (t.y0 + r * t.step)) > t.step * 0.5f) continue;
                            hit = t;
                            row = r;
                            col = Math.min(t.cols - 1, Math.max(0, (int) ((u - t.x0) / ((t.x1 - t.x0) / t.cols))));
                            break;
                        }
                    }
                    if (hit != null) {
                        // where the cursors must go: the row counts from the top of the whole list
                        final int targetRow = row + (hit.scrollSize > 0 ? peek1(hit.scrollAddr, hit.scrollSize) : 0);
                        for (int attempt = 0; attempt < 2; ++attempt) {  // move, look where the cursors are, correct once
                            boolean moved = false;
                            if (hit.rowSize > 0) {
                                final int at = peek1(hit.rowAddr, hit.rowSize);
                                for (int k = 0; k < Math.abs(targetRow - at) && k < 16; ++k, moved = true) press(targetRow > at ? DOWN : UP);
                            }
                            if (hit.colSize > 0) {
                                final int at = peek1(hit.colAddr, hit.colSize);
                                for (int k = 0; k < Math.abs(col - at) && k < 16; ++k, moved = true) press(col > at ? RIGHT : LEFT);
                            }
                            if (!moved) break;
                            Thread.sleep(60);
                        }
                    }
                    if (hit == null || !hit.moveOnly) press(CROSS);
                } catch (InterruptedException ignored) {
                }
            });
        }

        private int visibleMembers() {
            return live != null ? live.joinedCount() : 3;
        }
        private long configStamp = -1;

        BottomScreen(Context context, Display display) {
            super(context, display);
        }

        // should a key or stick event still reach this screen, it belongs to the game
        @Override
        public boolean dispatchKeyEvent(android.view.KeyEvent event) {
            return DualActivity.this.dispatchKeyEvent(event);
        }

        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent event) {
            return DualActivity.this.dispatchGenericMotionEvent(event);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            // touch only: a touch here would otherwise give this window the key focus, and the controller's buttons would come here
            // (Android then marks the first button with its grey focus highlight) instead of to the game
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            FrameLayout root = new FrameLayout(getContext());
            root.setBackgroundColor(Color.BLACK);

            gameMenu = new SurfaceView(getContext());
            gameMenu.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override
                public void surfaceCreated(SurfaceHolder h) {
                }

                @Override
                public void surfaceChanged(SurfaceHolder h, int format, int width, int height) {
                    nativeSecondSurface(h.getSurface(), width, height);
                }

                @Override
                public void surfaceDestroyed(SurfaceHolder h) {
                    nativeSecondSurface(null, 0, 0);
                }
            });
            gameMenu.setOnTouchListener(this::onGameMenuTouch);
            root.addView(gameMenu, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            if (Game.hasLiveMenu()) {
                live = new FfxMenu(getContext(), () -> presses);
                live.setGameView(gameMenu);
                root.addView(live, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                live2 = new Ffx2Menu(getContext());
                root.addView(live2, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }

            logo = new LogoView(getContext(), new File(getExternalFilesDir(null), "logo.png"));
            root.addView(logo, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (live == null) {  // FFX Dual has these on its Config page
                display = new DisplayPanel(getContext());
                root.addView(display, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            nativeRouteMenu(true);  // as keepMenuUp starts (a screen made again after one that kept the title's menu up)
            setContentView(root);
        }

        // When the logo page shows: on the title screens at once; in a cutscene once the player has had no control for 2 s (a door,
        // a chest or a few words with someone pass without it), except while the airship's destination menu is open (it has its own
        // page); while a film plays (the video decoder had work in the last second).
        // It goes 0.3 s after none of that holds any more (a cutscene can hand control back for a moment). The game's own menu
        // comes first, except on the title screens: there it stays on the main screen (the load screen is a menu too).
        private static final long CUTSCENE_MS = 2000, FILM_MS = 1000, LEAVE_MS = 300;
        private long waitsSince = -1, filmSeen = Long.MIN_VALUE / 2, filmDecodes = -1, reasonGone = -1;
        private boolean keepMenuUp = false;  // the game's menu kept on the main screen: from the title until its menu has closed

        private boolean logoWanted(long now, boolean menuOpen) {
            final long decodes = nativeFilmDecodes();
            if (filmDecodes >= 0 && decodes != filmDecodes) filmSeen = now;
            filmDecodes = decodes;
            final boolean waits = live == null ? Ffx2Menu.playerWaits() : FfxMenu.playerWaits();
            if (waits) {
                if (waitsSince < 0) waitsSince = now;
            } else waitsSince = -1;
            final boolean cutscene = waitsSince >= 0 && now - waitsSince >= CUTSCENE_MS;
            // FFX-2: the logo page on the title screens, in films and in cutscenes, unless the game's menu is on this screen
            // (bottom_screen.txt). A film counts only while the player waits: the first battle plays one behind it.
            if (live == null) return !menuOpen && (Ffx2Menu.onTitle() || (waits && now - filmSeen < FILM_MS) || cutscene);
            final boolean title = FfxMenu.onTitle();
            // back to normal only once the menu is closed, so the load screen does not jump down as the save loads
            final boolean keep = title || (keepMenuUp && menuOpen);
            if (keep != keepMenuUp) {
                keepMenuUp = keep;
                nativeRouteMenu(!keep);
            }
            if (keepMenuUp) return true;
            if (menuOpen) return false;
            // the airship's destination menu takes the player's control away too, but it has its own page here
            if (Airship.block() >= 0) return false;
            // so does a blitzball match, which has its page here too
            if (Blitz.block() >= 0) return false;
            return now - filmSeen < FILM_MS || cutscene;
        }

        /** Every 100 ms: the config file (when it changed), which of the layers shows, and the live menu. */
        void refresh() {
            File f = new File(getExternalFilesDir(null), "bottom_screen.txt");
            long stamp = f.exists() ? f.lastModified() : 0;
            if (config == null || stamp != configStamp) {
                configStamp = stamp;
                config = readConfig();
            }
            final long now = SystemClock.uptimeMillis();
            final boolean menuOpen = nativeMenuOpen();
            boolean showLogo = logoWanted(now, menuOpen);
            final boolean menuHere = menuOpen && !keepMenuUp;  // the game's menu is on this screen
            if (showLogo || menuHere) reasonGone = -1;
            else if (logo.shown()) {
                if (reasonGone < 0) reasonGone = now;
                showLogo = now - reasonGone < LEAVE_MS;
            }
            logo.setShown(showLogo);
            if (live == null) {
                display.refresh(!menuHere);
                live2.setVisibility(menuHere ? View.GONE : logo.covering() ? View.INVISIBLE : View.VISIBLE);
                if (live2.getVisibility() == View.VISIBLE) live2.refresh();
                return;
            }
            live.setVisibility(menuHere ? View.GONE : logo.covering() ? View.INVISIBLE : View.VISIBLE);
            if (!menuHere) live.refresh();
            else live.whileGameMenuOpen();
        }
    }
}
