package com.ps2native.ffx;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Using spheres and moving on the Sphere Grid from the live map, by driving the game's own grid the way a player would (the game
 * does the rest: what a node gives, what it costs, whether it is allowed at all). Runs on the presses thread; every step checks
 * where the game got to and backs out when something is not as expected.
 *
 * The game's grid (FFX US, from RAM dumps with it open; addresses relative to node 0's record, which is found by its position):
 *  - the menu state (0x323B7C) is 29 while the grid is open
 *  - STATE: 255 on the grid (looking around, choosing a node, moving), 7 the Move/Use menu, 8 the sphere list
 *  - MENU: the Move/Use cursor (0 Move, 1 Use)
 *  - LIST: the sphere list's cursor (u16); its entries follow at ENTRIES, 12 bytes each, the sphere's item number first
 *  - CURSOR: the node the grid's cursor is on (u16). Using a sphere puts it on a node that sphere can open; X activates it. In Move it
 *    steps node to node along the links with the d-pad (diagonals are two directions at once); X moves there.
 *  - PICKING: 1 while choosing a node (Use) or moving
 * From the grid: Circle, then Up and X on "Exit to Menu?" go back to the main menu (state 5); Circle closes it.
 */
final class SphereActions {
    static final int MENU_SPHERE_GRID = 29, MENU_MAIN = 5, MENU_PICK = 7, CHAR_CURSOR = 0x67F874;
    static final int STATE = -0x80E, MENU = -0x1836, LIST = -0x14F6, ENTRIES = -0x14C6, CURSOR = 0xFAFE, PICKING = 0xFD6D;
    static final int STATE_GRID = 255, STATE_MENU = 7, STATE_LIST = 8;
    static final int POWER = 0x2046, MANA = 0x2047, SPEED = 0x2048, ABILITY = 0x2049, FORTUNE = 0x204A, KEY1 = 0x2051, KEY2 = 0x2052,
            KEY3 = 0x2053, KEY4 = 0x2054;

    private SphereActions() {
    }

    /** The sphere that activates a node of this type (from the game's sphere descriptions), or 0 for none (empty nodes). */
    static int sphereFor(int type) {
        if (type == 39) return KEY1;
        if (type == 40) return KEY2;
        if (type == 0) return KEY3;
        if (type == 41) return KEY4;
        if (type == 1) return 0;
        if ((type >= 2 && type <= 9) || type == 34 || type == 35) return POWER;    // strength, defense, HP
        if ((type >= 10 && type <= 17) || (type >= 36 && type <= 38)) return MANA; // magic, magic defense, MP
        if ((type >= 18 && type <= 21) || (type >= 26 && type <= 33)) return SPEED; // agility, evasion, accuracy
        if (type >= 22 && type <= 25) return FORTUNE;                              // luck
        if (type >= 42 && type <= 118) return ABILITY;
        return 0;
    }

    static boolean isLock(int type) {
        return type == 0 || (type >= 39 && type <= 41);
    }

    static boolean linked(SphereGridView g, int a, int b) {
        for (int i = 0; i < g.linkCount(); ++i)
            if ((g.linkA(i) == a && g.linkB(i) == b) || (g.linkA(i) == b && g.linkB(i) == a)) return true;
        return false;
    }

    /** The shortest way from one node to another along the links, not through locks; null when there is none. */
    static int[] path(SphereGridView g, int from, int to) {
        final int n = g.nodeCount();
        if (from < 0 || to < 0 || from >= n || to >= n) return null;
        int[] prev = new int[n];
        Arrays.fill(prev, -2);
        prev[from] = -1;
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(from);
        while (!queue.isEmpty()) {
            int at = queue.poll();
            if (at == to) break;
            for (int i = 0; i < g.linkCount(); ++i) {
                int other = g.linkA(i) == at ? g.linkB(i) : g.linkB(i) == at ? g.linkA(i) : -1;
                if (other < 0 || prev[other] != -2 || isLock(g.type(other))) continue;
                prev[other] = at;
                queue.add(other);
            }
        }
        if (prev[to] == -2) return null;
        int len = 0;
        for (int at = to; at != -1; at = prev[at]) ++len;
        int[] out = new int[len];
        for (int at = to, k = len - 1; at != -1; at = prev[at], --k) out[k] = at;
        return out;
    }

