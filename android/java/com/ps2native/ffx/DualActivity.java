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
import java.util.List;

/**
 * The game on the main screen (SDL) and, on a second screen (the AYN Thor's lower one), a live menu that is always there:
 * the party's HP and MP and other values read from the game's memory, plus touch buttons that press controller buttons.
 * While the game's own menu is open it is shown on the second screen instead (host/android_dual.cpp routes the pictures there)
 * and the main screen keeps the last picture of the game.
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
    static native boolean nativeDumpRam(String path);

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
        super.onCreate(savedInstanceState);  // loads libSDL2.so and libmain.so: the native methods above are there from here on
        nativeReady = true;
        showOnSecondScreen();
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
                        case "dump":
                            log.append(line).append(nativeDumpRam(new File(dir, p[1]).getPath()) ? ": written\n" : ": failed\n");
                            continue;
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

    /** One value of the live menu: a label and where it is. */
    static final class Value {
        String label;
        int addr, size;
    }

    /** One party member: name, and the addresses of HP, max HP, MP and max MP. */
    static final class Member {
        String name;
        int hp, hpMax, mp, mpMax, size = 4;
        int ifAddr, ifSize, ifMask, ifValue;  // shown only while (value at ifAddr) & ifMask == ifValue (ifSize 0: always)
        int nameAddr, nameLen;                // the name from memory (FFX text), when nameLen > 0
    }

    /** FFX's text bytes: 0x30-0x39 digits, 0x50-0x69 A-Z, 0x6A-0x83 a-z; 0x00 ends the text. */
    static String ffxText(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            int c = x & 0xFF;
            if (c == 0) break;
            if (c >= 0x30 && c <= 0x39) s.append((char) ('0' + c - 0x30));
            else if (c >= 0x50 && c <= 0x69) s.append((char) ('A' + c - 0x50));
            else if (c >= 0x6A && c <= 0x83) s.append((char) ('a' + c - 0x6A));
            else if (c == 0x3A) s.append(' ');
        }
        return s.toString();
    }

    static final class Config {
        String title = "FINAL FANTASY X";
        boolean menuRule = false;
        final List<Value> values = new ArrayList<>();
        final List<Member> party = new ArrayList<>();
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
                        case "title":
                            c.title = line.substring(5).trim();
                            break;
                        case "menu":
                            nativeMenuRule(num(p[1]), num(p[2]), num(p[3]), num(p[4]));
                            c.menuRule = true;
                            break;
                        case "value": {
                            Value v = new Value();
                            v.label = p[1].replace('_', ' ');
                            v.addr = num(p[2]);
                            v.size = num(p[3]);
                            c.values.add(v);
                            break;
                        }
                        case "member": {
                            Member m = new Member();
                            m.name = p[1].replace('_', ' ');
                            m.hp = num(p[2]);
                            m.hpMax = num(p[3]);
                            m.mp = num(p[4]);
                            m.mpMax = num(p[5]);
                            for (int k = 6; k < p.length; ++k) {  // size=<1|2|4>  if=<addr>:<size>:<mask>:<value>  name=<addr>:<length>
                                String[] kv = p[k].split("=", 2);
                                String[] fld = kv.length > 1 ? kv[1].split(":") : new String[0];
                                switch (kv[0]) {
                                    case "size": m.size = num(kv[1]); break;
                                    case "if": m.ifAddr = num(fld[0]); m.ifSize = num(fld[1]); m.ifMask = num(fld[2]); m.ifValue = num(fld[3]); break;
                                    case "name": m.nameAddr = num(fld[0]); m.nameLen = num(fld[1]); break;
                                    default: if (kv.length == 1) m.size = num(kv[0]);
                                }
                            }
                            c.party.add(m);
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
        private LinearLayout live;      // the live menu, covering it otherwise
        private TextView header;
        private LinearLayout values, party;
        private Config config;
        private long configStamp = -1;
        private final List<TextView[]> memberText = new ArrayList<>();
        private final List<ProgressBar[]> memberBars = new ArrayList<>();
        private final List<TextView> valueText = new ArrayList<>();
        private final List<View> memberRows = new ArrayList<>();
        private final List<TextView> memberNames = new ArrayList<>();

        BottomScreen(Context context, Display display) {
            super(context, display);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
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
            root.addView(gameMenu, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            live = buildLiveMenu();
            root.addView(live, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            setContentView(root);
        }

        private TextView text(String s, float sp, int color, boolean bold) {
            TextView t = new TextView(getContext());
            t.setText(s);
            t.setTextSize(sp);
            t.setTextColor(color);
            if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
            return t;
        }

        private LinearLayout buildLiveMenu() {
            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);
            col.setBackgroundColor(BG);
            col.setPadding(28, 20, 28, 20);

            // header: the title (or the player's own picture, bottom_idle.png) and the values
            LinearLayout top = new LinearLayout(getContext());
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            File picture = new File(getExternalFilesDir(null), "bottom_idle.png");
            Bitmap bmp = picture.exists() ? BitmapFactory.decodeFile(picture.getPath()) : null;
            if (bmp != null) {
                ImageView image = new ImageView(getContext());
                image.setImageBitmap(bmp);
                image.setAdjustViewBounds(true);
                image.setScaleType(ImageView.ScaleType.FIT_START);
                top.addView(image, new LinearLayout.LayoutParams(0, 110, 1f));
            } else {
                header = text("", 22, TEXT, true);
                header.setLetterSpacing(0.12f);
                top.addView(header, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            values = new LinearLayout(getContext());
            values.setOrientation(LinearLayout.HORIZONTAL);
            top.addView(values);
            col.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // the party
            party = new LinearLayout(getContext());
            party.setOrientation(LinearLayout.VERTICAL);
            party.setPadding(0, 16, 0, 16);
            col.addView(party, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // the touch panel
            col.addView(buildButtons(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return col;
        }

        private View button(String label, int bit, int fill) {
            TextView b = text(label, 20, TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setBackground(box(fill, EDGE, 22));
            b.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        touchHeld |= bit;
                        v.setAlpha(0.6f);
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        touchHeld &= ~bit;
                        v.setAlpha(1f);
                        break;
                    default:
                        return true;
                }
                sendButtons();
                return true;
            });
            return b;
        }

        private LinearLayout row(View... views) {
            LinearLayout r = new LinearLayout(getContext());
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (View v : views) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 96, 1f);
                lp.setMargins(8, 8, 8, 8);
                r.addView(v, lp);
            }
            return r;
        }

        private View buildButtons() {
            LinearLayout grid = new LinearLayout(getContext());
            grid.setOrientation(LinearLayout.VERTICAL);
            grid.addView(row(button("Menu", TRIANGLE, PANEL), button("Confirm", CROSS, PANEL), button("Back", CIRCLE, PANEL), button("□", SQUARE, PANEL)));
            grid.addView(row(button("◀", LEFT, PANEL), button("▲", UP, PANEL), button("▼", DOWN, PANEL), button("▶", RIGHT, PANEL)));
            grid.addView(row(button("L1", L1, PANEL), button("R1", R1, PANEL), button("Select", SELECT, PANEL), button("Start", START, PANEL)));
            return grid;
        }

        private void rebuild() {
            if (header != null) header.setText(config.title);
            values.removeAllViews();
            valueText.clear();
            for (Value v : config.values) {
                LinearLayout cell = new LinearLayout(getContext());
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.END);
                cell.setPadding(28, 0, 0, 0);
                cell.addView(text(v.label, 13, DIM, false));
                TextView t = text("-", 22, TEXT, true);
                cell.addView(t);
                valueText.add(t);
                values.addView(cell);
            }
            party.removeAllViews();
            memberText.clear();
            memberBars.clear();
            memberRows.clear();
            memberNames.clear();
            if (config.party.isEmpty()) {
                TextView t = text("Live party data appears here once bottom_screen.txt describes it.", 18, DIM, false);
                t.setGravity(Gravity.CENTER);
                party.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                return;
            }
            for (Member m : config.party) {
                LinearLayout r = new LinearLayout(getContext());
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setBackground(box(PANEL, EDGE, 16));
                r.setPadding(22, 10, 22, 10);
                TextView name = text(m.name, 20, TEXT, true);
                r.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
                TextView[] t = new TextView[2];
                ProgressBar[] b = new ProgressBar[2];
                for (int k = 0; k < 2; ++k) {
                    LinearLayout cell = new LinearLayout(getContext());
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setPadding(14, 0, 14, 0);
                    t[k] = text(k == 0 ? "HP" : "MP", 16, TEXT, false);
                    b[k] = new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
                    b[k].setMax(1000);
                    b[k].setProgressTintList(android.content.res.ColorStateList.valueOf(k == 0 ? HP : MP));
                    cell.addView(t[k]);
                    cell.addView(b[k], new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 14));
                    r.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                lp.setMargins(0, 6, 0, 6);
                party.addView(r, lp);
                memberText.add(t);
                memberBars.add(b);
                memberRows.add(r);
                memberNames.add(name);
            }
        }

        /** Every 100 ms: the config file (when it changed), the values, and which of the two layers shows. */
        void refresh() {
            File f = new File(getExternalFilesDir(null), "bottom_screen.txt");
            long stamp = f.exists() ? f.lastModified() : 0;
            if (config == null || stamp != configStamp) {
                configStamp = stamp;
                config = readConfig();
                rebuild();
            }
            live.setVisibility(nativeMenuOpen() ? View.GONE : View.VISIBLE);
            if (live.getVisibility() != View.VISIBLE) return;

            int n = config.values.size() + config.party.size() * 5;
            if (n == 0) return;
            int[] addrs = new int[n], sizes = new int[n], out = new int[n];
            int i = 0;
            for (Value v : config.values) {
                addrs[i] = v.addr;
                sizes[i++] = v.size;
            }
            for (Member m : config.party) {
                for (int a : new int[]{m.hp, m.hpMax, m.mp, m.mpMax}) {
                    addrs[i] = a;
                    sizes[i++] = m.size;
                }
                addrs[i] = m.ifAddr;  // the row's condition (0 bytes: none)
                sizes[i++] = m.ifSize == 0 ? 4 : m.ifSize;
            }
            nativePeek(addrs, sizes, out);
            i = 0;
            for (TextView t : valueText) t.setText(String.valueOf(out[i++] & 0xFFFFFFFFL));
            for (int k = 0; k < memberText.size(); ++k) {
                int hp = out[i++], hpMax = out[i++], mp = out[i++], mpMax = out[i++], cond = out[i++];
                Member m = config.party.get(k);
                boolean shown = m.ifSize == 0 || (cond & m.ifMask) == m.ifValue;
                memberRows.get(k).setVisibility(shown ? View.VISIBLE : View.GONE);
                if (!shown) continue;
                if (m.nameLen > 0) {
                    String name = ffxText(nativePeekBytes(m.nameAddr, m.nameLen));
                    memberNames.get(k).setText(name.isEmpty() ? m.name : name);
                }
                memberText.get(k)[0].setText("HP  " + hp + " / " + hpMax);
                memberText.get(k)[1].setText("MP  " + mp + " / " + mpMax);
                memberBars.get(k)[0].setProgress(hpMax > 0 ? (int) (1000L * hp / hpMax) : 0);
                memberBars.get(k)[1].setProgress(mpMax > 0 ? (int) (1000L * mp / mpMax) : 0);
            }
        }
    }
}
