package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * The blitzball pool seen from above, drawn here (no art from the game): the sphere as a disc turned as the game's own minimap
 * is, with the Aurochs' goal on the right (with their goal at -z: +z to the left and +x down; turned half round when it is at
 * +z), and in its colours (the Aurochs green, the other team magenta); every player where they are with their name and HP, and
 * the ball. A tap picks the nearest player (or none, away from them all).
 */
final class BlitzPool extends View {
    interface OnPick {
        void pick(int player);  // an index into Blitz.State.players, or -1
    }

    static final int OURS = Color.rgb(84, 214, 160), THEIRS = Color.rgb(232, 84, 196);

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            label = new Paint(Paint.ANTI_ALIAS_FLAG), pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private OnPick onPick;
    private Blitz.State s;
    private int focus = -1;
    private float cx, cy, scale;
    private boolean flip;  // the Aurochs' goal is at +z

    BlitzPool(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    }

    void setOnPick(OnPick p) {
        onPick = p;
    }

    /** The match now, and the player the side panel shows (-1: none). */
    void set(Blitz.State s, int focus) {
        this.s = s;
        this.focus = focus;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        cx = w / 2f;
        cy = h / 2f;
        scale = (Math.min(w, h) / 2f - 6 * density) / Blitz.POOL_RADIUS;
    }

    // as the game's minimap: the Aurochs' goal on the right
    private float sx(float x, float z) {
        return cx + (flip ? z : -z) * scale;
    }

    private float sy(float x, float z) {
        return cy + (flip ? -x : x) * scale;
    }

