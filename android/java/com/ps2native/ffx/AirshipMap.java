package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Spira as the airship's destination list knows it, drawn here (no art from the game): each destination in the list at its place on
 * the game's world map (north up), the pilgrimage's road between them, the airship where it is, and the route to the chosen one as
 * the game's own map shows it. A tap picks the nearest destination; in Search, a tap is a spot to move the search cursor to, and
 * the cursor is drawn where it is with its X and Y.
 */
final class AirshipMap extends View {
    interface OnPick {
        void pick(int row);
    }

    interface OnSearch {
        void search(float x, float z);  // a spot on the map (map units, north +z)
    }

    // the order of the pilgrimage, for the faint road between destinations (game place numbers)
    private static final int[] ROAD = {0x02, 0x03, 0x04, 0x05, 0x15, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x12, 0x0D, 0x0E, 0x0F};
    private static final float MARGIN = 7f;  // map units around the outermost destinations

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            label = new Paint(Paint.ANTI_ALIAS_FLAG), pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private OnPick onPick;
    private OnSearch onSearch;
    private boolean searching;
    private float searchX, searchY, targetX = Float.NaN, targetZ;

    private int[] ids = new int[0];
    private int selected = -1;
    private boolean route;
    private float fromX = Float.NaN, fromZ, markX, markZ;
    // places the game listed that are not in Airship.PLACES: where the map showed them when chosen
    private final Map<Integer, float[]> learned = new HashMap<>();

    // the map's frame: map units to pixels
    private float minX, maxZ, scale, offX, offY;

    AirshipMap(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, z0 = Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        for (Airship.Place p : Airship.PLACES) {
            x0 = Math.min(x0, p.x);
            x1 = Math.max(x1, p.x);
            z0 = Math.min(z0, p.z);
            z1 = Math.max(z1, p.z);
        }
        minX = x0 - MARGIN;
        maxZ = z1 + MARGIN;
        spanX = x1 - x0 + 2 * MARGIN;
        spanZ = z1 - z0 + 2 * MARGIN;
    }

    private final float spanX, spanZ;

    void setOnPick(OnPick p) {
        onPick = p;
    }

    void setOnSearch(OnSearch s) {
        onSearch = s;
    }

    /** Search open or not, and its cursor (the game's X and Y: Y = -z). */
    void setSearch(boolean on, float x, float y) {
        if (on == searching && (!on || (x == searchX && y == searchY))) return;
        searching = on;
        searchX = x;
        searchY = y;
        if (!on || (Float.isFinite(targetX) && Math.hypot(x - targetX, -y - targetZ) < 2 * Airship.SEARCH_NEAR)) targetX = Float.NaN;
        invalidate();
    }

    /** The list, the chosen row (-1: none), and the route when the game shows one (from where the airship is to the chosen place). */
    void set(int[] ids, int selected, boolean route, float fromX, float fromZ, float markX, float markZ) {
        if (route && selected >= 0 && selected < ids.length && Airship.place(ids[selected]) == null && Float.isFinite(markX))
            learned.put(ids[selected], new float[]{markX, markZ});
        boolean same = java.util.Arrays.equals(ids, this.ids) && selected == this.selected && route == this.route
                && (!route || (fromX == this.fromX && fromZ == this.fromZ && markX == this.markX && markZ == this.markZ));
        this.ids = ids;
        this.selected = selected;
        this.route = route;
        this.fromX = fromX;
        this.fromZ = fromZ;
        this.markX = markX;
        this.markZ = markZ;
        if (!same) invalidate();
    }

    private float[] where(int id) {
        Airship.Place p = Airship.place(id);
        if (p != null) return new float[]{p.x, p.z};
        return learned.get(id);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        scale = Math.min(w / spanX, h / spanZ);
        offX = (w - spanX * scale) / 2;
        offY = (h - spanZ * scale) / 2;
    }

    private float px(float x) {
        return offX + (x - minX) * scale;
    }

    private float py(float z) {
        return offY + (maxZ - z) * scale;
    }

