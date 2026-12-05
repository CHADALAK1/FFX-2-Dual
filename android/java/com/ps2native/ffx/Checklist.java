package com.ps2native.ffx;

import java.util.ArrayList;
import java.util.List;

/**
 * The late game's checklist, read from the save's data in memory: each character's celestial weapon with its crest and sigil, the
 * optional aeons, the Al Bhed Primers, the Jecht Spheres and the Monster Arena's captures, each thing still to get with the airship
 * destination to fly to for it.
 *
 * Where the save keeps them (found 2026-12-04 from the save editor FFXED, github.com/gabacode/FFXED, whose save offsets are SAVE
 * bytes before the game's memory: its character blocks, gil and gear land on FfxMenu's; checked against a dump of file 02):
 *  - KEY_ITEMS: the key items, a bit each: 2 Cloudy Mirror, 3 Celestial Mirror, 4-29 Al Bhed Primers I-XXVI, 32 Jecht's Sphere,
 *    CREST_BIT[character] the crest (the sigil the next bit), 50 Blossom Crown, 51 Flower Scepter
 *  - ARENA: the Monster Arena's captures, a byte per fiend (how many are caught, up to 10); the fiends of each area are as the
 *    FFX TAS (github.com/shenef/FFX-TAS, memory/main.py) lists them; the save editor's "capture all" fills the same 104 bytes
 *  - JECHT_FLAGS: the Jecht Spheres found in the field, a bit each, and JECHT_COUNT how many (FFXDataParser's
 *    JechtSpheresFoundFlags and JechtSpheresCollectedCount, save data 0xC7C and 0xC7F, which sits at SAVE + 0x40 + its index:
 *    checked on the Celestial Mirror and Jecht Shot flags). The story's first sphere is key item 32 and not one of these bits:
 *    file 02, late in the game, has bits 0-8 set and a count of 9, the 9 field spheres, so 10 in all. Which bit is which place
 *    isn't known, so the list says how many are left, not which. Auron learns his overdrives at 1, 3 and 10.
 *  - the Dark Aeons are only in the International and PAL versions; this US version (SLUS-20312) has none to list
 *  - an aeon has joined when its character block's JOINED byte is 0x11 (FfxMenu)
 *  - a celestial weapon is a gear entry whose name is the first of the game's gear names (name id 0: Caladbolg for Tidus, Nirvana
 *    for Yuna...) on a character's weapon; at full power it has Break Damage Limit and no longer No AP
 * Where each thing is comes from guides (jegged.com's celestial weapon, primer, aeon and Jecht Sphere pages).
 */
final class Checklist {
    static final int SAVE = 0x3162A0;  // the save editor's offset 0 in the game's memory
    static final int KEY_ITEMS = SAVE + 17612, KEY_BYTES = 8, ARENA = SAVE + 16972, ARENA_FIENDS = 104;
    static final int JECHT_FLAGS = SAVE + 0x40 + 0xC7C, JECHT_COUNT = SAVE + 0x40 + 0xC7F;
    static final int BIT_CLOUDY = 2, BIT_CELESTIAL = 3, BIT_PRIMER = 4, PRIMERS = 26, BIT_JECHT = 32, BIT_CROWN = 50, BIT_SCEPTER = 51;
    static final int[] CREST_BIT = {35, 37, 39, 42, 44, 46, 48};
    static final int NO_AP = 0x8014, BREAK_DAMAGE_LIMIT = 0x8019;
    static final int GEAR_NAME = 0, GEAR_EXISTS = 2, GEAR_OWNER = 4, GEAR_KIND = 5, GEAR_ABILITIES = 14;

    // the airship's destinations (Airship.PLACES)
    static final int SIN = 0x10, BAAJ = 0x01, BESAID = 0x02, KILIKA = 0x03, LUCA = 0x04, MIIHEN = 0x05, MUSHROOM_ROCK = 0x15,
            DJOSE = 0x06, MOONFLOW = 0x07, GUADOSALAM = 0x08, THUNDER_PLAINS = 0x09, MACALANIA = 0x0A, BIKANEL = 0x0B,
            SANUBIA = 0x19, CALM_LANDS = 0x0D, OMEGA = 0x11, GAGAZET = 0x0E, ZANARKAND = 0x0F;

