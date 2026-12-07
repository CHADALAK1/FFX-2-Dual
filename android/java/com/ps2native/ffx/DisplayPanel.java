package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;

/**
 * The display settings on the lower screen of a game without a live menu yet (FFX-2 Dual, Game.hasLiveMenu), over the logo page: a
 * Display button in the corner opens the Widescreen and Resolution rows that FFX Dual has on its Config page (FfxMenu). They work
 * the same way: Widescreen needs widescreen.txt in the files folder (DualActivity.nativeWidescreen) and is kept in the "display"
 * preferences, Resolution is switched live (the runner keeps it in keys.ini).
 */
final class DisplayPanel extends FrameLayout {
    private final TextView button;
    private final FrameLayout backdrop;
    private final LinearLayout rows;
    private final TextView help;
    private boolean wideOn;
    private int ticks;

    DisplayPanel(Context context) {
        super(context);
        button = text("Display", 18, FfxMenu.GOLD);
        button.setGravity(Gravity.CENTER);
        button.setPadding(28, 0, 28, 0);
        button.setBackground(FfxMenu.panel(FfxMenu.PANEL_TOP, FfxMenu.PANEL_BOTTOM, FfxMenu.RIM, 12));
        button.setOnClickListener(v -> open(true));
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 64, Gravity.BOTTOM | Gravity.END);
        blp.setMargins(0, 0, 24, 24);
        addView(button, blp);

        // the open panel: the page dimmed behind it (a tap there closes it), the rows in the middle
        backdrop = new FrameLayout(context);
        backdrop.setBackgroundColor(Color.argb(150, 0, 0, 0));
        backdrop.setOnClickListener(v -> open(false));
        backdrop.setVisibility(GONE);
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(28, 22, 28, 22);
        column.setBackground(FfxMenu.panel(FfxMenu.PANEL_TOP, FfxMenu.PANEL_BOTTOM, FfxMenu.RIM, 16));
        column.setClickable(true);  // taps on the panel itself stay there
        TextView title = text("Display", 22, FfxMenu.GOLD);
        title.setPadding(4, 0, 0, 8);
        column.addView(title);
        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        column.addView(rows);
        help = text("", 16, FfxMenu.DIM);
        help.setPadding(4, 14, 4, 6);
        help.setTypeface(Typeface.DEFAULT);
        column.addView(help);
        TextView close = text("Close", 18, FfxMenu.TEXT);
        close.setGravity(Gravity.CENTER);
        close.setBackground(FfxMenu.panel(FfxMenu.CMD_TOP, FfxMenu.CMD_BOTTOM, FfxMenu.RIM, 10));
        close.setOnClickListener(v -> open(false));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 58);
        clp.setMargins(0, 8, 0, 0);
        column.addView(close, clp);
        LayoutParams plp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        plp.setMargins(40, 0, 40, 0);
        backdrop.addView(column, plp);
        addView(backdrop, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Every 100 ms with the logo page: shows while the page does (the game's own menu on this screen takes the taps otherwise). The
     *  first call switches widescreen on when it was on last time, as FfxMenu does. */
    void refresh(boolean pageShown) {
        if (++ticks == 1 && getContext().getSharedPreferences(FfxMenu.DISPLAY_PREFS, 0).getBoolean("widescreen", false)) setWidescreen(true);
        if (!pageShown) open(false);
        setVisibility(pageShown ? VISIBLE : GONE);
    }

    private void open(boolean on) {
        if (on == (backdrop.getVisibility() == VISIBLE)) return;
        if (on) {
            help.setText("");
            fill();
        }
        backdrop.setVisibility(on ? VISIBLE : GONE);
        button.setVisibility(on ? GONE : VISIBLE);
    }

    private void fill() {
        rows.removeAllViews();
        if (file().exists())
            row("Widescreen", new String[]{"Off", "On"}, wideOn ? 1 : 0, "Wider 3D view on the top screen (16:9).", c -> {
                if (!setWidescreen(c == 1)) help.setText("The widescreen patch lines are missing (" + FfxMenu.WIDESCREEN_FILE + ").");
            });
        final int scale = DualActivity.nativeVideoScale(0);
        row("Resolution", FfxMenu.SCALE_CHOICES, Math.max(0, Math.min(FfxMenu.SCALE_CHOICES.length - 1, scale - 1)),
                "2x is sharper; it uses more of the GPU.", c -> DualActivity.nativeVideoScale(c + 1));
    }

    /** A name, then its choices with the one in use lit (FfxMenu.choiceRow's look). */
    private void row(String name, String[] choices, int on, String about, java.util.function.IntConsumer pick) {
        LinearLayout r = new LinearLayout(getContext());
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(22, 0, 10, 0);
        r.setBackground(FfxMenu.panel(FfxMenu.PANEL_TOP, FfxMenu.PANEL_BOTTOM, FfxMenu.RIM, 12));
        r.setOnClickListener(v -> help.setText(about));
        r.addView(text(name, 20, FfxMenu.TEXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        for (int c = 0; c < choices.length; ++c) {
            final int choice = c;
            final boolean lit = c == on;
            TextView t = text(choices[c], 18, lit ? FfxMenu.INK : FfxMenu.TEXT);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            if (lit) t.setShadowLayer(0, 0, 0, 0);
            t.setBackground(lit ? FfxMenu.panel(FfxMenu.GOLD, Color.rgb(200, 150, 60), FfxMenu.GOLD, 10)
                    : FfxMenu.panel(FfxMenu.CMD_TOP, FfxMenu.CMD_BOTTOM, FfxMenu.RIM, 10));
            t.setOnClickListener(v -> {
                help.setText(name + ": " + choices[choice] + ".  " + about);
                pick.accept(choice);  // which may say something else instead (a missing file)
                fill();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 54, 0.6f);
            lp.setMargins(8, 0, 0, 0);
            r.addView(t, lp);
        }
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 72);
        rlp.setMargins(0, 6, 0, 0);
        rows.addView(r, rlp);
    }

    private File file() {
        return new File(getContext().getExternalFilesDir(null), FfxMenu.WIDESCREEN_FILE);
    }

    /** Widescreen on or off (and remembered); false when widescreen.txt is missing. */
    private boolean setWidescreen(boolean on) {
        if (!DualActivity.nativeWidescreen(file().getPath(), on)) return false;
        wideOn = on;
        getContext().getSharedPreferences(FfxMenu.DISPLAY_PREFS, 0).edit().putBoolean("widescreen", on).apply();
        return true;
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setShadowLayer(4f, 2f, 2f, Color.argb(230, 0, 0, 0));
        return t;
    }
}