    @Override
    protected void onDraw(Canvas c) {
        final int w = getWidth(), h = getHeight();
        final float dp = density;
        // the sea: deep blue, lighter toward the middle, a faint grid of the map's units and a north mark
        fill.setShader(new RadialGradient(w * 0.45f, h * 0.45f, Math.max(w, h) * 0.75f, Color.rgb(28, 58, 116), Color.rgb(6, 14, 40),
                Shader.TileMode.CLAMP));
        RectF all = new RectF(0, 0, w, h);
        c.drawRoundRect(all, 14 * dp, 14 * dp, fill);
        fill.setShader(null);
        line.setStyle(Paint.Style.STROKE);
        line.setPathEffect(null);
        line.setStrokeWidth(1f);
        line.setColor(Color.argb(34, 170, 200, 255));
        for (float g = (float) Math.ceil(minX / 10) * 10; g < minX + spanX; g += 10) c.drawLine(px(g), 0, px(g), h, line);
        for (float g = (float) Math.floor(maxZ / 10) * 10; g > maxZ - spanZ; g -= 10) c.drawLine(0, py(g), w, py(g), line);
        drawNorth(c, w - 34 * dp, 40 * dp, dp);

        // the pilgrimage's road through the listed destinations
        Path road = new Path();
        boolean started = false;
        for (int id : ROAD) {
            if (indexOf(id) < 0) continue;
            float[] p = where(id);
            if (p == null) continue;
            if (!started) road.moveTo(px(p[0]), py(p[1]));
            else road.lineTo(px(p[0]), py(p[1]));
            started = true;
        }
        line.setStrokeWidth(3 * dp);
        line.setColor(Color.argb(70, 200, 220, 255));
        line.setPathEffect(new DashPathEffect(new float[]{2 * dp, 7 * dp}, 0));
        line.setStrokeCap(Paint.Cap.ROUND);
        c.drawPath(road, line);
        line.setPathEffect(null);

        // the route the game shows, dashes moving toward the destination
        final boolean haveFrom = Float.isFinite(fromX) && Float.isFinite(fromZ);
        if (route && selected >= 0 && haveFrom) {
            float[] to = selected < ids.length ? where(ids[selected]) : null;
            if (to == null) to = new float[]{markX, markZ};
            final float phase = (SystemClock.uptimeMillis() % 1000) / 1000f * 18 * dp;
            line.setStrokeWidth(4 * dp);
            line.setColor(Color.rgb(250, 214, 110));
            line.setPathEffect(new DashPathEffect(new float[]{10 * dp, 8 * dp}, -phase));
            c.drawLine(px(fromX), py(fromZ), px(to[0]), py(to[1]), line);
            line.setPathEffect(null);
        }

        // the destinations, then their names where there is room (the chosen one always, in gold)
        final float r = 7 * dp;
        for (int i = 0; i < ids.length; ++i) {
            float[] p = where(ids[i]);
            if (p == null || i == selected) continue;
            dot(c, px(p[0]), py(p[1]), r, Color.rgb(120, 220, 255), Color.rgb(230, 246, 255));
        }
        List<RectF> taken = new ArrayList<>();
        if (selected >= 0 && selected < ids.length) {
            float[] p = where(ids[selected]);
            if (p == null && route) p = new float[]{markX, markZ};
            if (p != null) {
                final float x = px(p[0]), y = py(p[1]);
                final float pulse = (float) (0.5 + 0.5 * Math.sin(SystemClock.uptimeMillis() / 220.0));
                fill.setStyle(Paint.Style.STROKE);
                fill.setStrokeWidth(3 * dp);
                fill.setColor(Color.argb((int) (90 + 120 * pulse), 250, 214, 110));
                c.drawCircle(x, y, r * (2.0f + 0.6f * pulse), fill);
                fill.setStyle(Paint.Style.FILL);
                dot(c, x, y, r * 1.25f, Color.rgb(250, 214, 110), Color.WHITE);
                labelAt(c, name(selected), x, y, r * 1.6f, 17 * dp, Color.rgb(250, 220, 120), true, taken, w, h);
            }
        }
        if (haveFrom && (route || selected < 0)) airship(c, px(fromX), py(fromZ), dp);
        for (int i = 0; i < ids.length; ++i) {
            if (i == selected) continue;
            float[] p = where(ids[i]);
            if (p == null) continue;
            labelAt(c, name(i), px(p[0]), py(p[1]), r * 1.4f, 12.5f * dp, Color.rgb(214, 228, 250), false, taken, w, h);
        }
        if (searching) searchCursor(c, w, h, dp);
        if (route || searching) postInvalidateOnAnimation();  // the moving dashes and the pulse
    }