    /** A thing to get: where to fly for it (the first of `places` that is in the airship's list) and what to do there. */
    static final class Item {
        final String title, how;
        final int[] places;
        final boolean done, gone;  // gone: it can't be gotten any more

        Item(String title, String how, boolean done, boolean gone, int... places) {
            this.title = title;
            this.how = how;
            this.done = done;
            this.gone = gone;
            this.places = places;
        }
    }

    /** A part of the list: its title, how far along it is, and its things. */
    static final class Section {
        final String title;
        String progress = "";
        final List<Item> items = new ArrayList<>();

        Section(String title) {
            this.title = title;
        }
    }

    // ------------------------------------------------------------------------------------------------ where things are

    static final String[] WEAPONS = {"Caladbolg", "Nirvana", "Masamune", "Spirit Lance", "World Champion", "Onion Knight", "Godhand"};
    static final String[] SIGNS = {"Sun", "Moon", "Mars", "Saturn", "Jupiter", "Venus", "Mercury"};
    // per character: the weapon's, the crest's and the sigil's destination and what to do there
    private static final int[][] WHERE = {
            {CALM_LANDS, ZANARKAND, CALM_LANDS}, {CALM_LANDS, BESAID, CALM_LANDS}, {DJOSE, MIIHEN, CALM_LANDS},
            {THUNDER_PLAINS, GAGAZET, MACALANIA}, {LUCA, LUCA, LUCA}, {BAAJ, GUADOSALAM, THUNDER_PLAINS}, {MUSHROOM_ROCK, SANUBIA, SANUBIA}};
    private static final String[][] HOW = {
            {"Finish the chocobo trainer's training, then hold up the Celestial Mirror at the northwest cliff.",
                    "Zanarkand Dome: the chest that appears where Yunalesca was beaten.",
                    "Win the trainer's Catcher Chocobo race with a time of 0:00.0."},
            {"Capture one of each Calm Lands fiend, then see the Monster Arena's owner.",
                    "A chest on the beach, right of where Tidus first came ashore.",
                    "Remiem Temple: beat all of Belgemine's aeons."},
            {"Take the Rusty Sword (Calm Lands gorge) to Lord Mi'ihen's statue on Mushroom Rock Road; go in from Djose Highroad.",
                    "Oldroad South: the chest at the end of the path.",
                    "A Monster Arena prize, for 10 conquests (areas or species)."},
            {"Pray at the three glowing Qactuar stones, then follow the ghost.",
                    "The underwater passage (Prominence) on the way to Zanarkand.",
                    "Macalania Woods: the butterfly game."},
            {"Place 3rd or better in a blitzball tournament, then talk to the café's owner.",
                    "A chest at the back of the Aurochs' locker room.",
                    "A blitzball prize, after Wakka's other prizes."},
            {"Beat Geosgaeno; the chest is in the water off Baaj Temple.",
                    "The Farplane: the chest on the left.",
                    "Dodge 200 lightning bolts in a row."},
            {"Enter the password GODHAND (Password), then open the chest at Mushroom Rock.",
                    "Sanubia Desert West: a chest in a sand whirlpool.",
                    "The Village of the Cactuars' quest."}};

    // the primers, I to XXVI: destination and where there (gone: the place is gone by the time there is an airship)
    private static final int[] PRIMER_PLACE = {SANUBIA, BESAID, SANUBIA, KILIKA, SANUBIA, LUCA, LUCA, MIIHEN, MIIHEN, MUSHROOM_ROCK,
            DJOSE, MOONFLOW, GUADOSALAM, THUNDER_PLAINS, MACALANIA, MACALANIA, SANUBIA, SANUBIA, -1, -1, -1, -1, CALM_LANDS, CALM_LANDS,
            CALM_LANDS, OMEGA};
    private static final String[] PRIMER_HOW = {
            "Was on the salvage ship; a missed one turns up in Sanubia Sands.", "The Crusaders' tent in Besaid Village.",
            "Was in the S.S. Liki's engine room; a missed one turns up in Sanubia Sands.", "In Kilika's village.",
            "Was on the S.S. Winno's bridge; a missed one turns up in Sanubia Sands.", "Luca Stadium, basement B: the locker room.",
            "By the stairs to the Sphere Theater.", "Rin's Travel Agency.", "North of Rin's Travel Agency.",
            "Mushroom Rock Road: the valley's hidden path.", "Behind a large pillar.", "The north wharf.", "In one of the houses.",
            "Rin's Travel Agency (answer Okay); a missed one turns up in Sanubia Sands.", "Macalania Woods' lake road, by the save sphere.",
            "Left of Rin's Travel Agency.", "In the middle of the desert.", "In the middle of the desert.",
            "Was outside Home; Home is gone.", "Was in Home's living quarters; Home is gone.", "Was in Home's main corridor; Home is gone.",
            "Was in Bevelle after the wedding; it can't be gotten after that.", "The northwest corner.", "Remiem Temple.",
            "The Cavern of the Stolen Fayth.", "Near the chests."};
    private static final String[] ROMAN = {"I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII", "XIII", "XIV",
            "XV", "XVI", "XVII", "XVIII", "XIX", "XX", "XXI", "XXII", "XXIII", "XXIV", "XXV", "XXVI"};

