package com.ps2native.ffx;

/**
 * The airship's destination menu (talk to Cid on the bridge), read from the game's memory, and the button presses that drive it.
 *
 * Found from RAM dumps on 2026-12-04 (file 02, late game, every destination found):
 *  - while the menu is open the place (FfxMenu.PLACE) is 235, "Airship - Bridge" (the bridge itself is 342)
 *  - the menu's block is at 0xBB0400 (the same after closing and opening it again), known by its first words SIG; when the menu
 *    closes the memory is used for other things
 *  - block + DEPTH: 0 the first menu (List, Input, Search), 1 the screen chosen there, 2 "Proceed?" (Yes 0, No 1)
 *  - block + CURSOR: the cursor of the open menu (Input and Search keep the first menu's: 1 and 2), + CURSOR + 4 the list's row at
 *    depth 2; block + LAST: the open menu's last row (2 in the first menu, Input and Search; the list's last row in the list)
 *  - block + LIST_LAST: the destination list's last row, block + LIST: its destinations in order, a word each (the game's place
 *    numbers, PLACES)
 *  - block + MARK_X and + MARK_Z: where the chosen destination is on the game's world map (floats; north is +z, east is +x);
 *    + TRAIL_X and + TRAIL_Z: the 17 points of the dotted route the map draws to it from where the airship is, evenly spaced
 *  - in Search, block + SEARCH_X and + SEARCH_Y: the search cursor as Search shows it (X = x, Y = -z; + 0x1B4 the ground's
 *    height there), copies of the cursor's model (its position at +0x10 of the record the block's word at +0x37CC points to).
 *    Writing the model's position moves the cursor but leaves it stuck (the game keeps track of the ground under it), so the
 *    page moves it with the d-pad: held, it starts slowly (100 ms 1.5 units, 200 ms 7.2, 400 ms 20) and then goes about
 *    0.064 units a ms; X stops at 79.95 (found 2026-12-04)
 * The destination names are not in memory as text (the list's names come from elsewhere), so they are here with each place's
 * map position, read from the menu with the cursor on each row.
 */
final class Airship {
    static final int PLACE_MENU = 235;
    static final int BLOCK = 0xBB0400;
    private static final int[] SIG = {0, 0x14D80, 0x14E68, 0, 0, 0x14E7C};
    static final int DEPTH = 0x11C, CURSOR = 0x40, LAST = 0x64, LIST_LAST = 0x68, LIST = 0x6C, MARK_X = 0x190, MARK_Z = 0x198,
            TRAIL_X = 0x1CC, TRAIL_Z = 0x254, TRAIL_POINTS = 17;
    static final int TOP_LIST = 0, TOP_INPUT = 1, TOP_SEARCH = 2;
    static final int SEARCH_X = 0x1B0, SEARCH_Y = 0x1B8;
    static final float SEARCH_MIN = 4f, SEARCH_MAX = 79.9f, SEARCH_NEAR = 0.8f;

    /** A destination: the game's number for it, its name in the list, and where it is on the world map. */
    static final class Place {
        final int id;
        final String name;
        final float x, z;

        Place(int id, String name, float x, float z) {
            this.id = id;
            this.name = name;
            this.x = x;
            this.z = z;
        }
    }

    // in the order the game lists them
    static final Place[] PLACES = {
            new Place(0x10, "Sin", 37.866f, -23.143f),
            new Place(0x01, "Baaj Temple", 14.315f, -59.843f),
            new Place(0x02, "Besaid Island", 30.580f, -74.615f),
            new Place(0x16, "Besaid Falls", 30.580f, -74.615f),
            new Place(0x03, "Kilika Port", 33.675f, -71.946f),
            new Place(0x04, "Luca", 35.640f, -65.451f),
            new Place(0x05, "Mi'ihen Highroad", 36.889f, -58.531f),
            new Place(0x17, "Mi'ihen Ruins", 35.087f, -57.519f),
            new Place(0x15, "Mushroom Rock", 37.884f, -56.352f),
            new Place(0x18, "Battle Site", 41.497f, -58.689f),
            new Place(0x06, "Djose Highroad", 43.742f, -58.106f),
            new Place(0x07, "Moonflow", 46.584f, -47.681f),
            new Place(0x08, "Guadosalam", 41.311f, -43.869f),
            new Place(0x09, "Thunder Plains", 45.986f, -37.481f),
            new Place(0x0A, "Lake Macalania", 39.824f, -33.656f),
            new Place(0x0B, "Bikanel Island", 16.533f, -41.303f),
            new Place(0x19, "Sanubia Sands", 14.204f, -42.900f),
            new Place(0x12, "Highbridge", 35.414f, -32.793f),
            new Place(0x0D, "Calm Lands", 35.401f, -24.718f),
            new Place(0x11, "Omega Ruins", 72.036f, -36.379f),
            new Place(0x0E, "Mt. Gagazet", 36.888f, -15.859f),
            new Place(0x0F, "Zanarkand Ruins", 41.165f, -9.803f),
    };

    static Place place(int id) {
        for (Place p : PLACES) if (p.id == id) return p;
        return null;
    }