    /** Search's cursor: crosshairs across the map, a ring, and its X and Y; the spot tapped (while it goes there) as a faint ring. */
    private void searchCursor(Canvas c, int w, int h, float dp) {
        if (!Float.isFinite(searchX) || !Float.isFinite(searchY)) return;
        final int pink = Color.rgb(255, 110, 170);
        if (Float.isFinite(targetX)) {
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(2 * dp);
            fill.setColor(Color.argb(150, 255, 255, 255));
            fill.setPathEffect(new DashPathEffect(new float[]{4 * dp, 4 * dp}, 0));
            c.drawCircle(px(targetX), py(targetZ), 12 * dp, fill);
            fill.setPathEffect(null);
        }
        final float x = px(searchX), y = py(-searchY);
        line.setStrokeWidth(1.5f * dp);
        line.setColor(Color.argb(110, 255, 110, 170));
        c.drawLine(0, y, w, y, line);
        c.drawLine(x, 0, x, h, line);
        final float pulse = (float) (0.5 + 0.5 * Math.sin(SystemClock.uptimeMillis() / 220.0));
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(3 * dp);
        fill.setColor(Color.argb((int) (140 + 100 * pulse), 255, 110, 170));
        c.drawCircle(x, y, (9 + 3 * pulse) * dp, fill);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(pink);
        c.drawCircle(x, y, 3.5f * dp, fill);
        labelAt(c, String.format(java.util.Locale.US, "X %.1f  Y %.1f", searchX, searchY), x, y, 16 * dp, 15 * dp, Color.rgb(255, 200, 225),
                true, new ArrayList<>(), w, h);
    }

    private String name(int row) {
        Airship.Place p = Airship.place(ids[row]);
        return p != null ? p.name : "Place " + ids[row];
    }

    private int indexOf(int id) {
        for (int i = 0; i < ids.length; ++i) if (ids[i] == id) return i;
        return -1;
    }