    // where Jecht Spheres are found (the first comes with the story, at Macalania Woods)
    private static final String[][] JECHT = {
            {"Besaid Village", "Right of the temple."}, {"S.S. Liki", "The bridge, by the captain."},
            {"Luca Stadium", "Basement A: the hall outside the Aurochs' locker room."}, {"Mi'ihen Highroad", "Oldroad South, by the Mars Crest's chest."},
            {"Mushroom Rock Road", "The top of the ridge."}, {"Moonflow", "The south wharf."},
            {"Thunder Plains", "By a lightning tower in the south."}, {"Macalania Woods", "The entrance, on the right."},
            {"Mt. Gagazet", "A crevice on the mountain trail."}};
    private static final int[][] JECHT_PLACE = {{BESAID}, {KILIKA}, {LUCA}, {MIIHEN}, {MUSHROOM_ROCK, DJOSE}, {MOONFLOW},
            {THUNDER_PLAINS}, {MACALANIA}, {GAGAZET}};

    // the Monster Arena's areas: name, destination, and the fiends (indexes into ARENA)
    private static final String[] AREAS = {"Besaid", "Kilika", "Mi'ihen Highroad", "Mushroom Rock Road", "Djose Highroad",
            "Thunder Plains", "Lake Macalania", "Macalania Woods", "Bikanel Island", "Calm Lands", "Mt. Gagazet",
            "Cavern of the Stolen Fayth", "Inside Sin", "Omega Ruins"};
    private static final int[][] AREA_PLACE = {{BESAID}, {KILIKA}, {MIIHEN}, {MUSHROOM_ROCK, DJOSE}, {DJOSE}, {THUNDER_PLAINS},
            {MACALANIA}, {MACALANIA}, {SANUBIA, BIKANEL}, {CALM_LANDS}, {GAGAZET}, {CALM_LANDS}, {SIN}, {OMEGA}};
    private static final int[][] AREA_FIENDS = {
            {8, 15, 27}, {21, 30, 38, 61}, {0, 9, 16, 22, 34, 47, 50, 62, 85}, {5, 23, 40, 51, 63, 91}, {1, 10, 17, 28, 31, 79, 83},
            {6, 24, 35, 52, 64, 76, 89, 87}, {3, 11, 18, 36}, {2, 25, 32, 65, 71, 94}, {12, 29, 41, 42, 53, 88},
            {4, 13, 19, 33, 55, 57, 72, 73, 80}, {14, 20, 37, 39, 45, 46, 49, 58, 60, 69, 84, 86}, {7, 26, 44, 48, 54, 66, 68, 92, 98},
            {56, 70, 77, 78, 81, 93, 90, 97}, {67, 74, 75, 82, 95, 96, 99, 100, 101, 102, 103}};

    // ------------------------------------------------------------------------------------------------ reading