    // ---------------------------------------------------------------------------------------------------- without the game's menu
    //
    // What the game's grid does, found by watching its writes (ANDROID_PLAN.md), done straight to the save data, with the game's own
    // routines for the rest, called between frames (DualActivity.nativeGuestCall, kernel.cpp run_host_calls):
    //  - activating: the node's character bit (an opened lock becomes an empty node instead), one sphere fewer, the sphere's bit in the
    //    used-items table; then the game recalculates the character (RECALCULATE), which adds up every node they have activated:
    //    stats, HP, MP and the abilities they know
    //  - moving: the cheapest way there, each link a quarter S.LV when the character has been along it before (their bit in the
    //    link's byte from LINKS) and a whole one when not, rounded up; the game's own routine takes the S.LV (SPEND); then the new
    //    position and the links along the way marked as theirs

    static final int RECALCULATE = 0x001BD9C8, SPEND = 0x001BD8E0;  // (character) and (character, S.LV)
    // the game's own inventory change (item, count change): takes one with -1, sets the item's bit in the used-items table, and is
    // what the Item screen uses, so a last one goes out of the list the game's way
    static final int ITEM_CHANGE = 0x001BEC38;
    static final int LINKS = 0x318ECC, USED_ITEMS = 0x31A4CC, CHARACTERS = 0x31B8AC, CHARACTER_SIZE = 0x94, SLV = 0x3B;

    /** Runs a game routine at the next frame and waits for it: its v0, or -1 when it did not run in time. */
    static long guestCall(int address, int a0, int a1) throws InterruptedException {
        return guestCall(address, a0, a1, 0);
    }

    static long guestCall(int address, int a0, int a1, int a2) throws InterruptedException {
        final int id = DualActivity.nativeGuestCall(address, a0, a1, a2, 0);
        for (int t = 0; t < 100; ++t) {
            long r = DualActivity.nativeGuestResult(id);
            if (r >= 0) return r;
            Thread.sleep(20);
        }
        return -1;
    }

    /** The inventory slot holding item `id`, or -1. */
    static int itemSlot(int id) {
        byte[] ids = DualActivity.nativePeekBytes(FfxMenu.INV_IDS, FfxMenu.INV_SLOTS * 2);
        for (int i = 0; 2 * i + 1 < ids.length; ++i) if (((ids[2 * i] & 0xFF) | (ids[2 * i + 1] & 0xFF) << 8) == id) return i;
        return -1;
    }

    /**
     * Activates `node` for `who` with `sphere` without opening any menu. Returns null when done, a message when it can not be done.
     */
    static String activateDirect(SphereGridView g, int who, int node, int sphere) throws InterruptedException {
        final int bit = 1 << who, at = g.position(who), type = g.type(node);
        // the node they stand on, or one linked to it (the game's Use takes both)
        if (node != at && !linked(g, at, node)) return "That node is not next to where they stand.";
        if (sphereFor(type) != sphere) return "That sphere does not fit that node.";
        if (!isLock(type) && (g.activatedBits(node) & bit) != 0) return "Already activated.";
        final int slot = itemSlot(sphere), count = slot < 0 ? 0 : DualActivity.peek1(FfxMenu.INV_COUNTS + slot, 1);
        if (count <= 0) return "None of that sphere left.";
        final int flags = SphereGridView.NODES + 2 * node;
        if (isLock(type)) DualActivity.nativePoke(flags, 1, 1);  // an opened lock is an empty node
        else DualActivity.nativePoke(flags + 1, 1, DualActivity.peek1(flags + 1, 1) | bit);
        if (guestCall(ITEM_CHANGE, sphere, -1) < 0) return "Activated, but the sphere was not taken yet.";
        if (guestCall(RECALCULATE, who, 0) < 0) return "Activated, but the game did not recalculate yet.";
        return null;
    }

    /** The cheapest way and its cost in S.LV (the game's rule, see above), or null when there is no way (locks block it). */
    static int[] cheapestPath(SphereGridView g, int who, int from, int to, int[] costOut) {
        final int n = g.nodeCount(), bit = 1 << who;
        byte[] travelled = DualActivity.nativePeekBytes(LINKS, g.linkCount());
        int[] dist = new int[n], prev = new int[n];
        Arrays.fill(dist, Integer.MAX_VALUE);
        Arrays.fill(prev, -1);
        boolean[] done = new boolean[n];
        dist[from] = 0;
        for (;;) {
            int u = -1;
            for (int i = 0; i < n; ++i) if (!done[i] && dist[i] != Integer.MAX_VALUE && (u < 0 || dist[i] < dist[u])) u = i;
            if (u < 0 || u == to) break;
            done[u] = true;
            for (int l = 0; l < g.linkCount(); ++l) {
                int v = g.linkA(l) == u ? g.linkB(l) : g.linkB(l) == u ? g.linkA(l) : -1;
                if (v < 0 || done[v] || isLock(g.type(v))) continue;
                int w = l < travelled.length && (travelled[l] & bit) != 0 ? 1 : 4;
                if (dist[u] + w < dist[v]) {
                    dist[v] = dist[u] + w;
                    prev[v] = u;
                }
            }
        }
        if (dist[to] == Integer.MAX_VALUE) return null;
        int len = 0;
        for (int at = to; at != -1; at = prev[at]) ++len;
        int[] way = new int[len];
        for (int at = to, k = len - 1; at != -1; at = prev[at], --k) way[k] = at;
        costOut[0] = (dist[to] + 3) / 4;
        return way;
    }

