package com.ps2native.ffx;

import android.os.SystemClock;

/**
 * A blitzball match, read from the game's memory: who plays where, their HP and stats, where everyone and the ball are, the score and
 * the clock.
 *
 * Found from RAM dumps on 2026-12-04 (exhibition matches from a late-game save, the Aurochs against the Luca Goers):
 *  - during a match the place (FfxMenu.PLACE) is 101
 *  - the match's block: its address is the word at MATCH_PTR (the PC version's pointer at base + 0xF2FF14 leads to the same layout)
 *  - the block has 16 slots: 0-5 the Aurochs, 8-13 the other team (6, 7, 14 and 15 empty). Per slot a word, in arrays of 16 words:
 *    HP_MAX, HP (now), and the stats AT EN PA SH BL CA SP (each array twice: the first copy here). CLOCK: seconds into the half,
 *    HALF: the half's length (300)
 *  - block + HOLDER: the slot with the ball; + IDS: per slot the player (a byte: the player's number in the game's list of names,
 *    NO_PLAYER for none); + POSITIONS: per slot the position (a byte: 0 LF, 1 RF, 2 MF, 3 LD, 4 RD, 5 GL)
 *  - MODELS: a record of 0x20 bytes per model the match loaded, its first word a pointer into the model's actor. Records 1-12 are
 *    the players in slot order (0-5, then 8-13); the actor's x, y, z (floats) are 0x300 before where the record points, and the
 *    ball's actor follows the last player's, 0x840 on. The pool is a sphere: the keepers stay at z = +-577 and x runs about +-330
 *    across it; the players' y is about -520
 *  - SCORE: the Aurochs' goals, then the other team's (bytes, in the save's data). ROSTERS: each team's players, 8 bytes a team
 *    (NO_PLAYER for none), in the game's team order: Goers, Beasts, Psyches, Fangs, Glories, Aurochs
 *  - the players' and the teams' names are in the blitzball text the game loads, found by searching for them
 */
final class Blitz {
    static final int PLACE_MATCH = 101;
    static final int MATCH_PTR = 0x76F710, MODELS = 0x52F8E0, MODEL_SIZE = 0x20, SCORE = 0x31791E, ROSTERS = 0x3178E6;
    static final int HP_MAX = 0x148, HP = 0x1C8, CLOCK = 0x24C, HALF = 0x250, AT = 0x314, EN = 0x394, PA = 0x414, SH = 0x494,
            BL = 0x514, CA = 0x594, SP = 0x614, HOLDER = 0x107E, IDS = 0x1098, POSITIONS = 0x10A8;
    static final int TEAMS = 6, AUROCHS = 5, NO_PLAYER = 60, PLAYERS = 12;
    static final int ACTOR_XYZ = -0x300, BALL_AFTER = 0x840;
    static final float POOL_RADIUS = 640f;  // game units, a little past the keepers
    static final String[] POSITION_NAMES = {"LF", "RF", "MF", "LD", "RD", "GL"};
    private static final int TAIL = HOLDER & ~0x3F;  // the second read: HOLDER to past POSITIONS

    /** A player on the field. */
    static final class Player {
        int slot, id, position, hp, hpMax, at, en, pa, sh, bl, ca, sp;
        float x, y, z;
        boolean ours;   // an Auroch
        String name;

        String positionName() {
            return position >= 0 && position < POSITION_NAMES.length ? POSITION_NAMES[position] : "";
        }

        boolean keeper() {
            return position == 5;
        }

        float distance(Player o) {
            return (float) Math.hypot(x - o.x, z - o.z);
        }
    }

    /** The match as it is now. */
    static final class State {
        final Player[] players = new Player[PLAYERS];  // the Aurochs (0-5), then the other team (6-11)
        int holder = -1;     // the player with the ball, -1 while it is loose (passed, shot or dropped)
        int lastHolder = -1;  // the game's own mark: the last player to hold it
        boolean ballKnown;
        float ballX, ballY, ballZ;
        int clock, half, ourScore, theirScore, theirTeam = -1;
        String ourName = "Aurochs", theirName = "";