    /** What the save holds now, or null when it can't be read. */
    static List<Section> read() {
        final byte[] keys = DualActivity.nativePeekBytes(KEY_ITEMS, KEY_BYTES);
        final byte[] arena = DualActivity.nativePeekBytes(ARENA, ARENA_FIENDS);
        final byte[] gear = new byte[FfxMenu.GEAR_SIZE * FfxMenu.GEAR_ENTRIES];
        for (int done = 0; done < gear.length; done += 4096) {
            final byte[] part = DualActivity.nativePeekBytes(FfxMenu.GEAR_BASE + done, Math.min(4096, gear.length - done));
            System.arraycopy(part, 0, gear, done, Math.min(part.length, gear.length - done));
        }
        final int jechtFlags = DualActivity.peek1(JECHT_FLAGS, 2), jechtCount = DualActivity.peek1(JECHT_COUNT, 1);
        final boolean[] aeon = new boolean[FfxMenu.AEONS.length];
        for (int i = 0; i < aeon.length; ++i)
            aeon[i] = DualActivity.peek1(FfxMenu.CHAR_BASE + (FfxMenu.AEON_FIRST + i) * FfxMenu.CHAR_SIZE + FfxMenu.JOINED, 1) == 0x11;
        if (keys.length < KEY_BYTES || arena.length < ARENA_FIENDS) return null;

        List<Section> out = new ArrayList<>();
        out.add(celestial(keys, gear));
        out.add(aeons(keys, aeon));
        out.add(primers(keys));
        out.add(jecht(keys, jechtFlags, jechtCount));
        out.add(arena(arena));
        return out;
    }

    private static boolean bit(byte[] b, int n) {
        return (b[n / 8] >> (n % 8) & 1) != 0;
    }

    private static Section celestial(byte[] keys, byte[] gear) {
        Section s = new Section("Celestial weapons");
        // each character's celestial weapon in the gear list, and whether it is at full power
        final boolean[] have = new boolean[7], full = new boolean[7];
        for (int e = 0; e + FfxMenu.GEAR_SIZE <= gear.length; e += FfxMenu.GEAR_SIZE) {
            final int owner = gear[e + GEAR_OWNER] & 0xFF;
            if (gear[e + GEAR_EXISTS] == 0 || (gear[e + GEAR_NAME] & 0xFF) != 0 || owner >= 7 || gear[e + GEAR_KIND] != 0) continue;
            have[owner] = true;
            boolean bdl = false, noAp = false;
            for (int k = 0; k < 4; ++k) {
                final int a = (gear[e + GEAR_ABILITIES + 2 * k] & 0xFF) | (gear[e + GEAR_ABILITIES + 2 * k + 1] & 0xFF) << 8;
                bdl |= a == BREAK_DAMAGE_LIMIT;
                noAp |= a == NO_AP;
            }
            full[owner] |= bdl && !noAp;
        }
        final boolean mirror = bit(keys, BIT_CELESTIAL);
        if (mirror) s.items.add(new Item("Celestial Mirror", "", true, false));
        else if (bit(keys, BIT_CLOUDY))
            s.items.add(new Item("Celestial Mirror", "Take the Cloudy Mirror to the man in Macalania Woods.", false, false, MACALANIA));
        else s.items.add(new Item("Cloudy Mirror", "Win the chocobo race to Remiem Temple, then the Celestial Mirror at Macalania Woods.",
                false, false, CALM_LANDS));
        int done = 0;
        for (int c = 0; c < 7; ++c) {
            final String who = FfxMenu.NAMES[c] + ": ";
            final boolean crest = bit(keys, CREST_BIT[c]), sigil = bit(keys, CREST_BIT[c] + 1);
            if (have[c] && crest && sigil) {
                if (full[c]) ++done;
                s.items.add(new Item(who + WEAPONS[c] + (full[c] ? ", at full power" : ", with its crest and sigil"), "", true, false));
                continue;
            }
            if (!have[c]) s.items.add(new Item(who + WEAPONS[c], HOW[c][0], false, false, WHERE[c][0]));
            if (!crest) s.items.add(new Item(who + SIGNS[c] + " Crest", HOW[c][1], false, false, WHERE[c][1]));
            if (!sigil) s.items.add(new Item(who + SIGNS[c] + " Sigil", HOW[c][2], false, false, WHERE[c][2]));
        }
        s.progress = done + " of 7 at full power";
        return s;
    }