    /** Moves `who` to `node` without opening any menu. Returns null when done, otherwise a message. */
    static String moveDirect(SphereGridView g, int who, int node) throws InterruptedException {
        final int at = g.position(who), bit = 1 << who;
        if (node == at) return "Already there.";
        int[] cost = new int[1];
        int[] way = cheapestPath(g, who, at, node, cost);
        if (way == null) return "There is no way there (locks are in the way).";
        final int slv = DualActivity.peek1(CHARACTERS + CHARACTER_SIZE * who + SLV, 1);
        if (cost[0] > slv) return "Not enough S.LV (" + cost[0] + " needed, " + slv + " left).";
        if (cost[0] > 0 && guestCall(SPEND, who, cost[0]) != 0) return "The game did not take the S.LV.";
        DualActivity.nativePoke(SphereGridView.POSITIONS + 2 * who, 2, node);
        for (int k = 1; k < way.length; ++k) {
            for (int l = 0; l < g.linkCount(); ++l) {
                if (!((g.linkA(l) == way[k - 1] && g.linkB(l) == way[k]) || (g.linkA(l) == way[k] && g.linkB(l) == way[k - 1]))) continue;
                DualActivity.nativePoke(LINKS + l, 1, DualActivity.peek1(LINKS + l, 1) | bit);
                break;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------------- special spheres
    //
    // Where each one reaches, found by using them in the game's grid (ANDROID_PLAN.md):
    //  - Attribute, Special, Skill, Wht Magic, Blk Magic: anywhere, a node of their kind an ally has activated and this one has not;
    //    activates it like a Power Sphere would
    //  - Master: anywhere, any node that is not empty, not a lock and not theirs yet
    //  - HP, MP, Strength...: the empty node they stand on or a linked one; it becomes that sphere's best node (HP +300, MP +40, +4)
    //  - Clear: a linked stat node (not an ability, not where they stand); it becomes empty and nobody has it any more
    //  - Return: a node they activated; Friend: where a party member stands; Teleport: a node an ally activated; Warp: any node.
    //    These only move them: no S.LV, no links marked.
    // Every one takes the sphere with the game's inventory change (one fewer, its used bit).

    static final int ATTRIBUTE = 0x204B, SPECIAL = 0x204C, SKILL = 0x204D, WHITE = 0x204E, BLACK = 0x204F, MASTER = 0x2050;
    static final int HP_SPHERE = 0x2055, LUCK_SPHERE = 0x205E, CLEAR = 0x205F, RETURN = 0x2060, FRIEND = 0x2061, TELEPORT = 0x2062,
            WARP = 0x2063;
    /** What each fill sphere (HP to Luck, in item order) makes of an empty node. */
    private static final int[] FILLS = {35, 36, 5, 9, 13, 17, 21, 29, 33, 25};
    static final int[] SPECIALS = {ATTRIBUTE, SPECIAL, SKILL, WHITE, BLACK, MASTER, 0x2055, 0x2056, 0x2057, 0x2058, 0x2059, 0x205A,
            0x205B, 0x205C, 0x205D, LUCK_SPHERE, CLEAR, RETURN, FRIEND, TELEPORT, WARP};

    /** The node a fill sphere makes of an empty one, or -1. */
    static int fillType(int sphere) {
        return sphere >= HP_SPHERE && sphere <= LUCK_SPHERE ? FILLS[sphere - HP_SPHERE] : -1;
    }

    static boolean isStat(int type) {
        return type >= 2 && type <= 38;
    }

    private static boolean ofKind(int sphere, int type) {
        switch (sphere) {
            case ATTRIBUTE: return isStat(type);
            case SPECIAL: return type >= 58 && type <= 77;
            case SKILL: return type >= 42 && type <= 57;
            case WHITE: return type >= 78 && type <= 99;
            case BLACK: return type >= 100 && type <= 118;
            default: return false;
        }
    }

    /** Whether `sphere` (one of SPECIALS) can be used by `who` on `node`; `party` has a bit per character in the party. */
    static boolean fits(SphereGridView g, int who, int node, int sphere, int party) {
        final int at = g.position(who), type = g.type(node), bits = g.activatedBits(node), self = 1 << who, allies = bits & 0x7F & ~self;
        final boolean mine = (bits & self) != 0, near = node != at && linked(g, at, node);
        switch (sphere) {
            case ATTRIBUTE: case SPECIAL: case SKILL: case WHITE: case BLACK:
                return ofKind(sphere, type) && allies != 0 && !mine;
            case MASTER: return type != 1 && !isLock(type) && !mine;
            case CLEAR: return near && isStat(type);
            case RETURN: return node != at && mine;
            case TELEPORT: return node != at && allies != 0;
            case WARP: return node != at && !isLock(type);
            case FRIEND:
                if (node == at) return false;
                for (int k = 0; k < 7; ++k) if (k != who && (party & (1 << k)) != 0 && g.position(k) == node) return true;
                return false;
            default:
                return sphere >= HP_SPHERE && sphere <= LUCK_SPHERE && type == 1 && (node == at || near);
        }
    }

    /** Uses special sphere `sphere` for `who` on `node` without any menu. Returns null when done, otherwise a message. */
    static String useSpecial(SphereGridView g, int who, int node, int sphere, int party) throws InterruptedException {
        if (!fits(g, who, node, sphere, party)) return "That sphere can't be used there.";
        final int slot = itemSlot(sphere), count = slot < 0 ? 0 : DualActivity.peek1(FfxMenu.INV_COUNTS + slot, 1);
        if (count <= 0) return "None of that sphere left.";
        final int flags = SphereGridView.NODES + 2 * node, bits = g.activatedBits(node);
        int recalc = 0;  // who to recalculate afterwards
        if (sphere >= ATTRIBUTE && sphere <= MASTER) {
            DualActivity.nativePoke(flags + 1, 1, DualActivity.peek1(flags + 1, 1) | (1 << who));
            recalc = 1 << who;
        } else if (sphere >= HP_SPHERE && sphere <= LUCK_SPHERE) {
            DualActivity.nativePoke(flags, 1, FILLS[sphere - HP_SPHERE]);
        } else if (sphere == CLEAR) {
            DualActivity.nativePoke(flags, 1, 1);
            DualActivity.nativePoke(flags + 1, 1, 0);
            recalc = bits & 0x7F;
        } else {
            DualActivity.nativePoke(SphereGridView.POSITIONS + 2 * who, 2, node);
        }
        if (guestCall(ITEM_CHANGE, sphere, -1) < 0) return "Done, but the sphere was not taken yet.";
        for (int k = 0; k < 7; ++k)
            if ((recalc & (1 << k)) != 0 && guestCall(RECALCULATE, k, 0) < 0) return "Done, but the game did not recalculate yet.";
        return null;
    }

    // ---------------------------------------------------------------------------------------------------- copying the grid's art

    /**
     * Opens the game's grid for `who` and moves its cursor over the whole grid, a pause in each part, so GridArt copies all of it
     * (the background, every node's icon). In the game's grid the d-pad moves the cursor to the nearest node in that direction,
     * linked or not. `progress` gets the share done (0 to 1). Returns null when done, otherwise a message.
     */
    static String sweepGrid(SphereGridView g, GridArt art, int who, java.util.function.Consumer<Float> progress) throws InterruptedException {
        final int base = openGrid(g, who);
        if (base < 0) {
            closeMenu();
            return "The Sphere Grid could not be opened right now.";
        }
        try {
            // one node in each part of the grid, row by row (back and forth): parts a little smaller than what the screen shows
            float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
            for (int i = 0; i < g.nodeCount(); ++i) {
                x0 = Math.min(x0, g.nodeX(i));
                y0 = Math.min(y0, g.nodeY(i));
                x1 = Math.max(x1, g.nodeX(i));
                y1 = Math.max(y1, g.nodeY(i));
            }
            final float cw = 330f, ch = 230f;
            java.util.ArrayList<Integer> stops = new java.util.ArrayList<>();
            int row = 0;
            for (float cy = y0; cy <= y1 + ch / 2; cy += ch, ++row) {
                java.util.ArrayList<Integer> line = new java.util.ArrayList<>();
                for (float cx = x0; cx <= x1 + cw / 2; cx += cw) {
                    int best = -1;
                    float bestD = Float.MAX_VALUE;
                    for (int i = 0; i < g.nodeCount(); ++i) {
                        float dx = g.nodeX(i) - cx, dy = g.nodeY(i) - cy;
                        if (Math.abs(dx) > cw * 0.75f || Math.abs(dy) > ch * 0.75f) continue;
                        float d = dx * dx + dy * dy;
                        if (d < bestD) {
                            bestD = d;
                            best = i;
                        }
                    }
                    if (best >= 0 && !stops.contains(best) && !line.contains(best)) line.add(best);
                }
                if (row % 2 == 1) java.util.Collections.reverse(line);
                stops.addAll(line);
            }
            int party = 0;
            for (int k = 0; k < 7; ++k) if (FfxMenu.joined(k)) ++party;
            final float steps = stops.size() + party + 10;
            for (int k = 0; k < stops.size(); ++k) {
                if (peek(FfxMenu.MENU_STATE, 1) != MENU_SPHERE_GRID) return "The game's grid closed.";
                final int stop = stops.get(k);
                lookAt(g, base, stop);
                waitForShot(art);
                // the cursor ring hides its own node: one node over (toward the clear side of the screen) and again
                DualActivity.press(g.nodeX(stop) < -1000 ? DualActivity.RIGHT : DualActivity.LEFT);
                waitForShot(art);
                progress.accept((k + 1) / steps);
            }
            // what is still not copied (at nodes and halfway along links): from a node beside it, so it shows on the clear side
            java.util.ArrayList<float[]> gaps = new java.util.ArrayList<>();
            for (int i = 0; i < g.nodeCount(); ++i) gaps.add(new float[]{g.nodeX(i), g.nodeY(i)});
            for (int i = 0; i < g.linkCount(); ++i)
                gaps.add(new float[]{(g.nodeX(g.linkA(i)) + g.nodeX(g.linkB(i))) / 2, (g.nodeY(g.linkA(i)) + g.nodeY(g.linkB(i))) / 2});
            int extra = 0;
            for (float[] gap : gaps) {
                if (extra >= 40 || art.covered(gap[0], gap[1])) continue;
                final boolean west = gap[0] < -1000;
                int best = -1;
                float bestD = Float.MAX_VALUE;
                for (int i = 0; i < g.nodeCount(); ++i) {
                    float dx = west ? g.nodeX(i) - gap[0] : gap[0] - g.nodeX(i), dy = gap[1] - g.nodeY(i);
                    if (dx < 70 || dx > 220 || Math.abs(dy) > 120) continue;
                    float d = Math.abs(dx - 140) + Math.abs(dy);
                    if (d < bestD) {
                        bestD = d;
                        best = i;
                    }
                }
                if (best < 0) continue;
                lookAt(g, base, best);
                waitForShot(art);
                ++extra;
                progress.accept((stops.size() + Math.min(10, extra / 4f)) / steps);
            }
            // everyone's portrait: R1 goes to the next character's grid
            for (int k = 1; k < party; ++k) {
                DualActivity.press(DualActivity.R1);
                waitForShot(art);
                Thread.sleep(600);
                waitForShot(art);  // a second look, in case the first was taken while the portrait changed over
                progress.accept((stops.size() + 10 + k) / steps);
            }
            return null;
        } finally {
            closeGrid(base);
        }
    }

    /**
     * Opens the game's grid on each character in `who` in turn (R1 goes to the next character's grid) and stays until GridArt has
     * copied the portrait from the grid's panel: for those who joined after the art was copied, or whose grid the game has not shown
     * (the map's own Activate and Move do not open it). Returns null when done, otherwise a message.
     */
    static String copyPortraits(SphereGridView g, GridArt art, int[] who) throws InterruptedException {
        if (who.length == 0) return null;
        final int base = openGrid(g, who[0]);
        if (base < 0) {
            closeMenu();
            return "The Sphere Grid could not be opened right now.";
        }
        try {
            for (int k : who) {
                for (int n = 0; n < 7 && peek(base + GridArt.GRID_WHO, 1) != k; ++n) {
                    DualActivity.press(DualActivity.R1);
                    Thread.sleep(700);
                }
                if (peek(base + GridArt.GRID_WHO, 1) != k) continue;
                waitForShot(art);
                Thread.sleep(600);
                waitForShot(art);  // a second look, in case the first was taken while the portrait changed over
            }
            return null;
        } finally {
            closeGrid(base);
        }
    }

    /** Until GridArt has taken and looked at another picture (the camera has settled), at most 4 s. */
    private static void waitForShot(GridArt art) throws InterruptedException {
        final int before = art.shots();
        for (int t = 0; t < 40 && art.shots() == before; ++t) Thread.sleep(100);
    }

    /** The game's grid cursor toward `target`, one d-pad press at a time, until it is there or stops getting closer. */
    private static void lookAt(SphereGridView g, int base, int target) throws InterruptedException {
        int stuck = 0;
        for (int step = 0; step < 60 && stuck < 3; ++step) {
            final int at = peek(base + CURSOR, 2);
            if (at == target || at >= g.nodeCount()) return;
            final double dx = g.nodeX(target) - g.nodeX(at), dy = g.nodeY(target) - g.nodeY(at), far = Math.hypot(dx, dy);
            if (far < 60) return;  // close enough: the screen shows it all
            final double angle = Math.atan2(dy, dx);
            boolean closer = false;
            for (double a : new double[]{angle, angle + Math.PI / 4, angle - Math.PI / 4}) {
                DualActivity.press(direction(a));
                Thread.sleep(170);
                int now = peek(base + CURSOR, 2);
                if (now != at && now < g.nodeCount() && Math.hypot(g.nodeX(target) - g.nodeX(now), g.nodeY(target) - g.nodeY(now)) < far) {
                    closer = true;
                    break;
                }
            }
            stuck = closer ? 0 : stuck + 1;
        }
    }

    // ---------------------------------------------------------------------------------------------------- the two actions

    /** Activates `node` for character `who` with sphere `sphere` (the node is next to where they stand). Returns what happened. */
    static String activate(SphereGridView g, int who, int node, int sphere, String sphereName) throws InterruptedException {
        int base = openGrid(g, who);
        if (base < 0) {
            closeMenu();
            return "The Sphere Grid could not be opened right now.";
        }
        int typeBefore = -1;
        try {
            if (!openMenu(base, 1)) return "The grid's Use command did not open.";
            int row = listRow(base, sphere);
            if (row < 0) return "No " + sphereName + " in the sphere list.";
            if (!moveTo(base + LIST, 2, row, DualActivity.UP, DualActivity.DOWN)) return "Could not pick the " + sphereName + ".";
            DualActivity.press(DualActivity.CROSS);
            Thread.sleep(900);
            if (peek(base + PICKING, 1) != 1) return "The " + sphereName + " can't be used there now.";
            if (!steer(g, base, node, false)) return "The game would not choose that node with the " + sphereName + ".";
            typeBefore = peek(SphereGridView.NODES + 2 * node, 1);
            DualActivity.press(DualActivity.CROSS);
            for (int i = 0; i < 20 && !activated(who, node, typeBefore); ++i) Thread.sleep(150);
            Thread.sleep(600);
        } finally {
            closeGrid(base);
        }
        // done when the node is theirs, or (a lock) when it has become something else: an opened lock is an empty node. Looked at
        // after the grid closes too, in case the game only writes it then.
        for (int i = 0; i < 20; ++i) {
            if (activated(who, node, typeBefore)) return null;
            Thread.sleep(150);
        }
        return "The node was not activated.";
    }

    private static boolean activated(int who, int node, int typeBefore) {
        return (peek(SphereGridView.NODES + 2 * node + 1, 1) & (1 << who)) != 0 || peek(SphereGridView.NODES + 2 * node, 1) != typeBefore;
    }

    /** Moves character `who` to `node` along the links. Returns what happened, or null when they are there. */
    static String move(SphereGridView g, int who, int node) throws InterruptedException {
        int base = openGrid(g, who);
        if (base < 0) {
            closeMenu();
            return "The Sphere Grid could not be opened right now.";
        }
        try {
            if (!openMenu(base, 0)) return "The grid's Move command did not open.";
            Thread.sleep(400);
            if (peek(base + PICKING, 1) != 1) return "Moving isn't possible right now.";
            if (!steer(g, base, node, true)) return "Couldn't get there (not enough S.LV, or the way is blocked).";
            DualActivity.press(DualActivity.CROSS);
            Thread.sleep(1500);  // the character walks there
        } finally {
            closeGrid(base);
        }
        // the game writes where the character stands when the grid closes
        for (int i = 0; i < 20; ++i) {
            if (peek(SphereGridView.POSITIONS + 2 * who, 2) == node) return null;
            Thread.sleep(150);
        }
        return "The move did not happen.";
    }

    // ---------------------------------------------------------------------------------------------------- the game's grid

    /** The game's menu, Sphere Grid, the character: the node records' address once that character's grid shows, or -1. */
    private static int openGrid(SphereGridView g, int who) throws InterruptedException {
        for (int attempt = 0; attempt < 3 && peek(FfxMenu.MENU_OPEN, 1) == 0; ++attempt) {
            DualActivity.press(DualActivity.TRIANGLE);
            waitFor(FfxMenu.MENU_OPEN, 1, 1, 1500);
        }
        if (peek(FfxMenu.MENU_OPEN, 1) == 0) return -1;
        waitFor(FfxMenu.MENU_STATE, 1, MENU_MAIN, 2000);
        Thread.sleep(600);  // the menu's opening animation
        if (!moveTo(FfxMenu.MENU_CURSOR, 1, FfxMenu.CMD_SPHERE, DualActivity.UP, DualActivity.DOWN)) return -1;
        // the character picker (an X during the menu's animation is not taken, so again if it does not come); its cursor goes back to
        // the last one picked as it opens, so it is only moved once the picker is there
        boolean picker = false;
        for (int attempt = 0; attempt < 3 && !picker; ++attempt) {
            if (peek(FfxMenu.MENU_STATE, 1) == MENU_MAIN) DualActivity.press(DualActivity.CROSS);
            picker = waitFor(FfxMenu.MENU_STATE, 1, MENU_PICK, 1200);
        }
        if (!picker) return -1;
        Thread.sleep(400);
        byte[] order = DualActivity.nativePeekBytes(FfxMenu.PARTY_ORDER, 8);
        int row = -1;
        // the first match: the list ends in zeros, and 0 is also Tidus
        for (int i = 0; i < order.length && row < 0 && (order[i] & 0xFF) != 0xFF; ++i) if ((order[i] & 0xFF) == who) row = i;
        if (row < 0 || !moveTo(CHAR_CURSOR, 1, row, DualActivity.UP, DualActivity.DOWN)) return -1;
        Thread.sleep(250);
        if (peek(CHAR_CURSOR, 1) != row) return -1;
        DualActivity.press(DualActivity.CROSS);
        final int at = g.position(who);
        for (int i = 0; i < 40; ++i) {
            Thread.sleep(200);
            if (peek(FfxMenu.MENU_STATE, 1) != MENU_SPHERE_GRID) continue;
            int base = SphereGridView.findNodeTable();
            if (base >= 0 && peek(base + STATE, 1) == STATE_GRID && peek(base + CURSOR, 2) == at) {
                Thread.sleep(1000);  // the grid's opening
                return base;
            }
        }
        return -1;
    }

    /** X on the character's node, then Move (0) or Use (1) in the menu that opens. */
    private static boolean openMenu(int base, int entry) throws InterruptedException {
        boolean open = false;
        for (int attempt = 0; attempt < 3 && !open; ++attempt) {  // an X while the grid is still settling is not taken
            DualActivity.press(DualActivity.CROSS);
            open = waitFor(base + STATE, 1, STATE_MENU, 1200);
        }
        if (!open) return false;
        Thread.sleep(200);
        if (!moveTo(base + MENU, 1, entry, DualActivity.UP, DualActivity.DOWN)) return false;
        DualActivity.press(DualActivity.CROSS);
        if (entry == 1) {
            if (!waitFor(base + STATE, 1, STATE_LIST, 2000)) return false;
            Thread.sleep(200);
        }
        return true;
    }

    /** The sphere list's row holding sphere `id`, or -1. */
    private static int listRow(int base, int id) {
        int count = Math.min(64, peek(base + LIST + 6, 2));
        byte[] e = DualActivity.nativePeekBytes(base + ENTRIES, 12 * count);
        for (int r = 0; r * 12 + 1 < e.length; ++r) if (((e[r * 12] & 0xFF) | (e[r * 12 + 1] & 0xFF) << 8) == id) return r;
        return -1;
    }

    /**
     * Steps the grid's cursor to `target`: each step toward the next node on the way (the first part of the link, an arc's tangent),
     * then a look at where it went; the way is worked out again from wherever it is. `alongLinks` (Move) follows the path; otherwise
     * (choosing a node for a sphere) it just heads for the target.
     */
    private static boolean steer(SphereGridView g, int base, int target, boolean alongLinks) throws InterruptedException {
        for (int presses = 0; presses < 60; ++presses) {
            int at = peek(base + CURSOR, 2);
            if (at == target) return true;
            if (at < 0 || at >= g.nodeCount()) return false;
            int next = target;
            if (alongLinks) {
                int[] way = path(g, at, target);
                if (way == null || way.length < 2) return false;
                next = way[1];
            }
            double angle = departure(g, at, next);
            boolean moved = false;
            for (double tryAngle : new double[]{angle, angle + Math.PI / 4, angle - Math.PI / 4}) {
                DualActivity.press(direction(tryAngle));
                Thread.sleep(250);
                int now = peek(base + CURSOR, 2);
                if (now != at) {
                    moved = true;
                    break;
                }
            }
            if (!moved) return false;
        }
        return peek(base + CURSOR, 2) == target;
    }

    /** The direction (radians, screen axes: y down) in which the link from `a` to `b` leaves `a`. */
    private static double departure(SphereGridView g, int a, int b) {
        float ax = g.nodeX(a), ay = g.nodeY(a), bx = g.nodeX(b), by = g.nodeY(b);
        for (int i = 0; i < g.linkCount(); ++i) {
            if (!((g.linkA(i) == a && g.linkB(i) == b) || (g.linkA(i) == b && g.linkB(i) == a))) continue;
            int arc = g.linkArc(i);
            if (arc < 0 || arc >= g.nodeCount()) break;
            // an arc: leaves along the tangent, the side that heads toward b
            double rx = ax - g.nodeX(arc), ry = ay - g.nodeY(arc), tx = -ry, ty = rx;
            if (tx * (bx - ax) + ty * (by - ay) < 0) {
                tx = -tx;
                ty = -ty;
            }
            return Math.atan2(ty, tx);
        }
        return Math.atan2(by - ay, bx - ax);
    }

    /** The d-pad buttons nearest a direction: one of eight (diagonals are two buttons). */
    private static int direction(double angle) {
        int k = (int) Math.round(angle / (Math.PI / 4));
        k = ((k % 8) + 8) % 8;  // 0 right, 2 down, 4 left, 6 up
        switch (k) {
            case 0: return DualActivity.RIGHT;
            case 1: return DualActivity.DOWN | DualActivity.RIGHT;
            case 2: return DualActivity.DOWN;
            case 3: return DualActivity.DOWN | DualActivity.LEFT;
            case 4: return DualActivity.LEFT;
            case 5: return DualActivity.UP | DualActivity.LEFT;
            case 6: return DualActivity.UP;
            default: return DualActivity.UP | DualActivity.RIGHT;
        }
    }

    /** Back out of whatever part of the grid is showing, leave the grid (Yes on "Exit to Menu?") and close the menu. */
    private static void closeGrid(int base) throws InterruptedException {
        int backs = 0;  // Circles while choosing a node or moving (the flag can stay set afterwards, so at most two)
        for (int i = 0; i < 8 && peek(FfxMenu.MENU_STATE, 1) == MENU_SPHERE_GRID; ++i) {
            int state = peek(base + STATE, 1);
            boolean picking = state == STATE_GRID && peek(base + PICKING, 1) == 1 && backs < 2;
            if (picking) ++backs;
            if (state == STATE_MENU || state == STATE_LIST || picking) {
                DualActivity.press(DualActivity.CIRCLE);
                Thread.sleep(600);
                continue;
            }
            DualActivity.press(DualActivity.CIRCLE);  // "Exit to Menu?" with No chosen
            Thread.sleep(700);
            DualActivity.press(DualActivity.UP);
            Thread.sleep(250);
            DualActivity.press(DualActivity.CROSS);
            waitFor(FfxMenu.MENU_STATE, 1, MENU_MAIN, 2500);
            Thread.sleep(300);
        }
        closeMenu();
    }

    /** Circle until the game's menu is closed (outside the grid). */
    private static void closeMenu() throws InterruptedException {
        for (int i = 0; i < 5 && peek(FfxMenu.MENU_OPEN, 1) != 0 && peek(FfxMenu.MENU_STATE, 1) != MENU_SPHERE_GRID; ++i) {
            DualActivity.press(DualActivity.CIRCLE);
            Thread.sleep(400);
        }
    }

    // ---------------------------------------------------------------------------------------------------- small helpers

    private static int peek(int addr, int size) {
        return DualActivity.peek1(addr, size);
    }

    private static boolean waitFor(int addr, int size, int value, int ms) throws InterruptedException {
        for (int t = 0; t < ms; t += 50) {
            if (peek(addr, size) == value) return true;
            Thread.sleep(50);
        }
        return peek(addr, size) == value;
    }

    private static boolean moveTo(int addr, int size, int target, int less, int more) throws InterruptedException {
        for (int attempt = 0; attempt < 3; ++attempt) {
            int at = peek(addr, size);
            if (at == target) return true;
            for (int k = 0; k < Math.abs(target - at) && k < 64; ++k) DualActivity.press(target > at ? more : less);
            Thread.sleep(120);
        }
        return peek(addr, size) == target;
    }
}
