package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.io.File;
import java.util.Random;

/**
 * The lower screen's logo page: a night sky (deep blue at the top fading to black, a few soft lights drifting slowly upwards) with
 * the game's logo in the middle. DualActivity.BottomScreen shows it on the title screens, in cutscenes and while a film plays.
 *
 * The logo is not part of the app: it is logo.png in the app's files folder (a PNG with transparency, with light letters for the
 * dark sky), read again when that file changes. Without it the sky shows alone.
 */
final class LogoView extends View {
    private static final int LIGHTS = 38;
    private static final long FRAME_MS = 33;  // about 30 pictures a second: the lights move slowly, more would only cost power
    private static final int FADE_MS = 400;
    // the lights' colours: light blue, pale blue and a little gold
    private static final int[] TINTS = {Color.rgb(120, 175, 255), Color.rgb(200, 225, 255), Color.rgb(255, 214, 140)};

    private final File logoFile;
    private long logoStamp = -1;
    private Bitmap logo;
    private final Paint skyPaint = new Paint();
    private final Paint logoPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint[] glow = new Paint[TINTS.length];
    private final RectF rect = new RectF();

    // each light: where it started (parts of the width and height), its size (parts of the height), its speed (heights a second),
    // how far it sways and how fast, how bright it is at most, its colour and where its sway and twinkle start
    private final float[] x0 = new float[LIGHTS], y0 = new float[LIGHTS], size = new float[LIGHTS], rise = new float[LIGHTS],
            sway = new float[LIGHTS], swayRate = new float[LIGHTS], bright = new float[LIGHTS], phase = new float[LIGHTS];
    private final int[] tint = new int[LIGHTS];
    private final long start = SystemClock.uptimeMillis();

    private boolean shown = false;
    private boolean covering = false;  // fully faded in: what is under it need not draw

    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            if (getVisibility() != VISIBLE) return;
            invalidate();
            postDelayed(this, FRAME_MS);
        }
    };

    LogoView(Context context, File logoFile) {
        super(context);
        this.logoFile = logoFile;
        Random r = new Random(10);
        for (int i = 0; i < LIGHTS; ++i) {
            x0[i] = r.nextFloat();
            y0[i] = r.nextFloat();
            size[i] = 0.012f + r.nextFloat() * r.nextFloat() * 0.05f;  // mostly small, a few large and soft
            rise[i] = 0.004f + r.nextFloat() * 0.012f;
            sway[i] = 0.004f + r.nextFloat() * 0.018f;
            swayRate[i] = 0.15f + r.nextFloat() * 0.35f;
            bright[i] = 0.25f + r.nextFloat() * 0.45f;
            phase[i] = r.nextFloat() * 6.2832f;
            tint[i] = r.nextFloat() < 0.18f ? 2 : (r.nextFloat() < 0.5f ? 0 : 1);
        }
        for (int t = 0; t < TINTS.length; ++t) glow[t] = new Paint(Paint.ANTI_ALIAS_FLAG);
        setAlpha(0f);
        setVisibility(GONE);
    }

    /** Fade the page in or out (from the main thread). */
    void setShown(boolean on) {
        if (on == shown) return;
        shown = on;
        animate().cancel();
        if (on) {
            loadLogo();
            setVisibility(VISIBLE);
            removeCallbacks(frame);
            post(frame);
            animate().alpha(1f).setDuration(FADE_MS).withEndAction(() -> covering = shown);
        } else {
            covering = false;
            animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> {
                if (!shown) setVisibility(GONE);
            });
        }
    }

    boolean shown() {
        return shown;
    }

    /** Fully shown: the views under it are hidden by it. */
    boolean covering() {
        return covering;
    }

    private void loadLogo() {
        final long stamp = logoFile.exists() ? logoFile.lastModified() : 0;
        if (stamp == logoStamp) return;
        logoStamp = stamp;
        logo = stamp != 0 ? BitmapFactory.decodeFile(logoFile.getPath()) : null;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        skyPaint.setShader(new LinearGradient(0, 0, 0, h, Color.rgb(18, 32, 64), Color.rgb(2, 4, 10), Shader.TileMode.CLAMP));
        // one soft round light of each colour, drawn scaled: a radial fade to nothing, made once per size
        for (int t = 0; t < TINTS.length; ++t) {
            final int c = TINTS[t];
            glow[t].setShader(new RadialGradient(0, 0, 1f, new int[]{c, Color.argb(110, Color.red(c), Color.green(c), Color.blue(c)), Color.argb(0, Color.red(c), Color.green(c), Color.blue(c))},
                    new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        canvas.drawRect(0, 0, w, h, skyPaint);
        final float t = (SystemClock.uptimeMillis() - start) / 1000f;
        for (int i = 0; i < LIGHTS; ++i) {
            // rising, and coming back in below the bottom once out above the top (a band 1.2 heights tall, so they pass out of sight)
            float y = (y0[i] - rise[i] * t + 0.1f) % 1.2f;
            y = (y < 0 ? y + 1.2f : y) - 0.1f;
            final float x = x0[i] + sway[i] * (float) Math.sin(t * swayRate[i] + phase[i]);
            final float twinkle = 0.65f + 0.35f * (float) Math.sin(t * (0.6f + swayRate[i]) + phase[i] * 1.7f);
            final float r = size[i] * h;
            final Paint p = glow[tint[i]];
            p.setAlpha(Math.round(255 * bright[i] * twinkle));
            canvas.save();
            canvas.translate(x * w, y * h);
            canvas.scale(r, r);
            canvas.drawCircle(0, 0, 1f, p);
            canvas.restore();
        }
        if (logo != null) {
            // as wide as fits with a margin (at most 82% of the width), centred
            final float scale = Math.min(w * 0.82f / logo.getWidth(), h * 0.70f / logo.getHeight());
            final float lw = logo.getWidth() * scale, lh = logo.getHeight() * scale;
            rect.set((w - lw) / 2f, (h - lh) / 2f, (w + lw) / 2f, (h + lh) / 2f);
            canvas.drawBitmap(logo, null, rect, logoPaint);
        }
    }

    // taps on the page do nothing (they would otherwise reach the menu under it)
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        return true;
    }
}