    /** What the menu shows now. */
    static final class State {
        int depth, cursor, under, last, listLast;
        int top;                  // the first menu's choice that is open (TOP_LIST in the list and at "Proceed?"), -1 at the first menu
        boolean inList;           // depth 1 in the destination list (not Input or Search)
        int[] ids = new int[0];  // the destination list
        float markX, markZ, fromX, fromZ;
        boolean route;            // the route (from, mark) is the list's: in the list, or at "Proceed?"
        float searchX, searchY;   // in Search, its cursor as the game shows it (X = x, Y = -z)
    }

    private static int block = -1;
    private static long lastSearch;

    /** The menu's block while the destination menu is open, else -1. */
    static int block() {
        if (DualActivity.peek1(FfxMenu.PLACE, 2) != PLACE_MENU) return -1;
        if (block >= 0 && isBlock(block)) return block;
        if (isBlock(BLOCK)) return block = BLOCK;
        // somewhere else this time: look for it (at most every 2 s)
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - lastSearch < 2000) return -1;
        lastSearch = now;
        byte[] sig = new byte[SIG.length * 4];
        for (int i = 0; i < SIG.length; ++i)
            for (int k = 0; k < 4; ++k) sig[4 * i + k] = (byte) (SIG[i] >> (8 * k));
        final int at = DualActivity.nativeFind(sig, 0x100000, 0x2000000);
        return block = at >= 0 && isBlock(at) ? at : -1;
    }

    private static boolean isBlock(int at) {
        byte[] b = DualActivity.nativePeekBytes(at, SIG.length * 4);
        if (b.length < SIG.length * 4) return false;
        for (int i = 0; i < SIG.length; ++i) if (u32(b, 4 * i) != SIG[i]) return false;
        final int depth = DualActivity.peek1(at + DEPTH, 4);
        return depth >= 0 && depth <= 2;
    }

    /** The menu as it is now, or null when it is not open. */
    static State read() {
        final int b = block();
        if (b < 0) return null;
        State s = new State();
        s.depth = DualActivity.peek1(b + DEPTH, 4);
        s.cursor = DualActivity.peek1(b + CURSOR, 4);
        s.under = DualActivity.peek1(b + CURSOR + 4, 4);
        s.last = DualActivity.peek1(b + LAST, 4);
        // the list is built when List is first chosen (until then it is one empty row); no destination is place 0
        final int listLast = s.listLast = DualActivity.peek1(b + LIST_LAST, 4);
        if (listLast >= 0 && listLast < 64) {
            byte[] ids = DualActivity.nativePeekBytes(b + LIST, 4 * (listLast + 1));
            int n = 0;
            int[] got = new int[ids.length / 4];
            for (int i = 0; i < got.length; ++i) {
                final int id = u32(ids, 4 * i);
                if (id != 0) got[n++] = id;
            }
            s.ids = java.util.Arrays.copyOf(got, n);
        }
        s.markX = f32(b + MARK_X);
        s.markZ = f32(b + MARK_Z);
        // where the airship is: one step back from the route's first point
        final float x0 = f32(b + TRAIL_X), x1 = f32(b + TRAIL_X + 4), z0 = f32(b + TRAIL_Z), z1 = f32(b + TRAIL_Z + 4);
        final boolean noRoute = x0 == 0 && x1 == 0 && z0 == 0 && z1 == 0;  // none drawn yet
        s.fromX = noRoute ? Float.NaN : 2 * x0 - x1;
        s.fromZ = noRoute ? Float.NaN : 2 * z0 - z1;
        s.inList = s.depth == 1 && s.last == listLast && listLast != TOP_SEARCH;
        s.top = s.depth == 0 ? -1 : s.inList || s.depth == 2 ? TOP_LIST : s.cursor;
        s.route = s.top == TOP_LIST;
        s.searchX = f32(b + SEARCH_X);
        s.searchY = f32(b + SEARCH_Y);
        return s;
    }

    /** The list's row now (the cursor in the list, or the row "Proceed?" asks about), or -1 outside the list. */
    static int row(State s) {
        if (s == null) return -1;
        if (s.inList) return s.cursor;
        if (s.depth == 2) return s.under;
        return -1;
    }

    // ---------------------------------------------------------------------------------------------------- presses

    /** Into the destination list from wherever the menu is (the first menu or "Proceed?"). Returns whether it is there. */
    static boolean toList() throws InterruptedException {
        for (int attempt = 0; attempt < 4; ++attempt) {
            State s = read();
            if (s == null) return false;
            if (s.inList) return true;
            if (s.depth == 2 || s.depth == 1) {  // "Proceed?" or Input/Search: back out
                DualActivity.press(DualActivity.CIRCLE);
                waitDepth(s.depth - 1, 1500);
                continue;
            }
            if (!moveTo(CURSOR, TOP_LIST)) return false;
            DualActivity.press(DualActivity.CROSS);
            waitDepth(1, 1500);
        }
        State s = read();
        return s != null && s.inList;
    }

    /** The list's cursor to the destination `id` (the main screen shows the route there). Returns null when it is there, else a message. */
    static String select(int id) throws InterruptedException {
        if (!toList()) return "The destination list did not open.";
        // the game builds the list as it opens
        int row = -1;
        for (int t = 0; t < 1000 && row < 0; t += 50) {
            final State s = read();
            if (s == null) return "The destination list did not open.";
            for (int i = 0; i < s.ids.length; ++i) if (s.ids[i] == id) row = i;
            if (row < 0 && s.ids.length > 0) break;
            if (row < 0) Thread.sleep(50);
        }
        if (row < 0) {
            final Place p = place(id);
            return (p != null ? p.name : "That place") + " is not in the list.";
        }
        return moveTo(CURSOR, row) ? null : "The list's cursor did not move.";
    }

    /** To the destination `id`: the cursor there, then X and Yes. Returns null when the airship is on its way, else a message. */
    static String fly(int id) throws InterruptedException {
        final String failed = select(id);
        if (failed != null) return failed;
        DualActivity.press(DualActivity.CROSS);
        if (!waitDepth(2, 1500)) return "The game did not ask to proceed.";
        Thread.sleep(250);
        if (!moveTo(CURSOR, 0)) return "Could not choose Yes.";
        DualActivity.press(DualActivity.CROSS);
        return null;
    }

    /** Input (a password) or Search (coordinates) on the first menu: they are done on the main screen. */
    static boolean open(int top) throws InterruptedException {
        for (int attempt = 0; attempt < 3; ++attempt) {
            State s = read();
            if (s == null) return false;
            if (s.depth == 1 && !s.inList && s.cursor == top) return true;
            if (s.depth > 0) {
                DualActivity.press(DualActivity.CIRCLE);
                waitDepth(s.depth - 1, 1500);
                continue;
            }
            if (!moveTo(CURSOR, top)) return false;
            DualActivity.press(DualActivity.CROSS);
            waitDepth(1, 1500);
        }
        return false;
    }

    /** In Search, its cursor to the game's X `x` and Y `y` (Y = -z), one axis at a time, holding the d-pad for about as long as the
     *  distance takes and then correcting. Returns null when it is there (within SEARCH_NEAR), else a message. */
    static String searchTo(float x, float y) throws InterruptedException {
        if (!open(TOP_SEARCH)) return "Search did not open.";
        final float[] to = {clamp(x), clamp(y)};
        final int[] at = {SEARCH_X, SEARCH_Y};
        for (int axis = 0; axis < 2; ++axis) {
            for (int step = 0; step < 8; ++step) {
                final int b = block();
                if (b < 0) return "The airship's menu closed.";
                final float now = f32(b + at[axis]), d = to[axis] - now;
                if (Math.abs(d) <= SEARCH_NEAR) break;
                final int dir = axis == 0 ? (d > 0 ? DualActivity.RIGHT : DualActivity.LEFT) : (d > 0 ? DualActivity.DOWN : DualActivity.UP);
                DualActivity.hold(dir, holdFor(Math.abs(d)));
                Thread.sleep(100);
                if (f32(b + at[axis]) == now) break;  // as far as it goes that way
            }
        }
        final State s = read();
        if (s == null) return "The airship's menu closed.";
        return Math.abs(s.searchX - to[0]) <= 2 * SEARCH_NEAR && Math.abs(s.searchY - to[1]) <= 2 * SEARCH_NEAR ? null
                : "The search cursor stopped short of that spot.";
    }

    private static float clamp(float v) {
        return Math.max(SEARCH_MIN, Math.min(SEARCH_MAX, v));
    }

    /** How long to hold the d-pad to move `d` units: a little short of it, so the next step corrects rather than comes back. */
    private static int holdFor(float d) {
        if (d < 1.6f) return 90;
        return (int) Math.min(2500, 88 + 0.9f * d / 0.064f);
    }

    /** Circle: one step back (out of the menu from the first one). */
    static void back() throws InterruptedException {
        DualActivity.press(DualActivity.CIRCLE);
    }

    private static boolean waitDepth(int depth, int ms) throws InterruptedException {
        for (int t = 0; t < ms; t += 50) {
            final int b = block();
            if (b < 0) return false;
            if (DualActivity.peek1(b + DEPTH, 4) == depth) return true;
            Thread.sleep(50);
        }
        return false;
    }

    /** Up and Down until the open menu's cursor is on `target` (at most three tries). */
    private static boolean moveTo(int offset, int target) throws InterruptedException {
        for (int attempt = 0; attempt < 3; ++attempt) {
            final int b = block();
            if (b < 0) return false;
            final int at = DualActivity.peek1(b + offset, 4), last = DualActivity.peek1(b + LAST, 4);
            if (target < 0 || target > last) return false;
            if (at == target) return true;
            for (int k = 0; k < Math.abs(target - at) && k < 64; ++k) DualActivity.press(target > at ? DualActivity.DOWN : DualActivity.UP);
            Thread.sleep(150);
        }
        final int b = block();
        return b >= 0 && DualActivity.peek1(b + offset, 4) == target;
    }

    private static float f32(int addr) {
        return Float.intBitsToFloat(DualActivity.peek1(addr, 4));
    }

    private static int u32(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24;
    }
}
