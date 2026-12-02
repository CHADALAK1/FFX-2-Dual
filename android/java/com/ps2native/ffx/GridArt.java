package com.ps2native.ffx;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The game's own Sphere Grid art, copied from the player's running game (nothing is bundled): while the game's grid is on the lower
 * screen, its picture is copied (PixelCopy of the SurfaceView the game's menu is drawn on) and kept in the app's folder:
 *  - each character's portrait, from the panel on the left (portrait_<k>.png)
 *  - the grid's background, stitched into tiles by grid position as the player looks around (bg_<x>_<y>.png)
 *  - each node type's icon, as it looks not activated and activated (node_<type>_<0|1>.png)
 *
 * Where things are in the game's grid picture (FFX US, measured on the lower screen, 1240 wide):
 *  - the node under the cursor is at the picture's centre once the camera has settled, and every node is at
 *    centre + (node - cursor node) * 2.39 * width / 1240; node icons are about 17 grid units across the radius
 *  - R2/L2 turn the camera: the value at node table + CAMERA_COS is the cosine of the turn, exactly 1.0 when straight
 *  - node table + CAMERA_AT (three copies) and + CAMERA_NEG (negated): where the camera looks, float x and y in grid units; equal to
 *    the cursor's node once the camera has caught up with it (it glides after a long move)
 *  - node table + GRID_WHO: whose grid it is (0 Tidus ... 6 Rikku)
 *  - the help box along the top, the name and portrait panel on the left and the button hint at the bottom left cover the grid;
 *    so do the cursor ring and the characters' name tags (just above and right of where each stands)
 */
final class GridArt {
    static final float PX_PER_UNIT = 2.39f / 1240f;      // times the picture's width
    static final float ART_SCALE = 1.5f;                  // tile pixels per grid unit
    static final int TILE_UNITS = 256, TILE_PX = (int) (TILE_UNITS * ART_SCALE);
    static final float ICON_RADIUS = 19f;                 // grid units, the icon with its rim
    static final int SPRITE_PX = 96, TYPES = 128;
    static final int CAMERA_COS = 0xFB5E, CAMERA_COS_2 = 0xFB72, GRID_WHO = 0xFD66, CAMERA_NEG = 0xFB7A;
    private static final int[] CAMERA_AT = {0xFABA, 0xFB0A, 0xFB1A};
    // the portrait (left, top, right, bottom in parts of the picture) with the panel on the left, and on the right: the game puts the
    // panel on the right when the cursor is far to the west (seen at x -1086, not at -892); its white frame's two sides are at FRAME_X
    private static final float[][] PORTRAIT = {{0.0590f, 0.2180f, 0.2345f, 0.4515f}, {0.7774f, 0.2180f, 0.9508f, 0.4515f}};
    private static final float[][] FRAME_X = {{0.0573f, 0.2339f}, {0.7758f, 0.9524f}};

    private final File dir;
    final Bitmap[] portraits = new Bitmap[7];
    // the background: which tiles are kept, the ones in use (at most CACHE_BYTES; the rest read again when needed), a small picture
    // of the whole grid for zoomed-out views, and which parts are copied (a bit per CELL grid units)
    private static final int CACHE_BYTES = 48 << 20, CELL = 8, CELLS = 1024;  // cells: -4096 to +4096 grid units each way
    static final float OVERVIEW_SCALE = 0.25f;  // overview pixels per grid unit
    static final int OVERVIEW_UNITS = 4096, OVERVIEW_PX = (int) (OVERVIEW_UNITS * OVERVIEW_SCALE);  // centred on 0, 0
    private final java.util.Set<Integer> onDisk = ConcurrentHashMap.newKeySet(), loading = ConcurrentHashMap.newKeySet();
    private final android.util.LruCache<Integer, Bitmap> cache = new android.util.LruCache<Integer, Bitmap>(CACHE_BYTES) {
        @Override
        protected int sizeOf(Integer k, Bitmap b) {
            return b.getByteCount();
        }
    };
    private final java.util.BitSet cover = new java.util.BitSet(CELLS * CELLS);
    private final Bitmap overview = Bitmap.createBitmap(OVERVIEW_PX, OVERVIEW_PX, Bitmap.Config.ARGB_8888);
    private final Bitmap[][] sprites = new Bitmap[TYPES][2];
    private final float[][] spriteLight = new float[TYPES][2];  // how bright each icon's copy is (a darker one is replaced)
    private Runnable redraw;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile int version;  // changes whenever something new was copied
    private volatile int shots;    // pictures taken and looked at (for the sweep, which waits for each)
    // bg_locked in the folder: the background is the player's own full-grid picture (made into tiles on a PC, see ANDROID_PLAN.md),
    // so copies from the screen leave it alone and only portraits and icons are copied
    private volatile boolean backgroundFixed;

    // the capture's state (main thread)
    private int base = -1, stableNode = -1, stableWho = -1, stableTicks;
    private long lastCapture, gridSince;
    private boolean copying;

    GridArt(File filesDir) {
        dir = new File(filesDir, "grid_art");
        dir.mkdirs();
        worker.execute(this::load);
    }

    int version() {
        return version;
    }

    int shots() {
        return shots;
    }

    boolean backgroundFixed() {
        return backgroundFixed;
    }

    /**
     * The node types the player's full-grid picture shows (kept in bg_types.bin): read when kept, otherwise `now` is kept as them
     * (the first time the map is drawn with the picture, from the save as loaded). A node whose type is not its type here was
     * filled or cleared since, and the map draws its icon over the picture's.
     */
    byte[] baseTypes(byte[] now) {
        File f = new File(dir, "bg_types.bin");
        try {
            if (f.exists()) return java.nio.file.Files.readAllBytes(f.toPath());
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(now);
            }
        } catch (IOException ignored) {
            // compared with the save as it is now, this time
        }
        return now.clone();
    }

    Bitmap sprite(int type, boolean on) {
        return type >= 0 && type < TYPES ? sprites[type][on ? 1 : 0] : null;
    }

    /** What the map runs when a tile it asked for has been read. */
    void setRedraw(Runnable r) {
        redraw = r;
    }

    /** A background tile, or null (not copied, or still being read: the map is redrawn once it is). */
    Bitmap tile(int tx, int ty) {
        final int k = key(tx, ty);
        Bitmap b = cache.get(k);
        if (b == null && onDisk.contains(k) && loading.add(k)) {
            worker.execute(() -> {
                Bitmap d = BitmapFactory.decodeFile(tileFile(tx, ty).getPath());
                if (d != null) cache.put(k, d);
                loading.remove(k);
                if (redraw != null) main.post(redraw);
            });
        }
        return b;
    }

    /** The whole grid's copied background, small: OVERVIEW_SCALE pixels per grid unit, grid position 0, 0 in its middle. */
    Bitmap overview() {
        return overview;
    }

    private File tileFile(int tx, int ty) {
        return new File(dir, "bg_" + tx + "_" + ty + ".png");
    }

    /** Whether the copied background covers this grid position. */
    boolean covered(float wx, float wy) {
        int cx = (int) Math.floor(wx / CELL) + CELLS / 2, cy = (int) Math.floor(wy / CELL) + CELLS / 2;
        if (cx < 0 || cy < 0 || cx >= CELLS || cy >= CELLS) return false;
        synchronized (cover) {
            return cover.get(cx * CELLS + cy);
        }
    }

    /** Worker thread: a tile's copied parts into `cover`, and the tile into the overview. */
    private void addTile(Bitmap t, int tx, int ty) {
        final int per = TILE_UNITS / CELL;
        synchronized (cover) {
            for (int i = 0; i < per; ++i)
                for (int j = 0; j < per; ++j) {
                    int px = (int) ((i * CELL + CELL / 2f) * ART_SCALE), py = (int) ((j * CELL + CELL / 2f) * ART_SCALE);
                    if (Color.alpha(t.getPixel(px, py)) < 140) continue;
                    int cx = tx * per + i + CELLS / 2, cy = ty * per + j + CELLS / 2;
                    if (cx >= 0 && cy >= 0 && cx < CELLS && cy < CELLS) cover.set(cx * CELLS + cy);
                }
        }
        float x = (tx * TILE_UNITS + OVERVIEW_UNITS / 2f) * OVERVIEW_SCALE, y = (ty * TILE_UNITS + OVERVIEW_UNITS / 2f) * OVERVIEW_SCALE;
        float size = TILE_UNITS * OVERVIEW_SCALE;
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));  // the tile replaces what was there
        new Canvas(overview).drawBitmap(t, null, new RectF(x, y, x + size, y + size), p);
    }

    /** How bright an icon is in its middle. */
    private static float light(Bitmap b) {
        float sum = 0;
        int n = 0;
        final int c = b.getWidth() / 2, r = (int) (b.getWidth() * 0.3f);
        for (int y = c - r; y <= c + r; y += 3)
            for (int x = c - r; x <= c + r; x += 3) {
                int p = b.getPixel(x, y);
                sum += Color.red(p) + Color.green(p) + Color.blue(p);
                ++n;
            }
        return sum / Math.max(1, n);
    }

    private static int key(int tx, int ty) {
        return (tx + 512) << 10 | (ty + 512);
    }

    private void load() {
        backgroundFixed = new File(dir, "bg_locked").exists();
        File[] files = dir.listFiles();
        if (files == null) return;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inMutable = false;
        for (File f : files) {
            String n = f.getName();
            if (!n.endsWith(".png")) continue;
            String[] p = n.substring(0, n.length() - 4).split("_");
            try {
                Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
                if (b == null) continue;
                if (p[0].equals("portrait") && p.length == 2) portraits[Integer.parseInt(p[1])] = b;
                else if (p[0].equals("bg") && p.length == 3) {
                    int tx = Integer.parseInt(p[1]), ty = Integer.parseInt(p[2]);
                    onDisk.add(key(tx, ty));
                    addTile(b, tx, ty);
                    cache.put(key(tx, ty), b);
                } else if (p[0].equals("node") && p.length == 3) {
                    int t = Integer.parseInt(p[1]), on = Integer.parseInt(p[2]);
                    sprites[t][on] = b;
                    spriteLight[t][on] = light(b);
                }
            } catch (RuntimeException ignored) {
                // not one of ours
            }
        }
        ++version;
        main.post(this::listeners);
    }

    // ---------------------------------------------------------------------------------------------------- copying

    /** Every 100 ms while the game's menu is on the lower screen: copy the picture once the grid's camera has settled. */
    void tick(SurfaceView view, SphereGridView g) {
        if (view == null || !g.hasLayout() || copying || view.getWidth() == 0) return;
        if (DualActivity.peek1(FfxMenu.MENU_STATE, 1) != SphereActions.MENU_SPHERE_GRID) {
            base = -1;
            stableTicks = 0;
            gridSince = 0;
            return;
        }
        // the grid fades in as it opens: no copies in its first moments
        if (gridSince == 0) gridSince = SystemClock.uptimeMillis();
        if (SystemClock.uptimeMillis() - gridSince < 2500) return;
        if (base < 0 || !isNodeTable(base)) {
            base = SphereGridView.findNodeTable();
            if (base < 0) return;
        }
        final int node = DualActivity.peek1(base + SphereActions.CURSOR, 2), who = DualActivity.peek1(base + GRID_WHO, 1);
        final boolean still = DualActivity.peek1(base + SphereActions.STATE, 1) == SphereActions.STATE_GRID
                && DualActivity.peek1(base + SphereActions.PICKING, 1) == 0 && straight(base + CAMERA_COS) && straight(base + CAMERA_COS_2)
                && node < g.nodeCount() && arrived(base, g.nodeX(node), g.nodeY(node));
        if (!still || node != stableNode || who != stableWho || node >= g.nodeCount() || who > 6) {
            stableNode = node;
            stableWho = who;
            stableTicks = 0;
            return;
        }
        if (++stableTicks < 7) return;  // the camera eases to the cursor
        final long now = SystemClock.uptimeMillis();
        if (stableTicks > 7 && now - lastCapture < 2500) return;
        lastCapture = now;
        // the picture: 4:3 in the middle of the view, as the game's menu is drawn there
        final int w = view.getWidth(), h = view.getHeight();
        final int vw = (int) Math.min(w, h * 4f / 3f), vh = (int) (vw * 3f / 4f);
        final Rect src = new Rect((w - vw) / 2, (h - vh) / 2, (w - vw) / 2 + vw, (h - vh) / 2 + vh);
        final Bitmap shot = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        g.refreshLive();  // who has what now, even while the map isn't showing
        final Snapshot s = new Snapshot(g, node, who);
        copying = true;
        try {
            PixelCopy.request(view, src, shot, result -> {
                copying = false;
                // still the same view of the grid?
                if (result != PixelCopy.SUCCESS || DualActivity.peek1(base + SphereActions.CURSOR, 2) != node) return;
                worker.execute(() -> process(shot, s));
            }, main);
        } catch (IllegalArgumentException e) {
            copying = false;
        }
    }

    private static boolean isNodeTable(int at) {
        byte[] b = DualActivity.nativePeekBytes(at + 2, 4);
        return b.length == 4 && b[0] == (byte) 0xFF && b[1] == (byte) 0xFF && b[2] == 0x3C && b[3] == (byte) 0xFE;
    }

    /** Whether the camera looks at (x, y): every copy of its position there. */
    private static boolean arrived(int base, float x, float y) {
        for (int a : CAMERA_AT) if (!near(a + base, x, y)) return false;
        return near(base + CAMERA_NEG, -x, -y);
    }

    private static boolean near(int addr, float x, float y) {
        byte[] b = DualActivity.nativePeekBytes(addr, 8);
        if (b.length < 8) return false;
        float fx = Float.intBitsToFloat((b[0] & 0xFF) | (b[1] & 0xFF) << 8 | (b[2] & 0xFF) << 16 | (b[3] & 0xFF) << 24);
        float fy = Float.intBitsToFloat((b[4] & 0xFF) | (b[5] & 0xFF) << 8 | (b[6] & 0xFF) << 16 | (b[7] & 0xFF) << 24);
        return Math.abs(fx - x) < 0.6f && Math.abs(fy - y) < 0.6f;
    }

    private static boolean straight(int addr) {
        byte[] b = DualActivity.nativePeekBytes(addr, 4);
        if (b.length < 4) return false;
        int bits = (b[0] & 0xFF) | (b[1] & 0xFF) << 8 | (b[2] & 0xFF) << 16 | (b[3] & 0xFF) << 24;
        return Float.intBitsToFloat(bits) == 1.0f;
    }

    /** What the grid looked like when the picture was taken. */
    private static final class Snapshot {
        final int cursor, who, count;
        final float[] x, y;
        final int[] type, bits, positions = new int[7];
        final int[] linkA, linkB;
        final boolean[] joined = new boolean[7];

        Snapshot(SphereGridView g, int cursor, int who) {
            this.cursor = cursor;
            this.who = who;
            count = g.nodeCount();
            x = new float[count];
            y = new float[count];
            type = new int[count];
            bits = new int[count];
            for (int i = 0; i < count; ++i) {
                x[i] = g.nodeX(i);
                y[i] = g.nodeY(i);
                type[i] = g.type(i);
                bits[i] = g.activatedBits(i);
            }
            for (int k = 0; k < 7; ++k) {
                positions[k] = g.position(k);
                joined[k] = FfxMenu.joined(k);
            }
            linkA = new int[g.linkCount()];
            linkB = new int[g.linkCount()];
            for (int i = 0; i < linkA.length; ++i) {
                linkA[i] = g.linkA(i);
                linkB[i] = g.linkB(i);
            }
        }
    }

    /** Worker thread: the portrait, the background and the icons from one picture of the game's grid. */
    private void process(Bitmap shot, Snapshot s) {
        try {
            look(shot, s);
        } finally {
            ++shots;
        }
    }

    private void look(Bitmap shot, Snapshot s) {
        final int w = shot.getWidth(), h = shot.getHeight();
        final float scale = PX_PER_UNIT * w, cx = s.x[s.cursor], cy = s.y[s.cursor];
        boolean changed = false;

        // which side the portrait panel is on (by its white frame); neither: something covers the grid, leave this picture
        final int side = panelSide(shot);
        if (side < 0) return;

        // the portrait
        final float[] pf = PORTRAIT[side];
        Rect pr = new Rect((int) (pf[0] * w), (int) (pf[1] * h), (int) (pf[2] * w), (int) (pf[3] * h));
        Bitmap portrait = Bitmap.createScaledBitmap(Bitmap.createBitmap(shot, pr.left, pr.top, pr.width(), pr.height()), 192, 192, true);
        if (looksLikePortrait(portrait)) {
            portraits[s.who] = portrait;
            save(portrait, "portrait_" + s.who);
            changed = true;
        }

        // what of the picture shows the grid: everything but the boxes and what moves (the cursor, the name tags)
        final float ux = w / 2f, uy = h / 2f;
        Path keep = visible(s, w, h, scale, 0f, side);
        Region region = new Region();
        region.setPath(keep, new Region(0, 0, w, h));

        // the background, at ART_SCALE pixels per grid unit, into the tiles it touches (a copy of each, then swapped in)
        final float k = ART_SCALE / scale;
        Bitmap half = Bitmap.createScaledBitmap(shot, w / 2, h / 2, true);
        Bitmap small = Bitmap.createScaledBitmap(half, Math.round(w * k), Math.round(h * k), true);
        // with soft edges, so copies blend into each other: the shape shrunk by the feather, then blurred by it
        final float feather = 10f;  // tile pixels
        Path keepSmall = visible(s, w, h, scale, feather / k, side);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(k, k);
        keepSmall.transform(m);
        Bitmap piece = small.copy(Bitmap.Config.ARGB_8888, true);
        {
            Bitmap mask = Bitmap.createBitmap(piece.getWidth(), piece.getHeight(), Bitmap.Config.ARGB_8888);
            Paint mp = new Paint(Paint.ANTI_ALIAS_FLAG);
            mp.setColor(Color.BLACK);
            mp.setMaskFilter(new BlurMaskFilter(feather, BlurMaskFilter.Blur.NORMAL));
            new Canvas(mask).drawPath(keepSmall, mp);
            Paint in = new Paint();
            in.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            new Canvas(piece).drawBitmap(mask, 0, 0, in);
        }
        // grid position of the small picture's top left corner, in tile pixels
        final float originX = (cx - ux / scale) * ART_SCALE, originY = (cy - uy / scale) * ART_SCALE;
        int tx0 = (int) Math.floor(originX / TILE_PX), ty0 = (int) Math.floor(originY / TILE_PX);
        int tx1 = (int) Math.floor((originX + small.getWidth()) / TILE_PX), ty1 = (int) Math.floor((originY + small.getHeight()) / TILE_PX);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        if (backgroundFixed) tx1 = tx0 - 1;  // the background is the player's picture: no tiles from the screen
        for (int tx = tx0; tx <= tx1; ++tx)
            for (int ty = ty0; ty <= ty1; ++ty) {
                final int key = key(tx, ty);
                Bitmap old = cache.get(key);
                if (old == null && onDisk.contains(key)) old = BitmapFactory.decodeFile(tileFile(tx, ty).getPath());
                Bitmap t = old != null ? old.copy(Bitmap.Config.ARGB_8888, true) : Bitmap.createBitmap(TILE_PX, TILE_PX, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(t);
                c.translate(originX - tx * TILE_PX, originY - ty * TILE_PX);
                c.drawBitmap(piece, 0, 0, p);
                cache.put(key, t);
                onDisk.add(key);
                save(t, "bg_" + tx + "_" + ty);
                addTile(t, tx, ty);
                changed = true;
            }

        // icons not copied yet (or only a darker copy), from nodes whose whole icon shows
        final float r = ICON_RADIUS * scale;
        for (int i = 0; i < s.count; ++i) {
            int t = s.type[i];
            if (t < 0 || t >= TYPES || i == s.cursor) continue;
            int on = (s.bits[i] & (1 << s.who)) != 0 ? 1 : 0;
            float nx = ux + (s.x[i] - cx) * scale, ny = uy + (s.y[i] - cy) * scale;
            if (!inside(region, nx, ny, r)) continue;
            Bitmap icon = Bitmap.createBitmap(SPRITE_PX, SPRITE_PX, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(icon);
            c.drawBitmap(shot, new Rect((int) (nx - r), (int) (ny - r), (int) (nx + r), (int) (ny + r)), new RectF(0, 0, SPRITE_PX, SPRITE_PX), p);
            Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
            mask.setShader(new RadialGradient(SPRITE_PX / 2f, SPRITE_PX / 2f, SPRITE_PX / 2f, new int[]{Color.BLACK, Color.BLACK, 0},
                    new float[]{0f, 0.86f, 1f}, Shader.TileMode.CLAMP));
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            c.drawRect(0, 0, SPRITE_PX, SPRITE_PX, mask);
            final float l = light(icon);
            if (sprites[t][on] != null) continue;  // the first whole copy stays (a brighter one can be a stray piece of the cursor ring)
            sprites[t][on] = icon;
            spriteLight[t][on] = l;
            save(icon, "node_" + t + "_" + on);
            changed = true;
        }
        if (changed) {
            ++version;
            main.post(() -> listeners());
        }
    }

    private Runnable onChange;

    void setOnChange(Runnable r) {
        onChange = r;
    }

    private void listeners() {
        if (onChange != null) onChange.run();
    }

    /** 0 when the portrait panel is on the left, 1 on the right (its frame's two white sides found), -1 when neither. */
    private static int panelSide(Bitmap b) {
        final int w = b.getWidth(), h = b.getHeight();
        final int y0 = (int) (0.25f * h), y1 = (int) (0.42f * h);
        int best = -1;
        float bestScore = 0;
        for (int side = 0; side < 2; ++side) {
            float score = 255;
            for (float fx : FRAME_X[side]) {
                float edge = 0;  // the brightest column near where the frame's side should be
                for (int x = (int) (fx * w) - 5; x <= (int) (fx * w) + 5; ++x) {
                    if (x < 0 || x >= w) continue;
                    float sum = 0;
                    for (int y = y0; y < y1; y += 2) {
                        int c = b.getPixel(x, y);
                        sum += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3f;
                    }
                    edge = Math.max(edge, sum / ((y1 - y0 + 1) / 2));
                }
                score = Math.min(score, edge);
            }
            if (score > 190 && score > bestScore) {
                bestScore = score;
                best = side;
            }
        }
        return best;
    }

    /** A real portrait has light and dark in it (not the panel's even blue while it loads). */
    private static boolean looksLikePortrait(Bitmap b) {
        int lo = 255, hi = 0, bright = 0, n = 0;
        for (int y = 16; y < b.getHeight(); y += 16)
            for (int x = 16; x < b.getWidth(); x += 16) {
                int c = b.getPixel(x, y), l = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10;
                lo = Math.min(lo, l);
                hi = Math.max(hi, l);
                if (l > 150) ++bright;
                ++n;
            }
        return hi - lo > 120 && bright >= n / 10;
    }

    /**
     * The part of the picture that shows the grid itself, in picture pixels: all of it but the help box, the portrait panel and the
     * button hint, the cursor and its glowing links, and the name tags; `grow` pixels more taken off all round.
     */
    private static Path visible(Snapshot s, int w, int h, float scale, float grow, int side) {
        Path keep = new Path();
        keep.addRect(grow, 0.095f * h + grow, w - grow, h - grow, Path.Direction.CW);
        Path cut = new Path();
        if (side == 0) {
            cut.addRect(0, 0, 0.31f * w + grow, 0.565f * h + grow, Path.Direction.CW);
            cut.addRect(0, 0.905f * h - grow, 0.37f * w + grow, h, Path.Direction.CW);
        } else {
            cut.addRect(0.70f * w - grow, 0, w, 0.565f * h + grow, Path.Direction.CW);
            cut.addRect(0.645f * w - grow, 0.905f * h - grow, w, h, Path.Direction.CW);
        }
        final float ux = w / 2f, uy = h / 2f, cx = s.x[s.cursor], cy = s.y[s.cursor];
        cut.addCircle(ux, uy, 26f * scale + grow, Path.Direction.CW);
        for (int i = 0; i < s.linkA.length; ++i) {  // the cursor's links glow
            int a = s.linkA[i], b = s.linkB[i];
            if (a != s.cursor && b != s.cursor) continue;
            int o = a == s.cursor ? b : a;
            addThickLine(cut, ux, uy, ux + (s.x[o] - cx) * scale, uy + (s.y[o] - cy) * scale, 7f * scale + grow);
        }
        for (int k = 0; k < 7; ++k) {
            if (!s.joined[k] || s.positions[k] >= s.count) continue;
            float nx = ux + (s.x[s.positions[k]] - cx) * scale, ny = uy + (s.y[s.positions[k]] - cy) * scale;
            cut.addRect(nx + 6f * scale - grow, ny - 32f * scale - grow, nx + 95f * scale + grow, ny - 4f * scale + grow, Path.Direction.CW);
        }
        keep.op(cut, Path.Op.DIFFERENCE);
        return keep;
    }

    private static boolean inside(Region region, float x, float y, float r) {
        for (int a = 0; a < 8; ++a) {
            double t = a * Math.PI / 4;
            if (!region.contains((int) (x + r * Math.cos(t)), (int) (y + r * Math.sin(t)))) return false;
        }
        return region.contains((int) x, (int) y);
    }

    private static void addThickLine(Path p, float x1, float y1, float x2, float y2, float half) {
        float dx = x2 - x1, dy = y2 - y1, len = (float) Math.hypot(dx, dy);
        if (len < 1) return;
        float nx = -dy / len * half, ny = dx / len * half;
        p.moveTo(x1 + nx, y1 + ny);
        p.lineTo(x2 + nx, y2 + ny);
        p.lineTo(x2 - nx, y2 - ny);
        p.lineTo(x1 - nx, y1 - ny);
        p.close();
    }

    private void save(Bitmap b, String name) {
        File tmp = new File(dir, name + ".tmp"), f = new File(dir, name + ".png");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (IOException e) {
            return;
        }
        tmp.renameTo(f);
    }
}
