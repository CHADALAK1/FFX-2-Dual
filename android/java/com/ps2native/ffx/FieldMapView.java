package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * The field from above, drawn live on the lower screen: the floor the game lets the party walk on (the walkmesh its corner minimap
 * draws), its edges, the save spheres, and the party leader with the way they face. North is up, as on the minimap. A new area
 * shows whole; drag to move, pinch or double tap to zoom. With follow on, the map keeps the leader in the middle.
 *
 * The game's memory (found 2026-12-05 from RAM dumps in the Tower of the Dead and Kilika Woods, and the code that sets the walkmesh
 * up, 0x120D18):
 *  - MESH, a pointer to the area's walkmesh (0 when there is none). Its header: +0 its own address, +4 u16 0x1203, +6 u16 groups,
 *    +0xA u16 vertices, +0xC float scale, +0x18 the vertices, +0x1C the groups (16 bytes each, +8 s16 triangles, +0xC where they
 *    start). The game walks on the first group only.
 *  - a vertex: s16 x, y, z and a pad. Mesh units are world units times scale / 10 (the game converts an actor's position so,
 *    0x121D98, and the actors' triangles agree in both areas).
 *  - a triangle: 16 bytes, three vertex numbers, then three neighbours (neighbour j across the edge from vertex j to vertex j + 1;
 *    -1 where the floor ends), then two flag words. BLOCKED in the first marks strips the player can't walk on: an exit's
 *    trigger, a path that is shut.
 *  - LEADER_POS: where the party leader stands (float x, y, z).
 *  - the field's actors: ACTORS holds the table's address and the number of entries, ACTOR_SIZE bytes each: +0 u16 the model
 *    (SAVE_SPHERE for a save sphere), +2 in use, +0x10 the position, +0x164 the facing in radians (the direction is cos, sin along
 *    x, z), +0x82E the triangle stood on (-1: off the floor, as hidden party members are). The leader is the actor at LEADER_POS.
 */
final class FieldMapView extends View {
    interface Listener {
        void followChanged(boolean on);
    }

    static final int MESH = 0x564934, LEADER_POS = 0x571460, ACTORS = 0x2FD6E4, ACTOR_SIZE = 0x840;
    static final int A_MODEL = 0x0, A_USED = 0x2, A_POS = 0x10, A_FACING = 0x164, A_TRI = 0x82E;
    static final int MESH_MARK = 0x1203, BLOCKED = 0x8000, SAVE_SPHERE = 0x5001;
    private static final int RAM = 0x2000000, MAX_VERTS = 20000, MAX_TRIS = 30000, MAX_ACTORS = 96;

    // the area drawn: its header (address and first 16 bytes, to see it change) and its floor in world units
    private int header;
    private byte[] headerBytes;
    private boolean have;
    private float[] vx = new float[0], vz = new float[0];
    private int[] walk = new int[0], shut = new int[0];  // triangles, three vertex numbers each
    private int[] edge = new int[0];                     // the floor's edges, two vertex numbers each
    private float minX, maxX, minZ, maxZ;

    // the leader and the save spheres
    private boolean leaderSeen, facingSeen;
    private float leaderX, leaderZ, facing;
    private int leaderActor = -1, ticks;
    private float[] saves = new float[0];  // x, z pairs

    // the view: world to pixels is (x * scale + offX, -z * scale + offY)
    private float scale = 1f, offX, offY, fitScale = 1f;
    private boolean follow, fitPending = true;
    private Listener listener;

    private final float dp;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF frame = new RectF();
    private Shader ground;
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;

    FieldMapView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        label.setTextAlign(Paint.Align.CENTER);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoomAt(d.getFocusX(), d.getFocusY(), d.getScaleFactor());
                return true;
            }
        });
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (!have) return false;
                offX -= dx;
                offY -= dy;
                setFollow(false);
                invalidate();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                // a tap on the leader follows them
                if (have && leaderSeen && Math.hypot(e.getX() - sx(leaderX), e.getY() - sy(leaderZ)) < 40 * dp) setFollow(true);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                zoomAt(e.getX(), e.getY(), 1.8f);
                return true;
            }
        });
    }

    void setListener(Listener l) {
        listener = l;
    }

    boolean hasMap() {
        return have;
    }

    boolean following() {
        return follow;
    }

    void setFollow(boolean on) {
        if (on == follow) return;
        follow = on;
        if (on && have && fitScale > 0 && scale < fitScale * 2.5f) scale = fitScale * 2.5f;  // close enough to see around them
        invalidate();
        if (listener != null) listener.followChanged(on);
    }

    /** The whole area in the view (follow goes off). */
    void showWhole() {
        setFollow(false);
        fitPending = true;
        invalidate();
    }

    /** Reads the game's memory again (each refresh while the page is up): the floor when the area changes, the leader, the save spheres. */
    void refresh() {
        ++ticks;
        final int h = peek1(MESH, 4) & 0x1FFFFFFF;
        final byte[] hb = h != 0 && h < RAM - 32 ? peek(h, 16) : null;
        if (hb == null || hb.length < 16) {
            if (have || header != 0) clear();
            return;
        }
        if (!have || h != header || !java.util.Arrays.equals(hb, headerBytes)) {
            header = h;
            headerBytes = hb;
            have = load(h);
            if (!have) {
                clear();
                header = h;
                headerBytes = hb;  // not tried again until it changes
                return;
            }
            leaderActor = -1;
            fitPending = true;
            setFollow(false);
        }
        if (!have) return;
        // the leader
        final byte[] p = peek(LEADER_POS, 12);
        if (p.length == 12) {
            final float x = f32(p, 0), z = f32(p, 8);
            if (Float.isFinite(x) && Float.isFinite(z) && Math.abs(x) < 1e5f && Math.abs(z) < 1e5f) {
                leaderSeen = true;
                leaderX = x;
                leaderZ = z;
            }
        }
        // the actors: all of them each second (the save spheres, and which one is the leader), the leader's facing every time
        if (leaderActor < 0 || ticks % 10 == 0) readActors();
        if (leaderActor >= 0) {
            final int base = peek1(ACTORS, 4) & 0x1FFFFFFF;
            final int e = base + leaderActor * ACTOR_SIZE;
            final int[] v = peekMany(new int[]{e + A_POS, e + A_POS + 8, e + A_FACING}, new int[]{4, 4, 4});
            final float ax = Float.intBitsToFloat(v[0]), az = Float.intBitsToFloat(v[1]), f = Float.intBitsToFloat(v[2]);
            if (Math.abs(ax - leaderX) < 1f && Math.abs(az - leaderZ) < 1f && Float.isFinite(f) && Math.abs(f) < 50f) {
                facing = f;
                facingSeen = true;
            } else {
                leaderActor = -1;
                facingSeen = false;
            }
        }
        invalidate();
    }

    private void clear() {
        have = false;
        header = 0;
        headerBytes = null;
        leaderActor = -1;
        leaderSeen = facingSeen = false;
        saves = new float[0];
        invalidate();
    }

    /** The walkmesh at h, checked (its own address, its mark, counts and pointers in memory, every vertex number in range). */
    private boolean load(int h) {
        final byte[] hd = peek(h, 32);
        if (hd.length < 32 || (u32(hd, 0) & 0x1FFFFFFF) != h || u16(hd, 4) != MESH_MARK) return false;
        final int groups = u16(hd, 6), nv = u16(hd, 10);
        final float sc = f32(hd, 12);
        final int vp = u32(hd, 24) & 0x1FFFFFFF, gp = u32(hd, 28) & 0x1FFFFFFF;
        if (groups < 1 || nv < 3 || nv > MAX_VERTS || !(sc > 0.01f && sc < 1e6f) || !inRam(vp, nv * 8) || !inRam(gp, 16)) return false;
        final byte[] g = peek(gp, 16);
        if (g.length < 16) return false;
        final int nt = s16(g, 8), tp = u32(g, 12) & 0x1FFFFFFF;
        if (nt < 1 || nt > MAX_TRIS || !inRam(tp, nt * 16)) return false;
        final byte[] v = peek(vp, nv * 8), t = peek(tp, nt * 16);
        if (v.length < nv * 8 || t.length < nt * 16) return false;
        final float k = 10f / sc;
        final float[] xs = new float[nv], zs = new float[nv];
        for (int i = 0; i < nv; ++i) {
            xs[i] = s16(v, i * 8) * k;
            zs[i] = s16(v, i * 8 + 4) * k;
        }
        int nWalk = 0, nShut = 0, nEdge = 0;
        final int[] w = new int[nt * 3], s = new int[nt * 3], ed = new int[nt * 6];
        float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, z0 = Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        for (int i = 0; i < nt; ++i) {
            final int o = i * 16, a = s16(t, o), b = s16(t, o + 2), c = s16(t, o + 4);
            if (a < 0 || b < 0 || c < 0 || a >= nv || b >= nv || c >= nv) return false;
            final boolean blocked = (u16(t, o + 12) & BLOCKED) != 0;
            final int[] dst = blocked ? s : w;
            final int at = blocked ? nShut++ * 3 : nWalk++ * 3;
            dst[at] = a;
            dst[at + 1] = b;
            dst[at + 2] = c;
            final int[] corner = {a, b, c};
            for (int j = 0; j < 3; ++j) {
                final int n = s16(t, o + 6 + j * 2);
                if (n < 0 || n >= nt) {
                    ed[nEdge * 2] = corner[j];
                    ed[nEdge * 2 + 1] = corner[(j + 1) % 3];
                    ++nEdge;
                }
                x0 = Math.min(x0, xs[corner[j]]);
                x1 = Math.max(x1, xs[corner[j]]);
                z0 = Math.min(z0, zs[corner[j]]);
                z1 = Math.max(z1, zs[corner[j]]);
            }
        }
        vx = xs;
        vz = zs;
        walk = java.util.Arrays.copyOf(w, nWalk * 3);
        shut = java.util.Arrays.copyOf(s, nShut * 3);
        edge = java.util.Arrays.copyOf(ed, nEdge * 2);
        minX = x0;
        maxX = x1;
        minZ = z0;
        maxZ = z1;
        return true;
    }

    private void readActors() {
        final int[] head = peekMany(new int[]{ACTORS, ACTORS + 4}, new int[]{4, 4});
        final int base = head[0] & 0x1FFFFFFF, count = head[1];
        if (base == 0 || count <= 0 || count > MAX_ACTORS || !inRam(base, count * ACTOR_SIZE)) {
            saves = new float[0];
            leaderActor = -1;
            return;
        }
        final int[] addrs = new int[count * 5], sizes = new int[count * 5];
        for (int i = 0; i < count; ++i) {
            final int e = base + i * ACTOR_SIZE, o = i * 5;
            addrs[o] = e + A_MODEL;
            sizes[o] = 2;
            addrs[o + 1] = e + A_USED;
            sizes[o + 1] = 1;
            addrs[o + 2] = e + A_POS;
            sizes[o + 2] = 4;
            addrs[o + 3] = e + A_POS + 8;
            sizes[o + 3] = 4;
            addrs[o + 4] = e + A_TRI;
            sizes[o + 4] = 2;
        }
        final int[] v = peekMany(addrs, sizes);
        float[] found = new float[count * 2];
        int n = 0, best = -1;
        float bestD = 1f;
        for (int i = 0; i < count; ++i) {
            final int o = i * 5;
            if (v[o + 1] == 0) continue;
            final float x = Float.intBitsToFloat(v[o + 2]), z = Float.intBitsToFloat(v[o + 3]);
            if (!Float.isFinite(x) || !Float.isFinite(z)) continue;
            final boolean onFloor = (short) v[o + 4] >= 0;
            if (v[o] == SAVE_SPHERE && onFloor) {
                found[n * 2] = x;
                found[n * 2 + 1] = z;
                ++n;
            }
            final float d = Math.abs(x - leaderX) + Math.abs(z - leaderZ);
            if (leaderSeen && d < bestD) {
                bestD = d;
                best = i;
            }
        }
        saves = java.util.Arrays.copyOf(found, n * 2);
        leaderActor = best;
    }

    // ------------------------------------------------------------------------------------------------ drawing

    private float sx(float x) {
        return x * scale + offX;
    }

    private float sy(float z) {
        return -z * scale + offY;
    }

    private void fit(int w, int h) {
        final float m = 24 * dp, spanX = Math.max(maxX - minX, 1f), spanZ = Math.max(maxZ - minZ, 1f);
        fitScale = Math.max(1e-4f, Math.min((w - 2 * m) / spanX, (h - 2 * m) / spanZ));
        scale = fitScale;
        offX = w / 2f - (minX + maxX) / 2f * scale;
        offY = h / 2f + (minZ + maxZ) / 2f * scale;
        fitPending = false;
    }

    private void zoomAt(float fx, float fy, float factor) {
        if (!have) return;
        final float next = Math.max(fitScale * 0.5f, Math.min(fitScale * 24f, scale * factor));
        if (follow) {
            scale = next;  // the leader stays in the middle
        } else {
            factor = next / scale;
            offX = fx - (fx - offX) * factor;
            offY = fy - (fy - offY) * factor;
            scale = next;
        }
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        fitPending = true;
        ground = null;
    }

    @Override
    protected void onDraw(Canvas c) {
        final int w = getWidth(), h = getHeight();
        // the ground: deep blue, lighter toward the middle
        fill.setStyle(Paint.Style.FILL);
        if (ground == null) ground = new RadialGradient(w * 0.5f, h * 0.45f, Math.max(w, h) * 0.75f, Color.rgb(22, 30, 64),
                Color.rgb(6, 8, 22), Shader.TileMode.CLAMP);
        fill.setShader(ground);
        frame.set(0, 0, w, h);
        c.drawRoundRect(frame, 14 * dp, 14 * dp, fill);
        fill.setShader(null);
        if (!have) {
            label.setColor(FfxMenu.TEXT);
            label.setTextSize(20 * dp);
            c.drawText("No map here", w / 2f, h / 2f - 8 * dp, label);
            label.setColor(FfxMenu.DIM);
            label.setTextSize(14 * dp);
            c.drawText("The map is of the field, where the party walks.", w / 2f, h / 2f + 22 * dp, label);
            return;
        }
        if (fitPending) fit(w, h);
        if (follow && leaderSeen) {
            offX = w / 2f - leaderX * scale;
            offY = h / 2f + leaderZ * scale;
        }
        c.save();
        c.clipRect(0, 0, w, h);
        drawGrid(c, w, h);

        // the floor: what the party can walk on, then the strips they can't, then its edges
        fill.setColor(Color.rgb(46, 74, 156));
        c.drawPath(triangles(walk), fill);
        fill.setColor(Color.rgb(64, 52, 92));
        c.drawPath(triangles(shut), fill);
        path.rewind();
        for (int i = 0; i + 1 < edge.length; i += 2) {
            path.moveTo(sx(vx[edge[i]]), sy(vz[edge[i]]));
            path.lineTo(sx(vx[edge[i + 1]]), sy(vz[edge[i + 1]]));
        }
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(Math.max(1.6f, Math.min(1.5f * dp, scale * 2.5f)));  // thinner on a big area seen whole
        line.setColor(Color.rgb(160, 196, 255));
        c.drawPath(path, line);

        // the save spheres: a white diamond in a pale ring
        final float r = 5.5f * dp;
        for (int i = 0; i + 1 < saves.length; i += 2) {
            final float x = sx(saves[i]), y = sy(saves[i + 1]);
            line.setStrokeWidth(1.4f * dp);
            line.setColor(Color.argb(150, 170, 220, 255));
            c.drawCircle(x, y, r * 1.6f, line);
            path.rewind();
            path.moveTo(x, y - r);
            path.lineTo(x + r, y);
            path.lineTo(x, y + r);
            path.lineTo(x - r, y);
            path.close();
            fill.setColor(Color.WHITE);
            c.drawPath(path, fill);
        }

        // the leader: a gold arrow the way they face (a gold dot when the facing isn't known), with a ring round it
        if (leaderSeen) {
            final float x = sx(leaderX), y = sy(leaderZ), a = 8f * dp;
            line.setStrokeWidth(1.6f * dp);
            line.setColor(Color.argb(170, 240, 200, 96));
            c.drawCircle(x, y, a * 1.45f, line);
            fill.setColor(FfxMenu.GOLD);
            if (facingSeen) {
                final float dx = (float) Math.cos(facing), dy = (float) -Math.sin(facing);  // screen y is -z
                final float nx = -dy, ny = dx;
                path.rewind();
                path.moveTo(x + dx * a, y + dy * a);
                path.lineTo(x - dx * a * 0.7f + nx * a * 0.72f, y - dy * a * 0.7f + ny * a * 0.72f);
                path.lineTo(x - dx * a * 0.35f, y - dy * a * 0.35f);
                path.lineTo(x - dx * a * 0.7f - nx * a * 0.72f, y - dy * a * 0.7f - ny * a * 0.72f);
                path.close();
                c.drawPath(path, fill);
                line.setColor(Color.rgb(60, 40, 0));
                line.setStrokeWidth(1f * dp);
                c.drawPath(path, line);
            } else {
                c.drawCircle(x, y, a * 0.55f, fill);
            }
        }
        c.restore();
        drawNorth(c, w - 26 * dp, 30 * dp);
    }

    private Path triangles(int[] t) {
        path.rewind();
        for (int i = 0; i + 2 < t.length; i += 3) {
            path.moveTo(sx(vx[t[i]]), sy(vz[t[i]]));
            path.lineTo(sx(vx[t[i + 1]]), sy(vz[t[i + 1]]));
            path.lineTo(sx(vx[t[i + 2]]), sy(vz[t[i + 2]]));
            path.close();
        }
        return path;
    }

    /** A faint grid of world units, at a step that keeps its lines apart on the screen. */
    private void drawGrid(Canvas c, int w, int h) {
        float step = 10f;
        for (float s : new float[]{10f, 25f, 50f, 100f, 250f, 500f, 1000f}) {
            step = s;
            if (s * scale >= 26 * dp) break;
        }
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1f);
        line.setColor(Color.argb(30, 170, 200, 255));
        final float x0 = (0 - offX) / scale, x1 = (w - offX) / scale, z1 = (offY - 0) / scale, z0 = (offY - h) / scale;
        for (float g = (float) Math.ceil(x0 / step) * step; g <= x1; g += step) c.drawLine(sx(g), 0, sx(g), h, line);
        for (float g = (float) Math.ceil(z0 / step) * step; g <= z1; g += step) c.drawLine(0, sy(g), w, sy(g), line);
    }

    private void drawNorth(Canvas c, float x, float y) {
        final float s = 9f * dp;
        path.rewind();
        path.moveTo(x, y - s * 1.5f);
        path.lineTo(x + s * 0.8f, y + s * 0.6f);
        path.lineTo(x, y + s * 0.1f);
        path.lineTo(x - s * 0.8f, y + s * 0.6f);
        path.close();
        fill.setColor(Color.argb(200, 238, 242, 252));
        c.drawPath(path, fill);
        label.setColor(FfxMenu.DIM);
        label.setTextSize(12 * dp);
        c.drawText("N", x, y + s * 2.4f, label);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        final boolean a = pinch.onTouchEvent(e);
        final boolean b = gestures.onTouchEvent(e);
        return a || b || super.onTouchEvent(e);
    }

    // ------------------------------------------------------------------------------------------------ the game's memory

    private static boolean inRam(int addr, int bytes) {
        return addr > 0 && bytes >= 0 && addr + (long) bytes <= RAM;
    }

    private static int peek1(int addr, int size) {
        return peekMany(new int[]{addr}, new int[]{size})[0];
    }

    private static int[] peekMany(int[] addrs, int[] sizes) {
        final int[] out = new int[addrs.length];
        DualActivity.nativePeek(addrs, sizes, out);
        return out;
    }

    /** count bytes from addr; the native read gives at most 4096 at a time. Shorter when memory ends. */
    private static byte[] peek(int addr, int count) {
        final byte[] out = new byte[count];
        int got = 0;
        while (got < count) {
            final byte[] part = DualActivity.nativePeekBytes(addr + got, Math.min(4096, count - got));
            if (part.length == 0) break;
            System.arraycopy(part, 0, out, got, part.length);
            got += part.length;
        }
        return got == count ? out : java.util.Arrays.copyOf(out, got);
    }

    private static int s16(byte[] b, int o) {
        return (short) ((b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8);
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8;
    }

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }

    private static float f32(byte[] b, int o) {
        return Float.intBitsToFloat(u32(b, o));
    }
}
