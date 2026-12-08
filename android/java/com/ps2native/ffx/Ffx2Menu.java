package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * FFX-2 Dual's live page on the lower screen: a card for each member of the party (name, level, dressphere, HP and MP), the chapter
 * and the place above them, and the play time, the Story Completion the save screen shows and gil below. Everything is read from the game's
 * memory every 100 ms; the names of places and dresspheres come from the game's own text tables, as FfxMenu reads FFX's (FFX-2 uses
 * FFX's text encoding).
 *
 * Addresses (FFX-2 US, found 2026-12-07 from RAM dumps of a complete save, with the routines of the game that use them; see
 * FFX2_PLAN.md): the game keeps its saved data in one block at BLOCK (a save file holds the same bytes from its offset 0x40, so a
 * save's field is at RAM 0x36C6D0 + its offset in the file), gil and the party a little after it, and a record of 0x70 bytes per
 * character at RECORDS (Yuna, Rikku, Paine, then the parts of the special dresspheres).
 */
final class Ffx2Menu extends FrameLayout {
    static final int BLOCK = 0x36C710;                    // routine 0x1D0670 returns it
    static final int PLAY_SECONDS = BLOCK + 0xBC;         // u32, the save screen's play time
    // the place, a number in the place-name table: u16 at +0x0E, or at +0xD4 while the byte at +0xD6 is set (routine 0x156468)
    static final int PLACE = BLOCK + 0x0E, PLACE_OTHER = BLOCK + 0xD4, PLACE_OTHER_ON = BLOCK + 0xD6;
    static final int STORY = BLOCK + 0xBEC;               // u16 story progress; the chapter is its thousands, 1 below 2000 (routine 0x158950)
    // Story Completion (the save screen's, routine 0x2416D0): (u32 at +0x138 - the bits set in the 16 KiB from +0x21EC) / 5, at most 100
    static final int COMPLETION_POINTS = BLOCK + 0x138, COMPLETION_BITS = BLOCK + 0x21EC, COMPLETION_BYTES = 0x4000;
    static final int GIL = 0x373EE8;                      // u32, routine 0x1D08E8
    static final int PARTY = 0x373EF8;                    // three bytes, the character in each slot, 0xFF for none (routine 0x1D05F0)
    static final int RECORDS = 0x3748B0, RECORD_SIZE = 0x70;  // routine 0x1D0A70
    // in a record: experience, HP and MP now and at most (the game's full heal at 0x13D680 copies the second pair over the first),
    // and the dressphere as 0x5000 + its number in the dressphere table (routine 0x1D1C78)
    static final int EXP = 0x14, HP = 0x1C, MP = 0x20, HP_MAX = 0x24, MP_MAX = 0x28, DRESS = 0x36;
    static final String[] NAMES = {"Yuna", "Rikku", "Paine"};
    // The level is not kept: the game counts it from the experience (routine 0x1FF750). Level L needs ((L*a + a + b) * L*L) / 10, up
    // to 99 (routine 0x1FF7E0), with a and b bytes 5 and 6 of the character's entry in a table of the game's data (at the pointer
    // in 0x36C118): Yuna 14 and 20, Rikku 13 and 14, Paine 12 and 30.
    static final int[][] LEVEL_AB = {{14, 20}, {13, 14}, {12, 30}};
    static final int MAX_LEVEL = 99;
    // The field state, as FFX's (FfxMenu.FIELD_STATE): the first word of the field's records of 0x238 bytes (routine 0x147A90, the same
    // routine as FFX's at 0x13A440): bit 1 while the player has control (off on the title and in cutscenes; it stays on while the
    // main menu is open), bit 31 in a battle.
    static final int FIELD_STATE = 0x4AFD90, FIELD_CONTROL = 1 << 1, FIELD_BATTLE = 1 << 31;
    // In a battle the records' HP and MP wait for its end: the battle keeps them in an entry of 0x11C bytes per party member from
    // BATTLE_PARTY, in the party's order (routine 0x2292E0 clears three and fills one per member with routine 0x229130): the
    // character as a halfword (0xFF for none), then u32 HP and max HP, and at +0x30 MP and max MP, from the game's own getters.
    static final int BATTLE_PARTY = 0x53E6E8, BATTLE_ENTRY = 0x11C, BATTLE_ENTRIES = 3;
    static final int B_WHO = 0x00, B_HP = 0x04, B_HP_MAX = 0x08, B_MP = 0x30, B_MP_MAX = 0x34;
    // the text tables, found by their first strings: places (a long and a short name each, after "NONAME"; place p's long name is
    // string 2p - 1) and dresspheres (a name and a description each, from "None", "----"; dressphere d's name is string 2d)
    private static final String[] PLACE_START = {"NONAME", "Besaid - Port"}, DRESS_START = {"None", "----", "Gunner"};
    private static final int PLACE_TABLE_BYTES = 40000, PLACE_STRINGS = 1200, DRESS_TABLE_BYTES = 4000, DRESS_STRINGS = 64;

    private final TextView chapter, completion, time, place, gil;
    private final Card[] cards = new Card[3];
    private int ticks;
    private TextTable places, dresses;
    private int completionShown = -1;

    Ffx2Menu(Context context) {
        super(context);
        setBackgroundColor(FfxMenu.INK);
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(24, 24, 24, 24);
        addView(column, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // the top line: chapter and place (the Display button of DisplayPanel sits at its right end)
        LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(8, 0, 230, 0);
        chapter = text("", 24, FfxMenu.GOLD, true);
        top.addView(chapter);
        place = text("", 22, FfxMenu.TEXT, true);
        place.setPadding(36, 0, 0, 0);
        place.setSingleLine(true);
        place.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(place, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        column.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 64));

        for (int i = 0; i < cards.length; ++i) {
            cards[i] = new Card(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            lp.setMargins(0, 16, 0, 0);
            column.addView(cards[i], lp);
        }

        // the footer: play time, Story Completion and gil
        LinearLayout footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setBackground(FfxMenu.panel(FfxMenu.INK, Color.rgb(26, 30, 46), FfxMenu.RIM, 14));
        footer.setPadding(26, 12, 26, 12);
        footer.addView(text("Time", 14, FfxMenu.DIM, false));
        time = text("-", 21, FfxMenu.TEXT, true);
        time.setPadding(16, 0, 0, 0);
        footer.addView(time, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        footer.addView(text("Story Completion", 14, FfxMenu.GOLD, true));
        completion = text("-", 21, FfxMenu.TEXT, true);
        completion.setPadding(16, 0, 0, 0);
        footer.addView(completion, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        gil = text("-", 21, FfxMenu.TEXT, true);
        footer.addView(gil);
        TextView gilLabel = text("Gil", 14, FfxMenu.GOLD, true);
        gilLabel.setPadding(14, 0, 0, 0);
        footer.addView(gilLabel);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMargins(0, 16, 0, 0);
        column.addView(footer, flp);
    }

    /** No game loaded yet: the pictures at start, the title and its load screen. They have no place, and the player waits. The
     *  New Game's opening concert has no place either, but its battle is not this. */
    static boolean onTitle() {
        return place() == 0 && playerWaits();
    }

    /** A cutscene, or a talk: the player has no control, outside a battle. */
    static boolean playerWaits() {
        final int s = DualActivity.peek1(FIELD_STATE, 4);
        return (s & FIELD_CONTROL) == 0 && (s & FIELD_BATTLE) == 0;
    }

    private static int place() {
        return DualActivity.peek1(PLACE_OTHER_ON, 1) != 0 ? DualActivity.peek1(PLACE_OTHER, 2) : DualActivity.peek1(PLACE, 2);
    }

    /** The level that `exp` experience gives character `who` (0-2), as the game counts it. */
    static int level(int who, long exp) {
        final int a = LEVEL_AB[who][0], b = LEVEL_AB[who][1];
        int lv = 1;
        while (lv < MAX_LEVEL && exp >= (long) (lv * a + a + b) * lv * lv / 10) ++lv;
        return lv;
    }

    /** Every 100 ms while the page shows. */
    void refresh() {
        ++ticks;
        // every 5 s, and every second while a text table is not found yet (it comes with the first place): the text tables (found
        // once, checked they are still there) and Story Completion
        if (ticks % 50 == 1 || (ticks % 10 == 1 && (places == null || dresses == null))) {
            places = TextTable.keep(places, PLACE_START, PLACE_TABLE_BYTES, PLACE_STRINGS);
            dresses = TextTable.keep(dresses, DRESS_START, DRESS_TABLE_BYTES, DRESS_STRINGS);
            completionShown = completion();
        }
        final int story = DualActivity.peek1(STORY, 2);
        chapter.setText("Chapter " + (story < 2000 ? 1 : story / 1000));
        completion.setText(completionShown < 0 ? "-" : completionShown + "%");
        final long seconds = DualActivity.peek1(PLAY_SECONDS, 4) & 0xFFFFFFFFL;
        time.setText(String.format(java.util.Locale.US, "%d:%02d", seconds / 3600, seconds / 60 % 60));
        final int p = place();
        final String name = places == null ? null : places.get(2 * p - 1);
        place.setText(p <= 0 || name == null ? "" : name);
        gil.setText(String.format(java.util.Locale.US, "%,d", DualActivity.peek1(GIL, 4) & 0xFFFFFFFFL));

        // the party in its slots' order (anyone not in it has no card)
        final List<Integer> members = new ArrayList<>();
        for (int s = 0; s < 3; ++s) {
            final int who = DualActivity.peek1(PARTY + s, 1);
            if (who < NAMES.length && !members.contains(who)) members.add(who);
        }
        // in a battle, HP and MP from its entries (read once for the three)
        final byte[] battle = (DualActivity.peek1(FIELD_STATE, 4) & FIELD_BATTLE) != 0
                ? DualActivity.nativePeekBytes(BATTLE_PARTY, BATTLE_ENTRY * BATTLE_ENTRIES) : null;
        for (int i = 0; i < cards.length; ++i) {
            if (i >= members.size()) {
                cards[i].setVisibility(View.INVISIBLE);
                continue;
            }
            final int who = members.get(i), r = RECORDS + who * RECORD_SIZE;
            final byte[] rec = DualActivity.nativePeekBytes(r, RECORD_SIZE);
            if (rec.length < RECORD_SIZE) continue;
            final int dress = u16(rec, DRESS) & 0xFFF;
            final String dressName = dresses == null ? null : dresses.get(2 * dress);
            final int e = battleEntry(battle, who);
            final int hp, hpMax, mp, mpMax;
            if (e >= 0) {
                hp = u32(battle, e + B_HP);
                hpMax = u32(battle, e + B_HP_MAX);
                mp = u32(battle, e + B_MP);
                mpMax = u32(battle, e + B_MP_MAX);
            } else {
                hp = u32(rec, HP);
                hpMax = u32(rec, HP_MAX);
                mp = u32(rec, MP);
                mpMax = u32(rec, MP_MAX);
            }
            cards[i].set(NAMES[who], level(who, u32(rec, EXP) & 0xFFFFFFFFL), dress == 0 ? "" : dressName != null ? dressName : "",
                    hp, hpMax, mp, mpMax);
            cards[i].setVisibility(View.VISIBLE);
        }
    }

    /** Where character `who`'s entry starts in the battle's party entries, or -1 (no battle, or she isn't in it). */
    private static int battleEntry(byte[] battle, int who) {
        if (battle == null || battle.length < BATTLE_ENTRY * BATTLE_ENTRIES) return -1;
        for (int k = 0; k < BATTLE_ENTRIES; ++k)
            if (u16(battle, k * BATTLE_ENTRY + B_WHO) == who && u32(battle, k * BATTLE_ENTRY + B_HP_MAX) > 0) return k * BATTLE_ENTRY;
        return -1;
    }

    /** Story Completion in percent, as the save screen counts it; -1 if the memory can't be read. */
    private static int completion() {
        long bits = 0;
        for (int done = 0; done < COMPLETION_BYTES; done += 4096) {
            final byte[] part = DualActivity.nativePeekBytes(COMPLETION_BITS + done, 4096);
            if (part.length < 4096) return -1;
            for (byte b : part) bits += Integer.bitCount(b & 0xFF);
        }
        final long pct = (DualActivity.peek1(COMPLETION_POINTS, 4) - bits) / 5;
        return (int) Math.max(0, Math.min(100, pct));
    }

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setShadowLayer(4f, 2f, 2f, Color.argb(230, 0, 0, 0));
        t.setIncludeFontPadding(false);
        return t;
    }

    /** One member of the party: name, level and dressphere on the left, HP and MP over their bars on the right. */
    final class Card extends LinearLayout {
        private final TextView name, level, dress, hp, mp;
        private final FfxMenu.Bar hpBar, mpBar;

        Card(Context c) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(30, 10, 30, 10);
            setBackground(FfxMenu.panel(FfxMenu.PANEL_TOP, FfxMenu.PANEL_BOTTOM, FfxMenu.RIM, 14));
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(VERTICAL);
            name = text("", 28, FfxMenu.TEXT, true);
            level = text("", 17, FfxMenu.GOLD, true);
            level.setPadding(0, 8, 0, 0);
            dress = text("", 19, FfxMenu.DIM, true);
            dress.setPadding(0, 8, 0, 0);
            dress.setSingleLine(true);
            dress.setEllipsize(TextUtils.TruncateAt.END);
            left.addView(name);
            left.addView(level);
            left.addView(dress);
            addView(left, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));
            LinearLayout right = new LinearLayout(c);
            right.setOrientation(VERTICAL);
            hp = text("", 20, FfxMenu.TEXT, false);
            hpBar = new FfxMenu.Bar(c, FfxMenu.HP_COL);
            mp = text("", 20, FfxMenu.TEXT, false);
            mp.setPadding(0, 14, 0, 0);
            mpBar = new FfxMenu.Bar(c, FfxMenu.MP_COL);
            right.addView(hp);
            LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 12);
            blp.setMargins(0, 6, 0, 0);
            right.addView(hpBar, blp);
            right.addView(mp);
            LayoutParams mlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 12);
            mlp.setMargins(0, 6, 0, 0);
            right.addView(mpBar, mlp);
            addView(right, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        }

        void set(String who, int lv, String dressphere, int hpNow, int hpMax, int mpNow, int mpMax) {
            name.setText(who);
            level.setText("Lv " + lv);
            dress.setText(dressphere);
            hp.setText("HP  " + hpNow + " / " + hpMax);
            mp.setText("MP  " + mpNow + " / " + mpMax);
            hpBar.set(hpMax > 0 ? (float) hpNow / hpMax : 0f);
            mpBar.set(mpMax > 0 ? (float) mpNow / mpMax : 0f);
        }
    }

    /**
     * A table of the game's text in memory, found by its first strings: a run of zero-ended strings in FFX's encoding. The game may
     * load other things over it, so keep() checks every few seconds that its first strings are still there and looks again if not.
     */
    static final class TextTable {
        final int at;
        private final byte[] start;
        private final String[] strings;

        private TextTable(int at, byte[] start, String[] strings) {
            this.at = at;
            this.start = start;
            this.strings = strings;
        }

        String get(int i) {
            return i >= 0 && i < strings.length ? strings[i] : null;
        }

        static TextTable keep(TextTable t, String[] first, int bytes, int count) {
            if (t != null && Arrays.equals(DualActivity.nativePeekBytes(t.at, t.start.length), t.start)) return t;
            final byte[] start = signature(first);
            final int at = DualActivity.nativeFind(start, 0x100000, 0x2000000);
            if (at < 0) return null;
            final byte[] b = new byte[bytes];
            for (int done = 0; done < bytes; done += 4096) {
                final byte[] part = DualActivity.nativePeekBytes(at + done, Math.min(4096, bytes - done));
                System.arraycopy(part, 0, b, done, Math.min(part.length, bytes - done));
            }
            final List<String> out = new ArrayList<>();
            for (int i = 0; i < bytes && out.size() < count; ) {
                int end = i;
                while (end < bytes && b[end] != 0) ++end;
                if (end >= bytes) break;
                out.add(FfxMenu.text(b, i, end));
                i = end + 1;
            }
            return new TextTable(at, start, out.toArray(new String[0]));
        }

        /** The strings encoded, each ended by a zero. */
        private static byte[] signature(String[] first) {
            final java.io.ByteArrayOutputStream s = new java.io.ByteArrayOutputStream();
            for (String f : first) {
                final byte[] e = FfxMenu.encode(f);
                s.write(e, 0, e.length);
                s.write(0);
            }
            return s.toByteArray();
        }
    }
}
