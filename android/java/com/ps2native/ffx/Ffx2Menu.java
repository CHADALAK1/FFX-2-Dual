package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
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
 * and the place above them, and the play time, the Story Completion the save screen shows and gil below. In a battle the cards and
 * the footer give way to the battle page: a row for each of the girls (dressphere, HP, MP and her turn gauge, gold on her turn) and a
 * card for each enemy (name, HP, its turn gauge and what the elements do to it). Everything is read from the game's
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
    // The battle page (found 2026-12-07 in RAM dumps of the opening concert's battle): every fighter has a record of UNIT_SIZE bytes,
    // fighter k's (k < 31) at the pointer in UNITS + k * UNIT_SIZE (routine 0x1C5200); the pointer is 0 outside a battle. Yuna, Rikku
    // and Paine are fighters 0-2, the enemies come later (from 15 in the concert, with the stage's props among them).
    static final int UNITS = 0x51B860, UNIT_SIZE = 0x1580, UNIT_COUNT = 31, GIRLS = 3;
    // In a record: +0x00 not 0 while in use, +0x10 the side (0 the party, 1 the enemies), +0x110 the name (FFX's encoding, 40 bytes),
    // +0x13C and +0x140 max HP and MP as they are in this battle, +0x16C and +0x170 HP and MP, +0x620 the dressphere worn (0x5000 +
    // its number, as in RECORDS), +0x790 the time left before the next turn (s32, counting down at the fighter's speed; 0 or less:
    // ready) out of the u16 at +0x794, and the byte at +0x152C set while the fighter takes part (0 for props, and for enemies that
    // have fallen).
    static final int U_USED = 0x00, U_SIDE = 0x10, U_NAME = 0x110, U_NAME_BYTES = 40, U_HP_MAX = 0x13C, U_MP_MAX = 0x140, U_HP = 0x16C,
            U_MP = 0x170, U_DRESS = 0x620, U_WAIT = 0x790, U_WAIT_FULL = 0x794, U_READ = 0x798, U_FIGHTING = 0x152C;
    // +0x168 to +0x16B: what the elements do to the fighter, a byte of element bits each in FfxMenu.ELEMENT_KINDS' order (absorbs,
    // immune, half, weak) as in FFX's records. Routine 0x1FD158 applies them to damage: weak doubles it; otherwise an element that is
    // none of the other three leaves it; otherwise half halves it, immune makes it 0, absorbs turns it into healing. The bits are
    // the commands' (the byte at +0x2E of their entries of 0x88 bytes, which routine 0x1FB068 reads): 1 fire, 2 ice, 4 lightning,
    // 8 water, 0x10 gravity (Demi, Black Hole), 0x20 holy. The concert's Goons have none; its "????" is immune to gravity.
    static final int U_ELEMENTS = 0x168;
    static final String[] ELEMENTS = {"Fire", "Ice", "Lightning", "Water", "Gravity", "Holy"};
    static final int[] ELEMENT_COLS = {FfxMenu.ELEMENT_COLS[0], FfxMenu.ELEMENT_COLS[1], FfxMenu.ELEMENT_COLS[2], FfxMenu.ELEMENT_COLS[3],
            Color.rgb(196, 150, 255), FfxMenu.ELEMENT_COLS[4]};
    static final int TURN = 0x53D048;  // the fighter whose commands the game asks for, 0xFF while nobody's
    static final int MAX_FOES = 12;
    static final int ATB_COL = Color.rgb(150, 230, 250);
    // the text tables, found by their first strings: places (a long and a short name each, after "NONAME"; place p's long name is
    // string 2p - 1) and dresspheres (a name and a description each, from "None", "----"; dressphere d's name is string 2d)
    private static final String[] PLACE_START = {"NONAME", "Besaid - Port"}, DRESS_START = {"None", "----", "Gunner"};
    private static final int PLACE_TABLE_BYTES = 40000, PLACE_STRINGS = 1200, DRESS_TABLE_BYTES = 4000, DRESS_STRINGS = 64;

    private final TextView chapter, completion, time, place, gil;
    private final Card[] cards = new Card[3];
    private final LinearLayout home, fight, foeGrid;     // the two bodies under the top line: the party's cards, or the battle
    private final Fighter[] fighters = new Fighter[GIRLS];
    private final List<Foe> foes = new ArrayList<>();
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

        home = new LinearLayout(context);
        home.setOrientation(LinearLayout.VERTICAL);
        column.addView(home, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        for (int i = 0; i < cards.length; ++i) {
            cards[i] = new Card(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            lp.setMargins(0, 16, 0, 0);
            home.addView(cards[i], lp);
        }

        // the battle: a row for each of the girls, then the enemies two to a row (refreshFoes)
        fight = new LinearLayout(context);
        fight.setOrientation(LinearLayout.VERTICAL);
        fight.setVisibility(GONE);
        column.addView(fight, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        for (int i = 0; i < fighters.length; ++i) {
            fighters[i] = new Fighter(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 14, 0, 0);
            fight.addView(fighters[i], lp);
        }
        TextView foesTitle = text("Enemies", 17, FfxMenu.DIM, true);
        foesTitle.setPadding(8, 26, 0, 4);
        fight.addView(foesTitle);
        foeGrid = new LinearLayout(context);
        foeGrid.setOrientation(LinearLayout.VERTICAL);
        fight.addView(foeGrid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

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
        home.addView(footer, flp);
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
        final boolean battling = refreshBattle(members);
        home.setVisibility(battling ? GONE : VISIBLE);
        fight.setVisibility(battling ? VISIBLE : GONE);
        if (battling) return;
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

    /**
     * The battle page, while a battle is on (false otherwise, and the cards show): the girls in the party's order, then the
     * enemies still standing. The fighters' records are found in one look at their first words, then only those shown are read.
     */
    private boolean refreshBattle(List<Integer> members) {
        if ((DualActivity.peek1(FIELD_STATE, 4) & FIELD_BATTLE) == 0) return false;
        final int base = DualActivity.peek1(UNITS, 4);
        if (base < 0x100000 || base > 0x2000000 - UNIT_SIZE * UNIT_COUNT) return false;
        final int[] addr = new int[3 * UNIT_COUNT], size = new int[3 * UNIT_COUNT], got = new int[3 * UNIT_COUNT];
        for (int k = 0; k < UNIT_COUNT; ++k) {
            final int r = base + k * UNIT_SIZE;
            addr[3 * k] = r + U_USED;
            size[3 * k] = 4;
            addr[3 * k + 1] = r + U_SIDE;
            size[3 * k + 1] = 1;
            addr[3 * k + 2] = r + U_FIGHTING;
            size[3 * k + 2] = 1;
        }
        DualActivity.nativePeek(addr, size, got);
        final int turn = DualActivity.peek1(TURN, 1);

        // the girls: the party's slots first, then anyone else in the battle
        final List<Integer> order = new ArrayList<>(members);
        for (int k = 0; k < GIRLS; ++k) if (!order.contains(k)) order.add(k);
        int shown = 0;
        for (int k : order) {
            if (got[3 * k] == 0 || got[3 * k + 1] != 0 || shown >= fighters.length) continue;
            final byte[] rec = DualActivity.nativePeekBytes(base + k * UNIT_SIZE, U_READ);
            if (rec.length < U_READ) continue;
            final int dress = u16(rec, U_DRESS) & 0xFFF;
            final String dressName = dress == 0 || dresses == null ? null : dresses.get(2 * dress);
            fighters[shown].set(NAMES[k], dressName == null ? "" : dressName, u32(rec, U_HP), u32(rec, U_HP_MAX), u32(rec, U_MP),
                    u32(rec, U_MP_MAX), filled(rec), turn == k);
            fighters[shown++].setVisibility(VISIBLE);
        }
        for (int i = shown; i < fighters.length; ++i) fighters[i].setVisibility(GONE);

        // the enemies taking part (props and fallen enemies are not)
        final List<Integer> standing = new ArrayList<>();
        for (int k = GIRLS; k < UNIT_COUNT && standing.size() < MAX_FOES; ++k)
            if (got[3 * k] != 0 && got[3 * k + 1] != 0 && got[3 * k + 2] != 0) standing.add(k);
        refreshFoes(standing.size());
        for (int i = 0; i < standing.size(); ++i) {
            final byte[] rec = DualActivity.nativePeekBytes(base + standing.get(i) * UNIT_SIZE, U_READ);
            if (rec.length < U_READ) continue;
            foes.get(i).set(FfxMenu.text(rec, U_NAME, U_NAME + U_NAME_BYTES), u32(rec, U_HP), u32(rec, U_HP_MAX), filled(rec),
                    u32(rec, U_ELEMENTS), rec);
        }
        return shown > 0 || !standing.isEmpty();
    }

    /** How full a fighter's turn gauge is, 0 to 1 (1: ready, or waiting for its commands). */
    private static float filled(byte[] rec) {
        final int left = u32(rec, U_WAIT), full = u16(rec, U_WAIT_FULL);
        if (left <= 0) return 1f;
        return full > 0 ? Math.max(0f, 1f - (float) left / full) : 0f;
    }

    /** n enemy cards, two to a row (three when there are more than eight); built again only when the count changes. */
    private void refreshFoes(int n) {
        if (foes.size() == n) return;
        foes.clear();
        foeGrid.removeAllViews();
        final int perRow = n > 8 ? 3 : 2;
        LinearLayout row = null;
        for (int i = 0; i < n || (row != null && i % perRow != 0); ++i) {
            if (i % perRow == 0) {
                row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.setMargins(0, 12, 0, 0);
                foeGrid.addView(row, rlp);
            }
            // past the last enemy: empty room, so the last row's cards keep the width of the others
            final View v = i < n ? new Foe(getContext(), perRow > 2) : new View(getContext());
            if (v instanceof Foe) foes.add((Foe) v);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(i % perRow == 0 ? 0 : 12, 0, 0, 0);
            row.addView(v, lp);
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

    /** One of the girls on the battle page: name and dressphere over her turn gauge on the left, HP and MP over their bars on the
     *  right. Her name and rim turn gold while the game asks for her commands; the name is red while she is down. */
    final class Fighter extends LinearLayout {
        private final TextView name, dress, hp, mp;
        private final FfxMenu.Bar hpBar, mpBar, gauge;
        private final android.graphics.drawable.Drawable plain, lit;
        private int look = -1;

        Fighter(Context c) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(28, 14, 28, 18);
            plain = FfxMenu.panel(FfxMenu.PANEL_TOP, FfxMenu.PANEL_BOTTOM, FfxMenu.RIM, 14);
            lit = FfxMenu.panel(FfxMenu.PANEL_TOP, FfxMenu.PANEL_BOTTOM, FfxMenu.GOLD, 14);
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(VERTICAL);
            name = text("", 26, FfxMenu.TEXT, true);
            dress = text("", 17, FfxMenu.DIM, true);
            dress.setPadding(0, 6, 0, 0);
            dress.setSingleLine(true);
            dress.setEllipsize(TextUtils.TruncateAt.END);
            gauge = new FfxMenu.Bar(c, ATB_COL);
            left.addView(name);
            left.addView(dress);
            LayoutParams glp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 10);
            glp.setMargins(0, 10, 30, 0);
            left.addView(gauge, glp);
            addView(left, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));
            LinearLayout right = new LinearLayout(c);
            right.setOrientation(VERTICAL);
            hp = text("", 19, FfxMenu.TEXT, false);
            hpBar = new FfxMenu.Bar(c, FfxMenu.HP_COL);
            mp = text("", 19, FfxMenu.TEXT, false);
            mp.setPadding(0, 12, 0, 0);
            mpBar = new FfxMenu.Bar(c, FfxMenu.MP_COL);
            right.addView(hp);
            LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 10);
            blp.setMargins(0, 6, 0, 0);
            right.addView(hpBar, blp);
            right.addView(mp);
            LayoutParams mlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 10);
            mlp.setMargins(0, 6, 0, 0);
            right.addView(mpBar, mlp);
            addView(right, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        }

        void set(String who, String dressphere, int hpNow, int hpMax, int mpNow, int mpMax, float ready, boolean turn) {
            name.setText(who);
            dress.setText(dressphere);
            hp.setText("HP  " + hpNow + " / " + hpMax);
            mp.setText("MP  " + mpNow + " / " + mpMax);
            hpBar.set(hpMax > 0 ? (float) hpNow / hpMax : 0f);
            mpBar.set(mpMax > 0 ? (float) mpNow / mpMax : 0f);
            gauge.set(hpNow > 0 ? ready : 0f);
            name.setTextColor(hpNow <= 0 ? FfxMenu.KO_COL : turn ? FfxMenu.GOLD : FfxMenu.TEXT);
            final int l = turn && hpNow > 0 ? 1 : 0;
            if (l != look) {
                look = l;
                setBackground(l == 1 ? lit : plain);
            }
        }
    }

    /** What the elements do to an enemy, weak first: "Weak Fire  Immune Gravity", each element in its colour (FfxMenu.elementLine's
     *  look, with FFX-2's six elements). */
    static CharSequence elementLine(byte[] rec) {
        final SpannableStringBuilder s = new SpannableStringBuilder();
        for (int k : new int[]{3, 2, 1, 0}) {
            final int bits = rec[U_ELEMENTS + k] & 0x3F;
            if (bits == 0) continue;
            if (s.length() > 0) s.append("  ");
            int from = s.length();
            s.append(FfxMenu.ELEMENT_KINDS[k]);
            s.setSpan(new ForegroundColorSpan(k == 3 ? FfxMenu.GOLD : FfxMenu.DIM), from, s.length(), 0);
            for (int e = 0; e < ELEMENTS.length; ++e) {
                if ((bits >> e & 1) == 0) continue;
                s.append(' ');
                from = s.length();
                s.append(ELEMENTS[e]);
                s.setSpan(new ForegroundColorSpan(ELEMENT_COLS[e]), from, s.length(), 0);
            }
        }
        if (s.length() == 0) s.append("No elemental weak points");
        return s;
    }

    /** An enemy on the battle page: name and HP over a bar, a thin turn gauge, then what the elements do to it. */
    final class Foe extends LinearLayout {
        private final TextView name, hp, elements;
        private final FfxMenu.Bar hpBar, gauge;
        private final boolean compact;
        private int shown = -1;  // the element bytes shown, to rebuild the line only when they change

        Foe(Context c, boolean compact) {
            super(c);
            this.compact = compact;
            setOrientation(VERTICAL);
            setPadding(18, 10, 18, 14);
            setBackground(FfxMenu.panel(FfxMenu.ENEMY_TOP, FfxMenu.ENEMY_BOTTOM, FfxMenu.ENEMY_RIM, 12));
            LinearLayout top = new LinearLayout(c);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            name = text("", compact ? 17 : 20, FfxMenu.TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(name, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            hp = text("", compact ? 14 : 16, FfxMenu.TEXT, false);
            hp.setPadding(10, 0, 0, 0);
            top.addView(hp);
            addView(top);
            hpBar = new FfxMenu.Bar(c, FfxMenu.ENEMY_HP_COL);
            LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 10);
            blp.setMargins(0, 8, 0, 0);
            addView(hpBar, blp);
            gauge = new FfxMenu.Bar(c, ATB_COL);
            LayoutParams glp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 5);
            glp.setMargins(0, 6, 0, 0);
            addView(gauge, glp);
            // one line, the type shrinking to fit a long one (several kinds at once, or three cards to a row)
            elements = text("", compact ? 14 : 16, FfxMenu.DIM, false);
            elements.setMaxLines(1);
            elements.setAutoSizeTextTypeUniformWithConfiguration(8, compact ? 14 : 16, 1, TypedValue.COMPLEX_UNIT_SP);
            LayoutParams elp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, compact ? 19 : 22, c.getResources().getDisplayMetrics())));
            elp.setMargins(0, 6, 0, 0);
            addView(elements, elp);
        }

        void set(String n, int hpNow, int hpMax, float ready, int elementBytes, byte[] rec) {
            name.setText(n);
            hp.setText(compact ? String.valueOf(hpNow) : "HP " + hpNow + "/" + hpMax);  // a narrow card: the bar says the rest
            hpBar.set(hpMax > 0 ? (float) hpNow / hpMax : 0f);
            gauge.set(ready);
            if (elementBytes == shown) return;
            shown = elementBytes;
            elements.setText(elementLine(rec));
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