    @Override
    protected void onDraw(Canvas c) {
        final float dp = density, r = Blitz.POOL_RADIUS * scale;
        // the water: a disc, lighter in the middle, with faint rings and the halfway line
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(new RadialGradient(cx, cy - r * 0.2f, r * 1.1f, Color.rgb(40, 120, 190), Color.rgb(8, 30, 74), Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, fill);
        fill.setShader(null);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.2f * dp);
        line.setColor(Color.argb(46, 190, 230, 255));
        for (float k = 0.33f; k < 1f; k += 0.33f) c.drawCircle(cx, cy, r * k, line);
        line.setPathEffect(new DashPathEffect(new float[]{6 * dp, 6 * dp}, 0));
        c.drawLine(cx, cy - r, cx, cy + r, line);
        line.setPathEffect(null);
        line.setStrokeWidth(2.5f * dp);
        line.setColor(Color.argb(150, 190, 230, 255));
        c.drawCircle(cx, cy, r, line);
        if (s == null) return;
        flip = !s.ourGoalAtMinusZ();
        // the goals: a bar at each end in the colour of the team that keeps it
        goal(c, cx + r, OURS, dp);
        goal(c, cx - r, THEIRS, dp);

        final Blitz.Player[] ps = s.players;
        final float dot = 9 * dp;
        // the ball holder's gold ring, pulsing; the picked player's white ring
        final float pulse = (float) (0.5 + 0.5 * Math.sin(SystemClock.uptimeMillis() / 200.0));
        if (s.holder >= 0) {
            Blitz.Player h = ps[s.holder];
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(3 * dp);
            fill.setColor(Color.argb((int) (110 + 120 * pulse), 250, 214, 110));
            c.drawCircle(sx(h.x, h.z), sy(h.x, h.z), dot * (1.9f + 0.4f * pulse), fill);
        }
        if (focus >= 0 && focus != s.holder) {
            Blitz.Player f = ps[focus];
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(2.5f * dp);
            fill.setColor(Color.argb(220, 255, 255, 255));
            c.drawCircle(sx(f.x, f.z), sy(f.x, f.z), dot * 1.8f, fill);
        }
        for (Blitz.Player p : ps) {
            final int col = p.ours ? OURS : THEIRS;
            playerDot(c, sx(p.x, p.z), sy(p.x, p.z), dot, col, p.keeper(), p.hp <= 0);
        }
        // the ball: on its holder, or loose with a glow
        if (s.ballKnown) {
            final float bx = sx(s.ballX, s.ballZ), by = sy(s.ballX, s.ballZ), br = 5 * dp;
            if (s.holder < 0) {
                fill.setStyle(Paint.Style.FILL);
                fill.setShader(new RadialGradient(bx, by, br * 4, Color.argb(150, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP));
                c.drawCircle(bx, by, br * 4, fill);
                fill.setShader(null);
            }
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(Color.WHITE);
            c.drawCircle(bx, by, br, fill);
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(1.5f * dp);
            fill.setColor(Color.rgb(30, 60, 120));
            c.drawCircle(bx, by, br, fill);
        }
        // names and HP: the holder's and the picked player's first, so theirs always show
        List<RectF> taken = new ArrayList<>();
        for (Blitz.Player p : ps) taken.add(new RectF(sx(p.x, p.z) - dot, sy(p.x, p.z) - dot, sx(p.x, p.z) + dot, sy(p.x, p.z) + dot));
        final int w = getWidth(), h = getHeight();
        if (s.holder >= 0) tag(c, ps[s.holder], dot, true, taken, w, h);
        if (focus >= 0 && focus != s.holder) tag(c, ps[focus], dot, true, taken, w, h);
        for (int i = 0; i < ps.length; ++i) if (i != s.holder && i != focus) tag(c, ps[i], dot, false, taken, w, h);
        if (s.holder >= 0) postInvalidateOnAnimation();  // the pulse
    }

    private void goal(Canvas c, float x, int color, float dp) {
        final float gh = 46 * dp;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeWidth(6 * dp);
        line.setColor(color);
        c.drawLine(x, cy - gh / 2, x, cy + gh / 2, line);
        line.setStrokeCap(Paint.Cap.BUTT);
    }

    private void playerDot(Canvas c, float x, float y, float r, int color, boolean keeper, boolean out) {
        fill.setStyle(Paint.Style.FILL);
        final int body = out ? Color.rgb(110, 110, 120) : color;
        fill.setShader(new RadialGradient(x - r * 0.3f, y - r * 0.3f, r * 1.5f, Color.WHITE, body, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, fill);
        fill.setShader(null);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth((keeper ? 3f : 1.5f) * density);
        fill.setColor(keeper ? Color.WHITE : Color.argb(200, 10, 20, 40));
        c.drawCircle(x, y, r, fill);
        fill.setStyle(Paint.Style.FILL);
    }

    /** The name and an HP bar beside the dot: below, above, right or left, the first that overlaps nothing (always, when `must`). */
    private void tag(Canvas c, Blitz.Player p, float dot, boolean must, List<RectF> taken, int w, int h) {
        final float x = sx(p.x, p.z), y = sy(p.x, p.z), dp = density;
        label.setTextSize((must ? 14f : 12.5f) * dp);
        final String text = p.name;
        final float tw = Math.max(label.measureText(text), 36 * dp), pad = 4 * dp, barH = 4 * dp;
        Paint.FontMetrics m = label.getFontMetrics();
        final float th = m.descent - m.ascent, bw = tw + 2 * pad, bh = th + barH + 2.5f * pad;
        final float gap = dot + 3 * dp;
        float[][] spots = {{x - bw / 2, y + gap}, {x - bw / 2, y - gap - bh}, {x + gap, y - bh / 2}, {x - gap - bw, y - bh / 2}};
        RectF box = null;
        for (float[] sp : spots) {
            RectF b = new RectF(sp[0], sp[1], sp[0] + bw, sp[1] + bh);
            if (b.left < 0 || b.top < 0 || b.right > w || b.bottom > h) continue;
            boolean clear = true;
            for (RectF t : taken) if (RectF.intersects(t, b)) clear = false;
            if (clear) {
                box = b;
                break;
            }
        }
        if (box == null && must) {
            final float left = Math.max(0, Math.min(w - bw, x - bw / 2)), top = Math.max(0, Math.min(h - bh, y + gap));
            box = new RectF(left, top, left + bw, top + bh);
        }
        if (box == null) return;
        taken.add(box);
        pill.setStyle(Paint.Style.FILL);
        pill.setColor(Color.argb(must ? 225 : 165, 6, 12, 34));
        c.drawRoundRect(box, 6 * dp, 6 * dp, pill);
        if (must) {
            pill.setStyle(Paint.Style.STROKE);
            pill.setStrokeWidth(1.5f * dp);
            pill.setColor(p.ours ? OURS : THEIRS);
            c.drawRoundRect(box, 6 * dp, 6 * dp, pill);
        }
        label.setColor(p.ours ? Color.rgb(212, 250, 232) : Color.rgb(255, 222, 244));
        c.drawText(text, box.left + pad, box.top + pad - m.ascent, label);
        // HP: green when full, through yellow to red
        final float f = p.hpMax > 0 ? Math.max(0f, Math.min(1f, p.hp / (float) p.hpMax)) : 0f;
        final float bx = box.left + pad, by = box.top + pad + th + pad * 0.5f, full = box.width() - 2 * pad;
        pill.setStyle(Paint.Style.FILL);
        pill.setColor(Color.argb(200, 30, 36, 60));
        c.drawRoundRect(new RectF(bx, by, bx + full, by + barH), barH / 2, barH / 2, pill);
        pill.setColor(f > 0.5f ? Color.rgb(110, 214, 140) : f > 0.25f ? Color.rgb(240, 200, 96) : Color.rgb(230, 100, 100));
        if (f > 0) c.drawRoundRect(new RectF(bx, by, bx + full * f, by + barH), barH / 2, barH / 2, pill);
    }

    private float downX, downY;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                return true;
            case MotionEvent.ACTION_UP:
                if (Math.hypot(e.getX() - downX, e.getY() - downY) > 30 * density || s == null) return true;
                int best = -1;
                double bestD = 36 * density;
                for (int i = 0; i < s.players.length; ++i) {
                    Blitz.Player p = s.players[i];
                    final double d = Math.hypot(sx(p.x, p.z) - e.getX(), sy(p.x, p.z) - e.getY());
                    if (d < bestD) {
                        bestD = d;
                        best = i;
                    }
                }
                if (onPick != null) onPick.pick(best);
                return true;
            default:
                return true;
        }
    }
}
