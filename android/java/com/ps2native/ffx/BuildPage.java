package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The page over the game's screen while the app builds the game code (an app without game code in libmain.so compiles it the
 * first time it starts: host/android_main.cpp, build_game_code). It says what is happening, how far the build is and about how long
 * is left. DualActivity shows it while nativeBuildState says the build compiles or links, and takes it away when the game starts.
 */
final class BuildPage extends FrameLayout {
    private static final int BAD = Color.rgb(255, 128, 112);

    private final TextView title, status, time;
    private final Bar bar;

    BuildPage(Context c) {
        super(c);
        setBackgroundColor(DualActivity.BG);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);

        title = text("Building the game for this device", 26, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        TextView body = text("The first time it starts, " + Game.appName() + " makes the game's code for this device from your disc. That takes a few "
                + "minutes and happens only once: after that the game starts straight away. Keep the app open until it does.", 16, DualActivity.TEXT);
        body.setPadding(0, dp(10), 0, dp(26));
        col.addView(body);

        bar = new Bar(c);
        col.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(16)));
        status = text("Getting ready", 18, DualActivity.TEXT);
        status.setPadding(0, dp(14), 0, 0);
        col.addView(status);
        time = text("", 15, DualActivity.DIM);
        time.setPadding(0, dp(4), 0, 0);
        col.addView(time);

        final int width = Math.min(dp(640), getResources().getDisplayMetrics().widthPixels - dp(48));
        addView(col, new FrameLayout.LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private static String clock(long ms) {
        final long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private long compileFrom = -1;  // the build's milliseconds when compiling began

    /** s: nativeBuildState's phase, files done, files in all, bytes done, bytes in all (of the archive while unpacking, of the source
     *  files while compiling), milliseconds so far. */
    void update(long[] s) {
        final boolean linking = s[0] == DualActivity.BUILD_LINKING, unpacking = s[0] == DualActivity.BUILD_UNPACKING;
        final long done = s[3], all = Math.max(1, s[4]), ms = s[5];
        final float part = linking ? 1f : (float) done / all;
        if (unpacking) {
            bar.set(0);
            status.setText(String.format(Locale.US, "Unpacking the compiler: %d%%", Math.round(part * 100)));
            time.setText(clock(ms) + " so far");
            return;
        }
        if (s[0] == DualActivity.BUILD_TRANSLATING) {  // a few seconds, with nothing to count
            bar.set(0);
            status.setText("Translating the game's program from your disc");
            time.setText(clock(ms) + " so far");
            return;
        }
        bar.set(part);
        if (linking) {
            status.setText("Putting it together");
            time.setText(clock(ms) + " so far");
            return;
        }
        if (compileFrom < 0) compileFrom = ms;
        status.setText(String.format(Locale.US, "Compiling: %d of %d files, %d%%", s[1], s[2], Math.round(part * 100)));
        String left = "";
        final long compiling = ms - compileFrom;
        if (part >= 0.1f && compiling >= 15000) {  // the rate of the bytes done so far, once there is enough of it to go by
            final long rest = (long) (compiling * (all - done) / (double) Math.max(1, done)), minutes = Math.round(rest / 60000.0);
            left = rest < 45000 ? ", less than a minute to go" : minutes <= 1 ? ", about a minute to go" : ", about " + minutes + " minutes to go";
        }
        time.setText(clock(ms) + " so far" + left);
    }

    /** The build stopped: the message box the native side shows says why. */
    void failed() {
        title.setText("The game could not be built");
        status.setText("The message says what went wrong.");
        status.setTextColor(BAD);
        time.setText("");
        bar.color = BAD;
        bar.invalidate();
    }

    /** A plain progress bar in the second screen's colours. */
    private static final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float part = 0;
        int color = DualActivity.MP;

        Bar(Context c) {
            super(c);
        }

        void set(float p) {
            if (p == part) return;
            part = Math.max(0, Math.min(1, p));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final float h = getHeight(), radius = h / 2;
            r.set(0, 0, getWidth(), h);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(DualActivity.PANEL);
            canvas.drawRoundRect(r, radius, radius, paint);
            if (part > 0) {
                r.set(0, 0, Math.max(h, getWidth() * part), h);
                paint.setColor(color);
                canvas.drawRoundRect(r, radius, radius, paint);
            }
            r.set(1, 1, getWidth() - 1, h - 1);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2);
            paint.setColor(DualActivity.EDGE);
            canvas.drawRoundRect(r, radius, radius, paint);
        }
    }
}