    private void dot(Canvas c, float x, float y, float r, int color, int rim) {
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(new RadialGradient(x - r * 0.3f, y - r * 0.3f, r * 1.4f, Color.WHITE, color, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, fill);
        fill.setShader(null);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(1.5f * density);
        fill.setColor(rim);
        c.drawCircle(x, y, r, fill);
        fill.setStyle(Paint.Style.FILL);
    }

    /** A name beside its dot: right, left, above or below, the first that overlaps nothing drawn (always, for the chosen one). */
    private void labelAt(Canvas c, String text, float x, float y, float gap, float size, int color, boolean must, List<RectF> taken,
                         int w, int h) {
        label.setTextSize(size);
        final float tw = label.measureText(text), pad = 5 * density;
        Paint.FontMetrics m = label.getFontMetrics();
        final float th = m.descent - m.ascent;
        float[][] spots = {{x + gap, y - th / 2}, {x - gap - tw, y - th / 2}, {x - tw / 2, y - gap - th}, {x - tw / 2, y + gap}};
        RectF box = null;
        for (float[] s : spots) {
            RectF b = new RectF(s[0] - pad, s[1] - pad / 2, s[0] + tw + pad, s[1] + th + pad / 2);
            if (b.left < 0 || b.top < 0 || b.right > w || b.bottom > h) continue;
            boolean clear = true;
            for (RectF t : taken) if (RectF.intersects(t, b)) clear = false;
            if (clear) {
                box = b;
                break;
            }
        }
        if (box == null && must) {
            float left = Math.max(0, Math.min(w - tw - 2 * pad, x + gap - pad)), top = Math.max(0, Math.min(h - th - pad, y - th / 2 - pad / 2));
            box = new RectF(left, top, left + tw + 2 * pad, top + th + pad);
        }
        if (box == null) return;
        taken.add(box);
        pill.setStyle(Paint.Style.FILL);
        pill.setColor(must ? Color.argb(220, 40, 30, 10) : Color.argb(150, 6, 12, 34));
        c.drawRoundRect(box, th / 2, th / 2, pill);
        if (must) {
            pill.setStyle(Paint.Style.STROKE);
            pill.setStrokeWidth(1.5f * density);
            pill.setColor(color);
            c.drawRoundRect(box, th / 2, th / 2, pill);
        }
        label.setColor(color);
        c.drawText(text, box.left + pad, box.top + pad / 2 - m.ascent, label);
    }

    /** The airship: a small gold arrowhead with a glow, pointing north. */
    private void airship(Canvas c, float x, float y, float dp) {
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(new RadialGradient(x, y, 18 * dp, Color.argb(120, 255, 200, 90), Color.argb(0, 255, 200, 90), Shader.TileMode.CLAMP));
        c.drawCircle(x, y, 18 * dp, fill);
        fill.setShader(null);
        Path p = new Path();
        p.moveTo(x, y - 11 * dp);
        p.lineTo(x + 8 * dp, y + 8 * dp);
        p.lineTo(x, y + 4 * dp);
        p.lineTo(x - 8 * dp, y + 8 * dp);
        p.close();
        fill.setShader(new LinearGradient(x, y - 11 * dp, x, y + 8 * dp, Color.rgb(255, 236, 170), Color.rgb(220, 140, 40), Shader.TileMode.CLAMP));
        c.drawPath(p, fill);
        fill.setShader(null);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(1.5f * dp);
        fill.setColor(Color.rgb(80, 40, 10));
        c.drawPath(p, fill);
        fill.setStyle(Paint.Style.FILL);
    }

    private void drawNorth(Canvas c, float x, float y, float dp) {
        line.setStrokeWidth(2 * dp);
        line.setColor(Color.argb(120, 200, 220, 255));
        c.drawCircle(x, y, 16 * dp, line);
        Path p = new Path();
        p.moveTo(x, y - 13 * dp);
        p.lineTo(x + 5 * dp, y);
        p.lineTo(x - 5 * dp, y);
        p.close();
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(Color.argb(170, 200, 220, 255));
        c.drawPath(p, fill);
        label.setTextSize(12 * dp);
        label.setColor(Color.argb(170, 200, 220, 255));
        c.drawText("N", x - label.measureText("N") / 2, y + 30 * dp, label);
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
                if (Math.hypot(e.getX() - downX, e.getY() - downY) > 30 * density) return true;
                if (searching) {
                    if (onSearch == null || scale <= 0) return true;
                    targetX = minX + (e.getX() - offX) / scale;
                    targetZ = maxZ - (e.getY() - offY) / scale;
                    invalidate();
                    onSearch.search(targetX, targetZ);
                    return true;
                }
                final int row = nearest(e.getX(), e.getY());
                if (row >= 0 && onPick != null) onPick.pick(row);
                return true;
            default:
                return true;
        }
    }

    /** The listed destination nearest the tap (within 40 dp); where two share a spot, the one after the chosen one. */
    private int nearest(float x, float y) {
        int best = -1;
        double bestD = 40 * density;
        for (int i = 0; i < ids.length; ++i) {
            float[] p = where(ids[i]);
            if (p == null) continue;
            double d = Math.hypot(px(p[0]) - x, py(p[1]) - y);
            if (d < bestD - 0.5) {
                bestD = d;
                best = i;
            }
        }
        if (best < 0 || selected < 0 || selected >= ids.length) return best;
        // the chosen one is at the same spot: the next one there
        float[] b = where(ids[best]), s = where(ids[selected]);
        if (s == null || b[0] != s[0] || b[1] != s[1]) return best;
        for (int k = 1; k <= ids.length; ++k) {
            int i = (selected + k) % ids.length;
            float[] p = where(ids[i]);
            if (p != null && p[0] == s[0] && p[1] == s[1]) return i;
        }
        return best;
    }
}