    private static Section aeons(byte[] keys, boolean[] joined) {
        Section s = new Section("Optional aeons");
        final boolean yojimbo = joined[6], anima = joined[5], magus = joined[7] || joined[8] || joined[9];
        s.items.add(new Item("Yojimbo", "The Cavern of the Stolen Fayth, north of the Calm Lands: pay Yojimbo to join.", yojimbo, false, CALM_LANDS));
        s.items.add(new Item("Anima", "Get the Destruction Sphere treasure in all six temples, then go to Baaj Temple's chamber.", anima, false, BAAJ));
        final boolean crown = bit(keys, BIT_CROWN), scepter = bit(keys, BIT_SCEPTER);
        s.items.add(new Item("Magus Sisters", "Remiem Temple's door, with Yojimbo and Anima"
                + (crown && scepter ? " (you have the Blossom Crown and Flower Scepter)." : ", the Blossom Crown" + (crown ? " (have it)" : "")
                + " and the Flower Scepter" + (scepter ? " (have it)." : ".")), magus, false, CALM_LANDS));
        s.progress = ((yojimbo ? 1 : 0) + (anima ? 1 : 0) + (magus ? 1 : 0)) + " of 3";
        return s;
    }

    private static Section primers(byte[] keys) {
        Section s = new Section("Al Bhed Primers");
        int n = 0;
        for (int i = 0; i < PRIMERS; ++i) if (bit(keys, BIT_PRIMER + i)) ++n;
        s.progress = n + " of " + PRIMERS;
        if (n == PRIMERS) s.items.add(new Item("All 26 primers", "", true, false));
        for (int i = 0; i < PRIMERS && n < PRIMERS; ++i) {
            if (bit(keys, BIT_PRIMER + i)) continue;
            final boolean gone = PRIMER_PLACE[i] < 0;
            // Mushroom Rock is a destination only after its password: else Djose Highroad, beside the road
            final int[] places = PRIMER_PLACE[i] == MUSHROOM_ROCK ? new int[]{MUSHROOM_ROCK, DJOSE} : new int[]{PRIMER_PLACE[i]};
            s.items.add(gone ? new Item("Primer " + ROMAN[i], PRIMER_HOW[i], false, true)
                    : new Item("Primer " + ROMAN[i], PRIMER_HOW[i], false, false, places));
        }
        return s;
    }

    private static Section jecht(byte[] keys, int flags, int count) {
        Section s = new Section("Jecht Spheres");
        final boolean story = bit(keys, BIT_JECHT);
        // the bits and the count agree on the saves seen; the larger of the two, so neither undercounts
        final int field = Math.min(JECHT.length, Math.max(Integer.bitCount(flags & 0xFFFF), count));
        final int found = (story ? 1 : 0) + field;
        s.progress = found + " of 10";
        if (found == 10) {
            s.items.add(new Item("All 10: Auron knows Tornado", "", true, false));
            return s;
        }
        final String next = found < 1 ? "Shooting Star at 1" : found < 3 ? "Banishing Blade at 3 (" + (3 - found) + " to go)"
                : "Tornado at 10 (" + (10 - found) + " to go)";
        s.items.add(new Item("Auron learns " + next, "", false, false));
        s.items.add(new Item("Jecht's Sphere", "Comes with the story, at Macalania Woods.", story, false));
        if (field < JECHT.length) {
            s.items.add(new Item("Found " + field + " of the " + JECHT.length + " in the field",
                    "The save doesn't say which ones here; they are at these places:", false, false));
            for (int i = 0; i < JECHT.length; ++i) s.items.add(new Item("Jecht Sphere: " + JECHT[i][0], JECHT[i][1], false, false, JECHT_PLACE[i]));
        } else {
            s.items.add(new Item("All " + JECHT.length + " in the field", "", true, false));
        }
        return s;
    }

    private static Section arena(byte[] caught) {
        Section s = new Section("Monster Arena");
        int areas = 0;
        s.items.add(new Item("Capture weapons", "The Monster Arena's owner sells them; catch one of each fiend in an area to complete it.",
                false, false, CALM_LANDS));
        for (int a = 0; a < AREAS.length; ++a) {
            int n = 0;
            for (int f : AREA_FIENDS[a]) if (caught[f] != 0) ++n;
            final boolean all = n == AREA_FIENDS[a].length;
            if (all) ++areas;
            s.items.add(new Item(AREAS[a] + ": " + n + " of " + AREA_FIENDS[a].length + " caught", "", all, false, AREA_PLACE[a]));
        }
        s.progress = areas + " of " + AREAS.length + " areas complete";
        return s;
    }

    /** A key that changes when anything the list shows does. */
    static String key(List<Section> list) {
        StringBuilder b = new StringBuilder();
        for (Section s : list) {
            b.append(s.progress).append('|');
            for (Item i : s.items) b.append(i.title).append(i.done).append(i.how.length()).append(',');
        }
        return b.toString();
    }
}
