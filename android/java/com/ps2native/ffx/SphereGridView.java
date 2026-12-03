package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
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
import java.util.ArrayList;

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
    private float scale = 1.5f, offX, offY;
    private boolean placed;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            ring = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG), tag = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;

    static final int[] CHARACTER_COLOURS = {Color.rgb(250, 200, 70), Color.rgb(120, 200, 255), Color.rgb(230, 80, 80),
            Color.rgb(120, 140, 255), Color.rgb(255, 150, 60), Color.rgb(200, 120, 230), Color.rgb(110, 220, 120)};

    // the game's art copied from its own grid (GridArt), and what is moving on the map
    private GridArt art;
    private int artVersion = -1;
    private boolean[] covered = new boolean[0];
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect tileSrc = new Rect();
    private final RectF dst = new RectF();
    private Bitmap[] roundPortraits = new Bitmap[7];
    private static final int MOVE_MS = 900;
    private static final int ACTIVATED = Color.rgb(176, 112, 238);
    /** A flash on a node: activated (purple), changed (gold) or cleared (pale). */
    private static final class Effect {
        final int node, colour, ms;
        final long start;
        final boolean big;

        Effect(int node, int colour, long start, boolean big) {
            this.node = node;
            this.colour = colour;
            this.start = start;
            this.big = big;
            ms = big ? 1900 : 1100;
        }
    }
    private byte[] travelled = new byte[0];  // per link, the characters who have been along it (the save's link bytes)
    private Bitmap halo;                     // the activated nodes' soft light, drawn once
    private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG), fx = new Paint(Paint.ANTI_ALIAS_FLAG);
    private byte[] baseTypes;  // what the full-grid picture shows (GridArt.baseTypes)
    // the camera gliding to where a character went
    private float panFromX, panFromY, panToX, panToY;
    private final float[] walkPoint = new float[3];
    private long panStart = -1;
    private static final int PAN_MS = 800;
    private final ArrayList<Effect> effects = new ArrayList<>();
    private final int[] moveFrom = {-1, -1, -1, -1, -1, -1, -1};
    private final long[] moveStart = new long[7];
    // a walk along the links (Move here): the way as points in grid units (arcs as several), where each node's part starts, the nodes
    private final float[][] walkX = new float[7][], walkY = new float[7][];
    private final int[][] walkPart = new int[7][], walkNodes = new int[7][];
    private final long[] walkStart = new long[7];
    private final int[] walkStepMs = new int[7], walkLastStep = new int[7];
    private int follow = -1;  // the character the camera keeps in the middle while they walk
    // the way "Move here" would take to the tapped node, shown before it is chosen: dashes flowing along the links
    private int[] previewWay;
    private int previewWho = -1;

    /** Show the way character k would walk (null: none). */
    void preview(int k, int[] way) {
        previewWho = way == null || way.length < 2 || k < 0 || k > 6 ? -1 : k;
        previewWay = previewWho < 0 ? null : way.clone();
        invalidate();
    }

    /** The link between nodes u and v (either way round), or -1. */
    private int linkBetween(int u, int v) {
        for (int i = 0; i < linkA.length; ++i)
            if ((linkA[i] == u && linkB[i] == v) || (linkA[i] == v && linkB[i] == u)) return i;
        return -1;
    }

    /** Adds the link from u to v to p, in screen space and in that direction, cut back by `rim` at both ends. */
    private void addWay(Path p, int u, int v, float rim) {
        int i = linkBetween(u, v), arc = i < 0 ? -1 : linkArc[i];
        float x1 = sx(nodeX[u]), y1 = sy(nodeY[u]), x2 = sx(nodeX[v]), y2 = sy(nodeY[v]);
        if (arc < 0 || arc >= count) {
            float dx = x2 - x1, dy = y2 - y1, len = (float) Math.hypot(dx, dy);
            if (len <= 2 * rim) return;
            float ux = dx / len * rim, uy = dy / len * rim;
            p.moveTo(x1 + ux, y1 + uy);
            p.lineTo(x2 - ux, y2 - uy);
            return;
        }
        float ox = sx(nodeX[arc]), oy = sy(nodeY[arc]);
        double a1 = Math.atan2(y1 - oy, x1 - ox), a2 = Math.atan2(y2 - oy, x2 - ox), sweep = a2 - a1;
        while (sweep > Math.PI) sweep -= 2 * Math.PI;
        while (sweep < -Math.PI) sweep += 2 * Math.PI;
        float rad = (float) Math.hypot(x1 - ox, y1 - oy);
        if (rad < 1) return;
        double cut = rim / rad * Math.signum(sweep);
        if (Math.abs(sweep) <= 2 * Math.abs(cut)) return;
        oval.set(ox - rad, oy - rad, ox + rad, oy + rad);
        p.arcTo(oval, (float) Math.toDegrees(a1 + cut), (float) Math.toDegrees(sweep - 2 * cut), true);
    }

    /** The previewed way: a dark bed, then dashes in the character's colour flowing towards the end, and a ring on each node passed. */
    private void drawPreview(Canvas c, long now) {
        final int col = CHARACTER_COLOURS[previewWho], cr = Color.red(col), cg = Color.green(col), cb = Color.blue(col);
        final float r = GridArt.ICON_RADIUS * scale;
        path.reset();
        for (int s = 1; s < previewWay.length; ++s) addWay(path, previewWay[s - 1], previewWay[s], r * 0.8f);
        final float dash = Math.max(9f, 13f * scale), gap = Math.max(6f, 9f * scale), period = dash + gap;
        final float phase = period - (now * 0.06f * Math.max(1f, scale)) % period;  // the pattern moves forward along each link
        line.setPathEffect(null);
        line.setColor(Color.argb(150, 0, 0, 0));
        line.setStrokeWidth(Math.max(6f, 7.5f * scale));
        c.drawPath(path, line);
        line.setPathEffect(new DashPathEffect(new float[]{dash, gap}, phase));
        line.setColor(Color.argb(245, cr, cg, cb));
        line.setStrokeWidth(Math.max(3.5f, 4.4f * scale));
        c.drawPath(path, line);
        line.setColor(Color.argb(225, 255, 255, 255));
        line.setStrokeWidth(Math.max(1.2f, 1.5f * scale));
        c.drawPath(path, line);
        line.setPathEffect(null);
        // the nodes on the way, one after another lighting up a little as the dashes pass
        final float beat = (now % 1200) / 1200f;
        for (int s = 1; s < previewWay.length - 1; ++s) {
            int n = previewWay[s];
            float x = sx(nodeX[n]), y = sy(nodeY[n]);
            float wave = (float) Math.max(0, Math.cos((beat - s / (float) previewWay.length) * 2 * Math.PI));
            line.setColor(Color.argb((int) (120 + 110 * wave), cr, cg, cb));
            line.setStrokeWidth(Math.max(2f, 2.4f * scale));
            c.drawCircle(x, y, r * (0.86f + 0.08f * wave), line);
        }
    }

    /** How long one step from node to node takes on the map, for a walk of `steps` (the whole walk at most about 2.4 s). */
    static int stepMs(int steps) {
        return Math.max(110, Math.min(260, 2400 / Math.max(1, steps)));
    }

    /**
     * Character `k` walks `way` (nodes, from where they stand to where they go) along the links, the camera with them: call before
     * the save data shows them at the end (refreshLive then leaves the walk to this instead of a straight slide).
     */
    void walk(int k, int[] way) {
        if (way == null || way.length < 2 || k < 0 || k > 6 || count == 0) return;
        java.util.ArrayList<float[]> pts = new java.util.ArrayList<>();
        int[] part = new int[way.length];
        pts.add(new float[]{nodeX[way[0]], nodeY[way[0]]});
        for (int s = 1; s < way.length; ++s) {
            part[s - 1] = pts.size() - 1;
            int u = way[s - 1], v = way[s], link = linkBetween(u, v), arc = link < 0 ? -1 : linkArc[link];
            if (arc < 0 || arc >= count) {
                pts.add(new float[]{nodeX[v], nodeY[v]});
                continue;
            }
            // round the node the arc goes round, from u to v the short way
            double ox = nodeX[arc], oy = nodeY[arc];
            double a1 = Math.atan2(nodeY[u] - oy, nodeX[u] - ox), a2 = Math.atan2(nodeY[v] - oy, nodeX[v] - ox), sweep = a2 - a1;
            while (sweep > Math.PI) sweep -= 2 * Math.PI;
            while (sweep < -Math.PI) sweep += 2 * Math.PI;
            double r1 = Math.hypot(nodeX[u] - ox, nodeY[u] - oy), r2 = Math.hypot(nodeX[v] - ox, nodeY[v] - oy);
            for (int j = 1; j <= 12; ++j) {
                double t = j / 12.0, a = a1 + sweep * t, rr = r1 + (r2 - r1) * t;
                pts.add(new float[]{(float) (ox + Math.cos(a) * rr), (float) (oy + Math.sin(a) * rr)});
            }
        }
        part[way.length - 1] = pts.size() - 1;
        float[] xs = new float[pts.size()], ys = new float[pts.size()];
        for (int i = 0; i < xs.length; ++i) {
            xs[i] = pts.get(i)[0];
            ys[i] = pts.get(i)[1];
        }
        walkX[k] = xs;
        walkY[k] = ys;
        walkPart[k] = part;
        walkNodes[k] = way.clone();
        walkStepMs[k] = stepMs(way.length - 1);
        walkStart[k] = SystemClock.uptimeMillis();
        walkLastStep[k] = 0;
        moveFrom[k] = -1;
        follow = k;
        panStart = -1;
        preview(-1, null);
        invalidate();
    }

    /** Where character k is on their walk now (grid units, into out), how far (0 to 1); -1 when the walk is over. */
    private float walkAt(int k, long now, float[] out) {
        final int steps = walkNodes[k].length - 1;
        float m = (now - walkStart[k]) / (float) (steps * walkStepMs[k]);
        if (m >= 1f) return -1f;
        m = Math.max(0f, m);
        int step = Math.min(steps - 1, (int) (m * steps));
        float local = m * steps - step;
        local = local * local * (3 - 2 * local);  // ease in and out of each node
        int i0 = walkPart[k][step], i1 = walkPart[k][step + 1];
        float f = i0 + (i1 - i0) * local;
        int a = Math.min(i1, (int) Math.floor(f)), b = Math.min(i1, a + 1);
        float t = f - a;
        out[0] = walkX[k][a] + (walkX[k][b] - walkX[k][a]) * t;
        out[1] = walkY[k][a] + (walkY[k][b] - walkY[k][a]) * t;
        out[2] = f;  // where on the points
        return m;
    }

    /** The way walked so far: a glowing line in the character's colour along the points, to where they are now. */
    private void drawWalked(Canvas c, int k, float upTo, float hx, float hy, float r) {
        final int col = CHARACTER_COLOURS[k], cr = Color.red(col), cg = Color.green(col), cb = Color.blue(col);
        path.reset();
        path.moveTo(sx(walkX[k][0]), sy(walkY[k][0]));
        for (int i = 1; i <= (int) upTo && i < walkX[k].length; ++i) path.lineTo(sx(walkX[k][i]), sy(walkY[k][i]));
        path.lineTo(hx, hy);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setColor(Color.argb(120, cr, cg, cb));
        line.setStrokeWidth(Math.max(8f, r * 1.1f));
        c.drawPath(path, line);
        line.setColor(Color.argb(235, cr, cg, cb));
        line.setStrokeWidth(Math.max(4f, r * 0.42f));
        c.drawPath(path, line);
        line.setColor(Color.argb(230, 255, 255, 255));
        line.setStrokeWidth(Math.max(1.5f, r * 0.13f));
        c.drawPath(path, line);
    }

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
        setBackgroundColor(Color.rgb(14, 17, 27));
        glow.setStyle(Paint.Style.STROKE);
    }

    /** The art copied from the game's grid; the map redraws when more of it comes in. */
    void setArt(GridArt a) {
        art = a;
        invalidate();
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

    /** The camera glides to `node` (after a move), instead of jumping there. */
    void glideTo(int node) {
        if (getWidth() == 0 || node < 0 || node >= count) return;
        panFromX = offX;
        panFromY = offY;
        panToX = getWidth() / 2f - nodeX[node] * scale;
        panToY = getHeight() / 2f - nodeY[node] * scale;
        panStart = SystemClock.uptimeMillis();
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
        final boolean first = types.length != count;
        for (int k = 0; k < 7; ++k) {
            int v = (p[2 * k] & 0xFF) | (p[2 * k + 1] & 0xFF) << 8;
            if (v != positions[k]) {
                changed = true;
                boolean walking = walkNodes[k] != null && walkNodes[k][walkNodes[k].length - 1] == v;
                if (!first && positions[k] < count && !walking) {  // slide there (a jump: Warp, Teleport...)
                    moveFrom[k] = positions[k];
                    moveStart[k] = SystemClock.uptimeMillis();
                }
            }
            positions[k] = v;
        }
        if (types.length == count) {  // not the first read: show what changed
            final long now = SystemClock.uptimeMillis();
            for (int i = 0; i < count; ++i) {
                int gained = act[i] & ~activated[i] & 0x7F, lost = activated[i] & ~act[i] & 0x7F;
                if (gained != 0) effects.add(new Effect(i, ACTIVATED, now, true));
                else if (t[i] != types[i]) effects.add(new Effect(i, t[i] == 1 ? Color.rgb(205, 220, 245) : Color.rgb(255, 205, 90), now, true));
                else if (lost != 0) effects.add(new Effect(i, Color.rgb(205, 220, 245), now, false));
            }
        }
        types = t;
        activated = act;
        byte[] l = linkA == null ? new byte[0] : DualActivity.nativePeekBytes(SphereActions.LINKS, linkA.length);
        if (!java.util.Arrays.equals(l, travelled)) {
            travelled = l;
            changed = true;
        }
        if (changed) invalidate();
    }

    // ---------------------------------------------------------------------------------------------------- drawing

    /** A node's colour by what it holds (the stat or the kind of ability), for its symbol when the game's icon isn't copied yet. */
    static int colour(int t) {
        if (t == 0 || (t >= 39 && t <= 41)) return Color.rgb(230, 70, 70);    // locks
        if (t == 1) return Color.rgb(120, 126, 140);                         // empty
        if (t <= 5) return Color.rgb(235, 95, 90);                           // strength
        if (t <= 9) return Color.rgb(240, 170, 70);                          // defense
        if (t <= 13) return Color.rgb(110, 145, 255);                        // magic
        if (t <= 17) return Color.rgb(90, 210, 235);                         // magic defense
        if (t <= 21) return Color.rgb(110, 215, 110);                        // agility
        if (t <= 25) return Color.rgb(240, 225, 90);                         // luck
        if (t <= 29) return Color.rgb(200, 200, 215);                        // evasion
        if (t <= 33) return Color.rgb(175, 175, 190);                        // accuracy
        if (t <= 35) return Color.rgb(130, 240, 160);                        // HP
        if (t <= 38) return Color.rgb(195, 140, 250);                        // MP
        if (t <= 57) return Color.rgb(250, 230, 175);                        // skills
        if (t <= 77) return Color.rgb(250, 190, 120);                        // specials
        if (t <= 99) return Color.rgb(250, 250, 250);                        // white magic
        return Color.rgb(215, 160, 255);                                     // black magic
    }

    static String lockLevel(int t) {
        return t == 0 ? "3" : t == 39 ? "1" : t == 40 ? "2" : t == 41 ? "4" : null;
    }

    /** The symbol on a node drawn without the game's icon. */
    private static String symbol(int t) {
        String lv = lockLevel(t);
        if (lv != null) return "L." + lv;
        if (t == 1) return "";
        if (t <= 5) return "St";
        if (t <= 9) return "Df";
        if (t <= 13) return "Mg";
        if (t <= 17) return "MD";
        if (t <= 21) return "Ag";
        if (t <= 25) return "Lk";
        if (t <= 29) return "Ev";
        if (t <= 33) return "Ac";
        if (t <= 35) return "H";
        if (t <= 38) return "M";
        if (t <= 57) return "\u25C6";
        if (t <= 77) return "\u2605";
        if (t <= 99) return "\u271A";
        return "\u2726";
    }

    /** Another node type whose copied icon looks the same (the same stat or kind of ability), or -1. */
    private static int[] family(int t) {
        if (t >= 2 && t <= 33) { int f = 2 + (t - 2) / 4 * 4; return new int[]{f, f + 1, f + 2, f + 3}; }
        if (t == 34 || t == 35) return new int[]{34, 35};
        if (t >= 36 && t <= 38) return new int[]{36, 37, 38};
        if (t >= 42 && t <= 57) return range(42, 57);
        if (t >= 58 && t <= 77) return range(58, 77);
        if (t >= 78 && t <= 99) return range(78, 99);
        if (t >= 100 && t <= 118) return range(100, 118);
        return new int[]{t};
    }

    private static int[] range(int a, int b) {
        int[] r = new int[b - a + 1];
        for (int i = 0; i < r.length; ++i) r[i] = a + i;
        return r;
    }

    /** The game's icon for this node as it is now: its own type first, then one of the same family. */
    private Bitmap icon(int t, boolean on) {
        if (art == null) return null;
        Bitmap b = art.sprite(t, on);
        if (b != null) return b;
        for (int f : family(t)) if ((b = art.sprite(f, on)) != null) return b;
        return null;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (!placed && count > 0) centreOn(positions[who] < count ? positions[who] : 0);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (count == 0) return;
        if (!placed) centreOn(positions[who] < count ? positions[who] : 0);
        final long now = SystemClock.uptimeMillis();
        if (art != null && art.version() != artVersion) {  // which nodes stand on copied background (their links are in it)
            artVersion = art.version();
            covered = new boolean[count];
            for (int i = 0; i < count; ++i) covered[i] = art.covered(nodeX[i], nodeY[i]);
            roundPortraits = new Bitmap[7];
        }
        boolean animating = picked >= 0;
        if (panStart >= 0) {  // the camera gliding
            float m = Math.min(1f, (now - panStart) / (float) PAN_MS), e = m * m * (3 - 2 * m);
            offX = panFromX + (panToX - panFromX) * e;
            offY = panFromY + (panToY - panFromY) * e;
            if (m >= 1f) panStart = -1;
            else animating = true;
        }
        if (art != null && art.backgroundFixed() && baseTypes == null && types.length == count && FfxMenu.joined(0)) {
            int set = 0;
            for (byte b : types) if (b != 0) ++set;
            if (set > 100) baseTypes = art.baseTypes(types);  // a save is loaded
        }

        // the game's own background, where it has been copied: the small picture of all of it when zoomed out, the tiles closer in
        if (art != null && scale < 0.6f) {
            final float half = GridArt.OVERVIEW_UNITS / 2f;
            dst.set(sx(-half), sy(-half), sx(half), sy(half));
            c.drawBitmap(art.overview(), null, dst, bitmapPaint);
        } else if (art != null) {
            final float tilePx = GridArt.TILE_UNITS * scale;
            int tx0 = (int) Math.floor(-offX / tilePx), ty0 = (int) Math.floor(-offY / tilePx);
            int tx1 = (int) Math.floor((getWidth() - offX) / tilePx), ty1 = (int) Math.floor((getHeight() - offY) / tilePx);
            for (int tx = tx0; tx <= tx1; ++tx)
                for (int ty = ty0; ty <= ty1; ++ty) {
                    Bitmap t = art.tile(tx, ty);
                    if (t == null) continue;
                    dst.set(sx(tx * GridArt.TILE_UNITS), sy(ty * GridArt.TILE_UNITS), sx((tx + 1) * GridArt.TILE_UNITS), sy((ty + 1) * GridArt.TILE_UNITS));
                    c.drawBitmap(t, null, dst, bitmapPaint);
                }
        }

        // links not in the copied background: pale steel lines with a dark edge, like the game's
        final float lw = Math.max(1.5f, 2.6f * scale);
        for (int pass = 0; pass < 2; ++pass) {
            line.setColor(pass == 0 ? Color.argb(200, 10, 12, 20) : Color.rgb(196, 202, 218));
            line.setStrokeWidth(pass == 0 ? lw * 2.2f : lw);
            for (int i = 0; i < linkA.length; ++i) {
                int a = linkA[i], b = linkB[i];
                if (a < covered.length && b < covered.length && covered[a] && covered[b]) continue;
                drawLink(c, i);
            }
        }

        // the way this character has come: the links they have been along, in violet light
        final int whoBit = 1 << who;
        for (int pass = 0; pass < 2; ++pass) {
            line.setColor(pass == 0 ? Color.argb(110, 170, 100, 255) : Color.argb(235, 232, 210, 255));
            line.setStrokeWidth(pass == 0 ? Math.max(5f, 8f * scale) : Math.max(1.5f, 2.2f * scale));
            for (int i = 0; i < linkA.length && i < travelled.length; ++i)
                if ((travelled[i] & whoBit) != 0) drawLinkBetweenRims(c, i, GridArt.ICON_RADIUS * scale * 0.8f);
        }
        if (previewWay != null && walkNodes[previewWho] == null) {
            drawPreview(c, now);
            animating = true;
        }

        // nodes: the game's icon when copied, else a steel disc with the node's symbol; activated ones glow
        final float r = GridArt.ICON_RADIUS * scale;
        label.setTextSize(Math.max(9f, 13f * scale));
        final int bit = 1 << who;
        for (int i = 0; i < count; ++i) {
            float x = sx(nodeX[i]), y = sy(nodeY[i]);
            if (x < -r || y < -r || x > getWidth() + r || y > getHeight() + r) continue;
            int t = type(i);
            boolean on = (activatedBits(i) & bit) != 0;
            if (art != null && art.backgroundFixed() && i < covered.length && covered[i]
                    && (baseTypes == null || i >= baseTypes.length || (baseTypes[i] & 0xFF) == t)) {
                // the player's full-grid picture already shows every node's icon: only an activated one gets the game's purple
                if (on) drawActivated(c, x, y, r, 1f);
                continue;
            }
            if (art != null && art.backgroundFixed()) {  // filled or cleared since: the picture shows what was there
                fill.setColor(Color.rgb(18, 20, 30));
                c.drawCircle(x, y, r * 0.9f, fill);
            }
            Bitmap b = icon(t, on);
            if (b != null) {
                dst.set(x - r, y - r, x + r, y + r);
                c.drawBitmap(b, null, dst, bitmapPaint);
                if (on && art.backgroundFixed()) drawActivated(c, x, y, r, 1f);
                continue;
            }
            Bitmap other = icon(t, !on);
            if (other != null) {  // the other state's icon, and the activated light drawn here
                dst.set(x - r, y - r, x + r, y + r);
                c.drawBitmap(other, null, dst, bitmapPaint);
                if (on) drawActivated(c, x, y, r, 1f);
                else {
                    fill.setColor(Color.argb(120, 10, 12, 20));
                    c.drawCircle(x, y, r * 0.8f, fill);
                }
                continue;
            }
            drawDisc(c, x, y, r * 0.82f, t, on);
        }

        // effects where something changed: a flash, rings that spread, sparks, and for the big ones a column of light
        for (int e = effects.size() - 1; e >= 0; --e) {
            Effect f = effects.get(e);
            float k = (now - f.start) / (float) f.ms;
            if (k >= 1f || f.node >= count) {
                effects.remove(e);
                continue;
            }
            animating = true;
            drawBurst(c, sx(nodeX[f.node]), sy(nodeY[f.node]), r, k, f.colour, f.big, f.node);
        }

        // the picked node: the game's cursor, a white ring with a blue glow that breathes
        if (picked >= 0 && picked < count) {
            float x = sx(nodeX[picked]), y = sy(nodeY[picked]);
            float breathe = 0.5f + 0.5f * (float) Math.sin(now / 240.0);
            drawGlow(c, x, y, r * (1.25f + 0.12f * breathe), Color.rgb(100, 165, 255), (int) (150 + 105 * breathe));
            drawGlow(c, x, y, r * (1.6f + 0.25f * breathe), Color.rgb(80, 140, 255), (int) (60 + 60 * breathe));
            ring.setColor(Color.WHITE);
            ring.setStrokeWidth(Math.max(2.5f, 3f * scale));
            c.drawCircle(x, y, r * (1.2f + 0.06f * breathe), ring);
        }

        // where everyone stands: the game's name tag (an amber banner) with their portrait, the chosen one last (on top)
        tag.setTextSize(Math.max(17f, 19f * Math.min(1.3f, scale)));
        for (int pass = 0; pass < 2; ++pass)
            for (int k = 0; k < 7; ++k) {
                if ((k == who) != (pass == 1) || positions[k] >= count || !FfxMenu.joined(k)) continue;
                float x = sx(nodeX[positions[k]]), y = sy(nodeY[positions[k]]);
                if (walkNodes[k] != null) {
                    float m = walkAt(k, now, walkPoint);
                    if (m < 0f) {  // there
                        effects.add(new Effect(walkNodes[k][walkNodes[k].length - 1], CHARACTER_COLOURS[k], now, false));
                        walkNodes[k] = null;
                        if (follow == k) follow = -1;
                        animating = true;
                    } else {
                        animating = true;
                        int steps = walkNodes[k].length - 1, step = Math.min(steps, (int) (m * steps + 0.02f));
                        for (; walkLastStep[k] < step; ++walkLastStep[k]) {  // a node passed: it lights up
                            int passed = walkNodes[k][walkLastStep[k] + 1];
                            if (walkLastStep[k] + 1 < steps) effects.add(new Effect(passed, CHARACTER_COLOURS[k], now, false));
                        }
                        x = sx(walkPoint[0]);
                        y = sy(walkPoint[1]);
                        drawWalked(c, k, walkPoint[2], x, y, r);
                        drawGlow(c, x, y, r * 1.05f, CHARACTER_COLOURS[k], 240);
                        fx.setShader(new RadialGradient(x, y, r * 1.2f, new int[]{Color.argb(240, 255, 255, 255), 0}, null, Shader.TileMode.CLAMP));
                        c.drawCircle(x, y, r * 1.2f, fx);
                        fx.setShader(null);
                        if (follow == k) {  // the camera keeps them in the middle, a little behind
                            float tx = getWidth() / 2f - walkPoint[0] * scale, ty = getHeight() / 2f - walkPoint[1] * scale;
                            offX += (tx - offX) * 0.22f;
                            offY += (ty - offY) * 0.22f;
                        }
                    }
                } else if (moveFrom[k] >= 0) {
                    float m = (now - moveStart[k]) / (float) MOVE_MS;
                    if (m >= 1f) {
                        effects.add(new Effect(positions[k], CHARACTER_COLOURS[k], now, false));  // arrived
                        moveFrom[k] = -1;
                        animating = true;
                    } else {
                        animating = true;
                        float e = m * m * (3 - 2 * m);
                        float fx = sx(nodeX[moveFrom[k]]), fy = sy(nodeY[moveFrom[k]]), tx = x, ty = y;
                        x = fx + (tx - fx) * e;
                        y = fy + (ty - fy) * e;
                        drawTrail(c, fx, fy, x, y, r, CHARACTER_COLOURS[k], m);
                    }
                }
                drawTag(c, k, x, y, r);
            }
        if (animating) postInvalidateOnAnimation();
    }

    /** A link drawn from one node's rim to the other's (straight links shortened at both ends, arcs by the same length). */
    private void drawLinkBetweenRims(Canvas c, int i, float rim) {
        int a = linkA[i], b = linkB[i], arc = linkArc[i];
        float x1 = sx(nodeX[a]), y1 = sy(nodeY[a]), x2 = sx(nodeX[b]), y2 = sy(nodeY[b]);
        if (arc < 0 || arc >= count) {
            float dx = x2 - x1, dy = y2 - y1, len = (float) Math.hypot(dx, dy);
            if (len <= 2 * rim) return;
            float ux = dx / len * rim, uy = dy / len * rim;
            c.drawLine(x1 + ux, y1 + uy, x2 - ux, y2 - uy, line);
            return;
        }
        float ox = sx(nodeX[arc]), oy = sy(nodeY[arc]);
        double a1 = Math.atan2(y1 - oy, x1 - ox), a2 = Math.atan2(y2 - oy, x2 - ox);
        double sweep = a2 - a1;
        while (sweep > Math.PI) sweep -= 2 * Math.PI;
        while (sweep < -Math.PI) sweep += 2 * Math.PI;
        float rad = (float) Math.hypot(x1 - ox, y1 - oy);
        if (rad < 1) return;
        double cut = rim / rad * Math.signum(sweep);
        if (Math.abs(sweep) <= 2 * Math.abs(cut)) return;
        oval.set(ox - rad, oy - rad, ox + rad, oy + rad);
        path.reset();
        path.arcTo(oval, (float) Math.toDegrees(a1 + cut), (float) Math.toDegrees(sweep - 2 * cut), true);
        c.drawPath(path, line);
    }

    private void drawLink(Canvas c, int i) {
        int a = linkA[i], b = linkB[i], arc = linkArc[i];
        float x1 = sx(nodeX[a]), y1 = sy(nodeY[a]), x2 = sx(nodeX[b]), y2 = sy(nodeY[b]);
        if (arc < 0 || arc >= count) {
            c.drawLine(x1, y1, x2, y2, line);
            return;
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

    /** An activated node: a violet halo around it, its icon lit violet (screen blend, so the symbol shows through) and a bright rim.
     *  `grow` scales it (the pop when it is activated). */
    private void drawActivated(Canvas c, float x, float y, float r, float grow) {
        if (halo == null) {
            final int n = 128;
            halo = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new RadialGradient(n / 2f, n / 2f, n / 2f, new int[]{Color.argb(0, 190, 120, 255), Color.argb(200, 190, 120, 255),
                    Color.argb(90, 160, 90, 255), 0}, new float[]{0.38f, 0.5f, 0.68f, 1f}, Shader.TileMode.CLAMP));
            new Canvas(halo).drawCircle(n / 2f, n / 2f, n / 2f, p);
        }
        final float h = r * 1.9f * grow;
        dst.set(x - h, y - h, x + h, y + h);
        c.drawBitmap(halo, null, dst, bitmapPaint);
        tint.setBlendMode(BlendMode.SCREEN);
        tint.setColor(Color.rgb(125, 55, 215));
        c.drawCircle(x, y, r * 0.8f * grow, tint);
        ring.setStrokeWidth(Math.max(2f, r * 0.13f));
        ring.setColor(Color.rgb(232, 204, 255));
        c.drawCircle(x, y, r * 0.84f * grow, ring);
    }

    /** k from 0 to 1: a flash, two rings spreading out, sparks flying off; big ones also pop the node and send up light. */
    private void drawBurst(Canvas c, float x, float y, float r, float k, int colour, boolean big, int seed) {
        final float ease = 1f - (1f - k) * (1f - k) * (1f - k), fade = 1f - k;
        final int cr = Color.red(colour), cg = Color.green(colour), cb = Color.blue(colour);
        // the flash
        float fr = r * (1.5f + (big ? 3.2f : 2.0f) * ease);
        fx.setShader(new RadialGradient(x, y, fr, new int[]{Color.argb((int) (255 * fade * fade), 255, 255, 255),
                Color.argb((int) (200 * fade), cr, cg, cb), 0}, new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, fr, fx);
        fx.setShader(null);
        // a column of light going up
        if (big && k < 0.9f) {
            float colH = r * 9f * ease, colW = r * (1.4f - 0.6f * k);
            fx.setShader(new LinearGradient(0, y, 0, y - colH, new int[]{Color.argb((int) (230 * fade), 255, 255, 255),
                    Color.argb((int) (170 * fade), cr, cg, cb), 0}, new float[]{0f, 0.3f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(x - colW / 2, y - colH, x + colW / 2, y, fx);
            fx.setShader(new LinearGradient(0, y, 0, y - colH, Color.argb((int) (255 * fade), 255, 255, 255), 0, Shader.TileMode.CLAMP));
            c.drawRect(x - colW / 6, y - colH, x + colW / 6, y, fx);  // a bright core
            fx.setShader(null);
        }
        // the rings
        drawGlow(c, x, y, r * (1f + (big ? 3.4f : 2.2f) * ease), colour, (int) (255 * fade));
        drawGlow(c, x, y, r * (1f + (big ? 2.2f : 1.4f) * ease), colour, (int) (200 * fade));
        float k2 = Math.max(0f, (k - 0.18f) / 0.82f), e2 = 1f - (1f - k2) * (1f - k2);
        if (k2 > 0) {
            ring.setStrokeWidth(Math.max(2f, r * 0.16f * (1f - k2)));
            ring.setColor(Color.argb((int) (240 * (1f - k2)), 255, 255, 255));
            c.drawCircle(x, y, r * (1f + (big ? 2.6f : 1.6f) * e2), ring);
        }
        // sparks
        final int n = big ? 22 : 12;
        for (int j = 0; j < n; ++j) {
            double a = j * 2 * Math.PI / n + (seed % 7) * 0.37 + (j % 3) * 0.15;
            float reach = r * (0.9f + (big ? 4.6f : 2.8f) * ease * (0.7f + 0.3f * ((j * 7 + seed) % 5) / 4f));
            float px = x + (float) Math.cos(a) * reach, py = y + (float) Math.sin(a) * reach - (big ? r * 0.6f * k * k : 0);
            float size = Math.max(1.5f, r * 0.22f * fade);
            fill.setColor(Color.argb((int) (110 * fade), cr, cg, cb));
            c.drawCircle(px, py, size * 2.4f, fill);
            fill.setColor(j % 2 == 0 ? Color.argb((int) (255 * fade), 255, 255, 255) : Color.argb((int) (255 * fade), cr, cg, cb));
            c.drawCircle(px, py, size, fill);
        }
        // the node pops
        if (big && colour == ACTIVATED) drawActivated(c, x, y, r, 1f + 0.45f * (float) Math.sin(Math.PI * Math.min(1f, k * 2.2f)));
    }

    /** A character on their way: a fading line of light from where they set out, sparkles behind, a glow where they are. */
    private void drawTrail(Canvas c, float fx, float fy, float x, float y, float r, int colour, float m) {
        final int cr = Color.red(colour), cg = Color.green(colour), cb = Color.blue(colour);
        line.setShader(new LinearGradient(fx, fy, x, y, Color.argb(0, cr, cg, cb), Color.argb(150, cr, cg, cb), Shader.TileMode.CLAMP));
        line.setStrokeWidth(Math.max(10f, r * 1.3f));
        c.drawLine(fx, fy, x, y, line);
        line.setShader(new LinearGradient(fx, fy, x, y, Color.argb(0, cr, cg, cb), Color.argb(240, cr, cg, cb), Shader.TileMode.CLAMP));
        line.setStrokeWidth(Math.max(5f, r * 0.55f));
        c.drawLine(fx, fy, x, y, line);
        line.setShader(new LinearGradient(fx, fy, x, y, 0, Color.argb(255, 255, 255, 255), Shader.TileMode.CLAMP));
        line.setStrokeWidth(Math.max(1.5f, r * 0.14f));
        c.drawLine(fx, fy, x, y, line);
        line.setShader(null);
        for (int j = 1; j <= 5; ++j) {  // sparkles left behind
            float t = Math.max(0f, 1f - j * 0.12f);
            float px = fx + (x - fx) * t + (float) Math.sin((m * 20 + j) * 2.1) * r * 0.3f;
            float py = fy + (y - fy) * t + (float) Math.cos((m * 20 + j) * 1.7) * r * 0.3f;
            fill.setColor(Color.argb((int) (220 * (1f - j / 6f)), 255, 255, 255));
            c.drawCircle(px, py, Math.max(1.5f, r * 0.12f * (1f - j / 7f)), fill);
        }
        drawGlow(c, x, y, r * 1.1f, colour, 240);
        this.fx.setShader(new RadialGradient(x, y, r * 1.3f, new int[]{Color.argb(240, 255, 255, 255), Color.argb(120, cr, cg, cb), 0},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r * 1.3f, this.fx);
        this.fx.setShader(null);
    }

    /** A soft ring of light. */
    private void drawGlow(Canvas c, float x, float y, float rad, int colour, int alpha) {
        if (alpha <= 0) return;
        float width = Math.max(3f, rad * 0.35f);
        glow.setStrokeWidth(width);
        glow.setShader(new RadialGradient(x, y, rad + width, new int[]{0, Color.argb(alpha, Color.red(colour), Color.green(colour),
                Color.blue(colour)), 0}, new float[]{(rad - width) / (rad + width), rad / (rad + width), 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, rad, glow);
        glow.setShader(null);
    }

    /** A node without the game's icon: a steel disc with a rim, its symbol in its colour; purple light when activated. */
    private void drawDisc(Canvas c, float x, float y, float rad, int t, boolean on) {
        if (on) drawGlow(c, x, y, rad * 1.05f, ACTIVATED, 210);
        fill.setShader(new LinearGradient(x, y - rad, x, y + rad, on ? Color.rgb(150, 100, 210) : Color.rgb(78, 84, 100),
                on ? Color.rgb(70, 36, 120) : Color.rgb(26, 29, 40), Shader.TileMode.CLAMP));
        c.drawCircle(x, y, rad, fill);
        fill.setShader(null);
        ring.setStrokeWidth(Math.max(1.5f, rad * 0.14f));
        ring.setColor(on ? Color.rgb(220, 190, 255) : Color.rgb(150, 156, 172));
        c.drawCircle(x, y, rad, ring);
        String sym = symbol(t);
        if (sym.isEmpty() || scale < 0.4f) return;
        label.setColor(lockLevel(t) != null ? Color.rgb(240, 90, 90) : on ? Color.WHITE : colour(t));
        label.setTextSize(rad * (sym.length() > 2 ? 0.62f : sym.length() > 1 ? 0.78f : 1.0f));
        c.drawText(sym, x, y + label.getTextSize() * 0.36f, label);
        label.setColor(Color.WHITE);
    }

    /** The game's name tag: an amber banner with a slanted end above and right of the node, the portrait in a ring at its start. */
    private void drawTag(Canvas c, int k, float x, float y, float r) {
        String name = FfxMenu.NAMES[k];
        float th = tag.getTextSize() + 12, tw = tag.measureText(name) + 30;
        float left = x + r * 0.55f, bottom = y - r * 0.55f, top = bottom - th;
        Bitmap face = portrait(k, (int) (th * 1.5f));
        float faceR = face != null ? th * 0.75f : 0;
        float bx = left + (face != null ? faceR * 1.4f : 0);
        path.reset();
        path.moveTo(bx - 6, top);
        path.lineTo(bx + tw + th * 0.45f, top);
        path.lineTo(bx + tw, bottom);
        path.lineTo(bx - 6, bottom);
        path.close();
        boolean chosen = k == who;
        fill.setShader(new LinearGradient(0, top, 0, bottom, chosen ? Color.rgb(196, 110, 40) : Color.rgb(120, 64, 28),
                chosen ? Color.rgb(110, 50, 14) : Color.rgb(60, 30, 12), Shader.TileMode.CLAMP));
        c.drawPath(path, fill);
        fill.setShader(null);
        ring.setStrokeWidth(2f);
        ring.setColor(chosen ? Color.rgb(255, 214, 130) : Color.argb(170, 230, 180, 120));
        c.drawPath(path, ring);
        tag.setColor(Color.argb(200, 0, 0, 0));
        c.drawText(name, bx + 9, bottom - 7, tag);
        tag.setColor(Color.WHITE);
        c.drawText(name, bx + 8, bottom - 8, tag);
        if (face != null) {
            float fx = left + faceR * 0.6f, fy = (top + bottom) / 2f;
            dst.set(fx - faceR, fy - faceR, fx + faceR, fy + faceR);
            c.drawBitmap(face, null, dst, bitmapPaint);
            ring.setStrokeWidth(3f);
            ring.setColor(chosen ? Color.rgb(255, 214, 130) : Color.rgb(220, 224, 240));
            c.drawCircle(fx, fy, faceR, ring);
        }
    }

    /** The character's portrait in a circle, size pixels across (made once per size), or null before it is copied. */
    private Bitmap portrait(int k, int size) {
        if (art == null || art.portraits[k] == null || size < 8) return null;
        Bitmap have = roundPortraits[k];
        if (have != null && have.getWidth() == size) return have;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Bitmap src = art.portraits[k];
        BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        android.graphics.Matrix m = new android.graphics.Matrix();
        float s = size / (float) Math.min(src.getWidth(), src.getHeight());
        m.setScale(s, s);
        shader.setLocalMatrix(m);
        p.setShader(shader);
        c.drawCircle(size / 2f, size / 2f, size / 2f, p);
        roundPortraits[k] = out;
        return out;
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
