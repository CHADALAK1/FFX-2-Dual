package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * FFX's Sphere Grid, drawn live on the lower screen: every node in its place, coloured by what it holds, the ones the chosen
 * character has activated lit, and where everyone stands. Drag to move, pinch (or double tap) to zoom, tap a node for its name.
 *
 * Where the numbers come from (FFX US, found from RAM dumps with the game's grid open and closed, Kilika Woods):
 *  - the layout (node positions and the links between them, straight or arcs around a node) is only in memory while the game's
 *    own grid is open: 36-byte node records (+2 s16 x, +4 s16 y, +8 the node's first type, +14 a pointer to the first link) in a
 *    block of 1024, node 0 at (-1, -452) and node 1 at (-1, -400); 20-byte links (+0 node, +2 node, +4 the node an arc goes round,
 *    -1 for a straight line). It is read once, the first time that screen is open, and kept in sphere_grid.dat in the app's folder.
 *  - what each node holds and who activated it: two bytes per node from NODES (the type, the characters' bits: 1 Tidus ... 64
 *    Rikku), part of the save data and always in memory. Types: entry n of the game's node text table (0 Lv. 3 Lock, 1 Empty Node,
 *    2-5 Strength +1..+4, ... 42-77 skills and specials, 78-99 white magic, 100-118 black magic).
 *  - where each character stands: seven u16 node numbers at POSITIONS (Tidus first), right after the nodes.
 */
final class SphereGridView extends View {
    static final int NODES = 0x3184CC, POSITIONS = 0x3193CC, MAX_NODES = 1024, NODE_RECORD = 36, LINK_RECORD = 20;
    static final String FILE = "sphere_grid.dat";

    interface Listener {
        void onNodePicked(int node);
    }

    // the layout
    private short[] nodeX, nodeY;
    private short[] linkA, linkB, linkArc;
    private int count;
    // live
    private byte[] types = new byte[0], activated = new byte[0];
    private final int[] positions = new int[7];
    private int who = 0;  // whose activations are lit
    private int picked = -1;
    private Listener listener;

    // view: screen = world * scale + offset
    private float scale = 1.0f, offX, offY;
    private boolean placed;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            ring = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG), tag = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;

    static final int[] CHARACTER_COLOURS = {Color.rgb(250, 200, 70), Color.rgb(120, 200, 255), Color.rgb(230, 80, 80),
            Color.rgb(120, 140, 255), Color.rgb(255, 150, 60), Color.rgb(200, 120, 230), Color.rgb(110, 220, 120)};

    SphereGridView(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        ring.setStyle(Paint.Style.STROKE);
        label.setColor(Color.WHITE);
        label.setFakeBoldText(true);
        label.setTextAlign(Paint.Align.CENTER);
        tag.setFakeBoldText(true);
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
                offX -= dx;
                offY -= dy;
                invalidate();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                pick(e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                zoomAt(e.getX(), e.getY(), 1.8f);
                return true;
            }
        });
        setBackgroundColor(Color.rgb(9, 16, 36));
    }

    void setListener(Listener l) {
        listener = l;
    }

    boolean hasLayout() {
        return count > 0;
    }

    int picked() {
        return picked;
    }

    int type(int node) {
        return node >= 0 && node < types.length ? types[node] & 0xFF : -1;
    }

    int activatedBits(int node) {
        return node >= 0 && node < activated.length ? activated[node] & 0x7F : 0;
    }

    /** Whose activations are lit; the view moves to where that character stands. */
    void setWho(int w) {
        who = w;
        if (count > 0 && positions[w] < count) centreOn(positions[w]);
        invalidate();
    }

    void centreOn(int node) {
        if (getWidth() == 0 || node < 0 || node >= count) return;
        offX = getWidth() / 2f - nodeX[node] * scale;
        offY = getHeight() / 2f - nodeY[node] * scale;
        placed = true;
        invalidate();
    }

    // ---------------------------------------------------------------------------------------------------- the layout

    /** The layout kept from an earlier read, if any. */
    boolean loadLayout(File dir) {
        File f = new File(dir, FILE);
        if (!f.exists()) return false;
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            if (in.readInt() != 0x53474C31) return false;  // "SGL1"
            int n = in.readUnsignedShort(), links = in.readUnsignedShort();
            if (n == 0 || n > MAX_NODES || links > 4 * MAX_NODES) return false;
            short[] x = new short[n], y = new short[n], a = new short[links], b = new short[links], arc = new short[links];
            for (int i = 0; i < n; ++i) {
                x[i] = in.readShort();
                y[i] = in.readShort();
            }
            for (int i = 0; i < links; ++i) {
                a[i] = in.readShort();
                b[i] = in.readShort();
                arc[i] = in.readShort();
            }
            setLayout(x, y, a, b, arc, n);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Where the game's node records start (node 0's record), or -1. They stay in memory after the grid closes, so whether the grid is
     *  open is told by the menu state, not by this. */
    static int findNodeTable() {
        final byte[] node0 = {(byte) 0xFF, (byte) 0xFF, 0x3C, (byte) 0xFE, 0, 0};  // x -1, y -452
        int from = 0x100000;
        for (int tries = 0; tries < 8; ++tries) {
            int hit = DualActivity.nativeFind(node0, from, 0x2000000);
            if (hit < 0) return -1;
            from = hit + 1;
            byte[] t = DualActivity.nativePeekBytes(hit - 2, 3 * NODE_RECORD);
            if (t.length == 3 * NODE_RECORD && s16(t, NODE_RECORD + 2) == -1 && s16(t, NODE_RECORD + 4) == -400 && s16(t, 2 * NODE_RECORD + 4) == -504)
                return hit - 2;
        }
        return -1;
    }

    int nodeCount() {
        return count;
    }

    float nodeX(int n) {
        return nodeX[n];
    }

    float nodeY(int n) {
        return nodeY[n];
    }

    int linkCount() {
        return count == 0 ? 0 : linkA.length;
    }

    int linkA(int i) {
        return linkA[i];
    }

    int linkB(int i) {
        return linkB[i];
    }

    int linkArc(int i) {
        return linkArc[i];
    }

    int position(int who) {
        return positions[who];
    }

    /** Looks for the layout in memory (only there while the game's own grid is open); keeps it in dir when found. */
    boolean captureLayout(File dir) {
        final byte[] node0 = {(byte) 0xFF, (byte) 0xFF, 0x3C, (byte) 0xFE, 0, 0};  // x -1, y -452
        int from = 0x100000;
        for (int tries = 0; tries < 8; ++tries) {
            int hit = DualActivity.nativeFind(node0, from, 0x2000000);
            if (hit < 0) return false;
            from = hit + 1;
            final int base = hit - 2;
            byte[] t = peek(base, MAX_NODES * NODE_RECORD);
            if (t.length < MAX_NODES * NODE_RECORD || s16(t, NODE_RECORD + 2) != -1 || s16(t, NODE_RECORD + 4) != -400
                    || s16(t, 2 * NODE_RECORD + 4) != -504)
                continue;
            int n = 0;
            for (int i = 0; i < MAX_NODES; ++i) {
                int o = i * NODE_RECORD;
                if (s16(t, o + 2) != 0 || s16(t, o + 4) != 0 || (t[o + 8] & 0xFF) != 0) n = i + 1;
            }
            final int linksAt = (int) (u32(t, 14) & 0x1FFFFFF);
            byte[] l = peek(linksAt, 4 * MAX_NODES * LINK_RECORD);
            int links = 0;
            while ((links + 1) * LINK_RECORD <= l.length) {
                int o = links * LINK_RECORD, a = s16(l, o) & 0xFFFF, b = s16(l, o + 2) & 0xFFFF, arc = s16(l, o + 4);
                if (a >= n || b >= n || (a == 0 && b == 0) || arc >= n) break;
                ++links;
            }
            if (n < 100 || links < 100) continue;
            short[] x = new short[n], y = new short[n], la = new short[links], lb = new short[links], larc = new short[links];
            for (int i = 0; i < n; ++i) {
                x[i] = (short) s16(t, i * NODE_RECORD + 2);
                y[i] = (short) s16(t, i * NODE_RECORD + 4);
            }
            for (int i = 0; i < links; ++i) {
                la[i] = (short) s16(l, i * LINK_RECORD);
                lb[i] = (short) s16(l, i * LINK_RECORD + 2);
                larc[i] = (short) s16(l, i * LINK_RECORD + 4);
            }
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(new File(dir, FILE)))) {
                out.writeInt(0x53474C31);
                out.writeShort(n);
                out.writeShort(links);
                for (int i = 0; i < n; ++i) {
                    out.writeShort(x[i]);
                    out.writeShort(y[i]);
                }
                for (int i = 0; i < links; ++i) {
                    out.writeShort(la[i]);
                    out.writeShort(lb[i]);
                    out.writeShort(larc[i]);
                }
            } catch (IOException ignored) {
                // drawn this time anyway; read again next time
            }
            setLayout(x, y, la, lb, larc, n);
            return true;
        }
        return false;
    }

    private void setLayout(short[] x, short[] y, short[] a, short[] b, short[] arc, int n) {
        nodeX = x;
        nodeY = y;
        linkA = a;
        linkB = b;
        linkArc = arc;
        count = n;
        placed = false;
        invalidate();
    }

    /** What every node holds, who activated it, where everyone stands: from the save data. */
    void refreshLive() {
        if (count == 0) return;
        byte[] raw = DualActivity.nativePeekBytes(NODES, 2 * count);
        byte[] p = DualActivity.nativePeekBytes(POSITIONS, 14);
        if (raw.length < 2 * count || p.length < 14) return;
        byte[] t = new byte[count], act = new byte[count];
        boolean changed = types.length != count;
        for (int i = 0; i < count; ++i) {
            t[i] = raw[2 * i];
            act[i] = raw[2 * i + 1];
            if (!changed && (t[i] != types[i] || act[i] != activated[i])) changed = true;
        }
        for (int k = 0; k < 7; ++k) {
            int v = (p[2 * k] & 0xFF) | (p[2 * k + 1] & 0xFF) << 8;
            if (v != positions[k]) changed = true;
            positions[k] = v;
        }
        types = t;
        activated = act;
        if (changed) invalidate();
    }

    // ---------------------------------------------------------------------------------------------------- drawing

    /** A node's colour by what it holds (the stat or the kind of ability). */
    static int colour(int t) {
        if (t == 0 || (t >= 39 && t <= 41)) return Color.rgb(110, 110, 120);  // locks
        if (t == 1) return Color.rgb(44, 54, 84);                            // empty
        if (t <= 5) return Color.rgb(225, 85, 80);                           // strength
        if (t <= 9) return Color.rgb(235, 160, 60);                          // defense
        if (t <= 13) return Color.rgb(90, 125, 245);                         // magic
        if (t <= 17) return Color.rgb(80, 200, 225);                         // magic defense
        if (t <= 21) return Color.rgb(95, 205, 95);                          // agility
        if (t <= 25) return Color.rgb(235, 220, 80);                         // luck
        if (t <= 29) return Color.rgb(190, 190, 200);                        // evasion
        if (t <= 33) return Color.rgb(160, 160, 175);                        // accuracy
        if (t <= 35) return Color.rgb(120, 235, 150);                        // HP
        if (t <= 38) return Color.rgb(185, 125, 245);                        // MP
        if (t <= 77) return Color.rgb(245, 225, 170);                        // skills and specials
        if (t <= 99) return Color.rgb(250, 250, 250);                        // white magic
        return Color.rgb(205, 150, 255);                                     // black magic
    }

    static String lockLevel(int t) {
        return t == 0 ? "3" : t == 39 ? "1" : t == 40 ? "2" : t == 41 ? "4" : null;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (!placed && count > 0) centreOn(positions[who] < count ? positions[who] : 0);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (count == 0) return;
        if (!placed) centreOn(positions[who] < count ? positions[who] : 0);
        final float r = 13f * scale;
        // links
        line.setColor(Color.rgb(96, 118, 170));
        line.setStrokeWidth(Math.max(1.5f, 4f * scale));
        for (int i = 0; i < linkA.length; ++i) {
            int a = linkA[i], b = linkB[i], arc = linkArc[i];
            float x1 = sx(nodeX[a]), y1 = sy(nodeY[a]), x2 = sx(nodeX[b]), y2 = sy(nodeY[b]);
            boolean lit = (activatedBits(a) & activatedBits(b) & (1 << who)) != 0;
            line.setColor(lit ? Color.rgb(240, 205, 110) : Color.rgb(96, 118, 170));
            if (arc < 0 || arc >= count) {
                c.drawLine(x1, y1, x2, y2, line);
                continue;
            }
            float ox = sx(nodeX[arc]), oy = sy(nodeY[arc]);
            double a1 = Math.atan2(y1 - oy, x1 - ox), a2 = Math.atan2(y2 - oy, x2 - ox);
            double sweep = a2 - a1;
            while (sweep > Math.PI) sweep -= 2 * Math.PI;
            while (sweep < -Math.PI) sweep += 2 * Math.PI;
            float rad = (float) Math.hypot(x1 - ox, y1 - oy);
            oval.set(ox - rad, oy - rad, ox + rad, oy + rad);
            path.reset();
            path.arcTo(oval, (float) Math.toDegrees(a1), (float) Math.toDegrees(sweep), true);
            c.drawPath(path, line);
        }
        // nodes
        label.setTextSize(Math.max(10f, 15f * scale));
        ring.setStrokeWidth(Math.max(2f, 4f * scale));
        final int bit = 1 << who;
        for (int i = 0; i < count; ++i) {
            float x = sx(nodeX[i]), y = sy(nodeY[i]);
            if (x < -r || y < -r || x > getWidth() + r || y > getHeight() + r) continue;
            int t = type(i);
            boolean on = (activatedBits(i) & bit) != 0;
            int col = colour(t);
            fill.setColor(on ? col : dim(col));
            c.drawCircle(x, y, r, fill);
            if (on) {
                ring.setColor(Color.rgb(255, 215, 90));
                c.drawCircle(x, y, r + ring.getStrokeWidth() / 2, ring);
            }
            String lv = lockLevel(t);
            if (lv != null && scale > 0.35f) c.drawText(lv, x, y + label.getTextSize() * 0.35f, label);
            if (i == picked) {
                ring.setColor(Color.WHITE);
                c.drawCircle(x, y, r * 1.6f, ring);
            }
        }
        // where everyone stands: a tag beside their node, the chosen one last (on top)
        tag.setTextSize(Math.max(18f, 20f * Math.min(1.4f, scale * 1.6f)));
        for (int pass = 0; pass < 2; ++pass)
            for (int k = 0; k < 7; ++k) {
                if ((k == who) != (pass == 1) || positions[k] >= count || !FfxMenu.joined(k)) continue;
                int node = positions[k];
                float x = sx(nodeX[node]) + r + 4, y = sy(nodeY[node]) - r - 4;
                String name = FfxMenu.NAMES[k];
                float w = tag.measureText(name) + 16, h = tag.getTextSize() + 10;
                fill.setColor(k == who ? CHARACTER_COLOURS[k] : Color.argb(220, 30, 36, 60));
                oval.set(x, y - h, x + w, y);
                c.drawRoundRect(oval, 8, 8, fill);
                tag.setColor(k == who ? Color.rgb(20, 20, 30) : CHARACTER_COLOURS[k]);
                c.drawText(name, x + 8, y - 8, tag);
            }
    }

    private static int dim(int col) {
        return Color.rgb(Color.red(col) * 2 / 5 + 12, Color.green(col) * 2 / 5 + 14, Color.blue(col) * 2 / 5 + 26);
    }

    private float sx(float x) {
        return x * scale + offX;
    }

    private float sy(float y) {
        return y * scale + offY;
    }

    private void zoomAt(float fx, float fy, float factor) {
        float next = Math.max(0.15f, Math.min(3f, scale * factor));
        factor = next / scale;
        offX = fx - (fx - offX) * factor;
        offY = fy - (fy - offY) * factor;
        scale = next;
        invalidate();
    }

    private void pick(float x, float y) {
        int best = -1;
        float bestD = (26f * Math.max(scale, 0.5f)) * (26f * Math.max(scale, 0.5f));
        for (int i = 0; i < count; ++i) {
            float dx = sx(nodeX[i]) - x, dy = sy(nodeY[i]) - y, d = dx * dx + dy * dy;
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        picked = best;
        invalidate();
        if (listener != null) listener.onNodePicked(best);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        boolean a = pinch.onTouchEvent(e);
        boolean b = gestures.onTouchEvent(e);
        return a || b || super.onTouchEvent(e);
    }

    /** count bytes from addr; the native read gives at most 4096 at a time. Shorter when memory ends. */
    private static byte[] peek(int addr, int count) {
        byte[] out = new byte[count];
        int got = 0;
        while (got < count) {
            byte[] part = DualActivity.nativePeekBytes(addr + got, Math.min(4096, count - got));
            if (part.length == 0) break;
            System.arraycopy(part, 0, out, got, part.length);
            got += part.length;
        }
        return got == count ? out : java.util.Arrays.copyOf(out, got);
    }

    private static int s16(byte[] b, int o) {
        return (short) ((b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int o) {
        return (b[o] & 0xFFL) | (b[o + 1] & 0xFFL) << 8 | (b[o + 2] & 0xFFL) << 16 | (b[o + 3] & 0xFFL) << 24;
    }
}