        Player keeper(boolean ours) {
            for (Player p : players) if (p.ours == ours && p.keeper()) return p;
            return null;
        }

        /** Our goal is at -z (the first half here) or +z: where our keeper is. */
        boolean ourGoalAtMinusZ() {
            Player k = keeper(true);
            return k == null || k.z <= 0;
        }
    }

    private static String[] names, teams;
    private static long lastSearch = -10000;

    /** The match's block while a match is on, else -1. */
    static int block() {
        if (DualActivity.peek1(FfxMenu.PLACE, 2) != PLACE_MATCH) return -1;
        final int b = DualActivity.peek1(MATCH_PTR, 4);
        if (b < 0x100000 || b > 0x2000000 - 0x1100) return -1;
        final int half = DualActivity.peek1(b + HALF, 4), clock = DualActivity.peek1(b + CLOCK, 4);
        return half > 0 && half <= 3600 && clock >= 0 && clock <= half + 60 ? b : -1;
    }

    /** The match as it is now, or null when no match is on. */
    static State read() {
        final int b = block();
        if (b < 0) return null;
        final byte[] blk = DualActivity.nativePeekBytes(b, SP + 64);
        final byte[] tail = DualActivity.nativePeekBytes(b + TAIL, 0x80);
        if (blk.length < SP + 64 || tail.length < 0x80) return null;
        // the players' actors, through the model records
        final int[] recAddr = new int[PLAYERS], four = new int[PLAYERS], rec = new int[PLAYERS];
        for (int k = 0; k < PLAYERS; ++k) {
            recAddr[k] = MODELS + MODEL_SIZE * (k + 1);
            four[k] = 4;
        }
        DualActivity.nativePeek(recAddr, four, rec);
        for (int r : rec) if (r < 0x100000 || r > 0x2000000 - 0x1000) return null;
        final int[] at = new int[3 * (PLAYERS + 1)], sizes = new int[at.length], xyz = new int[at.length];
        for (int k = 0; k <= PLAYERS; ++k) {
            final int base = (k < PLAYERS ? rec[k] : rec[PLAYERS - 1] + BALL_AFTER) + ACTOR_XYZ;
            for (int c = 0; c < 3; ++c) {
                at[3 * k + c] = base + 4 * c;
                sizes[3 * k + c] = 4;
            }
        }
        DualActivity.nativePeek(at, sizes, xyz);

        loadNames();
        State s = new State();
        for (int k = 0; k < PLAYERS; ++k) {
            final int slot = k < 6 ? k : k + 2;
            Player p = new Player();
            p.slot = slot;
            p.ours = k < 6;
            p.id = tail[IDS - TAIL + slot] & 0xFF;
            p.position = tail[POSITIONS - TAIL + slot] & 0xFF;
            p.hpMax = word(blk, HP_MAX, slot);
            p.hp = word(blk, HP, slot);
            p.at = word(blk, AT, slot);
            p.en = word(blk, EN, slot);
            p.pa = word(blk, PA, slot);
            p.sh = word(blk, SH, slot);
            p.bl = word(blk, BL, slot);
            p.ca = word(blk, CA, slot);
            p.sp = word(blk, SP, slot);
            p.x = Float.intBitsToFloat(xyz[3 * k]);
            p.y = Float.intBitsToFloat(xyz[3 * k + 1]);
            p.z = Float.intBitsToFloat(xyz[3 * k + 2]);
            p.name = playerName(p.id);
            s.players[k] = p;
        }
        s.ballX = Float.intBitsToFloat(xyz[3 * PLAYERS]);
        s.ballY = Float.intBitsToFloat(xyz[3 * PLAYERS + 1]);
        s.ballZ = Float.intBitsToFloat(xyz[3 * PLAYERS + 2]);
        s.ballKnown = Float.isFinite(s.ballX) && Float.isFinite(s.ballZ) && Math.hypot(s.ballX, s.ballZ) < 2 * POOL_RADIUS;
        final int h = tail[HOLDER - TAIL] & 0xFF;
        s.lastHolder = h < 6 ? h : h >= 8 && h < 14 ? h - 2 : -1;
        // the mark stays on the last holder while the ball flies: held only while the ball is on that player
        if (s.lastHolder >= 0) {
            Player p = s.players[s.lastHolder];
            if (!s.ballKnown || Math.hypot(p.x - s.ballX, p.z - s.ballZ) < 40) s.holder = s.lastHolder;
        }
        s.clock = u32(blk, CLOCK);
        s.half = u32(blk, HALF);
        s.ourScore = DualActivity.peek1(SCORE, 1);
        s.theirScore = DualActivity.peek1(SCORE + 1, 1);
        // the other team: the one whose roster has the players in its slots
        final byte[] rosters = DualActivity.nativePeekBytes(ROSTERS, TEAMS * 8);
        for (int t = 0; t < TEAMS && s.theirTeam < 0 && rosters.length >= TEAMS * 8; ++t) {
            if (t == AUROCHS) continue;
            for (int i = 0; i < 8; ++i) {
                final int id = rosters[8 * t + i] & 0xFF;
                if (id != NO_PLAYER && id == s.players[6].id) s.theirTeam = t;
            }
        }
        s.ourName = teamName(AUROCHS);
        s.theirName = s.theirTeam >= 0 ? teamName(s.theirTeam) : "";
        return s;
    }

    private static int word(byte[] b, int array, int slot) {
        return u32(b, array + 4 * slot);
    }

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }

    static String playerName(int id) {
        if (names != null && id >= 0 && id < names.length && !names[id].isEmpty()) return names[id];
        return id == NO_PLAYER ? "" : "Player " + id;
    }

    /** The short name: "Goers" for "Luca Goers". */
    static String teamName(int team) {
        if (teams == null || team < 0 || team >= teams.length) return team == AUROCHS ? "Aurochs" : "";
        final String t = teams[team];
        final int sp = t.lastIndexOf(' ');
        return sp >= 0 ? t.substring(sp + 1) : t;
    }

    /** The names, from the blitzball text (searched for at most every 3 s until found; they never change). */
    private static void loadNames() {
        if (names != null && teams != null) return;
        final long now = SystemClock.uptimeMillis();
        if (now - lastSearch < 3000) return;
        lastSearch = now;
        if (names == null) {
            // the list starts with Tidus and Wakka as the codes for their names (3 bytes each with the zero), then Datto
            final int at = DualActivity.nativeFind(joined("Datto", "Letty", "Jassu", "Botta"), 0x100000, 0x2000000);
            if (at >= 6) names = strings(at - 6, NO_PLAYER);
        }
        if (teams == null) {
            final int at = DualActivity.nativeFind(joined("Luca Goers", "Kilika Beasts", "Al Bhed Psyches"), 0x100000, 0x2000000);
            if (at >= 0) teams = strings(at, TEAMS);
        }
    }

    private static byte[] joined(String... words) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (String w : words) {
            byte[] b = FfxMenu.encode(w);
            o.write(b, 0, b.length);
            o.write(0);
        }
        return o.toByteArray();
    }

    /** `count` zero-ended strings from `at`; a character's name code (0x13, then '0' + the character) as that character's name. */
    private static String[] strings(int at, int count) {
        final byte[] t = DualActivity.nativePeekBytes(at, 2048);
        String[] out = new String[count];
        int i = 0;
        for (int n = 0; n < count; ++n) {
            int j = i;
            while (j < t.length && t[j] != 0) ++j;
            if (j >= t.length) return null;
            final int who = (t[i] & 0xFF) == 0x13 && j - i == 2 ? (t[i + 1] & 0xFF) - 0x30 : -1;
            out[n] = who >= 0 && who < FfxMenu.NAMES.length ? FfxMenu.NAMES[who] : FfxMenu.text(t, i, j);
            i = j + 1;
        }
        return out;
    }
}
