package com.ps2native.ffx;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * FINAL FANTASY X (USA, SLUS-20312) on the second screen: a menu laid out like the game's own (a help line, the party, the
 * commands, play time and gil) that stays live while the game runs on the main screen. Item and Status are pages of this menu,
 * read from the game's memory; the other commands open the game's real menu at that command (it is then shown on this screen and
 * the game pauses, as it does on the console). Drawn with its own simple graphics; the names and texts come from the game's memory.
 *
 * Addresses (found from RAM dumps, ANDROID_PLAN.md): character blocks of 0x94 bytes from 0x31B8B4, gil 0x31A028, play time in
 * seconds 0x31639C, inventory item ids 0x31A1AC (u16 x 112) and counts 0x31A3AC (u8 x 112), the item text table found by searching
 * for Potion's entry, the main menu's cursor 0x67F9A8.
 */
final class FfxMenu extends FrameLayout {
    static final int CHAR_BASE = 0x31B8B4, CHAR_SIZE = 0x94, GIL = 0x31A028, PLAY_SECONDS = 0x31639C;
    static final int INV_IDS = 0x31A1AC, INV_COUNTS = 0x31A3AC, INV_SLOTS = 112, ITEM_FIRST = 0x2000;
    static final int MENU_CURSOR = 0x67F9A8;
    // where the party is: a u16 save field (found by walking from Kilika Woods, 70, into the Residential Area, 65) that numbers the
    // place in the game's place-name table, two names a place (the long one its menu shows by Location, then a short one). The
    // table stays in memory; it starts "None", "None", "Zanarkand - Stadium" and has 349 places.
    static final int PLACE = 0x3162EE, PLACE_COUNT = 349;
    // the game's own menu, for using an item through it: open flag, screen state (26 = Item), list or tabs, tab cursor, list cursor
    // row/column, the target pop-up's open flag and cursor, and the order the party is listed in (character numbers, 0xFF after)
    static final int MENU_OPEN = 0x320770, MENU_STATE = 0x323B7C, ITEM_IN_LIST = 0x67E74D, ITEM_TAB = 0x67E750, ITEM_ROW = 0x67E6B8,
            ITEM_COL = 0x67E6C8, TARGET_OPEN = 0x67E6B5, TARGET_CURSOR = 0x67E7E8, PARTY_ORDER = 0x67F860;
    // in a character block
    static final int HP = 0x14, MP = 0x18, HP_MAX = 0x1C, MP_MAX = 0x20, JOINED = 0x24, STATS = 0x27, OD = 0x31, OD_MAX = 0x32, SLV = 0x33;
    static final String[] NAMES = {"Tidus", "Yuna", "Auron", "Kimahri", "Wakka", "Lulu", "Rikku"};
    static final String[] STAT_NAMES = {"Strength", "Defense", "Magic", "Magic Def", "Agility", "Luck", "Evasion", "Accuracy"};
    static final String[] COMMANDS = {"Sphere Grid", "Item", "Ability", "Overdrive", "Equip", "Status", "Aeons", "Formation", "Config", "Help", "Map"};
    static final int CMD_ABILITY = 2, CMD_EQUIP = 4;
    static final int CMD_ITEM = 1, CMD_STATUS = 5;  // the commands this menu shows itself; the rest open the game's menu
    static final int CMD_SPHERE = 0, PAGE_SPHERE = 101;  // the Sphere Grid: a live map (page 0 is home, so it has its own page number)
    static final int CMD_OVERDRIVE = 3, CMD_AEONS = 6, CMD_FORMATION = 7, CMD_CONFIG = 8;
    static final int CMD_MAP = 10;  // the field map (FieldMapView): not in the game's menu, so after its commands
    // Overdrive modes (found by setting Tidus's mode in the game's Overdrive screen): +0x30 of a character block is the mode in use
    // (0 Warrior ... 16 Loner, the order of the game's mode text), +0x80 a u32 of the modes learned, a bit each, and +0x58 a u16 per
    // mode that counts its uses down: at the end of a battle the game learns every mode whose count is 0 (0x1E1360). The game's Set
    // Mode changes only the mode byte. Its list shows the learned ones, Stoic first.
    static final int OD_MODE = 0x30, OD_LEARNED = 0x80, OD_COUNTS = 0x58, OD_MODES = 17;
    static final String[] OD_MODE_NAMES = {"Warrior", "Comrade", "Stoic", "Healer", "Tactician", "Victim", "Dancer", "Avenger", "Slayer", "Hero",
            "Rook", "Victor", "Coward", "Ally", "Sufferer", "Daredevil", "Loner"};
    static final int[] OD_ORDER = {2, 0, 1, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    // the aeons: character blocks 8 to 17 (7 is a guest), laid out as the party's; +0x24 is 0x11 once Yuna has the aeon
    static final String[] AEONS = {"Valefor", "Ifrit", "Ixion", "Shiva", "Bahamut", "Anima", "Yojimbo", "Cindy", "Sandy", "Mindy"};
    static final int AEON_FIRST = 8;
    // the formation: the party in battle order (character numbers, 0xFF after the last), the first three fighting. The game's
    // Formation swaps two of these bytes (and its menu's own copy at 0x67F860, which it makes again each time the menu opens).
    static final int FORMATION = 0x31A038, FORMATION_MAX = 8, FRONT_LINE = 3;
    // the game's options (found by switching each in its Config): bits of two bytes. Per setting: the byte (0 for 0x319FEC, 1 for
    // 0x319FED), the bit, and 1 when a set bit means the first choice
    static final int CONFIG_A = 0x319FEC, CONFIG_B = 0x319FED, SET_SOUND_MODE = 0x0024F1C8, CONFIG_SOUND = 0;
    static final String[] CONFIG_NAMES = {"Sound", "Subtitles", "Names", "Cursor", "Help", "Aeons", "Map", "Vibration"};
    static final String[][] CONFIG_CHOICES = {{"Stereo", "Mono"}, {"On", "Off"}, {"On", "Off"}, {"Default", "Memory"}, {"On", "Off"},
            {"Default", "Short"}, {"On", "Off"}, {"On", "Off"}};
    static final int[][] CONFIG_BITS = {{0, 0x01, 1}, {1, 0x02, 1}, {0, 0x20, 1}, {0, 0x02, 0}, {1, 0x04, 1}, {1, 0x08, 1}, {0, 0x40, 1}, {0, 0x10, 1}};
    static final String[] CONFIG_HELP = {"Stereo or mono sound.", "Subtitles during scenes.", "The speaker's name with the subtitles.",
            "Default: the game's menu cursors start at the top. Memory: they stay where they were.", "The help line in the game's menus.",
            "Default: aeons' full summoning scenes. Short: shorter ones.", "The mini-map on the field.", "Controller vibration."};
    // The app's own display settings under the game's: widescreen (widescreen.txt in the files folder holds the patch lines, see
    // DualActivity.nativeWidescreen; the row is there only with it) and the inner resolution (switched live; the runner keeps it in
    // keys.ini for the next start).
    static final String WIDESCREEN_FILE = "widescreen.txt", DISPLAY_PREFS = "display";
    static final String[] SCALE_CHOICES = {"1x", "2x"};
    static final int NODE_TYPES = 119;  // entries of the game's node text table (Lv. 3 Lock ... Ultima)
    private static final boolean[] JOINED_NOW = new boolean[7];
    // gear: 22-byte entries from GEAR_BASE (+0 name id, +2 exists, +4 owner, +5 0 weapon / 1 armor, +11 slots, +14 four ability ids,
    // 0x00FF for an empty slot); a character's weapon and armor are entry numbers at +0x25 and +0x26 of the character block (0xFF: none)
    static final int GEAR_BASE = 0x31A77C, GEAR_SIZE = 22, WEAPON = 0x25, ARMOR = 0x26;
    // +6 of an entry is who has it on (0xFF: nobody); the list is 200 entries, up to the character blocks at 0x31B8AC.
    // Changing gear, as the game's Equip screen does it: 0x1BF0A0(character, 0 weapon / 1 armor, entry) frees the old piece and
    // puts the new one on, then 0x2253E8(character) recalculates them (0x1BD9C8) and keeps HP and MP within the new maximum.
    static final int GEAR_ENTRIES = 200, GEAR_WORN_BY = 6, EQUIP = 0x001BF0A0, EQUIP_RECALC = 0x002253E8;
    // learned abilities: a bitfield at +0x36 of the character block; ability n (entry n of the game's command table, Delay Attack
    // first) is bit n + 6, the first six bits being the commands before it (checked in the game's own Ability screen)
    static final int LEARNED = 0x36, LEARNED_FIRST_BIT = 6, LEARNED_BITS = 78;
    // Casting outside battle, as the game's Ability screen does it (found by watching Yuna cast Cure on Tidus): an ability's command
    // id is 0x3000 + its learned bit. 0x24AF80(id) selects it (the ability version of the Item screen's 0x24AD98): the party members
    // it can help now as bits of the menu's party order at 0x67FB28, one target (1) or everyone (0) at 0x67FB2C, the kind at
    // 0x67FB2D. 0x1BB478(id, 0) is its 96-byte command record, MP cost at +37. The screen then sets the caster's MP with
    // 0x23FCD0(caster, MP) (0x23FCB0(caster) reads it) and applies it with 0x24A9A8(target, caster) for kinds 0 and 2.
    static final int ABILITY_FIRST_ID = 0x3000, ABILITY_SELECT = 0x0024AF80, COMMAND_RECORD = 0x001BB478, COMMAND_MP_COST = 37,
            GET_MP = 0x0023FCB0, SET_MP = 0x0023FCD0, ABILITY_APPLY = 0x0024A9A8;
    // battle (found from RAM dumps during a battle on the S.S. Winno): a block of the game's globals that is all zeros outside battle;
    // +0xD1 is 4 while a command menu waits for input (0 during actions), +0xD8 whose turn it is, +0xDE the command cursor, +0xF0 a
    // pointer to the active character's command list (command ids, 0x00FF after the last; names: command table entry id - 0x3000)
    static final int BATTLE_READY = 0x3217D1, BATTLE_TURN = 0x3217D8, BATTLE_CURSOR = 0x3217DE, BATTLE_LIST = 0x3217F0;
    static final int PAGE_BATTLE = 100;
    // Whose choice the battle waits for: the character's number (BATTLE_TURN's) from their command prompt, through its lists and
    // its target, until the choice is made; 0xFF from then on, through actions, summons and enemy turns. Written only when that
    // changes (watched: 0xFF as the battle menu starts, the number as a prompt comes up, 0xFF as the target is confirmed), so it
    // is never caught halfway. So in all of about 150 battle RAM dumps (Besaid, Kilika, the Djose Highroad, Sin; commands, lists,
    // targets, actions, a summon and its aeon); 0 or 0xFF outside battle. Found 2026-12-04, replacing the battle camera (25 while a
    // target is chosen, but not asked for again when a target follows an action that has not quite ended, so it could stay 25
    // into the next turn's commands and actions). 0x31621E agrees, but is cleared and set again every other frame.
    static final int BATTLE_INPUT_WHO = 0x3220B4, NOBODY = 0xFF;
    // The battle menu's windows: WINDOW_COUNT records of WINDOW_SIZE bytes from WINDOWS (the command window first: its state is
    // BATTLE_READY). +1 the state, WINDOW_ACTIVE for the one taking input, the newest on top (a window keeps it after its choice
    // is made, through the action, so BATTLE_INPUT_WHO says whether it is still being chosen); +140 the routine that runs it, which
    // says what it is: the commands, a two-column list (Skill, Magic, Item, Use, also an aeon's), the Overdrive window, the Summon
    // list, the gear menu (Right on the commands: Weapon, Armor, Escape) and its weapon or armor list (these four one column, all
    // drawn where the lists are), the target, or the Switch window (the reserve, drawn at the top left). +0x40 the first entry
    // shown, +0x42 the cursor (entry numbers, two a row in a two-column list). +0x24 which list it is (0x01 Overdrive, 0x02 Yuna's
    // Wht Magic or Auron's Skill, 0x04 an aeon's Blk Magic, 0x06 Summon, 0x10 Kimahri's Skill, 0x13 Blk Magic, 0x14 Item, 0x15
    // Tidus's Special, 0x32 Use) or how many entries (the gear menu's three, the reserve's); the Switch window's +0x20 points to
    // its reserve, u16 character numbers in its order, 0xFF after the last (found 2026-12-04 in Sin and Kilika Woods).
    static final int WINDOWS = 0x3217D0, WINDOW_COUNT = 8, WINDOW_SIZE = 204, WINDOW_STATE = 1, WINDOW_ACTIVE = 4, WINDOW_RUN = 140,
            WINDOW_FIRST = 0x40, WINDOW_CURSOR = 0x42, SWITCH_WHO = 0x20;
    static final int RUN_COMMANDS = 0x20E960, RUN_LIST = 0x20FC10, RUN_OVERDRIVE = 0x20ECF0, RUN_SUMMON = 0x210310, RUN_TARGET = 0x210E78,
            RUN_GEAR = 0x20F478, RUN_GEAR_LIST = 0x2104D0, RUN_SWITCH = 0x212288;
    // who is targeted: bit n for character n (the party, then the aeons; see NAME_TABLE), bit 20 + n for the n-th enemy record
    static final int TARGET_SET = 0x316110, TARGET_FIRST_ENEMY = 20;
    // The characters' names as the player gave them: NAME_SIZE bytes each from NAME_TABLE in character order (Tidus, Yuna, Auron,
    // Kimahri, Wakka, Lulu, Rikku, Seymour, then the aeons from Valefor to Mindy, the 18th). An aeon's turn is turn number 8 and
    // up, its block CHAR_SIZE apart like the party's (found 2026-12-04 with Valefor out).
    static final int NAME_TABLE = 0x31C62C, NAME_SIZE = 20, CHARACTERS = 18;
    // on the field: 2 on the field and in its menus, 0 in a battle (every RAM dump so far, about 110: Besaid, the S.S. Winno and
    // Kilika; commands, lists, targets and actions in battle; the field, the menu and right after a battle). The battle's own blocks
    // are not all cleared after a battle, so this is what ends the panel.
    static final int ON_FIELD = 0x310774;
    // The field's state word (record 0 of the engine's, which the event scripts' native functions change): bit 1 is on while the
    // player has control (the scripts' functions 005D and 005E, enable and disable player control, set and clear it, so it is off
    // through cutscenes; in every RAM dump so far it was off in the opening's cutscenes and on the title, and on wherever Tidus could
    // walk, Zanarkand and Kilika), bit 12 while the menu may be opened (function 00E9), bit 31 in a battle.
    static final int FIELD_STATE = 0x571248, FIELD_CONTROL = 1 << 1, FIELD_BATTLE = 1 << 31;

    /** No game loaded yet (the place is "None"): the pictures at start, the title and its load screen. */
    static boolean onTitle() {
        return DualActivity.peek1(PLACE, 2) == 0;
    }

    /** A cutscene, or a talk: the player has no control, outside a battle. */
    static boolean playerWaits() {
        final int s = DualActivity.peek1(FIELD_STATE, 4);
        return (s & FIELD_CONTROL) == 0 && (s & FIELD_BATTLE) == 0;
    }
    // the front line's HP and MP as the battle shows them (found in a battle in Kilika Woods, with each character's HP set apart):
    // three slots 0x90 apart from BATTLE_HP, in the order the game lists them; +0 HP, +0x18 MP. Who is in each slot: u16 character
    // numbers from BATTLE_WHO. Max HP and MP come from the character blocks.
    static final int BATTLE_WHO = 0x6763A8, BATTLE_HP = 0x6763BC, BATTLE_SLOT = 0x90, BATTLE_MP = 0x18, BATTLE_SLOTS = 3;
    // The enemies (found 2026-12-04 from RAM dumps of battles on the S.S. Liki, in Besaid and on the Djose Highroad): the battle's
    // characters are records ENEMY_SIZE apart, the party's first, then the aeons', then from the 21st the enemies, eight at most; a
    // pointer to the first enemy is at ENEMY_PTR. In a record: +0x10 not 0 while it is in use, +0x200 the name (the Sensor line follows
    // it), +0x240 max HP, +0x27C HP, then a byte each of the elements it absorbs, is immune to, halves and is weak to, from
    // ENEMY_ELEMENTS (1 fire, 2 ice, 4 lightning, 8 water, 0x10 holy: the Yellow Element absorbs lightning, halves fire and ice and is
    // weak to water; Ragora is weak to fire).
    static final int ENEMY_PTR = 0x646364, ENEMY_SIZE = 0xC40, ENEMY_MAX = 8, ENEMY_USED = 0x10, ENEMY_NAME = 0x200, ENEMY_HP_MAX = 0x240,
            ENEMY_HP = 0x27C, ENEMY_ELEMENTS = 0x286;
    static final String[] ELEMENTS = {"Fire", "Ice", "Lightning", "Water", "Holy"};
    static final String[] ELEMENT_KINDS = {"Absorbs", "Immune", "Half", "Weak"};  // in the order of the record's bytes
    // Overdrive: +0x28 of a slot is how much of its gauge bar is filled, in the game's pixels (155 = full: the OVERDRIVE tab shows
    // and Left on the command menu opens it, Right closes it). Its window holds one entry (Swordplay for Tidus in Kilika, Bushido
    // for Auron in Sin).
    static final int OD_BAR = 0x28, OD_BAR_FULL = 155;
    // where the game draws them, in parts of its picture: the list window (three rows, of two columns or one) and the help line
    static final float[] LIST_WINDOW = {0.0f, 0.80f, 0.73f, 0.18f}, HELP_LINE = {0.0f, 0.0f, 1.0f, 0.095f};
    static final float LIST_ROW0 = 0.841f, LIST_ROW_STEP = 0.048f, LIST_COLUMN_SPLIT = 0.40f;
    // VIEW_TARGET_ALL: more than one target at once (Flee: the whole party), named on this screen (the game draws no help line
    // for Flee's, so there is nothing to show of it); VIEW_SWITCH: the Switch window's reserve, as buttons on this screen (the
    // window is too tall to show here at the width of the screen)
    static final int VIEW_COMMANDS = 0, VIEW_LIST = 1, VIEW_TARGET = 2, VIEW_WAIT = 3, VIEW_TARGET_ALL = 4, VIEW_SWITCH = 5;
    static final String[] ABILITY_GROUPS = {"Skill", "Special", "White Magic", "Black Magic"};
    static final int[] ABILITY_GROUP_START = {0, 16, 37, 59, 78};

    // colours: deep blue panels, pale text, a gold accent
    static final int INK = Color.rgb(8, 10, 30), PANEL_TOP = Color.rgb(46, 56, 150), PANEL_BOTTOM = Color.rgb(16, 20, 70),
            RIM = Color.rgb(178, 184, 255), TEXT = Color.rgb(238, 242, 252), DIM = Color.rgb(160, 174, 210), GOLD = Color.rgb(240, 200, 96),
            HP_COL = Color.rgb(110, 214, 140), MP_COL = Color.rgb(110, 160, 245), OD_COL = Color.rgb(240, 150, 70), CMD_TOP = Color.rgb(96, 74, 178),
            CMD_BOTTOM = Color.rgb(44, 28, 112), KO_COL = Color.rgb(230, 100, 100);
    // the enemy cards: a dark red panel, an orange HP bar; the elements in their own colours
    static final int ENEMY_TOP = Color.rgb(98, 34, 52), ENEMY_BOTTOM = Color.rgb(36, 12, 26), ENEMY_RIM = Color.rgb(236, 150, 150),
            ENEMY_HP_COL = Color.rgb(240, 130, 80);
    static final int[] ELEMENT_COLS = {Color.rgb(255, 120, 80), Color.rgb(140, 220, 255), Color.rgb(250, 220, 90), Color.rgb(100, 160, 255),
            Color.rgb(250, 248, 230)};

    interface Host {
        ExecutorService presses();       // where button presses for the game run, one after another
    }

    private final Host host;
    private final TextView help, time, gil, place, placeLabel, speed;
    private final float[] speedNow = new float[6];
    private int lastSlowTick = -100, slowLines;
    private String[] placeNames;
    private int placeSearchTick = -100;
    private final FrameLayout body;
    private final LinearLayout home, itemPage, statusPage, partyColumn, itemGrid, statusTabs, statusTable;
    private final Card[] cards = new Card[NAMES.length];
    private int page = 0;            // 0 home, CMD_ITEM, CMD_STATUS
    private int statusChar = 0;
    private int ticks = 0;
    private String[] itemNames, itemDescs;
    private int itemTableAt = -1, itemSearchTick = -100;
    private final List<TextView[]> itemCells = new ArrayList<>();
    private int itemSelected = -1;
    private LinearLayout useBar;
    private volatile boolean busy;  // an item is being used through the game's menu
    private int castPick = -1;  // the Ability page: the ability picked to cast (its learned index), or -1
    private LinearLayout castBar;
    private String[] commandDescs;
    private int equipPick = -1;  // the Equip page: -1 weapon and armor, 0 or 1 choosing a weapon or armor from the character's own
    private boolean opened;         // the game's menu opened for it
    private boolean helpShowsItem;  // the help line shows the picked item's description (not a message)
    private final TextView[] statValues = new TextView[STAT_NAMES.length + 4];
    private final LinearLayout equipPage, equipTabs, equipBody, abilityPage, abilityTabs, abilityBody;
    private String[] gearNames, autoAbilityNames, commandNames;
    private int tableSearchTick = -100;
    private String lastEquip = "", lastAbility = "";
    private String lastOverdrive = "", lastAeon = "", lastFormation = "", lastConfig = "";
    private boolean wideOn = false;
    private final LinearLayout overdrivePage, overdriveTabs, overdriveBody, aeonPage, aeonTabs, aeonBody, formationPage, formationBody,
            configPage, configBody;
    private String[] modeDescs;
    private int modeSearchTick = -100;
    private int aeonShown = 0;       // the Aeons page: which aeon (0 Valefor ... 9 Mindy)
    private int formationPick = -1;  // the Formation page: the place picked to swap, or -1
    private final LinearLayout battlePage, battleCommands;
    private final TextView battleTitle;
    private String[] battleNames;      // the command table from "Attack": entry k = command 0x3000 + k
    private String battleKey = "";
    private boolean inBattle;
    // the airship page: shown while the airship's destination menu is open (Airship.java)
    static final int PAGE_AIRSHIP = 102;  // the airship's destination menu (after PAGE_BATTLE and PAGE_SPHERE)
    private final LinearLayout airshipPage, airshipList;
    private final AirshipMap airshipMap;
    private final android.widget.ScrollView airshipScroll;
    private final TextView airshipFly;
    private final List<TextView> airshipRows = new ArrayList<>();
    private int[] airshipIds = new int[0], airshipKnown;
    private static final String AIRSHIP_FILE = "airship_list.txt";  // the last list the game built, in the files folder
    private int airshipRow = -1, airshipDepth = -1, airshipTop = -1;
    private boolean airshipOpen, airshipBusy;
    // the checklist (Checklist.java), in place of the list when Checklist is tapped: a row per thing to get, which picks its destination
    private final android.widget.ScrollView checkScroll;
    private final LinearLayout checkList;
    private final TextView checkToggle;
    private final List<View> checkRows = new ArrayList<>();  // the rows that pick a destination, and theirs
    private final List<Integer> checkRowPlace = new ArrayList<>();
    private List<Checklist.Section> checkData;
    private String checkKey = "";
    private int checkTick = -100, checkSel = -2;
    private boolean checkOn;
    // the blitzball page: shown while a match is on (Blitz.java)
    static final int PAGE_BLITZ = 103;
    private final LinearLayout blitzPage;
    private final LinearLayout mapPage;
    private final FieldMapView fieldMap;
    private final TextView mapPlace, mapFollow;
    private boolean mapBeforeBattle;  // the map was up when a battle began: it comes back after
    private final BlitzPool blitzPool;
    private final TextView blitzScore, blitzTime, blitzWho, blitzWhat, blitzHp, blitzStats, blitzShot, blitzNearTitle;
    private final TextView[] blitzNear = new TextView[4];
    private int blitzPick = -1, blitzGone;
    private boolean blitzOpen;
    private final LinearLayout column, helpBar;
    private View cropWindow;              // see-through: the game's own window shows there (set_second_crop)
    private LinearLayout battleContent;
    private int battleView = -1;
    private long targetHintUntil;         // a command or entry was just picked: a target choice probably follows
    private float cropW, cropH;           // where the crop is drawn on this screen
    private int lastPromptTick = -1;  // when a battle command prompt was last seen
    private final LinearLayout spherePage, sphereTabs;
    private final SphereGridView sphereGrid;
    private final TextView sphereNote;
    private String[] nodeNames, nodeDescs;
    private int nodeSearchTick = -100;
    private int menuTicks;
    private TextView sphereActivate, sphereMove, sphereOther, sphereCopy;
    private LinearLayout sphereBar, sphereChoices;  // the buttons under the map, and the special spheres that fit (Other spheres)
    private HorizontalScrollView sphereChoiceScroll;
    // right of the Sphere Grid title: the chosen character's S.LV, then the spheres held (STRIP_SPHERES; the last cell only for a
    // tapped node that takes another sphere, a Fortune or Key Sphere)
    private static final int[] STRIP_SPHERES = {SphereActions.POWER, SphereActions.MANA, SphereActions.SPEED, SphereActions.ABILITY};
    private LinearLayout sphereStats;
    private final LinearLayout[] statCells = new LinearLayout[STRIP_SPHERES.length + 2];
    private final TextView[] statLabels = new TextView[statCells.length], statNumbers = new TextView[statCells.length];
    private int itemModeFor = -1;          // the item whose mode the game was asked for (selectItem)
    private boolean itemForParty;          // and whether it goes to the whole party (the game's mode 0)
    private int activateSphere;  // the sphere the Activate button uses
    private int fieldTicks;           // how many refreshes in a row the field mark was seen
    private final BattleRow[] battleCards = new BattleRow[BATTLE_SLOTS];
    private final LinearLayout enemyGrid;               // the battle page's enemy cards, in rows (refreshEnemies)
    private final List<EnemyCard> enemyCards = new ArrayList<>();
    private String enemyKey = "";
    final GridArt art;                // the game's portraits and Sphere Grid art, copied from its own screens
    private SurfaceView gameView;     // where the game's menu is drawn on this screen (for copying it)

    FfxMenu(Context context, Host host) {
        super(context);
        this.host = host;
        setBackgroundColor(INK);
        art = new GridArt(context.getExternalFilesDir(null));

        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(18, 14, 18, 14);
        addView(column, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // the help line
        helpBar = new LinearLayout(context);
        helpBar.setOrientation(LinearLayout.VERTICAL);
        helpBar.setBackground(panel(INK, Color.rgb(26, 30, 46), RIM, 14));
        helpBar.setPadding(22, 8, 22, 10);
        helpBar.addView(text("HELP", 11, GOLD, true));
        help = text("", 19, TEXT, false);
        help.setSingleLine(true);
        help.setEllipsize(TextUtils.TruncateAt.END);
        helpBar.addView(help);
        column.addView(helpBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        body = new FrameLayout(context);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.setMargins(0, 10, 0, 10);
        column.addView(body, bodyLp);

        // home: the party on the left, the commands on the right
        home = new LinearLayout(context);
        home.setOrientation(LinearLayout.HORIZONTAL);
        partyColumn = new LinearLayout(context);
        partyColumn.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < NAMES.length; ++i) {
            cards[i] = new Card(context, NAMES[i]);
            final int who = i;
            cards[i].setOnClickListener(tick(v -> openStatus(who)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            lp.setMargins(0, 4, 0, 4);
            partyColumn.addView(cards[i], lp);
        }
        home.addView(partyColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2.15f));
        LinearLayout commands = new LinearLayout(context);
        commands.setOrientation(LinearLayout.VERTICAL);
        commands.setPadding(14, 0, 0, 0);
        for (int i = 0; i < COMMANDS.length; ++i) {
            final int cmd = i;
            TextView b = text(COMMANDS[i], 19, TEXT, true);
            b.setGravity(Gravity.CENTER_VERTICAL);
            b.setPadding(26, 0, 12, 0);
            b.setBackground(panel(CMD_TOP, CMD_BOTTOM, isLive(cmd) ? GOLD : RIM, 12));
            b.setOnClickListener(tick(v -> command(cmd)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            lp.setMargins(0, 4, 0, 4);
            commands.addView(b, lp);
        }
        home.addView(commands, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        body.addView(home);

        // the item page: every slot of the inventory in two columns
        itemPage = page("Items");
        ScrollView scroll = new ScrollView(context);
        itemGrid = new LinearLayout(context);
        itemGrid.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(itemGrid);
        itemPage.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        for (int row = 0; row < INV_SLOTS / 2; ++row) {
            LinearLayout r = new LinearLayout(context);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; ++c) {
                final int slot = row * 2 + c;
                LinearLayout cell = new LinearLayout(context);
                cell.setOrientation(LinearLayout.HORIZONTAL);
                cell.setGravity(Gravity.CENTER_VERTICAL);
                cell.setPadding(22, 0, 22, 0);
                cell.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 10));
                TextView name = text("", 18, TEXT, false);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                TextView count = text("", 18, GOLD, true);
                cell.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                cell.addView(count);
                cell.setOnClickListener(tick(v -> selectItem(slot)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 72, 1f);
                lp.setMargins(4, 4, 4, 4);
                r.addView(cell, lp);
                itemCells.add(new TextView[]{name, count});
            }
            itemGrid.addView(r);
        }
        useBar = new LinearLayout(context);
        useBar.setOrientation(LinearLayout.HORIZONTAL);
        useBar.setGravity(Gravity.CENTER_VERTICAL);
        useBar.setPadding(0, 10, 0, 0);
        itemPage.addView(useBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 86));
        useBar.setVisibility(View.GONE);
        body.addView(itemPage);

        // the status page: a tab per party member, then the numbers
        statusPage = page("Status");
        statusTabs = new LinearLayout(context);
        statusTabs.setOrientation(LinearLayout.HORIZONTAL);
        statusPage.addView(statusTabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        statusTable = new LinearLayout(context);
        statusTable.setOrientation(LinearLayout.VERTICAL);
        statusTable.setPadding(30, 16, 30, 16);
        statusTable.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 14));
        String[] labels = new String[STAT_NAMES.length + 4];
        labels[0] = "HP";
        labels[1] = "MP";
        labels[2] = "Sphere Level";
        labels[3] = "Overdrive";
        System.arraycopy(STAT_NAMES, 0, labels, 4, STAT_NAMES.length);
        for (int i = 0; i < labels.length; i += 2) {
            LinearLayout r = new LinearLayout(context);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int k = i; k < i + 2; ++k) {
                TextView label = text(labels[k], 18, DIM, false);
                statValues[k] = text("-", 20, TEXT, true);
                statValues[k].setGravity(Gravity.END);
                statValues[k].setSingleLine(true);
                r.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f);
                vlp.setMargins(0, 0, k == i ? 50 : 0, 0);
                r.addView(statValues[k], vlp);
            }
            statusTable.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        tlp.setMargins(0, 10, 0, 0);
        statusPage.addView(statusTable, tlp);
        body.addView(statusPage);

        // the equip page: a tab per party member, then weapon and armor with their slots and abilities
        equipPage = page("Equip");
        equipTabs = new LinearLayout(context);
        equipTabs.setOrientation(LinearLayout.HORIZONTAL);
        equipPage.addView(equipTabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        equipBody = new LinearLayout(context);
        equipBody.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        elp.setMargins(0, 10, 0, 0);
        equipPage.addView(equipBody, elp);
        body.addView(equipPage);

        // the ability page: a tab per party member, then the learned abilities by kind
        abilityPage = page("Ability");
        abilityTabs = new LinearLayout(context);
        abilityTabs.setOrientation(LinearLayout.HORIZONTAL);
        abilityPage.addView(abilityTabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        ScrollView abilityScroll = new ScrollView(context);
        abilityBody = new LinearLayout(context);
        abilityBody.setOrientation(LinearLayout.VERTICAL);
        abilityScroll.addView(abilityBody);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        alp.setMargins(0, 10, 0, 0);
        abilityPage.addView(abilityScroll, alp);
        castBar = new LinearLayout(context);
        castBar.setOrientation(LinearLayout.HORIZONTAL);
        castBar.setGravity(Gravity.CENTER_VERTICAL);
        castBar.setPadding(0, 10, 0, 0);
        castBar.setVisibility(View.GONE);
        abilityPage.addView(castBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 96));
        body.addView(abilityPage);

        // the Overdrive page: a tab per party member, the mode in use, the modes learned (tap one to use it) and the others
        overdrivePage = page("Overdrive");
        overdriveTabs = new LinearLayout(context);
        overdriveTabs.setOrientation(LinearLayout.HORIZONTAL);
        overdrivePage.addView(overdriveTabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        overdriveBody = scrolled(overdrivePage);
        body.addView(overdrivePage);

        // the Aeons page: a tab per aeon, then its numbers and abilities
        aeonPage = page("Aeons");
        aeonTabs = new LinearLayout(context);
        aeonTabs.setOrientation(LinearLayout.HORIZONTAL);
        aeonPage.addView(aeonTabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        aeonBody = scrolled(aeonPage);
        body.addView(aeonPage);

        // the Formation page: the party in battle order; tap two to swap them
        formationPage = page("Formation");
        formationBody = scrolled(formationPage);
        body.addView(formationPage);

        // the Config page: the game's options
        configPage = page("Config");
        configBody = scrolled(configPage);
        body.addView(configPage);

        // the Sphere Grid: a tab per party member (whose activations are lit), the map, and the game's own grid for using spheres
        spherePage = page("Sphere Grid");
        // in the title's row: a cell each for S.LV and the spheres, a small name over the number (refreshSphereStats fills them)
        sphereStats = new LinearLayout(context);
        sphereStats.setOrientation(LinearLayout.HORIZONTAL);
        for (int k = 0; k < statCells.length; ++k) {
            LinearLayout cell = new LinearLayout(context);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            TextView label = text(k == 0 ? "S.LV" : "", 10, k == 0 ? GOLD : DIM, true), number = text("", 15, TEXT, true);
            for (TextView tv : new TextView[]{label, number}) {
                tv.setGravity(Gravity.CENTER);
                tv.setIncludeFontPadding(false);
                tv.setMaxLines(1);
            }
            // smaller until it fits (a Key Sphere's name in a sixth cell); fixed heights, as sizing to fit needs
            label.setAutoSizeTextTypeUniformWithConfiguration(7, 10, 1, TypedValue.COMPLEX_UNIT_SP);
            number.setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1, TypedValue.COMPLEX_UNIT_SP);
            cell.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 28));
            cell.addView(number, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 42));
            cell.setPadding(4, 0, 4, 0);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, 74, 1f);
            clp.setMargins(3, 0, 3, 0);
            sphereStats.addView(cell, clp);
            statCells[k] = cell;
            statLabels[k] = label;
            statNumbers[k] = number;
        }
        statCells[statCells.length - 1].setVisibility(View.GONE);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stp.setMargins(16, 0, 0, 0);
        ((LinearLayout) spherePage.getChildAt(0)).addView(sphereStats, stp);
        sphereTabs = new LinearLayout(context);
        sphereTabs.setOrientation(LinearLayout.HORIZONTAL);
        spherePage.addView(sphereTabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        FrameLayout sphereHolder = new FrameLayout(context);
        sphereHolder.setBackground(panel(INK, INK, RIM, 14));
        sphereHolder.setPadding(3, 3, 3, 3);
        sphereGrid = new SphereGridView(context);
        sphereGrid.setListener(this::nodePicked);
        sphereGrid.setArt(art);
        art.setRedraw(sphereGrid::invalidate);
        art.setOnChange(this::artChanged);
        sphereHolder.addView(sphereGrid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sphereNote = text("The map is read from the game's own Sphere Grid the first time it is open.\n\n"
                + "Tap \"Open the game's grid\" below, pick anyone, and close it again. After that the map is always here.", 19, TEXT, false);
        sphereNote.setGravity(Gravity.CENTER);
        sphereNote.setPadding(40, 0, 40, 0);
        sphereHolder.addView(sphereNote, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams shp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        shp.setMargins(0, 10, 0, 10);
        spherePage.addView(sphereHolder, shp);
        // under the map: Activate and Move here for the tapped node (when they apply), and the game's own grid
        sphereBar = new LinearLayout(context);
        sphereBar.setOrientation(LinearLayout.HORIZONTAL);
        sphereActivate = text("", 18, GOLD, true);
        sphereMove = text("", 18, TEXT, true);
        sphereOther = text("Other spheres", 18, TEXT, true);
        sphereCopy = text("Copy the game's art", 18, TEXT, true);
        TextView useGrid = text("Game's grid", 18, TEXT, true);
        TextView[] barButtons = {sphereActivate, sphereMove, sphereOther, sphereCopy, useGrid};
        for (TextView b : barButtons) {
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setPadding(10, 0, 10, 0);
            b.setBackground(panel(CMD_TOP, CMD_BOTTOM, b == sphereActivate ? GOLD : RIM, 12));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT,
                    b == useGrid ? 0.8f : b == sphereOther ? 1.0f : 1.3f);
            blp.setMargins(4, 0, 4, 0);
            sphereBar.addView(b, blp);
        }
        sphereActivate.setVisibility(View.GONE);
        sphereMove.setVisibility(View.GONE);
        sphereOther.setVisibility(View.GONE);
        sphereOther.setOnClickListener(tick(v -> showSphereChoices(true)));
        sphereCopy.setOnClickListener(tick(v -> {
            if (art.backgroundFixed()) copyPortraits();
            else copyGridArt();
        }));
        sphereActivate.setOnClickListener(tick(v -> sphereAction(true)));
        sphereMove.setOnClickListener(tick(v -> sphereAction(false)));
        useGrid.setOnClickListener(v -> {
            gameSound(SOUND_SELECT);
            help.setText("Opening the Sphere Grid in the game's menu...");
            openGameMenu(CMD_SPHERE);
        });
        spherePage.addView(sphereBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        // in place of the bar after Other spheres: a button per special sphere that fits the tapped node, and Back
        sphereChoiceScroll = new HorizontalScrollView(context);
        sphereChoiceScroll.setHorizontalScrollBarEnabled(false);
        sphereChoices = new LinearLayout(context);
        sphereChoices.setOrientation(LinearLayout.HORIZONTAL);
        sphereChoiceScroll.addView(sphereChoices, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sphereChoiceScroll.setVisibility(View.GONE);
        spherePage.addView(sphereChoiceScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 76));
        body.addView(spherePage);
        sphereGrid.loadLayout(context.getExternalFilesDir(null));

        // the battle page: whose turn, that character's commands, and a pad for submenus and targets (shown on the main screen)
        battlePage = new LinearLayout(context);
        battlePage.setOrientation(LinearLayout.VERTICAL);
        cropWindow = new View(context);
        cropWindow.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) tapList(e.getX(), e.getY());
            return true;
        });
        battlePage.addView(cropWindow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0));
        battleContent = new LinearLayout(context);
        battleContent.setOrientation(LinearLayout.VERTICAL);
        battleContent.setBackgroundColor(INK);
        battlePage.addView(battleContent, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        // the front line: name, HP and MP, as on the main screen
        for (int i = 0; i < BATTLE_SLOTS; ++i) {
            battleCards[i] = new BattleRow(context);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.setMargins(0, i == 0 ? 6 : 3, 0, 0);
            battleContent.addView(battleCards[i], blp);
        }
        // the enemies: name, HP and what the elements do to them
        enemyGrid = new LinearLayout(context);
        enemyGrid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gridLp.setMargins(0, 8, 0, 0);
        battleContent.addView(enemyGrid, gridLp);
        battleTitle = text("", 26, GOLD, true);
        battleTitle.setPadding(8, 8, 0, 8);
        battleContent.addView(battleTitle);
        battleCommands = new LinearLayout(context);
        battleCommands.setOrientation(LinearLayout.VERTICAL);
        battleContent.addView(battleCommands, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout pad = new LinearLayout(context);
        pad.setOrientation(LinearLayout.HORIZONTAL);
        pad.setPadding(0, 10, 0, 0);
        String[] padLabels = {"◀", "▲", "▼", "▶", "Confirm", "Back"};
        int[] padButtons = {DualActivity.LEFT, DualActivity.UP, DualActivity.DOWN, DualActivity.RIGHT, DualActivity.CROSS, DualActivity.CIRCLE};
        for (int i = 0; i < padLabels.length; ++i) {
            final int button = padButtons[i];
            TextView b = text(padLabels[i], 20, TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setBackground(panel(CMD_TOP, CMD_BOTTOM, i >= 4 ? GOLD : RIM, 12));
            b.setOnClickListener(v -> host.presses().execute(() -> {
                try {
                    DualActivity.press(button);
                } catch (InterruptedException ignored) {
                }
            }));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 90, i >= 4 ? 1.6f : 1f);
            lp.setMargins(4, 0, 4, 0);
            pad.addView(b, lp);
        }
        battleContent.addView(pad);
        body.addView(battlePage);

        // the airship page: Spira drawn with the destinations on it, the game's list beside it, and Fly, Input and Search under them
        airshipPage = page("Airship");
        ((ViewGroup) airshipPage.getChildAt(0)).getChildAt(0).setOnClickListener(cancel(v -> airshipPress(Airship::back)));
        LinearLayout airshipBody = new LinearLayout(context);
        airshipBody.setOrientation(LinearLayout.HORIZONTAL);
        airshipMap = new AirshipMap(context);
        airshipMap.setOnPick(this::airshipTap);
        // in Search, a tap on the map moves the game's search cursor there (Search here then searches)
        airshipMap.setOnSearch((x, z) -> {
            if (airshipBusy) return;
            help.setText("Moving the search cursor there...");
            airshipRun(() -> Airship.searchTo(x, -z), null);
        });
        airshipBody.addView(airshipMap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.45f));
        airshipScroll = new android.widget.ScrollView(context);
        airshipScroll.setVerticalScrollBarEnabled(false);
        airshipList = new LinearLayout(context);
        airshipList.setOrientation(LinearLayout.VERTICAL);
        airshipScroll.addView(airshipList);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        slp.setMargins(12, 0, 0, 0);
        airshipBody.addView(airshipScroll, slp);
        checkScroll = new android.widget.ScrollView(context);
        checkScroll.setVerticalScrollBarEnabled(false);
        checkList = new LinearLayout(context);
        checkList.setOrientation(LinearLayout.VERTICAL);
        checkScroll.addView(checkList);
        checkScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.6f);
        clp.setMargins(12, 0, 0, 0);
        airshipBody.addView(checkScroll, clp);
        airshipPage.addView(airshipBody, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout airshipBar = new LinearLayout(context);
        airshipBar.setOrientation(LinearLayout.HORIZONTAL);
        airshipBar.setPadding(0, 10, 0, 0);
        airshipFly = text("", 19, GOLD, true);
        TextView input = text("Password", 18, TEXT, true), search = text("Search", 18, TEXT, true);
        checkToggle = text("Checklist", 18, TEXT, true);
        TextView[] airshipButtons = {airshipFly, input, search, checkToggle};
        for (TextView b : airshipButtons) {
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setPadding(10, 0, 10, 0);
            b.setBackground(panel(CMD_TOP, CMD_BOTTOM, b == airshipFly ? GOLD : RIM, 12));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, 84, b == airshipFly ? 2f : 1f);
            blp.setMargins(4, 0, 4, 0);
            airshipBar.addView(b, blp);
        }
        // Fly in the list; in Input and Search the game's X (past Input's messages, or search where the cursor is)
        airshipFly.setOnClickListener(v -> {
            if (airshipTop == Airship.TOP_INPUT || airshipTop == Airship.TOP_SEARCH) airshipPress(() -> DualActivity.press(DualActivity.CROSS));
            else if (airshipRow >= 0) airshipFlyTo(airshipRow);
        });
        input.setOnClickListener(tick(v -> airshipPress(() -> Airship.open(Airship.TOP_INPUT))));
        search.setOnClickListener(tick(v -> airshipPress(() -> Airship.open(Airship.TOP_SEARCH))));
        checkToggle.setOnClickListener(tick(v -> setChecklist(!checkOn)));
        airshipPage.addView(airshipBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(airshipPage);

        // the blitzball page: the pool from above, beside the score, the clock and the numbers of the player with the ball
        blitzPage = page("Blitzball");
        // no Back: the page is up for the whole match and goes by itself when the match ends (the bar keeps Back's height)
        final LinearLayout blitzBar = (LinearLayout) blitzPage.getChildAt(0);
        blitzBar.removeViewAt(0);
        blitzBar.setMinimumHeight(64);
        blitzBar.getChildAt(0).setPadding(8, 0, 0, 0);
        LinearLayout blitzBody = new LinearLayout(context);
        blitzBody.setOrientation(LinearLayout.HORIZONTAL);
        blitzPool = new BlitzPool(context);
        blitzPool.setOnPick(i -> blitzPick = i == blitzPick ? -1 : i);
        blitzBody.addView(blitzPool, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f));
        LinearLayout blitzSide = new LinearLayout(context);
        blitzSide.setOrientation(LinearLayout.VERTICAL);
        blitzSide.setBackground(panel(INK, Color.rgb(26, 30, 46), RIM, 14));
        blitzSide.setPadding(22, 14, 18, 14);
        blitzScore = text("", 21, GOLD, true);
        blitzScore.setSingleLine(true);
        blitzScore.setEllipsize(TextUtils.TruncateAt.END);
        blitzTime = text("", 16, DIM, false);
        blitzWho = text("", 20, TEXT, true);
        blitzWhat = text("", 15, GOLD, false);
        blitzHp = text("", 17, TEXT, false);
        blitzStats = text("", 17, TEXT, false);
        blitzShot = text("", 15, DIM, false);
        blitzNearTitle = text("", 15, DIM, false);
        blitzWho.setSingleLine(true);
        blitzWho.setEllipsize(TextUtils.TruncateAt.END);
        blitzSide.addView(blitzScore);
        blitzSide.addView(blitzTime);
        blitzSide.addView(new View(context), new LinearLayout.LayoutParams(1, 22));
        blitzSide.addView(blitzWho);
        blitzSide.addView(blitzWhat);
        blitzSide.addView(blitzHp);
        blitzSide.addView(blitzStats);
        blitzSide.addView(blitzShot);
        blitzSide.addView(new View(context), new LinearLayout.LayoutParams(1, 18));
        blitzSide.addView(blitzNearTitle);
        for (int i = 0; i < blitzNear.length; ++i) {
            blitzNear[i] = text("", 15, TEXT, false);
            blitzNear[i].setSingleLine(true);
            blitzNear[i].setEllipsize(TextUtils.TruncateAt.END);
            blitzSide.addView(blitzNear[i]);
        }
        LinearLayout.LayoutParams bslp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        bslp.setMargins(12, 0, 0, 0);
        blitzBody.addView(blitzSide, bslp);
        blitzPage.addView(blitzBody, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body.addView(blitzPage);

        // the field map: the floor from above with the party leader and the save spheres; Follow keeps the leader in the middle
        mapPage = page("Map");
        LinearLayout mapBar = (LinearLayout) mapPage.getChildAt(0);
        mapPlace = text("", 17, DIM, true);
        mapPlace.setPadding(24, 0, 12, 0);
        mapPlace.setSingleLine(true);
        mapPlace.setEllipsize(TextUtils.TruncateAt.END);
        mapBar.addView(mapPlace, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mapFollow = text("Follow", 17, TEXT, true);
        TextView mapWhole = text("Whole area", 17, TEXT, true);
        for (TextView b : new TextView[]{mapFollow, mapWhole}) {
            b.setGravity(Gravity.CENTER);
            b.setPadding(28, 0, 28, 0);
            b.setBackground(panel(CMD_TOP, CMD_BOTTOM, RIM, 12));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 64);
            blp.setMargins(10, 0, 0, 0);
            mapBar.addView(b, blp);
        }
        fieldMap = new FieldMapView(context);
        fieldMap.setListener(on -> mapFollow.setBackground(panel(CMD_TOP, CMD_BOTTOM, on ? GOLD : RIM, 12)));
        mapFollow.setOnClickListener(tick(v -> fieldMap.setFollow(!fieldMap.following())));
        mapWhole.setOnClickListener(tick(v -> fieldMap.showWhole()));
        mapPage.addView(fieldMap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body.addView(mapPage);

        // the footer: play time and gil
        LinearLayout footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setBackground(panel(INK, Color.rgb(26, 30, 46), RIM, 14));
        footer.setPadding(26, 10, 26, 10);
        footer.addView(text("Time", 14, DIM, false));
        time = text("-", 21, TEXT, true);
        time.setPadding(16, 0, 0, 0);
        footer.addView(time);
        // the game's speed: emulated frames a second (60 is full speed); a tap shows what the device spends it on
        speed = text("", 18, TEXT, true);
        speed.setPadding(32, 0, 0, 0);
        speed.setOnClickListener(v -> showSpeedDetails());
        footer.addView(speed);
        placeLabel = text("Location", 14, GOLD, true);
        placeLabel.setPadding(40, 0, 0, 0);
        placeLabel.setVisibility(View.INVISIBLE);
        footer.addView(placeLabel);
        place = text("", 18, TEXT, true);
        place.setPadding(14, 0, 24, 0);
        place.setSingleLine(true);
        place.setEllipsize(TextUtils.TruncateAt.END);
        footer.addView(place, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        gil = text("-", 21, TEXT, true);
        footer.addView(gil);
        TextView gilLabel = text("Gil", 14, GOLD, true);
        gilLabel.setPadding(14, 0, 0, 0);
        footer.addView(gilLabel);
        column.addView(footer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        show(0);
    }

    // ------------------------------------------------------------------------------------------------ pieces

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setShadowLayer(4f, 2f, 2f, Color.argb(230, 0, 0, 0));
        return t;
    }

    static Drawable panel(int top, int bottom, int rim, float radius) {
        return new GamePanel(top, bottom, rim, radius);
    }

    /**
     * A panel in the style of the game's menus: a gradient, a sheen over its top part, a pale rim and a soft glow of the rim's colour
     * just inside it.
     */
    static final class GamePanel extends Drawable {
        private final int top, bottom, rim;
        private final float radius;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        GamePanel(int top, int bottom, int rim, float radius) {
            this.top = top;
            this.bottom = bottom;
            this.rim = rim;
            this.radius = radius;
        }

        @Override
        public void draw(Canvas c) {
            final android.graphics.Rect b = getBounds();
            r.set(b.left + 2, b.top + 2, b.right - 2, b.bottom - 2);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, top, bottom, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, radius, radius, paint);
            // the sheen
            paint.setShader(new LinearGradient(0, r.top, 0, r.top + r.height() * 0.5f, Color.argb(46, 255, 255, 255), 0, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, radius, radius, paint);
            paint.setShader(null);
            // the rim's glow inside, then the rim
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(7f);
            paint.setColor(Color.argb(70, Color.red(rim), Color.green(rim), Color.blue(rim)));
            r.inset(3f, 3f);
            c.drawRoundRect(r, Math.max(0, radius - 3), Math.max(0, radius - 3), paint);
            r.inset(-3f, -3f);
            paint.setStrokeWidth(2.5f);
            paint.setColor(lighter(rim));
            c.drawRoundRect(r, radius, radius, paint);
        }

        private static int lighter(int c) {
            return Color.rgb((Color.red(c) + 255 * 2) / 3, (Color.green(c) + 255 * 2) / 3, (Color.blue(c) + 255 * 2) / 3);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** A portrait as the game frames it on its status screens: rounded corners and a pale edge, size pixels across. */
    static Bitmap face(Bitmap src, int size) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        android.graphics.Matrix m = new android.graphics.Matrix();
        float k = size / (float) Math.min(src.getWidth(), src.getHeight());
        m.setScale(k, k);
        shader.setLocalMatrix(m);
        p.setShader(shader);
        final float rad = size * 0.16f;
        RectF r = new RectF(1.5f, 1.5f, size - 1.5f, size - 1.5f);
        c.drawRoundRect(r, rad, rad, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(Color.rgb(226, 230, 255));
        c.drawRoundRect(r, rad, rad, p);
        return out;
    }

    /** New art from the game: the portraits go onto the cards, tabs and battle rows, and the map redraws. */
    private void artChanged() {
        sphereGrid.invalidate();
        updateSphereButtons(sphereGrid.picked());
        for (int i = 0; i < cards.length; ++i) cards[i].setFace(art.portraits[i]);
        for (LinearLayout tabs : new LinearLayout[]{statusTabs, equipTabs, abilityTabs, sphereTabs})
            if (tabs.getChildCount() > 0) rebuildTabs(tabs);
    }

    void setGameView(SurfaceView v) {
        gameView = v;
    }

    /** A page with a title bar and a Back button; the caller adds its contents. */
    private LinearLayout page(String title) {
        LinearLayout p = new LinearLayout(getContext());
        p.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(getContext());
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("◀  Back", 18, TEXT, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(panel(CMD_TOP, CMD_BOTTOM, RIM, 12));
        back.setOnClickListener(cancel(v -> show(0)));
        bar.addView(back, new LinearLayout.LayoutParams(190, 64));
        TextView t = text(title, 22, GOLD, true);
        t.setPadding(26, 0, 0, 0);
        bar.addView(t);
        p.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View gap = new View(getContext());
        p.addView(gap, new LinearLayout.LayoutParams(1, 10));
        return p;
    }

    /** A bar that fills to a fraction, in one colour, on a dark track. */
    static final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int color;
        private float fraction;

        Bar(Context c, int color) {
            super(c);
            this.color = color;
        }

        void set(float f) {
            f = Math.max(0f, Math.min(1f, f));
            if (f != fraction) {
                fraction = f;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final float r = getHeight() / 2f;
            rect.set(0, 0, getWidth(), getHeight());
            paint.setShader(null);
            paint.setColor(Color.rgb(12, 18, 36));
            canvas.drawRoundRect(rect, r, r, paint);
            if (fraction > 0) {
                rect.set(0, 0, getWidth() * fraction, getHeight());
                paint.setShader(new LinearGradient(0, 0, 0, getHeight(), Color.WHITE, color, Shader.TileMode.CLAMP));
                paint.setAlpha(255);
                canvas.drawRoundRect(rect, r, r, paint);
            }
        }
    }

    /** One party member on the home page: name and sphere level, HP and MP with bars, the Overdrive gauge. */
    final class Card extends LinearLayout {
        final TextView name, level, hp, mp;
        final Bar hpBar, mpBar, odBar;
        final ImageView faceView;
        private Bitmap faceFrom;

        void setFace(Bitmap b) {
            if (b == faceFrom) return;
            faceFrom = b;
            faceView.setVisibility(b == null ? GONE : VISIBLE);
            if (b != null) faceView.setImageBitmap(face(b, 208));
        }

        Card(Context c, String who) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(22, 6, 22, 6);
            setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 14));
            faceView = new ImageView(c);
            faceView.setVisibility(GONE);
            LayoutParams flp = new LayoutParams(104, 104);
            flp.setMargins(0, 0, 18, 0);
            addView(faceView, flp);
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(VERTICAL);
            name = text(who, 21, TEXT, true);
            level = text("", 13, GOLD, true);
            left.addView(name);
            left.addView(level);
            odBar = new Bar(c, OD_COL);
            LayoutParams olp = new LayoutParams(150, 8);
            olp.setMargins(0, 6, 0, 0);
            left.addView(odBar, olp);
            addView(left, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));
            LinearLayout right = new LinearLayout(c);
            right.setOrientation(VERTICAL);
            hp = text("", 17, TEXT, false);
            hpBar = new Bar(c, HP_COL);
            mp = text("", 17, TEXT, false);
            mpBar = new Bar(c, MP_COL);
            right.addView(hp);
            right.addView(hpBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, BAR_PX));
            LayoutParams mlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.setMargins(0, GAP_PX, 0, 0);
            right.addView(mp, mlp);
            right.addView(mpBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, BAR_PX));
            addView(right, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
            for (TextView t : new TextView[]{name, level, hp, mp}) t.setIncludeFontPadding(false);
        }

        private static final float NAME_SP = 21, LEVEL_SP = 13, NUMBER_SP = 17;
        private static final int BAR_PX = 10, GAP_PX = 4, OD_PX = 6 + 8;

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            if (h != oldH) post(this::fit);
        }

        /**
         * The text as large as the card's height allows, at most its usual size: with the whole party the cards are short, and HP and
         * MP over their bars (on the right) or the name, S.LV and Overdrive bar (on the left) would be cut off at the bottom.
         */
        private void fit() {
            final float inner = getHeight() - getPaddingTop() - getPaddingBottom();
            if (inner <= 0) return;
            final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            final float numbers = 2 * lineFor(hp, NUMBER_SP, dm), left = lineFor(name, NAME_SP, dm) + lineFor(level, LEVEL_SP, dm);
            final float k = Math.min(1f, Math.min((inner - 2 * BAR_PX - GAP_PX) / numbers, (inner - OD_PX) / left));
            name.setTextSize(NAME_SP * k);
            level.setTextSize(LEVEL_SP * k);
            hp.setTextSize(NUMBER_SP * k);
            mp.setTextSize(NUMBER_SP * k);
        }

        /** The height of one line of `t` at `sp`, in pixels (no font padding). */
        private float lineFor(TextView t, float sp, android.util.DisplayMetrics dm) {
            Paint p = new Paint(t.getPaint());
            p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, dm));
            Paint.FontMetrics m = p.getFontMetrics();
            return m.descent - m.ascent;
        }
    }

    /** One line of the battle panel's front line: name, then HP and MP each over a bar (red name: KO, gold: this character's turn). */
    final class BattleRow extends LinearLayout {
        final TextView name, hp, mp;
        final Bar hpBar, mpBar;
        final ImageView faceView;
        private Bitmap faceFrom;

        void setFace(Bitmap b) {
            if (b == faceFrom) return;
            faceFrom = b;
            faceView.setVisibility(b == null ? GONE : VISIBLE);
            if (b != null) faceView.setImageBitmap(face(b, 112));
        }

        BattleRow(Context c) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(14, 4, 20, 8);
            setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 12));
            faceView = new ImageView(c);
            faceView.setVisibility(GONE);
            LayoutParams flp = new LayoutParams(56, 56);
            flp.setMargins(0, 0, 12, 0);
            addView(faceView, flp);
            name = text("", 20, TEXT, true);
            addView(name, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
            hp = text("", 16, TEXT, false);
            hpBar = new Bar(c, HP_COL);
            mp = text("", 16, TEXT, false);
            mpBar = new Bar(c, MP_COL);
            for (int k = 0; k < 2; ++k) {
                LinearLayout col = new LinearLayout(c);
                col.setOrientation(VERTICAL);
                col.addView(k == 0 ? hp : mp);
                col.addView(k == 0 ? hpBar : mpBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 8));
                LayoutParams lp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, k == 0 ? 1.2f : 1f);
                lp.setMargins(k == 0 ? 0 : 18, 0, 0, 0);
                addView(col, lp);
            }
        }
    }

    /** An enemy on the battle page: name and HP over a bar, then what the elements do to it (smaller type three or four to a row). */
    final class EnemyCard extends LinearLayout {
        final TextView name, hp, elements;
        final Bar hpBar;
        private final boolean compact;
        private int shown = -1;  // the element bytes shown, to rebuild the line only when they change

        EnemyCard(Context c, boolean compact) {
            super(c);
            this.compact = compact;
            setOrientation(VERTICAL);
            setPadding(14, 2, 14, 4);
            setBackground(panel(ENEMY_TOP, ENEMY_BOTTOM, ENEMY_RIM, 12));
            LinearLayout top = new LinearLayout(c);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            name = text("", compact ? 16 : 19, TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(name, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            hp = text("", compact ? 13 : 15, TEXT, false);
            LayoutParams hlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.setMargins(10, 0, 0, 0);
            top.addView(hp, hlp);
            addView(top);
            hpBar = new Bar(c, ENEMY_HP_COL);
            LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 8);
            blp.setMargins(0, 0, 0, 2);
            addView(hpBar, blp);
            // one line, the type shrinking to fit a long one (Weak, Half, Immune and Absorbs all at once, or three cards to a row)
            elements = text("", 15, DIM, false);
            elements.setMaxLines(1);
            elements.setAutoSizeTextTypeUniformWithConfiguration(8, compact ? 13 : 15, 1, TypedValue.COMPLEX_UNIT_SP);
            addView(elements, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, compact ? 18 : 21, c.getResources().getDisplayMetrics()))));
        }

        void set(String n, int hpNow, int hpMax, byte[] rec) {
            name.setText(n);
            hp.setText(compact ? String.valueOf(hpNow) : "HP " + hpNow + "/" + hpMax);  // a narrow card: the name first, the bar says the rest
            hpBar.set(hpNow / (float) hpMax);
            final int at = ENEMY_ELEMENTS - ENEMY_NAME;
            final int bytes = u32(rec, at);
            if (bytes == shown) return;
            shown = bytes;
            elements.setText(elementLine(rec, at));
        }
    }

    /** What the elements do to an enemy, weak first: "Weak Water  Half Fire Ice  Absorbs Lightning", each element in its colour. */
    static CharSequence elementLine(byte[] rec, int at) {
        final SpannableStringBuilder s = new SpannableStringBuilder();
        for (int k : new int[]{3, 2, 1, 0}) {
            final int bits = rec[at + k] & 0x1F;
            if (bits == 0) continue;
            if (s.length() > 0) s.append("  ");
            int from = s.length();
            s.append(ELEMENT_KINDS[k]);
            s.setSpan(new ForegroundColorSpan(k == 3 ? GOLD : DIM), from, s.length(), 0);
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

    // ------------------------------------------------------------------------------------------------ the game's memory

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8;
    }

    private static byte[] read(int addr, int count) {
        byte[] out = new byte[count];
        for (int done = 0; done < count; done += 4096) {
            byte[] part = DualActivity.nativePeekBytes(addr + done, Math.min(4096, count - done));
            System.arraycopy(part, 0, out, done, Math.min(part.length, count - done));
        }
        return out;
    }

    /** FFX's text (US): 0x30-0x39 digits, 0x3A space, 0x3B exclamation mark, 0x41 apostrophe, 0x46 comma, 0x47 hyphen, 0x48 full
     *  stop, 0x4F question mark, 0x50-0x69 A-Z, 0x70-0x89 a-z; 0x0A starts a two-byte colour code, which is left out. */
    static String text(byte[] b, int from, int to) {
        StringBuilder s = new StringBuilder();
        for (int i = from; i < to; ++i) {
            int c = b[i] & 0xFF;
            if (c == 0) break;
            if (c == 0x0A) { ++i; continue; }
            if (c >= 0x30 && c <= 0x39) s.append((char) ('0' + c - 0x30));
            else if (c >= 0x50 && c <= 0x69) s.append((char) ('A' + c - 0x50));
            else if (c >= 0x70 && c <= 0x89) s.append((char) ('a' + c - 0x70));
            else if (c == 0x3A) s.append(' ');
            else if (c == 0x41) s.append('\'');
            else if (c == 0x46) s.append(',');
            else if (c == 0x47) s.append('-');
            else if (c == 0x48) s.append('.');
            else if (c == 0x45) s.append('+');
            else if (c == 0x3F) s.append('%');
            else if (c == 0x3B) s.append('!');
            else if (c == 0x4F) s.append('?');  // FFX-2's unknown enemies are "????"
        }
        return s.toString();
    }

    static byte[] encode(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < s.length(); ++i) {
            char c = s.charAt(i);
            b[i] = (byte) (c >= 'A' && c <= 'Z' ? 0x50 + c - 'A' : c >= 'a' && c <= 'z' ? 0x70 + c - 'a' : c >= '0' && c <= '9' ? 0x30 + c - '0'
                    : c == '.' ? 0x48 : c == '-' ? 0x47 : c == '+' ? 0x45 : c == ',' ? 0x46 : c == '\'' ? 0x41 : 0x3A);
        }
        return b;
    }

    /** The item names and descriptions, from the table the game loaded: per item its name, "-", its description, "-". */
    private void loadItemTable() {
        if (itemNames != null || ticks - itemSearchTick < 50) return;  // look again at most every 5 s until it is there
        itemSearchTick = ticks;
        byte[] potion = encode("Potion"), restores = encode("Restores 200 HP");  // the Mix table also has a "Potion ... Restores"
        byte[] sig = new byte[potion.length + 3 + restores.length];
        System.arraycopy(potion, 0, sig, 0, potion.length);
        sig[potion.length] = 0;
        sig[potion.length + 1] = 0x47;
        sig[potion.length + 2] = 0;
        System.arraycopy(restores, 0, sig, potion.length + 3, restores.length);
        itemTableAt = DualActivity.nativeFind(sig, 0x100000, 0x2000000);
        if (itemTableAt < 0) return;
        byte[] t = read(itemTableAt, 16384);
        String[] names = new String[INV_SLOTS], descs = new String[INV_SLOTS];
        int i = 0;
        for (int item = 0; item < INV_SLOTS; ++item) {
            String[] four = new String[4];
            for (int k = 0; k < 4; ++k) {
                int j = i;
                while (j < t.length && t[j] != 0) ++j;
                if (j >= t.length) return;  // the table is longer than expected: try again later
                four[k] = text(t, i, j);
                i = j + 1;
            }
            names[item] = four[0];
            descs[item] = four[2];
        }
        itemNames = names;
        itemDescs = descs;
    }

    /** Reads a table of zero-ended strings from the game's memory and keeps every `every`-th one, starting with the first. */
    private static String[] strings(int at, int bytes, int count, int every) {
        return strings(at, bytes, count, every, 0);
    }

    /** Every `every`th string from `at`, starting with string number `phase`. */
    private static String[] strings(int at, int bytes, int count, int every, int phase) {
        byte[] t = read(at, bytes);
        String[] out = new String[count];
        int i = 0;
        for (int n = 0; n < count * every + phase; ++n) {
            int j = i;
            while (j < t.length && t[j] != 0) ++j;
            if (j >= t.length) break;  // past what was read: the rest stays null
            if (n >= phase && (n - phase) % every == 0) out[(n - phase) / every] = text(t, i, j);
            i = j + 1;
        }
        return out;
    }

    private static byte[] join(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    /** The gear names (groups of seven names, one per character, then seven "-"), the auto-abilities and the commands
     *  (name, "-", description, "-" each), found in the game's memory by their first entries. */
    private void loadGearTables() {
        if ((gearNames != null && autoAbilityNames != null && commandNames != null) || ticks - tableSearchTick < 50) return;
        tableSearchTick = ticks;
        final byte[] z = {0}, dash = {0, 0x47, 0};
        if (gearNames == null) {
            int at = DualActivity.nativeFind(join(encode("Caladbolg"), z, encode("Nirvana"), z, encode("Masamune")), 0x100000, 0x2000000);
            if (at >= 0) gearNames = strings(at, 40000, 14 * 200, 1);
        }
        if (autoAbilityNames == null) {
            int at = DualActivity.nativeFind(join(encode("Sensor"), dash), 0x100000, 0x2000000);
            if (at >= 0) autoAbilityNames = strings(at, 24000, 0x120, 4);
        }
        if (commandNames == null) {
            int at = DualActivity.nativeFind(join(encode("Delay Attack"), dash, encode("Delays action")), 0x100000, 0x2000000);
            if (at >= 0) {
                commandNames = strings(at, 16000, LEARNED_BITS + 3, 4);  // and Shield, Boost and Dismiss (aeons)
                commandDescs = strings(at, 16000, LEARNED_BITS + 3, 4, 2);
            }
        }
    }

    /** Every 100 ms while the game's own menu covers this one: the grid's layout is only in memory while the game's grid is open,
     *  so look for it then (every 2 s), until it has been read once. */
    void whileGameMenuOpen() {
        art.tick(gameView, sphereGrid);
        if (sphereGrid.hasLayout() || ++menuTicks % 20 != 0) return;
        if (sphereGrid.captureLayout(getContext().getExternalFilesDir(null))) sphereGrid.refreshLive();
    }

    static boolean joined(int k) {
        return k >= 0 && k < JOINED_NOW.length && JOINED_NOW[k];
    }

    /** The node names and descriptions (name, "-", description, "-" per node type), found by the first entry. */
    private void loadNodeNames() {
        if (nodeNames != null || ticks - nodeSearchTick < 50) return;
        nodeSearchTick = ticks;
        int at = DualActivity.nativeFind(join(encode("Lv. 3 Lock"), new byte[]{0, 0x47, 0}, encode("Lv. 3 Lock is blocking")), 0x100000, 0x2000000);
        if (at < 0) return;
        String[] all = strings(at, 12000, NODE_TYPES * 4, 1);
        if (all[NODE_TYPES * 4 - 2] == null) return;
        String[] names = new String[NODE_TYPES], descs = new String[NODE_TYPES];
        for (int k = 0; k < NODE_TYPES; ++k) {
            names[k] = all[4 * k];
            descs[k] = all[4 * k + 2];
        }
        nodeNames = names;
        nodeDescs = descs;
    }

    /** A node on the map was tapped: what it holds and who has activated it, on the help line; Activate and Move here when they apply. */
    // the game's own sounds (FFX US): 0x24FF80(0, sound, 0x3F, 0x7F) is the menus' "play a sound" routine; it queues command 0x29 for
    // the sound driver on the IOP (sent each frame through RPC server 0x1000, function 0). Found with PS2_TRACE_RPC and a write watch
    // on the queue at 0x680600. 1 is the cursor tick (every move and X in the menus and the Sphere Grid), 4 cancel, 0x50 a node
    // activated in the Sphere Grid, 0x51 a step when moving there. They play with the game's menu closed too (key-ons seen).
    static final int SOUND_PLAY = 0x0024FF80, SOUND_SELECT = 1, SOUND_ERROR = 3, SOUND_CANCEL = 4, SOUND_ACTIVATE = 0x50,
            SOUND_MOVE = 0x51, SOUND_ITEM = 0x62;  // 3 the buzzer (an item refused), 0x62 an item used (both from the Item screen)

    static void gameSound(int id) {
        DualActivity.nativeGuestCall(SOUND_PLAY, 0, id, 0x3F, 0x7F);
    }

    /** A tap with the game's cursor tick first. */
    private static View.OnClickListener tick(View.OnClickListener l) {
        return v -> {
            gameSound(SOUND_SELECT);
            l.onClick(v);
        };
    }

    /** Back: the game's cancel sound first. */
    private static View.OnClickListener cancel(View.OnClickListener l) {
        return v -> {
            gameSound(SOUND_CANCEL);
            l.onClick(v);
        };
    }

    /** The game's step sound as the map's walk reaches each node (SphereGridView.stepMs apart). */
    private void moveSounds(int steps) {
        steps = Math.max(1, steps);
        final int every = SphereGridView.stepMs(steps);
        for (int k = 0; k < steps; ++k) postDelayed(() -> gameSound(SOUND_MOVE), (long) (k + 1) * every - every / 3);
    }

    private void nodePicked(int node) {
        if (node >= 0) gameSound(SOUND_SELECT);
        updateSphereButtons(node);
        if (node < 0) {
            help.setText("Drag to move, pinch or double tap to zoom, tap a node to see it.");
            return;
        }
        int t = sphereGrid.type(node), bits = sphereGrid.activatedBits(node);
        String name = nodeNames != null && t >= 0 && t < NODE_TYPES ? nodeNames[t] : "Node " + node;
        String desc = nodeDescs != null && t >= 0 && t < NODE_TYPES ? nodeDescs[t] : "";
        StringBuilder by = new StringBuilder();
        for (int k = 0; k < 7; ++k)
            if ((bits & (1 << k)) != 0) by.append(by.length() == 0 ? "" : ", ").append(NAMES[k]);
        help.setText(name + (desc.isEmpty() || t == 1 ? "" : ": " + desc) + (by.length() > 0 ? "  (activated: " + by + ")" : ""));
    }

    /** How many of an item are held (0 when none). */
    private int itemCount(int id) {
        return itemCounts(new int[]{id})[0];
    }

    /** How many of each item are held, from one read of the inventory (0 for one not held, and for an id of 0). */
    private int[] itemCounts(int[] want) {
        byte[] ids = read(INV_IDS, INV_SLOTS * 2), counts = read(INV_COUNTS, INV_SLOTS);
        int[] out = new int[want.length];
        for (int i = 0; i < INV_SLOTS && 2 * i + 1 < ids.length && i < counts.length; ++i) {
            final int id = u16(ids, 2 * i);
            for (int k = 0; k < want.length; ++k)
                if (want[k] != 0 && want[k] == id) out[k] = counts[i] & 0xFF;
        }
        return out;
    }

    private static final String[] STRIP_NAMES = {"Power", "Mana", "Speed", "Ability"};  // until the game's item names are found

    /** A sphere's name without " Sphere" ("Power", "Lv. 3 Key"); "" until the game's item names are found. */
    private String sphereShort(int id) {
        final String name = itemName(id);
        return name.endsWith(" Sphere") ? name.substring(0, name.length() - 7) : name;
    }
    private final boolean[] statLit = new boolean[statCells.length];

    /**
     * The strip in the Sphere Grid's title row: the chosen character's S.LV, and the Power, Mana, Speed and Ability Spheres held. A
     * tapped node they have not activated lights the sphere it takes (in a sixth cell when it is a Fortune or Key Sphere); 0 is dimmed.
     */
    private void refreshSphereStats() {
        final int who = statusChar;
        sphereStats.setVisibility(joined(who) ? View.VISIBLE : View.INVISIBLE);
        if (!joined(who)) return;
        loadItemTable();
        statNumbers[0].setText(String.valueOf(read(CHAR_BASE + who * CHAR_SIZE + SLV, 1)[0] & 0xFF));
        final int node = sphereGrid.picked();
        final int takes = node < 0 || !sphereGrid.hasLayout() || (sphereGrid.activatedBits(node) & (1 << who)) != 0 ? 0
                : SphereActions.sphereFor(sphereGrid.type(node));
        final int last = statCells.length - 1;
        int[] ids = new int[last];  // the spheres of cells 1 to last
        System.arraycopy(STRIP_SPHERES, 0, ids, 0, STRIP_SPHERES.length);
        ids[last - 1] = takes;
        for (int s : STRIP_SPHERES) if (s == takes) ids[last - 1] = 0;
        final int[] have = itemCounts(ids);
        statCells[last].setVisibility(ids[last - 1] != 0 ? View.VISIBLE : View.GONE);
        for (int k = 1; k <= last; ++k) {
            final int id = ids[k - 1];
            if (id == 0) continue;
            final String name = sphereShort(id);
            statLabels[k].setText(name.isEmpty() ? (k - 1 < STRIP_NAMES.length ? STRIP_NAMES[k - 1] : "Sphere") : name);
            statNumbers[k].setText(String.valueOf(have[k - 1]));
            final boolean lit = id == takes;
            if (lit != statLit[k]) {
                statLit[k] = lit;
                statCells[k].setBackground(lit ? panel(INK, INK, GOLD, 10) : null);
                statLabels[k].setTextColor(lit ? GOLD : DIM);
            }
            statNumbers[k].setTextColor(have[k - 1] == 0 ? DIM : lit ? GOLD : TEXT);
        }
    }

    /**
     * Activate: the node is where the chosen character stands or next to it, not yet theirs, and a sphere for it is held. Move here:
     * there is a way to it (not through locks); the S.LV shown counts the nodes on the way they have not activated (the game decides).
     */
    private void updateSphereButtons(int node) {
        refreshSphereStats();  // the sphere the node takes, lit
        sphereActivate.setVisibility(View.GONE);
        sphereMove.setVisibility(View.GONE);
        sphereOther.setVisibility(View.GONE);
        showSphereChoices(false);
        sphereGrid.preview(-1, null);
        // with the player's own background in place only the portraits are copied, and only when someone has none
        final boolean copyAll = !art.backgroundFixed();
        sphereCopy.setText(copyAll ? "Copy the game's art" : "Copy portraits");
        sphereCopy.setVisibility(node < 0 && !busy && sphereGrid.hasLayout() && (copyAll || missingPortraits().length > 0)
                ? View.VISIBLE : View.GONE);
        if (node < 0 || busy || !sphereGrid.hasLayout() || !joined(statusChar)) return;
        if (!specialsFor(node).isEmpty()) sphereOther.setVisibility(View.VISIBLE);
        loadItemTable();  // for the sphere's name
        final int who = statusChar, at = sphereGrid.position(who), t = sphereGrid.type(node), bit = 1 << who;
        if ((sphereGrid.activatedBits(node) & bit) == 0 && (node == at || SphereActions.linked(sphereGrid, at, node))) {
            int sphere = SphereActions.sphereFor(t), have = sphere == 0 ? 0 : itemCount(sphere);
            if (have > 0) {
                activateSphere = sphere;
                // the count is in the strip above the map (the whole name and count were cut off in the button)
                sphereActivate.setText("Activate (" + sphereShort(sphere) + ")");
                sphereActivate.setVisibility(View.VISIBLE);
            }
        }
        if (node != at && !SphereActions.isLock(t)) {
            int[] cost = new int[1], way = SphereActions.cheapestPath(sphereGrid, who, at, node, cost);
            if (way != null) {
                sphereMove.setText("Move here (" + cost[0] + " S.LV)");
                sphereMove.setVisibility(View.VISIBLE);
                sphereGrid.preview(who, way);  // the way there, before it is chosen
            }
        }
    }

    /** Activate (true) or Move here (false) for the tapped node, through the game's own grid; the game pauses while it runs. */
    private void sphereAction(final boolean activate) {
        final int node = sphereGrid.picked(), who = statusChar, sphere = activateSphere;
        if (node < 0 || busy) return;
        busy = true;
        final String name = NAMES[who], sphereName = itemName(sphere);
        final int t = sphereGrid.type(node);
        final String nodeName = nodeNames != null && t >= 0 && t < NODE_TYPES ? nodeNames[t] : "the node";
        help.setText(activate ? name + ": using a " + sphereName + " on " + nodeName + "..." : "Moving " + name + "...");
        sphereActivate.setVisibility(View.GONE);
        sphereMove.setVisibility(View.GONE);
        sphereOther.setVisibility(View.GONE);
        if (activate) sphereGrid.preview(-1, null);
        final int[] stepsOut = new int[1];
        final int[][] wayOut = new int[1][];
        if (!activate) {
            int[] cost = new int[1];
            wayOut[0] = SphereActions.cheapestPath(sphereGrid, who, sphereGrid.position(who), node, cost);
            stepsOut[0] = wayOut[0] == null ? 1 : wayOut[0].length - 1;
        }
        final boolean[] done = new boolean[1];
        host.presses().execute(() -> {
            String result;
            try {
                // straight to the save data and the game's own routines, no menu; the game's grid only for a sphere's last one
                String failed = activate ? SphereActions.activateDirect(sphereGrid, who, node, sphere) : SphereActions.moveDirect(sphereGrid, who, node);
                if (activate && "".equals(failed)) failed = SphereActions.activate(sphereGrid, who, node, sphere, sphereName);
                result = failed != null ? failed : activate ? (SphereActions.isLock(t) ? nodeName + " opened." : name + " activated " + nodeName + ".") : name + " moved.";
                done[0] = failed == null;
            } catch (InterruptedException e) {
                result = "";
            }
            final String text = result;
            post(() -> {
                busy = false;
                if (done[0]) {
                    if (activate) gameSound(SOUND_ACTIVATE);
                    else {  // along the links, node by node, the camera with them
                        sphereGrid.walk(who, wayOut[0]);
                        moveSounds(stepsOut[0]);
                    }
                } else if (!text.isEmpty()) gameSound(SOUND_ERROR);
                sphereGrid.refreshLive();
                if (!activate && (!done[0] || wayOut[0] == null)) sphereGrid.glideTo(sphereGrid.position(who));
                help.setText(text);
                updateSphereButtons(sphereGrid.picked());
            });
        });
    }

    /** Copy the game's art: the game's grid opens and its cursor goes over the whole grid while GridArt copies it (about two minutes). */
    private void copyGridArt() {
        if (busy || !sphereGrid.hasLayout()) return;
        busy = true;
        final int who = joined(statusChar) ? statusChar : firstJoined();
        sphereCopy.setVisibility(View.GONE);
        help.setText("Copying the game's Sphere Grid art (about two minutes)...");
        host.presses().execute(() -> {
            String result;
            try {
                String failed = SphereActions.sweepGrid(sphereGrid, art, who, f -> post(() -> help.setText(
                        "Copying the game's Sphere Grid art... " + Math.round(f * 100) + "%")));
                result = failed != null ? failed : "The map now has the game's own background and icons.";
            } catch (InterruptedException e) {
                result = "";
            }
            final String text = result;
            post(() -> {
                busy = false;
                sphereGrid.invalidate();
                help.setText(text);
                updateSphereButtons(sphereGrid.picked());
            });
        });
    }

    /** The portraits still missing: the game's grid opens on each of those characters in turn while GridArt copies them. */
    private void copyPortraits() {
        final int[] who = missingPortraits();
        if (busy || !sphereGrid.hasLayout() || who.length == 0) return;
        busy = true;
        sphereCopy.setVisibility(View.GONE);
        help.setText("Copying portraits from the game's Sphere Grid...");
        host.presses().execute(() -> {
            String failed;
            try {
                failed = SphereActions.copyPortraits(sphereGrid, art, who);
            } catch (InterruptedException e) {
                failed = "";
            }
            final String text = failed;
            post(() -> {
                busy = false;
                StringBuilder still = new StringBuilder();
                for (int k : missingPortraits()) still.append(still.length() == 0 ? "" : ", ").append(NAMES[k]);
                help.setText(text != null ? text : still.length() > 0 ? "No portrait copied for " + still + "." : "Portraits copied.");
                updateSphereButtons(sphereGrid.picked());
            });
        });
    }

    /** Characters in the party without a portrait yet. */
    private int[] missingPortraits() {
        int[] out = new int[NAMES.length];
        int n = 0;
        for (int k = 0; k < NAMES.length; ++k) if (joined(k) && art.portraits[k] == null) out[n++] = k;
        return java.util.Arrays.copyOf(out, n);
    }

    /** A bit per character in the party (for the Friend Sphere). */
    private static int partyBits() {
        int bits = 0;
        for (int k = 0; k < 7; ++k) if (joined(k)) bits |= 1 << k;
        return bits;
    }

    /** The special spheres held that the chosen character can use on `node`. */
    private List<Integer> specialsFor(int node) {
        List<Integer> out = new ArrayList<>();
        final int party = partyBits();
        for (int sphere : SphereActions.SPECIALS)
            if (SphereActions.fits(sphereGrid, statusChar, node, sphere, party) && itemCount(sphere) > 0) out.add(sphere);
        return out;
    }

    /** Other spheres: swaps the bar under the map for a button per special sphere that fits the tapped node (true), or back (false). */
    private void showSphereChoices(boolean show) {
        sphereChoices.removeAllViews();
        sphereChoiceScroll.setVisibility(show ? View.VISIBLE : View.GONE);
        sphereBar.setVisibility(show ? View.GONE : View.VISIBLE);
        if (!show) return;
        loadItemTable();
        final int node = sphereGrid.picked();
        List<Integer> spheres = node < 0 ? new ArrayList<>() : specialsFor(node);
        for (int sphere : spheres) {
            TextView b = text(itemName(sphere) + " " + itemCount(sphere), 18, GOLD, true);
            b.setOnClickListener(tick(v -> useSpecialSphere(sphere)));
            addChoice(b);
        }
        TextView back = text("Back", 18, TEXT, true);
        back.setOnClickListener(cancel(v -> showSphereChoices(false)));
        addChoice(back);
        help.setText(spheres.isEmpty() ? "No special sphere fits there." : "Which sphere?");
    }

    private void addChoice(TextView b) {
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setPadding(22, 0, 22, 0);
        b.setBackground(panel(CMD_TOP, CMD_BOTTOM, RIM, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMargins(4, 0, 4, 0);
        sphereChoices.addView(b, lp);
    }

    /** Uses a special sphere on the tapped node, straight to the save data and the game's own routines (no menu). */
    private void useSpecialSphere(final int sphere) {
        final int node = sphereGrid.picked(), who = statusChar, party = partyBits();
        if (node < 0 || busy) return;
        busy = true;
        final String name = NAMES[who], sphereName = itemName(sphere);
        final int t = sphereGrid.type(node);
        final String nodeName = nodeNames != null && t >= 0 && t < NODE_TYPES ? nodeNames[t] : "the node";
        final String fill = fillName(sphere);
        help.setText(name + ": using a " + sphereName + "...");
        showSphereChoices(false);
        sphereActivate.setVisibility(View.GONE);
        sphereMove.setVisibility(View.GONE);
        sphereOther.setVisibility(View.GONE);
        final boolean[] special = new boolean[1];
        host.presses().execute(() -> {
            String result;
            try {
                String failed = SphereActions.useSpecial(sphereGrid, who, node, sphere, party);
                special[0] = failed == null;
                if (failed != null) result = failed;
                else if (sphere >= SphereActions.RETURN) result = name + " moved.";
                else if (sphere == SphereActions.CLEAR) result = nodeName + " cleared.";
                else if (sphere >= SphereActions.HP_SPHERE) result = "The empty node became " + fill + ".";
                else result = name + " activated " + nodeName + ".";
            } catch (InterruptedException e) {
                result = "";
            }
            final String text = result;
            post(() -> {
                busy = false;
                if (special[0]) {
                    if (sphere >= SphereActions.RETURN) gameSound(SOUND_MOVE);
                    else gameSound(SOUND_ACTIVATE);
                } else if (!text.isEmpty()) gameSound(SOUND_ERROR);
                sphereGrid.refreshLive();
                if (sphere >= SphereActions.RETURN) sphereGrid.glideTo(sphereGrid.position(who));
                help.setText(text);
                updateSphereButtons(sphereGrid.picked());
            });
        });
    }

    private String fillName(int sphere) {
        int t = SphereActions.fillType(sphere);
        return nodeNames != null && t >= 0 && t < NODE_TYPES ? nodeNames[t] : "a stat node";
    }

    private String gearName(int nameId, int owner) {
        int k = (nameId & 0xFF) * 14 + owner;
        return gearNames != null && owner >= 0 && owner < 7 && k < gearNames.length && gearNames[k] != null ? gearNames[k] : "?";
    }

    private String autoAbility(int id) {
        int k = id & 0xFFF;
        return autoAbilityNames != null && k < autoAbilityNames.length && autoAbilityNames[k] != null ? autoAbilityNames[k] : String.format("#%04X", id);
    }

    /** One piece of gear on the equip page: its kind, its name, and a cell per slot (an ability or empty). Tap it to change it. */
    private void addGear(String kind, final int which, int entry) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(26, 14, 26, 16);
        box.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 14));
        box.setOnClickListener(tick(v -> {
            equipPick = which;
            lastEquip = "";
            refresh();
        }));
        LinearLayout head = new LinearLayout(getContext());
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.addView(text(kind, 14, GOLD, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(text("Tap to change", 14, DIM, false));
        box.addView(head);
        if (entry == 0xFF) {
            box.addView(text("Nothing equipped", 21, DIM, false));
        } else {
            byte[] e = read(GEAR_BASE + entry * GEAR_SIZE, GEAR_SIZE);
            box.addView(text(gearName(u16(e, 0), e[4] & 0xFF), 23, TEXT, true));
            int slots = Math.min(4, e[11] & 0xFF);
            LinearLayout grid = new LinearLayout(getContext());
            grid.setOrientation(LinearLayout.VERTICAL);
            grid.setPadding(0, 8, 0, 0);
            for (int row = 0; row < 2; ++row) {
                LinearLayout r = new LinearLayout(getContext());
                r.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < 2; ++c) {
                    int k = row * 2 + c;
                    int id = u16(e, 14 + k * 2);
                    String label = k >= slots ? "" : id == 0xFF || id == 0xFFFF ? "Empty slot" : autoAbility(id);
                    TextView cell = text(label, 18, k >= slots ? DIM : id == 0xFF || id == 0xFFFF ? DIM : TEXT, false);
                    cell.setGravity(Gravity.CENTER_VERTICAL);
                    cell.setPadding(18, 0, 10, 0);
                    if (k < slots) cell.setBackground(panel(Color.rgb(22, 34, 70), Color.rgb(14, 22, 48), RIM, 10));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 60, 1f);
                    lp.setMargins(4, 4, 4, 4);
                    r.addView(cell, lp);
                }
                grid.addView(r);
            }
            box.addView(grid);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.setMargins(0, 0, 0, 10);
        equipBody.addView(box, lp);
    }

    private void refreshEquip(byte[] chars) {
        loadGearTables();
        int o = statusChar * CHAR_SIZE;
        int weapon = chars[o + WEAPON] & 0xFF, armor = chars[o + ARMOR] & 0xFF;
        byte[] w = weapon == 0xFF ? new byte[0] : read(GEAR_BASE + weapon * GEAR_SIZE, GEAR_SIZE);
        byte[] a = armor == 0xFF ? new byte[0] : read(GEAR_BASE + armor * GEAR_SIZE, GEAR_SIZE);
        if (equipPick >= 0) {
            refreshGearChoices(chars, equipPick);
            return;
        }
        String key = statusChar + ":" + weapon + ":" + armor + ":" + java.util.Arrays.toString(w) + java.util.Arrays.toString(a) + (gearNames != null) + (autoAbilityNames != null);
        if (key.equals(lastEquip)) return;  // rebuilt only when something changed
        lastEquip = key;
        equipBody.removeAllViews();
        addGear("Weapon", 0, weapon);
        addGear("Armor", 1, armor);
    }

    /** What a piece of gear carries, in one line: its abilities and empty slots. */
    private String gearSummary(byte[] all, int e) {
        StringBuilder s = new StringBuilder();
        int slots = Math.min(4, all[e + 11] & 0xFF), empty = 0;
        for (int k = 0; k < slots; ++k) {
            int id = u16(all, e + 14 + k * 2);
            if (id == 0xFF || id == 0xFFFF) ++empty;
            else s.append(s.length() == 0 ? "" : ", ").append(autoAbility(id));
        }
        if (empty > 0) s.append(s.length() == 0 ? "" : "  +  ").append(empty).append(empty == 1 ? " empty slot" : " empty slots");
        return s.length() == 0 ? "No slots" : s.toString();
    }

    /** The Equip page while choosing: the character's own weapons (or armor), the one they have on marked; tap one to put it on. */
    private void refreshGearChoices(byte[] chars, final int which) {
        final int who = statusChar, current = chars[who * CHAR_SIZE + (which == 0 ? WEAPON : ARMOR)] & 0xFF;
        final byte[] all = read(GEAR_BASE, GEAR_SIZE * GEAR_ENTRIES);
        String key = "pick:" + who + ":" + which + ":" + current + ":" + java.util.Arrays.hashCode(all) + (gearNames != null) + (autoAbilityNames != null);
        if (key.equals(lastEquip)) return;
        lastEquip = key;
        equipBody.removeAllViews();
        LinearLayout head = new LinearLayout(getContext());
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("Back", 18, TEXT, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(panel(CMD_TOP, CMD_BOTTOM, RIM, 12));
        back.setOnClickListener(cancel(v -> {
            equipPick = -1;
            lastEquip = "";
            refresh();
        }));
        head.addView(back, new LinearLayout.LayoutParams(150, 64));
        TextView title = text((which == 0 ? "Weapon" : "Armor") + " for " + NAMES[who], 21, GOLD, true);
        title.setPadding(20, 0, 0, 0);
        head.addView(title);
        equipBody.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView scroll = new ScrollView(getContext());
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        int shown = 0;
        for (int i = 0; i < GEAR_ENTRIES; ++i) {
            final int e = i * GEAR_SIZE, entry = i;
            if (all[e + 2] == 0 || (all[e + 4] & 0xFF) != who || (all[e + 5] & 0xFF) != which) continue;
            final String name = gearName(u16(all, e), who);
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(24, 10, 24, 12);
            row.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, i == current ? GOLD : RIM, 12));
            LinearLayout top = new LinearLayout(getContext());
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.addView(text(name, 21, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (i == current) top.addView(text("Equipped", 16, GOLD, true));
            row.addView(top);
            row.addView(text(gearSummary(all, e), 16, DIM, false));
            row.setOnClickListener(i == current ? tick(v -> {
                equipPick = -1;
                lastEquip = "";
                refresh();
            }) : v -> equipGear(who, which, entry, name));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 8, 0, 0);
            list.addView(row, rlp);
            ++shown;
        }
        if (shown == 0) list.addView(text(NAMES[who] + " has no " + (which == 0 ? "weapons." : "armor."), 19, DIM, false));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.setMargins(0, 6, 0, 0);
        equipBody.addView(scroll, slp);
        help.setText("Tap a " + (which == 0 ? "weapon" : "piece of armor") + " to put it on " + NAMES[who] + ".");
    }

    /** Puts gear entry `entry` on character `who` with the game's own routines (between frames, the game keeps running). */
    private void equipGear(final int who, final int which, final int entry, final String name) {
        if (busy) return;
        if (inBattle || DualActivity.peek1(MENU_OPEN, 1) != 0) {
            gameSound(SOUND_ERROR);
            help.setText(inBattle ? "Gear can't be changed from here during a battle." : "Close the game's menu first.");
            return;
        }
        busy = true;
        gameSound(SOUND_SELECT);
        help.setText("Putting " + name + " on " + NAMES[who] + "...");
        host.presses().execute(() -> {
            boolean ran;
            try {
                ran = SphereActions.guestCall(EQUIP, who, which, entry) >= 0 && SphereActions.guestCall(EQUIP_RECALC, who, 0) >= 0;
            } catch (InterruptedException e) {
                ran = false;
            }
            final boolean done = ran && DualActivity.peek1(CHAR_BASE + who * CHAR_SIZE + (which == 0 ? WEAPON : ARMOR), 1) == entry;
            post(() -> {
                busy = false;
                if (!done) gameSound(SOUND_ERROR);
                equipPick = -1;
                lastEquip = "";
                refresh();
                help.setText(done ? NAMES[who] + " equipped " + name + "." : "The game did not take the change.");
            });
        });
    }

    private static boolean learnedBit(byte[] chars, int o, int b) {
        return (chars[o + LEARNED + b / 8] >> (b % 8) & 1) != 0;
    }

    private void refreshAbilities(byte[] chars) {
        loadGearTables();
        int o = statusChar * CHAR_SIZE;
        StringBuilder bits = new StringBuilder();
        for (int i = 0; i < 11; ++i) bits.append(chars[o + LEARNED + i] & 0xFF).append(',');
        String key = statusChar + ":" + bits + (commandNames != null) + ":" + castPick;
        if (key.equals(lastAbility)) return;
        lastAbility = key;
        abilityBody.removeAllViews();
        if (commandNames == null) {
            abilityBody.addView(text("Reading the ability names...", 18, DIM, false));
            return;
        }
        for (int g = 0; g < ABILITY_GROUPS.length; ++g) {
            List<Integer> learned = new ArrayList<>();
            for (int n = ABILITY_GROUP_START[g]; n < ABILITY_GROUP_START[g + 1]; ++n)
                if (learnedBit(chars, o, n + LEARNED_FIRST_BIT) && commandNames[n] != null) learned.add(n);
            TextView head = text(ABILITY_GROUPS[g] + "  (" + learned.size() + ")", 16, GOLD, true);
            head.setPadding(8, g == 0 ? 0 : 14, 0, 6);
            abilityBody.addView(head);
            for (int i = 0; i < learned.size(); i += 3) {
                LinearLayout r = new LinearLayout(getContext());
                r.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < 3; ++c) {
                    final int n = i + c < learned.size() ? learned.get(i + c) : -1;
                    TextView cell = text(n >= 0 ? commandNames[n] : "", 17, n >= 0 && n == castPick ? GOLD : TEXT, n == castPick);
                    cell.setSingleLine(true);
                    cell.setEllipsize(TextUtils.TruncateAt.END);
                    cell.setGravity(Gravity.CENTER_VERTICAL);
                    cell.setPadding(16, 0, 8, 0);
                    if (n >= 0) {
                        cell.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, n == castPick ? GOLD : RIM, 10));
                        cell.setOnClickListener(tick(v -> pickAbility(n, false)));
                    }
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 56, 1f);
                    lp.setMargins(4, 3, 4, 3);
                    r.addView(cell, lp);
                }
                abilityBody.addView(r);
            }
            if (learned.isEmpty()) {
                TextView none = text("None learned yet", 16, DIM, false);
                none.setPadding(16, 0, 0, 0);
                abilityBody.addView(none);
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ Overdrive, Aeons, Formation, Config

    /** A scrolling column that fills the rest of a page. */
    private LinearLayout scrolled(LinearLayout page) {
        ScrollView s = new ScrollView(getContext());
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        s.addView(col);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.setMargins(0, 10, 0, 0);
        page.addView(s, lp);
        return col;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(getContext());
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private TextView header(String s, boolean first) {
        TextView h = text(s, 16, GOLD, true);
        h.setPadding(8, first ? 0 : 16, 0, 6);
        return h;
    }

    /** A cell of a grid: a panel with a name, and a short note on its right. */
    private LinearLayout cell(String name, String note, boolean gold, boolean dim) {
        LinearLayout c = row();
        c.setPadding(18, 0, 14, 0);
        c.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, gold ? GOLD : RIM, 10));
        TextView t = text(name, 18, gold ? GOLD : dim ? DIM : TEXT, gold);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (note != null) c.addView(text(note, 15, gold ? GOLD : DIM, false));
        return c;
    }

    /** Lays cells out `per` to a row. */
    private void grid(LinearLayout into, List<View> cells, int per, int height) {
        for (int i = 0; i < cells.size(); i += per) {
            LinearLayout r = row();
            for (int c = 0; c < per; ++c) {
                View v = i + c < cells.size() ? cells.get(i + c) : new View(getContext());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height, 1f);
                lp.setMargins(4, 3, 4, 3);
                r.addView(v, lp);
            }
            into.addView(r);
        }
    }

    private static String modeName(int m) {
        return m >= 0 && m < OD_MODES ? OD_MODE_NAMES[m] : "Mode " + m;
    }

    private String modeDesc(int m) {
        return modeDescs != null && m >= 0 && m < modeDescs.length && modeDescs[m] != null ? modeDescs[m] : "";
    }

    /** The place names, from the game's table (the long name of each place: every other string). */
    private void loadPlaceNames() {
        if (placeNames != null || ticks - placeSearchTick < 50) return;
        placeSearchTick = ticks;
        byte[] none = encode("None");
        int at = DualActivity.nativeFind(join(none, new byte[]{0}, none, new byte[]{0}, encode("Zanarkand - Stadium")), 0x100000, 0x2000000);
        if (at < 0) return;
        String[] names = strings(at, 12500, PLACE_COUNT, 2);
        if (names[PLACE_COUNT - 1] != null) placeNames = names;
    }

    /** The bottom bar's Location, as the game's menu shows it. */
    private void refreshPlace() {
        loadPlaceNames();
        final int p = DualActivity.peek1(PLACE, 2);
        String name = placeNames != null && p >= 0 && p < placeNames.length ? placeNames[p] : null;
        if (name != null && (name.isEmpty() || name.equals("None"))) name = null;
        placeLabel.setVisibility(name == null ? View.INVISIBLE : View.VISIBLE);
        place.setText(name == null ? "" : name);
    }

    /**
     * The bottom bar's speed (emulated frames a second: 60 is full speed, gold below 57, red below 45). Every 2 s of play below 55, a
     * line goes to slow_spots.txt in the files folder: the play time, the place, the speed and what the device spent it on, so the
     * slow spots can be found again and profiled.
     */
    private void refreshSpeed() {
        DualActivity.nativeSpeed(speedNow);
        final float fps = speedNow[0];
        if (fps <= 0) {
            speed.setText("");
            return;
        }
        speed.setText(String.format(java.util.Locale.US, "%.0f fps", fps));
        speed.setTextColor(fps >= 57 ? TEXT : fps >= 45 ? GOLD : KO_COL);
        if (fps >= 55 || ticks - lastSlowTick < 20 || slowLines >= 5000) return;
        lastSlowTick = ticks;
        ++slowLines;
        final int seconds = DualActivity.peek1(PLAY_SECONDS, 4);
        final String line = String.format(java.util.Locale.US, "%d:%02d:%02d\t%s%s\t%.1f fps\tCPU %.0f%%\tGPU %.0f%%\tinterpreted EE %.0f/s\tVU1 %.0f/s\n",
                seconds / 3600, seconds / 60 % 60, seconds % 60, place.getText().length() > 0 ? place.getText() : "?", inBattle ? " (battle)" : "",
                fps, speedNow[2], speedNow[3], speedNow[4], speedNow[5]);
        try (java.io.FileWriter w = new java.io.FileWriter(new java.io.File(getContext().getExternalFilesDir(null), "slow_spots.txt"), true)) {
            w.write(line);
        } catch (java.io.IOException ignored) {
        }
    }

    /** A tap on the speed: what the device spends the time on, in the help line. */
    private void showSpeedDetails() {
        gameSound(SOUND_SELECT);
        DualActivity.nativeSpeed(speedNow);
        help.setText(String.format(java.util.Locale.US, "%.0f of 60 fps. CPU %.0f%%, GPU %.0f%%. Interpreted/s: EE %.0f, VU1 %.0f",
                speedNow[0], speedNow[2], speedNow[3], speedNow[4], speedNow[5]));
    }

    /** The modes' descriptions ("Warrior", "-", "Charges when ...", "-" per mode): part of the game's menu text, always in memory. */
    private void loadModeTable() {
        if (modeDescs != null || ticks - modeSearchTick < 50) return;
        modeSearchTick = ticks;
        int at = DualActivity.nativeFind(join(encode("Warrior"), new byte[]{0, 0x47, 0}, encode("Charges when")), 0x100000, 0x2000000);
        if (at < 0) return;
        String[] d = strings(at, 3000, OD_MODES, 4, 2);
        if (d[OD_MODES - 1] != null) modeDescs = d;
    }

    /** The Overdrive page: the mode in use and its gauge, the modes learned (tap one to use it), and how far off the others are. */
    private void refreshOverdrive(byte[] chars) {
        loadModeTable();
        final int who = statusChar, o = who * CHAR_SIZE;
        final int mode = chars[o + OD_MODE] & 0xFF, learned = u32(chars, o + OD_LEARNED);
        final int odMax = chars[o + OD_MAX] & 0xFF, od = Math.min(chars[o + OD] & 0xFF, odMax);
        StringBuilder counts = new StringBuilder();
        for (int m = 0; m < OD_MODES; ++m) counts.append(u16(chars, o + OD_COUNTS + 2 * m)).append(',');
        String key = who + ":" + mode + ":" + learned + ":" + od + "/" + odMax + ":" + counts + (modeDescs != null);
        if (key.equals(lastOverdrive)) return;
        lastOverdrive = key;
        overdriveBody.removeAllViews();
        LinearLayout now = new LinearLayout(getContext());
        now.setOrientation(LinearLayout.VERTICAL);
        now.setPadding(26, 12, 26, 16);
        now.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, GOLD, 14));
        LinearLayout head = row();
        head.addView(text("Mode in use", 14, GOLD, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(text("Gauge  " + od + " / " + odMax, 15, DIM, false));
        now.addView(head);
        now.addView(text(modeName(mode), 24, TEXT, true));
        if (!modeDesc(mode).isEmpty()) now.addView(text(modeDesc(mode), 17, DIM, false));
        Bar gauge = new Bar(getContext(), OD_COL);
        gauge.set(odMax > 0 ? od / (float) odMax : 0);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 12);
        glp.setMargins(0, 10, 0, 0);
        now.addView(gauge, glp);
        overdriveBody.addView(now);
        List<View> have = new ArrayList<>(), not = new ArrayList<>();
        for (final int m : OD_ORDER) {
            if ((learned >> m & 1) != 0) {
                View c = cell(modeName(m), m == mode ? "In use" : null, m == mode, false);
                c.setOnClickListener(v -> setMode(who, m));
                have.add(c);
            } else {
                // the game counts each mode's uses down and learns it at the end of the battle where its count reaches 0
                final int left = u16(chars, o + OD_COUNTS + 2 * m);
                View c = cell(modeName(m), left == 0 ? "After battle" : left + " to go", false, true);
                c.setOnClickListener(tick(v -> help.setText(modeName(m) + ": " + modeDesc(m)
                        + (left == 0 ? "  Learned at the end of the next battle." : "  Learned after " + left + " more."))));
                not.add(c);
            }
        }
        overdriveBody.addView(header("Learned  (" + have.size() + ")", false));
        grid(overdriveBody, have, 3, 58);
        if (!not.isEmpty()) {
            overdriveBody.addView(header("Not learned yet", false));
            grid(overdriveBody, not, 3, 58);
        }
    }

    /** Puts a learned mode in use, as the game's Set Mode does it: the mode byte of the character block. */
    private void setMode(int who, int m) {
        if (inBattle || DualActivity.peek1(MENU_OPEN, 1) != 0) {
            gameSound(SOUND_ERROR);
            help.setText(inBattle ? "The mode can't be changed during a battle." : "Close the game's menu first.");
            return;
        }
        gameSound(SOUND_SELECT);
        final int at = CHAR_BASE + who * CHAR_SIZE + OD_MODE;
        if (DualActivity.peek1(at, 1) != m) DualActivity.nativePoke(at, 1, m);
        lastOverdrive = "";
        refresh();
        help.setText(NAMES[who] + " uses " + modeName(m) + ". " + modeDesc(m));
    }

    private void rebuildAeonTabs(String joined) {
        aeonTabs.removeAllViews();
        int shown = 0;
        for (int i = 0; i < AEONS.length; ++i) {
            if (joined.charAt(i) != '1') continue;
            final int a = i;
            TextView tab = text(AEONS[i], 17, i == aeonShown ? INK : TEXT, true);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            if (i == aeonShown) tab.setShadowLayer(0, 0, 0, 0);
            tab.setBackground(i == aeonShown ? panel(GOLD, Color.rgb(200, 150, 60), GOLD, 12) : panel(CMD_TOP, CMD_BOTTOM, RIM, 12));
            tab.setOnClickListener(tick(v -> {
                aeonShown = a;
                lastAeon = "";
                refresh();
            }));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(4, 0, 4, 0);
            aeonTabs.addView(tab, lp);
            ++shown;
        }
        for (; shown < 5; ++shown) aeonTabs.addView(new View(getContext()), new LinearLayout.LayoutParams(0, 1, 1f));  // a lone tab stays tab-sized
    }

    /** The Aeons page: the aeon's HP, MP, gauge and attributes, and the abilities it has (the same blocks as the party, from 8). */
    private void refreshAeons() {
        loadGearTables();
        byte[] all = read(CHAR_BASE + AEON_FIRST * CHAR_SIZE, CHAR_SIZE * AEONS.length);
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < AEONS.length; ++i) joined.append((all[i * CHAR_SIZE + JOINED] & 0xFF) == 0x11 ? '1' : '0');
        if (joined.charAt(aeonShown) != '1' && joined.indexOf("1") >= 0) aeonShown = joined.indexOf("1");
        final int o = aeonShown * CHAR_SIZE;
        String tabsKey = joined + ":" + aeonShown + ":";
        String key = tabsKey + java.util.Arrays.hashCode(java.util.Arrays.copyOfRange(all, o, o + CHAR_SIZE)) + (commandNames != null);
        if (key.equals(lastAeon)) return;
        if (!lastAeon.startsWith(tabsKey)) rebuildAeonTabs(joined.toString());
        lastAeon = key;
        aeonBody.removeAllViews();
        if (joined.indexOf("1") < 0) {
            aeonBody.addView(text("There are no aeons yet.", 19, DIM, false));
            help.setText("Aeons show here once Yuna has one.");
            return;
        }
        int hp = u32(all, o + HP), hpMax = u32(all, o + HP_MAX), mp = u32(all, o + MP), mpMax = u32(all, o + MP_MAX);
        int odMax = all[o + OD_MAX] & 0xFF, od = Math.min(all[o + OD] & 0xFF, odMax);
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(30, 12, 30, 14);
        box.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 14));
        String[] labels = new String[4 + STAT_NAMES.length], values = new String[labels.length];
        labels[0] = "HP";
        values[0] = hp + " / " + hpMax;
        labels[1] = "MP";
        values[1] = mp + " / " + mpMax;
        labels[2] = "Overdrive";
        values[2] = od + " / " + odMax;
        labels[3] = "";
        values[3] = "";
        for (int k = 0; k < STAT_NAMES.length; ++k) {
            labels[4 + k] = STAT_NAMES[k];
            values[4 + k] = String.valueOf(all[o + STATS + k] & 0xFF);
        }
        for (int i = 0; i < labels.length; i += 2) {
            LinearLayout r = row();
            for (int k = i; k < i + 2; ++k) {
                r.addView(text(labels[k], 18, DIM, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView v = text(values[k], 19, TEXT, true);
                v.setGravity(Gravity.END);
                v.setSingleLine(true);
                LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
                vlp.setMargins(0, 0, k == i ? 44 : 0, 0);
                r.addView(v, vlp);
            }
            r.setPadding(0, 3, 0, 3);
            box.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        aeonBody.addView(box);
        if (commandNames == null) {
            aeonBody.addView(header("Reading the ability names...", false));
            return;
        }
        // its abilities: the same bits as the party's (Shield, Boost and Dismiss just after the Black Magic)
        boolean any = false;
        for (int g = 0; g <= ABILITY_GROUPS.length; ++g) {
            int from = g < ABILITY_GROUPS.length ? ABILITY_GROUP_START[g] : LEARNED_BITS, to = g < ABILITY_GROUPS.length ? ABILITY_GROUP_START[g + 1] : LEARNED_BITS + 3;
            List<View> cells = new ArrayList<>();
            for (int n = from; n < to && n < commandNames.length; ++n) {
                if (!learnedBit(all, o, n + LEARNED_FIRST_BIT) || commandNames[n] == null) continue;
                final int k = n;
                View c = cell(commandNames[n], null, false, false);
                c.setOnClickListener(tick(v -> help.setText(commandNames[k] + (commandDescs != null && k < commandDescs.length && commandDescs[k] != null ? ": " + commandDescs[k] : ""))));
                cells.add(c);
            }
            if (cells.isEmpty()) continue;
            aeonBody.addView(header(g < ABILITY_GROUPS.length ? ABILITY_GROUPS[g] : "Commands", false));
            grid(aeonBody, cells, 3, 52);
            any = true;
        }
        if (!any) aeonBody.addView(header("No abilities yet", false));
    }

    private static String memberName(int who) {
        return who >= 0 && who < NAMES.length ? NAMES[who] : "Guest";
    }

    /** The Formation page: the party in battle order, the first three fighting; tap two to swap them. */
    private void refreshFormation(byte[] chars) {
        byte[] order = read(FORMATION, FORMATION_MAX);
        StringBuilder key = new StringBuilder().append(formationPick).append(':');
        for (byte b : order) key.append(b & 0xFF).append(',');
        for (int i = 0; i < NAMES.length; ++i) key.append(u32(chars, i * CHAR_SIZE + HP)).append('/').append(u32(chars, i * CHAR_SIZE + MP)).append(';');
        if (key.toString().equals(lastFormation)) return;
        lastFormation = key.toString();
        formationBody.removeAllViews();
        for (int i = 0; i < order.length; ++i) {
            final int who = order[i] & 0xFF, place = i;
            if (who == 0xFF) break;
            if (i == 0) formationBody.addView(header("Front line", true));
            if (i == FRONT_LINE) formationBody.addView(header("Reserve", false));
            boolean picked = place == formationPick;
            LinearLayout r = row();
            r.setPadding(20, 0, 26, 0);
            r.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, picked ? GOLD : RIM, 12));
            TextView name = text(memberName(who), 21, picked ? GOLD : TEXT, true);
            if (who < NAMES.length && art.portraits[who] != null) {
                BitmapDrawable d = new BitmapDrawable(getResources(), face(art.portraits[who], 54));
                d.setBounds(0, 0, 54, 54);
                name.setCompoundDrawables(d, null, null, null);
                name.setCompoundDrawablePadding(14);
            }
            name.setGravity(Gravity.CENTER_VERTICAL);
            r.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (who < NAMES.length) {
                int o = who * CHAR_SIZE;
                r.addView(text("HP " + u32(chars, o + HP) + " / " + u32(chars, o + HP_MAX) + "     MP " + u32(chars, o + MP) + " / " + u32(chars, o + MP_MAX), 17, DIM, false));
                r.setOnClickListener(v -> pickPlace(place));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 78);
            lp.setMargins(0, 3, 0, 3);
            formationBody.addView(r, lp);
        }
    }

    /** A place on the Formation page was tapped: the first tap picks it, the second swaps the two (the party order bytes, as the
     *  game's Formation does it; its menu copies the order again each time it opens). */
    private void pickPlace(int place) {
        byte[] order = read(FORMATION, FORMATION_MAX);
        if (formationPick < 0 || formationPick >= order.length) {
            gameSound(SOUND_SELECT);
            formationPick = place;
            lastFormation = "";
            refresh();
            help.setText("Now tap who " + memberName(order[place] & 0xFF) + " should swap places with.");
            return;
        }
        if (formationPick == place) {
            gameSound(SOUND_CANCEL);
            formationPick = -1;
            lastFormation = "";
            refresh();
            help.setText("Tap two party members to swap them. The first three fight.");
            return;
        }
        final int a = order[formationPick] & 0xFF, b = order[place] & 0xFF;
        if (inBattle || DualActivity.peek1(MENU_OPEN, 1) != 0) {
            gameSound(SOUND_ERROR);
            help.setText(inBattle ? "The formation can't be changed from here during a battle." : "Close the game's menu first.");
        } else {
            DualActivity.nativePoke(FORMATION + formationPick, 1, b);
            DualActivity.nativePoke(FORMATION + place, 1, a);
            gameSound(SOUND_SELECT);
            help.setText(memberName(a) + " and " + memberName(b) + " swapped places.");
        }
        formationPick = -1;
        lastFormation = "";
        refresh();
    }

    private static boolean configFirst(int k, int a, int b) {
        int[] f = CONFIG_BITS[k];
        boolean set = ((f[0] == 0 ? a : b) & f[1]) != 0;
        return set == (f[2] == 1);
    }

    /** The Config page: each setting with its two choices, the one in use lit. */
    private void refreshConfig() {
        final int a = DualActivity.peek1(CONFIG_A, 1), b = DualActivity.peek1(CONFIG_B, 1);
        final int scale = DualActivity.nativeVideoScale(0);
        String key = a + ":" + b + ":" + wideOn + ":" + scale;
        if (key.equals(lastConfig)) return;
        lastConfig = key;
        configBody.removeAllViews();
        for (int i = 0; i < CONFIG_NAMES.length; ++i) {
            final int k = i;
            final boolean first = configFirst(k, a, b);
            LinearLayout r = row();
            r.setPadding(26, 0, 12, 0);
            r.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 12));
            r.setOnClickListener(tick(v -> help.setText(CONFIG_HELP[k])));
            r.addView(text(CONFIG_NAMES[k], 20, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            for (int c = 0; c < 2; ++c) {
                final boolean choiceFirst = c == 0, on = choiceFirst == first;
                TextView t = text(CONFIG_CHOICES[k][c], 18, on ? INK : TEXT, true);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                if (on) t.setShadowLayer(0, 0, 0, 0);
                t.setBackground(on ? panel(GOLD, Color.rgb(200, 150, 60), GOLD, 10) : panel(CMD_TOP, CMD_BOTTOM, RIM, 10));
                t.setOnClickListener(v -> setConfig(k, choiceFirst));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 54, 0.6f);
                lp.setMargins(8, 0, 0, 0);
                r.addView(t, lp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 72);
            rlp.setMargins(0, k == 0 ? 0 : 6, 0, 0);
            configBody.addView(r, rlp);
        }
        TextView display = text("Display", 20, GOLD, true);
        display.setPadding(8, 18, 0, 4);
        configBody.addView(display);
        if (filesFile(WIDESCREEN_FILE).exists())
            choiceRow("Widescreen", new String[]{"Off", "On"}, wideOn ? 1 : 0, "Wider 3D view on the top screen (16:9).", c -> {
                if (!setWidescreen(c == 1)) help.setText("The widescreen patch lines are missing (" + WIDESCREEN_FILE + ").");
            });
        choiceRow("Resolution", SCALE_CHOICES, Math.max(0, Math.min(SCALE_CHOICES.length - 1, scale - 1)),
                "2x is sharper; it uses more of the GPU.", c -> DualActivity.nativeVideoScale(c + 1));
    }

    /** A row of the Config page's Display part: a name, then its choices with the one in use lit. */
    private void choiceRow(String name, String[] choices, int on, String about, java.util.function.IntConsumer pick) {
        LinearLayout r = row();
        r.setPadding(26, 0, 12, 0);
        r.setBackground(panel(PANEL_TOP, PANEL_BOTTOM, RIM, 12));
        r.setOnClickListener(tick(v -> help.setText(about)));
        r.addView(text(name, 20, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        for (int c = 0; c < choices.length; ++c) {
            final int choice = c;
            final boolean lit = c == on;
            TextView t = text(choices[c], 18, lit ? INK : TEXT, true);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            if (lit) t.setShadowLayer(0, 0, 0, 0);
            t.setBackground(lit ? panel(GOLD, Color.rgb(200, 150, 60), GOLD, 10) : panel(CMD_TOP, CMD_BOTTOM, RIM, 10));
            t.setOnClickListener(v -> {
                gameSound(SOUND_SELECT);
                help.setText(name + ": " + choices[choice] + ".  " + about);
                pick.accept(choice);
                lastConfig = "";
                refresh();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 54, 0.6f);
            lp.setMargins(8, 0, 0, 0);
            r.addView(t, lp);
        }
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 72);
        rlp.setMargins(0, 6, 0, 0);
        configBody.addView(r, rlp);
    }

    private java.io.File filesFile(String name) {
        return new java.io.File(getContext().getExternalFilesDir(null), name);
    }

    /** Widescreen on or off (and remembered); false when widescreen.txt is missing. */
    private boolean setWidescreen(boolean on) {
        if (!DualActivity.nativeWidescreen(filesFile(WIDESCREEN_FILE).getPath(), on)) return false;
        wideOn = on;
        getContext().getSharedPreferences(DISPLAY_PREFS, 0).edit().putBoolean("widescreen", on).apply();
        return true;
    }

    /** Sets one of the game's options: its bit, as the game's Config does it; Sound also goes to the sound driver through the game's
     *  own routine (0x24F1C8: 1 stereo, 2 mono), which the game's Config calls as well. */
    private void setConfig(final int k, final boolean first) {
        if (DualActivity.peek1(MENU_OPEN, 1) != 0) {
            gameSound(SOUND_ERROR);
            help.setText("Close the game's menu first.");
            return;
        }
        final int[] f = CONFIG_BITS[k];
        final int at = f[0] == 0 ? CONFIG_A : CONFIG_B, was = DualActivity.peek1(at, 1);
        final int now = first == (f[2] == 1) ? was | f[1] : was & ~f[1];
        gameSound(SOUND_SELECT);
        help.setText(CONFIG_NAMES[k] + ": " + CONFIG_CHOICES[k][first ? 0 : 1] + ".  " + CONFIG_HELP[k]);
        if (now == was) return;
        DualActivity.nativePoke(at, 1, now);
        if (k == CONFIG_SOUND) host.presses().execute(() -> {
            try {
                SphereActions.guestCall(SET_SOUND_MODE, first ? 1 : 2, 0);
            } catch (InterruptedException ignored) {
            }
        });
        lastConfig = "";
        refresh();
    }

    private void loadBattleNames() {
        if (battleNames != null || ticks - tableSearchTick < 50) return;
        tableSearchTick = ticks;
        int at = DualActivity.nativeFind(join(encode("Attack"), new byte[]{0, 0x47, 0}, encode("Attack an enemy")), 0x100000, 0x2000000);
        if (at >= 0) battleNames = strings(at, 60000, 0x140, 4);
    }

    private String battleCommand(int id) {
        int k = id - 0x3000;
        return battleNames != null && k >= 0 && k < battleNames.length && battleNames[k] != null ? battleNames[k] : String.format("#%04X", id);
    }

    /** Which part of a battle menu is showing, and with it the crop on this screen: the list window, the help line, or none. */
    private void setBattleView(int view) {
        if (view == battleView) return;
        battleView = view;
        float[] part = view == VIEW_LIST ? LIST_WINDOW : view == VIEW_TARGET ? HELP_LINE : null;
        if (part == null) {
            DualActivity.nativeSecondCrop(false, 0, 0, 1, 1, 0, 1);
            cropWindow.getLayoutParams().height = 0;
            cropWindow.requestLayout();
            setBackgroundColor(INK);
            helpBar.setVisibility(View.VISIBLE);
            column.setPadding(18, 14, 18, 14);
            return;
        }
        // drawn across the full width at the very top of this screen, keeping its shape; the see-through window is made that tall
        final int w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
        final float aspect = (4f / 3f) * part[2] / part[3];
        cropW = w;
        cropH = w / aspect;
        DualActivity.nativeSecondCrop(true, part[0], part[1], part[2], part[3], 0f, Math.min(1f, (cropH + 4) / h));
        helpBar.setVisibility(View.GONE);
        column.setPadding(0, 0, 0, 14);
        setBackgroundColor(Color.TRANSPARENT);
        cropWindow.getLayoutParams().height = Math.round(cropH);
        cropWindow.requestLayout();
    }

    /** A tap on the game's list window: the entry under it (row and column of the three rows shown), then the cursor goes there. */
    private void tapList(float x, float y) {
        if (battleView != VIEW_LIST || cropW <= 0 || cropH <= 0) return;
        final float u = LIST_WINDOW[0] + x / cropW * LIST_WINDOW[2], v = LIST_WINDOW[1] + y / cropH * LIST_WINDOW[3];
        final int row = Math.round((v - LIST_ROW0) / LIST_ROW_STEP);
        if (row < 0 || row > 2) return;
        // two columns in a two-column list; the others (Summon, the gear menu and its lists) have one, their rows where its are
        final int columns = topWindow() == RUN_LIST ? 2 : 1;
        final int col = columns == 1 || u < LIST_COLUMN_SPLIT ? 0 : 1;
        targetHintUntil = System.currentTimeMillis() + 8000;
        host.presses().execute(() -> {
            try {
                // the window on top, while the battle still waits for its choice: its own first entry and cursor
                final int window = waitsFor(DualActivity.peek1(BATTLE_TURN, 1)) ? topWindowAt() : 0;
                final int run = window == 0 ? 0 : DualActivity.peek1(window + WINDOW_RUN, 4);
                if (run == 0 || run == RUN_COMMANDS || run == RUN_TARGET || run == RUN_SWITCH) return;
                if (run == RUN_OVERDRIVE) {  // one entry: take it
                    DualActivity.press(DualActivity.CROSS);
                    return;
                }
                final int cursor = window + WINDOW_CURSOR;
                final int target = DualActivity.peek1(window + WINDOW_FIRST, 2) + row * columns + col;
                for (int attempt = 0; attempt < 3; ++attempt) {
                    int at = DualActivity.peek1(cursor, 2);
                    if (at == target) break;
                    int rows = target / columns - at / columns;
                    for (int k = 0; k < Math.abs(rows) && k < 32; ++k) DualActivity.press(rows > 0 ? DualActivity.DOWN : DualActivity.UP);
                    at = DualActivity.peek1(cursor, 2);
                    int cols = target % columns - at % columns;
                    if (cols != 0) DualActivity.press(cols > 0 ? DualActivity.RIGHT : DualActivity.LEFT);
                    Thread.sleep(80);
                }
                if (DualActivity.peek1(cursor, 2) == target) DualActivity.press(DualActivity.CROSS);
            } catch (InterruptedException ignored) {
            }
        });
    }

    /** Whether the battle waits for this turn's choice (see BATTLE_INPUT_WHO). */
    private static boolean waitsFor(int turn) {
        final int who = DualActivity.peek1(BATTLE_INPUT_WHO, 1);
        return who != NOBODY && who == turn;
    }

    /** Where the record of the battle menu's newest active window is (see WINDOWS), or 0 when none is active. */
    private static int topWindowAt() {
        final byte[] w = read(WINDOWS, WINDOW_COUNT * WINDOW_SIZE);
        for (int k = WINDOW_COUNT - 1; k >= 0; --k) {
            final int o = k * WINDOW_SIZE;
            if (w.length < o + WINDOW_SIZE || (w[o + WINDOW_STATE] & 0xFF) != WINDOW_ACTIVE) continue;
            if (u32(w, o + WINDOW_RUN) != 0) return WINDOWS + o;
        }
        return 0;
    }

    /** The routine of the battle menu's newest active window (see WINDOWS), or 0 when none is. */
    private static int topWindow() {
        final int at = topWindowAt();
        return at == 0 ? 0 : DualActivity.peek1(at + WINDOW_RUN, 4);
    }

    /** Who the Switch window at `window` offers, in its order (see SWITCH_WHO). */
    private static List<Integer> switchList(int window) {
        final List<Integer> who = new ArrayList<>();
        final int at = DualActivity.peek1(window + SWITCH_WHO, 4);
        if (at < 0x100000 || at > 0x2000000 - 2 * NAMES.length) return who;
        final byte[] b = read(at, 2 * NAMES.length);
        for (int k = 0; k < NAMES.length; ++k) {
            final int ch = u16(b, 2 * k);
            if (ch >= NAMES.length) break;
            who.add(ch);
        }
        return who;
    }

    /** A character's name: the party's as this page calls them, the others' (Seymour, the aeons) from the game's own table. */
    private static String characterName(int ch) {
        if (ch >= 0 && ch < NAMES.length) return NAMES[ch];
        if (ch < 0 || ch >= CHARACTERS) return "";
        return text(read(NAME_TABLE + ch * NAME_SIZE, NAME_SIZE), 0, NAME_SIZE);
    }

    /**
     * Who a target choice is on, when it is more than one: "the whole party" or "all enemies" when it is every one of them on that
     * side, else by name (the target set's characters, then its enemies).
     */
    private String targetNames(int set) {
        final StringBuilder s = new StringBuilder();
        final byte[] who = read(BATTLE_WHO, 2 * BATTLE_SLOTS);
        final int characters = set & ((1 << CHARACTERS) - 1), enemies = set & -(1 << TARGET_FIRST_ENEMY);
        int frontLine = 0;
        for (int k = 0; k < BATTLE_SLOTS && who.length >= 2 * (k + 1); ++k) {
            final int ch = u16(who, 2 * k);
            if (ch < CHARACTERS) frontLine |= 1 << ch;
        }
        if (enemies == 0 && characters != 0 && characters == frontLine) return "the whole party";
        final int first = DualActivity.peek1(ENEMY_PTR, 4);
        if (characters == 0 && enemies != 0 && first >= 0x100000 && first <= 0x2000000 - ENEMY_MAX * ENEMY_SIZE) {
            int standing = 0;  // the enemies in use with HP left, as refreshEnemies shows them
            for (int i = 0; i < ENEMY_MAX && TARGET_FIRST_ENEMY + i < 32; ++i) {
                final int r = first + i * ENEMY_SIZE;
                if (DualActivity.peek1(r + ENEMY_USED, 1) != 0 && DualActivity.peek1(r + ENEMY_HP, 4) > 0) standing |= 1 << (TARGET_FIRST_ENEMY + i);
            }
            if (standing != 0 && (enemies & standing) == standing) return "all enemies";
        }
        // the front line in the order of its rows on this page (the battle's slots), then anyone else in the set
        int left = characters;
        for (int k = 0; k <= BATTLE_SLOTS; ++k) {
            for (int ch = 0; ch < CHARACTERS; ++ch) {
                if ((left & (1 << ch)) == 0 || k < BATTLE_SLOTS && (who.length < 2 * (k + 1) || u16(who, 2 * k) != ch)) continue;
                left &= ~(1 << ch);
                final String n = characterName(ch);
                if (!n.isEmpty()) s.append(s.length() > 0 ? ", " : "").append(n);
            }
        }
        final int at = DualActivity.peek1(ENEMY_PTR, 4);
        for (int i = 0; i < ENEMY_MAX && TARGET_FIRST_ENEMY + i < 32; ++i) {
            if ((set & (1 << (TARGET_FIRST_ENEMY + i))) == 0 || at < 0x100000 || at > 0x2000000 - ENEMY_MAX * ENEMY_SIZE) continue;
            final String n = text(read(at + i * ENEMY_SIZE + ENEMY_NAME, 0x20), 0, 0x20);
            if (!n.isEmpty()) s.append(s.length() > 0 ? ", " : "").append(n);
        }
        return s.toString();
    }

    /** The active character's commands as buttons; rebuilt when the turn, the list or the ready state changes. */
    private void refreshBattle(int listAt) {
        loadBattleNames();
        final boolean ready = DualActivity.peek1(BATTLE_READY, 1) == 4;
        final int turn = DualActivity.peek1(BATTLE_TURN, 1);
        // what the battle waits for: its newest window says which, while the choice is not yet made (the windows stay as they are
        // through the action). Every window but the commands, the target and the Switch window is drawn where the lists are (the
        // lists, Overdrive, the gear menu and its lists), so a window this does not know shows as a list too.
        final int topAt = waitsFor(turn) ? topWindowAt() : 0;
        final int top = topAt == 0 ? 0 : DualActivity.peek1(topAt + WINDOW_RUN, 4);
        final boolean targeting = !ready && top == RUN_TARGET, switching = !ready && top == RUN_SWITCH;
        final boolean listOpen = !ready && !targeting && !switching && top != 0 && top != RUN_COMMANDS;
        final int targetSet = targeting ? DualActivity.peek1(TARGET_SET, 4) : 0;
        setBattleView(ready ? VIEW_COMMANDS : targeting ? (Integer.bitCount(targetSet) > 1 ? VIEW_TARGET_ALL : VIEW_TARGET)
                : switching ? VIEW_SWITCH : listOpen ? VIEW_LIST : VIEW_WAIT);
        final boolean odReady = ready && overdriveFull(turn);
        final boolean odMenu = listOpen && top == RUN_OVERDRIVE;
        final List<Integer> reserve = switching ? switchList(topAt) : new ArrayList<>();
        byte[] raw = read(listAt, 32);
        final List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < 16; ++i) {
            int id = u16(raw, i * 2);
            if (id == 0xFF || id == 0xFFFF || id == 0) break;
            ids.add(id);
        }
        String key = turn + ":" + ready + ":" + battleView + ":" + ids + (battleNames != null) + odReady + odMenu
                + (battleView == VIEW_TARGET_ALL ? targetSet : 0) + reserve;
        if (key.equals(battleKey)) return;
        battleKey = key;
        String who = characterName(turn);
        battleTitle.setText(ready ? who + "'s turn" : odMenu ? "Overdrive: tap it above" : battleView == VIEW_LIST ? "Tap a name above"
                : battleView == VIEW_TARGET ? "Choose a target: \u25C0 \u25B6, then Confirm" : "Waiting...");
        battleTitle.setTextColor(ready || battleView == VIEW_LIST || battleView == VIEW_TARGET ? GOLD : DIM);
        // while the help line shows (no list or target window in its place) it says whose turn it is, which leaves the commands the
        // title's room; for several targets at once it names them, for the Switch window it asks who comes in
        final boolean helpShown = battleView == VIEW_COMMANDS || battleView == VIEW_WAIT || battleView == VIEW_TARGET_ALL
                || battleView == VIEW_SWITCH;
        battleTitle.setVisibility(helpShown ? View.GONE : View.VISIBLE);
        if (battleView == VIEW_TARGET_ALL) {
            final String names = targetNames(targetSet);
            help.setText((names.isEmpty() ? "Several targets" : "Targets: " + names) + ". Confirm, or Back.");
        } else if (battleView == VIEW_SWITCH) help.setText("Who comes in for " + who + "? Tap them, or Back.");
        else if (helpShown) help.setText(ready ? who + "'s turn. Tap a command." : "Waiting...");
        battleCommands.removeAllViews();
        if (odMenu) battleCommands.addView(battleButton("▶  Back to commands", RIM, DualActivity.RIGHT),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 110));
        for (int k = 0; k < reserve.size(); ++k) battleCommands.addView(switchButton(k, reserve.get(k)));
        if (!ready) return;  // a list or a target: the window above and the pad below; the reserve and the pad
        if (odReady) battleCommands.addView(battleButton("◀  Overdrive", GOLD, DualActivity.LEFT),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        for (int i = 0; i < ids.size(); i += 2) {
            LinearLayout r = new LinearLayout(getContext());
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; ++c) {
                final int index = i + c;
                TextView b = text(index < ids.size() ? battleCommand(ids.get(index)) : "", 22, ready ? TEXT : DIM, true);
                fitText(b);
                b.setGravity(Gravity.CENTER_VERTICAL);
                b.setPadding(28, 0, 12, 0);
                if (index < ids.size()) {
                    b.setBackground(panel(ready ? CMD_TOP : PANEL_BOTTOM, ready ? CMD_BOTTOM : INK, ready ? RIM : PANEL_BOTTOM, 14));
                    if (ready) b.setOnClickListener(v -> chooseBattleCommand(index));
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(4, 4, 4, 4);
                r.addView(b, lp);
            }
            battleCommands.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
    }

    /** A battle button's label shrinks to fit when the rows are short (many enemies, and Overdrive, leave the commands less room). */
    private static void fitText(TextView b) {
        b.setMaxLines(1);
        b.setAutoSizeTextTypeUniformWithConfiguration(12, 22, 1, TypedValue.COMPLEX_UNIT_SP);
    }

    /** Whether the gauge of the character whose turn it is is full (its slot's bar is filled to the end). */
    private boolean overdriveFull(int turn) {
        final byte[] who = read(BATTLE_WHO, 2 * BATTLE_SLOTS);
        for (int i = 0; i < BATTLE_SLOTS && who.length >= 2 * (i + 1); ++i)
            if (u16(who, 2 * i) == turn) return DualActivity.peek1(BATTLE_HP + i * BATTLE_SLOT + OD_BAR, 4) >= OD_BAR_FULL;
        return false;
    }

    /** A wide button on the battle panel that presses one button in the game (Overdrive: Left; back from it: Right). */
    private TextView battleButton(String label, int rim, final int button) {
        TextView b = text(label, 22, rim == GOLD ? GOLD : TEXT, true);
        fitText(b);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(28, 0, 12, 0);
        b.setBackground(panel(CMD_TOP, CMD_BOTTOM, rim, 14));
        b.setOnClickListener(v -> host.presses().execute(() -> {
            try {
                DualActivity.press(button);
            } catch (InterruptedException ignored) {
            }
        }));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMargins(4, 4, 4, 4);
        b.setLayoutParams(lp);
        return b;
    }

    /** The front line's HP and MP from the battle's own copies; the active character's name in gold. */
    private void refreshBattleParty(byte[] chars) {
        final byte[] who = read(BATTLE_WHO, 2 * BATTLE_SLOTS);
        final byte[] vals = read(BATTLE_HP, BATTLE_SLOT * BATTLE_SLOTS);
        final int turn = DualActivity.peek1(BATTLE_TURN, 1);
        boolean[] seen = new boolean[CHARACTERS];
        for (int i = 0; i < BATTLE_SLOTS; ++i) {
            final BattleRow c = battleCards[i];
            final int ch = who.length >= 2 * (i + 1) ? u16(who, 2 * i) : -1;
            // an empty slot repeats a character or holds no character number (fewer than three in the party; 0xFF beside an aeon,
            // which has the first slot to itself)
            if (ch < 0 || ch >= CHARACTERS || seen[ch] || vals.length < BATTLE_SLOT * (i + 1)) {
                c.setVisibility(View.GONE);
                continue;
            }
            seen[ch] = true;
            c.setVisibility(View.VISIBLE);
            final boolean party = ch < NAMES.length;
            final byte[] block = party ? chars : read(CHAR_BASE + ch * CHAR_SIZE, CHAR_SIZE);
            final int o = party ? ch * CHAR_SIZE : 0, v = i * BATTLE_SLOT;
            final int hp = u32(vals, v), mp = u32(vals, v + BATTLE_MP), hpMax = u32(block, o + HP_MAX), mpMax = u32(block, o + MP_MAX);
            c.name.setText(characterName(ch));
            c.setFace(party ? art.portraits[ch] : null);
            c.name.setTextColor(hp == 0 ? KO_COL : ch == turn ? GOLD : TEXT);
            c.hp.setText("HP " + hp + "/" + hpMax);
            c.mp.setText("MP " + mp + "/" + mpMax);
            c.hpBar.set(hpMax > 0 ? Math.min(1f, hp / (float) hpMax) : 0);
            c.mpBar.set(mpMax > 0 ? Math.min(1f, mp / (float) mpMax) : 0);
        }
    }

    /**
     * The enemies still standing, a card each in two rows at most (one alone across, two to a row up to four, then three or four
     * smaller ones), so the commands keep their room: rebuilt when who is there changes, HP every refresh.
     */
    private void refreshEnemies() {
        final int at = DualActivity.peek1(ENEMY_PTR, 4);
        final List<byte[]> recs = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final StringBuilder key = new StringBuilder();
        if (at >= 0x100000 && at <= 0x2000000 - ENEMY_MAX * ENEMY_SIZE) {
            for (int i = 0; i < ENEMY_MAX; ++i) {
                final int r = at + i * ENEMY_SIZE;
                if (DualActivity.peek1(r + ENEMY_USED, 1) == 0) continue;
                final byte[] b = read(r + ENEMY_NAME, ENEMY_ELEMENTS + 4 - ENEMY_NAME);
                final int hpMax = u32(b, ENEMY_HP_MAX - ENEMY_NAME), hp = u32(b, ENEMY_HP - ENEMY_NAME);
                final String n = text(b, 0, 0x20);
                if (n.isEmpty() || hpMax <= 0 || hp <= 0 || hp > hpMax) continue;  // empty, defeated, or not a record
                recs.add(b);
                names.add(n);
                key.append(i).append(n).append(',');
            }
        }
        if (!key.toString().equals(enemyKey)) {
            enemyKey = key.toString();
            enemyGrid.removeAllViews();
            enemyCards.clear();
            final int columns = recs.size() <= 1 ? 1 : recs.size() <= 4 ? 2 : (recs.size() + 1) / 2;
            LinearLayout row = null;
            for (int i = 0; i < recs.size(); ++i) {
                if (i % columns == 0) {
                    row = new LinearLayout(getContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.setMargins(0, i == 0 ? 0 : 6, 0, 0);
                    enemyGrid.addView(row, rlp);
                }
                EnemyCard c = new EnemyCard(getContext(), columns > 2);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.setMargins(i % columns == 0 ? 0 : 6, 0, 0, 0);
                row.addView(c, clp);
                enemyCards.add(c);
            }
            // the last row's empty places keep the cards their width: Space, which is 0 tall (the cards are all the same height
            // anyway: one line each of name, bar and elements). Not match_parent: in a row of wrap_content height a plain View
            // takes all the height there is, and match_parent cards beside a fixed-height view come out about 2 px tall.
            for (int k = recs.size() % columns; k > 0 && k < columns; ++k) {
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, 0, 1f);
                slp.setMargins(6, 0, 0, 0);
                row.addView(new android.widget.Space(getContext()), slp);
            }
        }
        for (int i = 0; i < enemyCards.size(); ++i) {
            final byte[] b = recs.get(i);
            enemyCards.get(i).set(names.get(i), u32(b, ENEMY_HP - ENEMY_NAME), u32(b, ENEMY_HP_MAX - ENEMY_NAME), b);
        }
    }

    /** One of the reserve in the Switch window: name and HP; a tap brings them in. */
    private TextView switchButton(final int index, int ch) {
        final byte[] block = read(CHAR_BASE + ch * CHAR_SIZE, CHAR_SIZE);
        final int hp = u32(block, HP), hpMax = u32(block, HP_MAX);
        TextView b = text(characterName(ch) + "    HP " + hp + "/" + hpMax, 22, hp == 0 ? KO_COL : TEXT, true);
        fitText(b);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(28, 0, 12, 0);
        b.setBackground(panel(CMD_TOP, CMD_BOTTOM, RIM, 14));
        b.setOnClickListener(v -> chooseSwitch(index));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.setMargins(4, 4, 4, 4);
        b.setLayoutParams(lp);
        return b;
    }

    /** Moves the Switch window's cursor to its `index`-th entry and confirms, while the battle still waits for it. */
    private void chooseSwitch(final int index) {
        host.presses().execute(() -> {
            try {
                final int window = waitsFor(DualActivity.peek1(BATTLE_TURN, 1)) ? topWindowAt() : 0;
                if (window == 0 || DualActivity.peek1(window + WINDOW_RUN, 4) != RUN_SWITCH) return;
                if (moveTo(window + WINDOW_CURSOR, 2, index, DualActivity.UP, DualActivity.DOWN)) DualActivity.press(DualActivity.CROSS);
            } catch (InterruptedException ignored) {
            }
        });
    }

    /** Moves the game's battle command cursor to `index` and confirms; what follows (a list, a target) is on the main screen. */
    private void chooseBattleCommand(final int index) {
        targetHintUntil = System.currentTimeMillis() + 8000;
        host.presses().execute(() -> {
            try {
                if (DualActivity.peek1(BATTLE_READY, 1) != 4) return;
                if (moveTo(BATTLE_CURSOR, 1, index, DualActivity.UP, DualActivity.DOWN)) DualActivity.press(DualActivity.CROSS);
            } catch (InterruptedException ignored) {
            }
        });
    }

    private String itemName(int id) {
        int k = id - ITEM_FIRST;
        if (itemNames != null && k >= 0 && k < itemNames.length) return itemNames[k];
        return "";
    }

    // ------------------------------------------------------------------------------------------------ what the player does

    int joinedCount() {
        int n = 0;
        for (Card c : cards) if (c.getVisibility() == View.VISIBLE) ++n;
        return n;
    }

    private void show(int which) {
        page = which;
        home.setVisibility(which == 0 ? View.VISIBLE : View.GONE);
        itemPage.setVisibility(which == CMD_ITEM ? View.VISIBLE : View.GONE);
        statusPage.setVisibility(which == CMD_STATUS ? View.VISIBLE : View.GONE);
        equipPage.setVisibility(which == CMD_EQUIP ? View.VISIBLE : View.GONE);
        abilityPage.setVisibility(which == CMD_ABILITY ? View.VISIBLE : View.GONE);
        overdrivePage.setVisibility(which == CMD_OVERDRIVE ? View.VISIBLE : View.GONE);
        aeonPage.setVisibility(which == CMD_AEONS ? View.VISIBLE : View.GONE);
        formationPage.setVisibility(which == CMD_FORMATION ? View.VISIBLE : View.GONE);
        configPage.setVisibility(which == CMD_CONFIG ? View.VISIBLE : View.GONE);
        spherePage.setVisibility(which == PAGE_SPHERE ? View.VISIBLE : View.GONE);
        battlePage.setVisibility(which == PAGE_BATTLE ? View.VISIBLE : View.GONE);
        airshipPage.setVisibility(which == PAGE_AIRSHIP ? View.VISIBLE : View.GONE);
        if (which == PAGE_AIRSHIP) airshipDepth = -1;  // the help line and list again
        blitzPage.setVisibility(which == PAGE_BLITZ ? View.VISIBLE : View.GONE);
        if (which == PAGE_BLITZ) blitzPick = -1;
        mapPage.setVisibility(which == CMD_MAP ? View.VISIBLE : View.GONE);
        if (which == CMD_MAP) mapPlace.setText(place.getText());
        if (which != PAGE_BATTLE) setBattleView(VIEW_COMMANDS);
        battleKey = "";
        lastEquip = lastAbility = lastOverdrive = lastAeon = lastFormation = lastConfig = "";
        formationPick = -1;
        if (which != CMD_EQUIP) equipPick = -1;
        castPick = -1;
        if (castBar != null) castBar.setVisibility(View.GONE);
        help.setText(which == CMD_ITEM ? "Tap an item, then who to use it on." : which == CMD_STATUS || which == CMD_EQUIP || which == CMD_ABILITY ? "Tap a name to see that character."
                : which == PAGE_BATTLE ? "Tap a command. The pad moves through lists and targets on the main screen."
                : which == PAGE_SPHERE ? "Drag to move, pinch or double tap to zoom, tap a node to see it."
                : which == CMD_MAP ? "Drag to move, pinch or double tap to zoom."
                : which == PAGE_BLITZ ? "Tap a player to see their numbers; tap them again to follow the ball."
                : which == CMD_OVERDRIVE ? "Tap a learned mode to use it."
                : which == CMD_AEONS ? "Tap an aeon to see it, or an ability to read about it."
                : which == CMD_FORMATION ? "Tap two party members to swap them. The first three fight."
                : which == CMD_CONFIG ? "Tap a choice to change it." : "Select a command.");
        if (which == CMD_STATUS) rebuildTabs(statusTabs);
        if (which == CMD_EQUIP) rebuildTabs(equipTabs);
        if (which == CMD_ABILITY) rebuildTabs(abilityTabs);
        if (which == CMD_OVERDRIVE) rebuildTabs(overdriveTabs);
        if (which == PAGE_SPHERE) {
            rebuildTabs(sphereTabs);
            sphereGrid.refreshLive();
            sphereGrid.setWho(statusChar);
            updateSphereButtons(sphereGrid.picked());  // who is in the party now (Copy portraits)
        }
        if (which != CMD_ITEM) {
            itemSelected = -1;
            useBar.setVisibility(View.GONE);
        }
        refresh();
    }

    private void openStatus(int who) {
        statusChar = who;
        show(CMD_STATUS);
    }

    private void command(int cmd) {
        if (cmd == CMD_SPHERE) {
            if (cards[statusChar].getVisibility() != View.VISIBLE) statusChar = firstJoined();
            show(PAGE_SPHERE);
            return;
        }
        if (isLive(cmd)) {
            if (cmd != CMD_ITEM && cards[statusChar].getVisibility() != View.VISIBLE) statusChar = firstJoined();
            show(cmd);
            return;
        }
        help.setText("Opening " + COMMANDS[cmd] + " in the game's menu...");
        openGameMenu(cmd);
    }

    /** The game's own menu at one of its commands: open it (Triangle), move its cursor there, confirm. It shows on this screen. */
    private void openGameMenu(final int cmd) {
        host.presses().execute(() -> {
            try {
                if (!DualActivity.nativeMenuOpen()) {
                    DualActivity.press(DualActivity.TRIANGLE);
                    for (int i = 0; i < 30 && !DualActivity.nativeMenuOpen(); ++i) Thread.sleep(100);
                    if (!DualActivity.nativeMenuOpen()) {
                        post(() -> help.setText("The menu can't be opened right now."));
                        return;
                    }
                    Thread.sleep(450);  // the menu's opening animation
                }
                for (int attempt = 0; attempt < 2; ++attempt) {
                    final int at = DualActivity.peek1(MENU_CURSOR, 1);
                    if (at == cmd) break;
                    for (int k = 0; k < Math.abs(cmd - at) && k < 10; ++k) DualActivity.press(cmd > at ? DualActivity.DOWN : DualActivity.UP);
                    Thread.sleep(60);
                }
                DualActivity.press(DualActivity.CROSS);
                post(() -> show(0));
            } catch (InterruptedException ignored) {
            }
        });
    }

    private int firstJoined() {
        for (int i = 0; i < cards.length; ++i) if (cards[i].getVisibility() == View.VISIBLE) return i;
        return 0;
    }

    private static boolean isLive(int cmd) {
        return cmd == CMD_ITEM || cmd == CMD_STATUS || cmd == CMD_EQUIP || cmd == CMD_ABILITY || cmd == CMD_SPHERE || cmd == CMD_OVERDRIVE
                || cmd == CMD_AEONS || cmd == CMD_FORMATION || cmd == CMD_CONFIG || cmd == CMD_MAP;
    }

    private void rebuildTabs(final LinearLayout tabs) {
        tabs.removeAllViews();
        for (int i = 0; i < NAMES.length; ++i) {
            if (cards[i].getVisibility() != View.VISIBLE) continue;
            final int who = i;
            TextView tab = text(NAMES[i], 18, i == statusChar ? INK : TEXT, true);
            tab.setGravity(Gravity.CENTER);
            // one line, the name made smaller until it fits (seven tabs with portraits: about 160 px each)
            tab.setMaxLines(1);
            tab.setAutoSizeTextTypeUniformWithConfiguration(11, 18, 1, TypedValue.COMPLEX_UNIT_SP);
            if (art.portraits[i] != null) {
                BitmapDrawable d = new BitmapDrawable(getResources(), face(art.portraits[i], 44));
                d.setBounds(0, 0, 44, 44);
                tab.setCompoundDrawables(d, null, null, null);
                tab.setCompoundDrawablePadding(4);
                tab.setPadding(8, 0, 6, 0);
                if (i == statusChar) tab.setShadowLayer(0, 0, 0, 0);
            }
            tab.setBackground(i == statusChar ? panel(GOLD, Color.rgb(200, 150, 60), GOLD, 12) : panel(CMD_TOP, CMD_BOTTOM, RIM, 12));
            tab.setOnClickListener(v -> {
                gameSound(SOUND_SELECT);
                statusChar = who;
                rebuildTabs(tabs);
                if (tabs == sphereTabs) {
                    sphereGrid.setWho(who);
                    nodePicked(sphereGrid.picked());
                }
                lastEquip = lastAbility = lastOverdrive = "";
                castPick = -1;
                castBar.setVisibility(View.GONE);
                refresh();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(4, 0, 4, 0);
            tabs.addView(tab, lp);
        }
    }

    private void selectItem(int slot) {
        if (busy) return;
        itemSelected = slot;
        helpShowsItem = true;
        refreshItems();
        rebuildUseBar();
        // whether it goes to one character or the whole party: the game's own answer (ITEM_SELECT's mode), asked between frames
        final int id = u16(read(INV_IDS + slot * 2, 2), 0);
        if (id == itemModeFor || inBattle) return;
        host.presses().execute(() -> {
            try {
                if (SphereActions.guestCall(MENU_PARTY_SETUP, 0, 0) < 0 || SphereActions.guestCall(ITEM_SELECT, id, 0) < 0) return;
                final boolean party = DualActivity.peek1(ITEM_MODE, 1) == 0 && DualActivity.peek1(ITEM_TARGET_TYPE, 1) <= 2;
                post(() -> {
                    itemModeFor = id;
                    itemForParty = party;
                    rebuildUseBar();
                });
            } catch (InterruptedException ignored) {
            }
        });
    }

    /**
     * An ability tapped on the Ability page: the game selects it for the character shown (who it can help now, one or everyone) and
     * the bar under the list offers them. Nobody to help (a battle-only ability, everyone well): the buzzer and why.
     */
    private void pickAbility(final int n, final boolean quiet) {
        if (busy) return;
        final int caster = statusChar, id = ABILITY_FIRST_ID + n + LEARNED_FIRST_BIT;
        castPick = n;
        lastAbility = "";
        refresh();
        final String name = commandNames[n], desc = commandDescs != null && n < commandDescs.length && commandDescs[n] != null ? commandDescs[n] : "";
        if (inBattle || DualActivity.peek1(MENU_OPEN, 1) != 0) {
            castBar.setVisibility(View.GONE);
            if (!quiet) help.setText(name + (desc.isEmpty() ? "" : ": " + desc));
            return;
        }
        busy = true;
        host.presses().execute(() -> {
            final List<Integer> targets = new ArrayList<>();
            boolean party = false;
            int cost = -1;
            try {
                if (SphereActions.guestCall(MENU_PARTY_SETUP, 0, 0) >= 0 && SphereActions.guestCall(ABILITY_SELECT, id, 0) >= 0) {
                    final int mask = DualActivity.peek1(ITEM_TARGETS, 2);
                    party = DualActivity.peek1(ITEM_MODE, 1) == 0 && mask != 0;
                    final long members = SphereActions.guestCall(PARTY_COUNT, 0, 0);
                    for (int i = 0; i < members && i < 8; ++i)
                        if ((mask & (1 << i)) != 0) targets.add((int) SphereActions.guestCall(PARTY_MEMBER, i, 0));
                    final long record = SphereActions.guestCall(COMMAND_RECORD, id, 0);
                    if (record > 0) cost = DualActivity.peek1((int) record + COMMAND_MP_COST, 1);
                }
            } catch (InterruptedException e) {
                targets.clear();
            }
            final boolean everyone = party;
            final int mp = cost;
            post(() -> {
                busy = false;
                if (castPick != n || statusChar != caster) return;
                String head = name + (mp > 0 ? " (" + mp + " MP)" : "");
                castBar.removeAllViews();
                if (targets.isEmpty()) {
                    castBar.setVisibility(View.GONE);
                    if (quiet) return;
                    gameSound(SOUND_ERROR);
                    help.setText(head + ": nobody it can help here right now." + (desc.isEmpty() ? "" : "  " + desc));
                    return;
                }
                if (!quiet) help.setText(head + (desc.isEmpty() ? "" : ": " + desc));
                TextView label = text("Cast on", 17, DIM, false);
                label.setPadding(6, 0, 18, 0);
                castBar.addView(label);
                List<Integer> buttons = everyone ? java.util.Collections.singletonList(targets.get(0)) : targets;
                for (final int who : buttons) {
                    TextView b = text(everyone ? "The whole party" : who >= 0 && who < NAMES.length ? NAMES[who] : "?", 18, TEXT, true);
                    b.setGravity(Gravity.CENTER);
                    b.setBackground(panel(CMD_TOP, CMD_BOTTOM, GOLD, 12));
                    b.setOnClickListener(v -> castAbility(caster, n, who, everyone));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    lp.setMargins(4, 0, 4, 0);
                    castBar.addView(b, lp);
                }
                castBar.setVisibility(View.VISIBLE);
            });
        });
    }

    /** Casts ability n of `caster` on `who` (or everyone) with the game's own steps, between frames; the game keeps running. */
    private void castAbility(final int caster, final int n, final int who, final boolean everyone) {
        if (busy) return;
        if (inBattle || DualActivity.peek1(MENU_OPEN, 1) != 0) {
            gameSound(SOUND_ERROR);
            help.setText(inBattle ? "Abilities are cast from the battle menu during a battle." : "Close the game's menu first.");
            return;
        }
        busy = true;
        final int id = ABILITY_FIRST_ID + n + LEARNED_FIRST_BIT;
        final String name = commandNames[n], caught = NAMES[caster], on = everyone ? "the whole party" : NAMES[who];
        help.setText(caught + " casts " + name + "...");
        host.presses().execute(() -> {
            String result;
            boolean ok = false;
            try {
                // select it again (things may have changed since it was picked), then the Ability screen's steps
                SphereActions.guestCall(MENU_PARTY_SETUP, 0, 0);
                SphereActions.guestCall(ABILITY_SELECT, id, 0);
                final int mask = DualActivity.peek1(ITEM_TARGETS, 2), kind = DualActivity.peek1(ITEM_TARGET_TYPE, 1);
                final long members = SphereActions.guestCall(PARTY_COUNT, 0, 0);
                int index = -1;
                for (int i = 0; i < members && i < 8 && index < 0; ++i) if (SphereActions.guestCall(PARTY_MEMBER, i, 0) == who) index = i;
                final long record = SphereActions.guestCall(COMMAND_RECORD, id, 0);
                final int cost = record > 0 ? DualActivity.peek1((int) record + COMMAND_MP_COST, 1) : -1;
                final long mp = SphereActions.guestCall(GET_MP, caster, 0);
                if (mask == 0 || (!everyone && (index < 0 || (mask & (1 << index)) == 0))) result = name + " can't help " + on + " now.";
                else if (cost < 0 || mp < 0) result = "The game did not answer; try again.";
                else if (mp < cost) result = caught + " doesn't have enough MP (" + cost + " needed, " + mp + " left).";
                else if (kind != 0 && kind != 2) result = name + " is cast from the game's own Ability menu.";
                else {
                    SphereActions.guestCall(SET_MP, caster, (int) (mp - cost));
                    SphereActions.guestCall(ABILITY_APPLY, who, caster);
                    ok = true;
                    result = caught + " cast " + name + " on " + on + ".";
                }
            } catch (InterruptedException e) {
                result = "";
            }
            final String text = result;
            final boolean done = ok;
            post(() -> {
                busy = false;
                gameSound(done ? SOUND_ITEM : SOUND_ERROR);
                refresh();
                if (castPick == n) pickAbility(n, true);  // who it can still help
                help.setText(text);
            });
        });
    }

    /** "Use on" and a button per party member, under the list, while an item is picked. */
    private void rebuildUseBar() {
        useBar.removeAllViews();
        if (itemSelected < 0) {
            useBar.setVisibility(View.GONE);
            return;
        }
        int id = u16(read(INV_IDS + itemSelected * 2, 2), 0), count = read(INV_COUNTS + itemSelected, 1)[0] & 0xFF;
        if (id == 0xFF || id == 0xFFFF || count == 0) {
            useBar.setVisibility(View.GONE);
            return;
        }
        TextView label = text("Use on", 17, DIM, false);
        label.setPadding(6, 0, 18, 0);
        useBar.addView(label);
        if (id == itemModeFor && itemForParty) {  // one button: it goes to everyone
            final int slot = itemSelected;
            TextView b = text("The whole party", 18, TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setBackground(panel(CMD_TOP, CMD_BOTTOM, GOLD, 12));
            b.setOnClickListener(tick(v -> useItem(slot, WHOLE_PARTY)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(4, 0, 4, 0);
            useBar.addView(b, lp);
            useBar.setVisibility(View.VISIBLE);
            return;
        }
        for (int i = 0; i < NAMES.length; ++i) {
            if (cards[i].getVisibility() != View.VISIBLE) continue;
            final int who = i, slot = itemSelected;
            TextView b = text(NAMES[i], 18, TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setBackground(panel(CMD_TOP, CMD_BOTTOM, GOLD, 12));
            b.setOnClickListener(tick(v -> useItem(slot, who)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(4, 0, 4, 0);
            useBar.addView(b, lp);
        }
        useBar.setVisibility(View.VISIBLE);
    }

    /** Waits up to ms for the value at addr to be value. */
    private static boolean waitFor(int addr, int size, int value, int ms) throws InterruptedException {
        for (int t = 0; t < ms; t += 50) {
            if (DualActivity.peek1(addr, size) == value) return true;
            Thread.sleep(50);
        }
        return DualActivity.peek1(addr, size) == value;
    }

    /** Moves a cursor (read at addr) to target with presses of less/more, checking where it got to; true when it is there. */
    private static boolean moveTo(int addr, int size, int target, int less, int more) throws InterruptedException {
        for (int attempt = 0; attempt < 3; ++attempt) {
            int at = DualActivity.peek1(addr, size);
            if (at == target) return true;
            for (int k = 0; k < Math.abs(target - at) && k < 64; ++k) DualActivity.press(target > at ? more : less);
            Thread.sleep(80);
        }
        return DualActivity.peek1(addr, size) == target;
    }

    /**
     * Uses the item in inventory slot `slot` on character `who` the way a player would: the game's menu opens, Item, the item, the
     * character in the target pop-up, confirm, and the menu closes again. The game does the rest (how much it heals, whether the item
     * can be used here at all), so this is right for every item and does nothing in battle, where the menu cannot be opened.
     */
    private void useItem(final int slot, final int who) {
        if (busy) return;
        busy = true;
        helpShowsItem = false;
        final int id = u16(read(INV_IDS + slot * 2, 2), 0);
        final String item = itemName(id), name = who == WHOLE_PARTY ? "the whole party" : NAMES[who];
        final int before = read(INV_COUNTS + slot, 1)[0] & 0xFF;
        help.setText("Using " + item + " on " + name + "...");
        final int[] itemSound = new int[1];  // the game's item or buzzer sound (the game's own menu, when driven, plays its own)
        host.presses().execute(() -> {
            String result;
            try {
                // the game's own item routines, no menu; the game's Item menu only for an item that goes to everyone
                final int direct = useItemDirect(id, who, slot, before);
                itemSound[0] = direct == USED ? SOUND_ITEM : direct == NOT_ON_THEM || direct == FAILED ? SOUND_ERROR : 0;
                if (direct == USED) result = "Used " + item + " on " + name + ".";
                else if (direct == NOT_ON_THEM) result = item + " can not be used on " + name + " now.";
                else if (direct == FAILED) result = item + " was not used.";
                else if (who == WHOLE_PARTY) result = item + " can not be used right now.";
                else if (driveItemMenu(slot, who, before)) result = "Used " + item + " on " + name + ".";
                else if (!opened) result = "Items can not be used right now.";
                else result = item + " can not be used on " + name + " here.";
            } catch (InterruptedException e) {
                result = "";
            }
            try {
                for (int i = 0; i < 6 && DualActivity.peek1(MENU_OPEN, 1) != 0; ++i) {  // back out of the game's menu
                    DualActivity.press(DualActivity.CIRCLE);
                    Thread.sleep(250);
                }
            } catch (InterruptedException ignored) {
            }
            final String text = result;
            post(() -> {
                busy = false;
                if (itemSound[0] != 0) gameSound(itemSound[0]);
                help.setText(text);
                refreshItems();
                rebuildUseBar();
            });
        });
    }

    // Using an item without the game's menu: what the Item screen does when an item is picked and a character confirmed (found by
    // watching its writes; ANDROID_PLAN.md), with the game's own routines, run between frames (SphereActions.guestCall):
    //  - MENU_PARTY_SETUP(0) makes the menu's party list (0x67F860, its counts), as the game does when its menu opens
    //  - ITEM_SELECT(item) sets up the screen's item globals: the item, its effect mode, its target type (ITEM_TARGET_TYPE: 0 and 2 the
    //    HP and status part, 1 and 2 the second part, 3 everyone) and which party members it can go to now (ITEM_TARGETS, one bit per
    //    member in the order PARTY_COUNT/PARTY_MEMBER give)
    //  - then ITEM_APPLY (character) and/or ITEM_APPLY_2 (character), as the target type says
    //  - then SphereActions.ITEM_CHANGE(item, -1) takes it (and marks it used)
    static final int ITEM_SELECT = 0x0024AD98, ITEM_APPLY = 0x0024A860, ITEM_APPLY_2 = 0x0024AB48, PARTY_COUNT = 0x0023FF10,
            PARTY_MEMBER = 0x0023FDD0, ITEM_TARGETS = 0x0067FB28, ITEM_TARGET_TYPE = 0x0067FB2D, MENU_PARTY_SETUP = 0x002403F8,
            ITEM_MODE = 0x0067FB2C;  // 1 one character, 0 the whole party (the apply routines then go through everyone themselves)
    static final int WHOLE_PARTY = -1;
    static final int USED = 0, NOT_ON_THEM = 1, USE_MENU = 2, FAILED = 3;

    private int useItemDirect(int id, int who, int slot, int before) throws InterruptedException {
        if (inBattle) return USE_MENU;  // the menu path refuses it there, as the game does
        // the menu's party list (who is in the party, in the menu's order) is only made when the game's menu opens: make it first
        if (SphereActions.guestCall(MENU_PARTY_SETUP, 0, 0) < 0) return USE_MENU;
        if (SphereActions.guestCall(ITEM_SELECT, id, 0) < 0) return USE_MENU;
        final int type = DualActivity.peek1(ITEM_TARGET_TYPE, 1), mode = DualActivity.peek1(ITEM_MODE, 1);
        if (type > 2) return USE_MENU;  // an item with a screen of its own: the game's menu
        int target = who;
        if (mode == 0) {
            // the whole party: anyone it can still help is enough, and the apply routines go through everyone themselves
            if (DualActivity.peek1(ITEM_TARGETS, 2) == 0) return NOT_ON_THEM;
            target = (int) SphereActions.guestCall(PARTY_MEMBER, 0, 0);
        } else {
            if (who == WHOLE_PARTY) return USE_MENU;
            final long members = SphereActions.guestCall(PARTY_COUNT, 0, 0);
            int index = -1;
            for (int i = 0; i < members && i < 8 && index < 0; ++i) if (SphereActions.guestCall(PARTY_MEMBER, i, 0) == who) index = i;
            if (index < 0) return USE_MENU;
            if ((DualActivity.peek1(ITEM_TARGETS, 2) & (1 << index)) == 0) return NOT_ON_THEM;
        }
        if (type == 0 || type == 2) SphereActions.guestCall(ITEM_APPLY, target, 0);
        if (type == 1 || type == 2) SphereActions.guestCall(ITEM_APPLY_2, target, 0);
        SphereActions.guestCall(SphereActions.ITEM_CHANGE, id, -1);
        final int after = u16(read(INV_IDS + slot * 2, 2), 0) == id ? read(INV_COUNTS + slot, 1)[0] & 0xFF : 0;
        return after < before ? USED : FAILED;
    }

    private boolean driveItemMenu(int slot, int who, int before) throws InterruptedException {
        opened = false;
        if (DualActivity.peek1(MENU_OPEN, 1) == 0) {
            DualActivity.press(DualActivity.TRIANGLE);
            if (!waitFor(MENU_OPEN, 1, 1, 3000)) return false;
            Thread.sleep(450);  // the menu's opening animation
        }
        opened = true;
        if (!moveTo(MENU_CURSOR, 1, CMD_ITEM, DualActivity.UP, DualActivity.DOWN)) return false;
        DualActivity.press(DualActivity.CROSS);
        if (!waitFor(MENU_STATE, 1, 26, 2500)) return false;
        Thread.sleep(300);
        if (DualActivity.peek1(ITEM_IN_LIST, 1) != 1) {  // on the tabs: Use, then into the list
            if (!moveTo(ITEM_TAB, 1, 0, DualActivity.LEFT, DualActivity.RIGHT)) return false;
            DualActivity.press(DualActivity.CROSS);
            if (!waitFor(ITEM_IN_LIST, 1, 1, 1500)) return false;
            Thread.sleep(200);
        }
        if (!moveTo(ITEM_ROW, 2, slot / 2, DualActivity.UP, DualActivity.DOWN)) return false;
        if (!moveTo(ITEM_COL, 2, slot % 2, DualActivity.LEFT, DualActivity.RIGHT)) return false;
        DualActivity.press(DualActivity.CROSS);
        if (waitFor(TARGET_OPEN, 1, 1, 1200)) {  // the target pop-up: the character's row in the menu's party order
            byte[] order = read(PARTY_ORDER, 8);
            int row = -1;
            // the first match: the list ends in zeros, and 0 is also Tidus
            for (int i = 0; i < order.length && row < 0 && (order[i] & 0xFF) != 0xFF; ++i) if ((order[i] & 0xFF) == who) row = i;
            if (row < 0 || !moveTo(TARGET_CURSOR, 1, row, DualActivity.UP, DualActivity.DOWN)) return false;
            DualActivity.press(DualActivity.CROSS);
        }
        Thread.sleep(700);
        return (read(INV_COUNTS + slot, 1)[0] & 0xFF) < before;
    }

    // ------------------------------------------------------------------------------------------------ every 100 ms

    void refresh() {
        ++ticks;
        if (ticks == 1 && getContext().getSharedPreferences(DISPLAY_PREFS, 0).getBoolean("widescreen", false)) setWidescreen(true);
        // A battle is on from its first command prompt until no prompt has come for 15 s (the block is not cleared after a battle, so
        // only the prompt flag tells), and never while the field menu is open.
        final int listAt = DualActivity.peek1(BATTLE_LIST, 4) & 0x1FFFFFFF;
        final int prompt = DualActivity.peek1(BATTLE_READY, 1);
        if (prompt == 4 && listAt != 0 && listAt < 0x2000000) lastPromptTick = ticks;
        // a battle that is already showing goes on while the game is in one (the field state's battle bit) or waits for the player
        // in a list or a target, however long: the prompt flag is 0 meanwhile, and long actions (summons, overdrives) go without a
        // prompt for more than the 15 s. Neither starts a battle by itself.
        else if (prompt == 0 && lastPromptTick >= 0 && ((DualActivity.peek1(FIELD_STATE, 4) & FIELD_BATTLE) != 0
                || waitsFor(DualActivity.peek1(BATTLE_TURN, 1))))
            lastPromptTick = ticks;
        // back on the field (half a second of it, in case it blinks during a change of scene): the battle's marks can stay after a
        // battle, so the field's own mark ends the panel
        if (DualActivity.peek1(ON_FIELD, 1) != 0) {
            if (++fieldTicks >= 5) lastPromptTick = -1;
        } else fieldTicks = 0;
        final boolean battle = lastPromptTick >= 0 && ticks - lastPromptTick < 150 && DualActivity.peek1(MENU_OPEN, 1) == 0;
        if (!battle) lastPromptTick = -1;
        if (battle != inBattle) {
            inBattle = battle;
            if (battle) mapBeforeBattle = page == CMD_MAP;
            show(battle ? PAGE_BATTLE : mapBeforeBattle ? CMD_MAP : 0);
        }
        if (battle) refreshBattle(listAt);
        // the airship's destination menu: its page comes up as the menu opens (and goes as it closes)
        final Airship.State air = battle ? null : Airship.read();
        if ((air != null) != airshipOpen) {
            airshipOpen = air != null;
            if (airshipOpen) show(PAGE_AIRSHIP);
            else if (page == PAGE_AIRSHIP) show(0);
        }
        if (air != null && page == PAGE_AIRSHIP) refreshAirship(air);
        // a blitzball match: its page comes up as the match starts, and goes a second after it ends (not on a blink between scenes)
        final Blitz.State bz = battle || air != null ? null : Blitz.read();
        blitzGone = bz != null ? 0 : blitzGone + 1;
        if (bz != null && !blitzOpen) {
            blitzOpen = true;
            show(PAGE_BLITZ);
        } else if (bz == null && blitzOpen && blitzGone >= 10) {
            blitzOpen = false;
            if (page == PAGE_BLITZ) show(0);
        }
        if (bz != null && page == PAGE_BLITZ) refreshBlitz(bz);
        // the party: all seven blocks in one read
        byte[] chars = read(CHAR_BASE, CHAR_SIZE * NAMES.length);
        if (battle) {
            refreshBattleParty(chars);
            refreshEnemies();
        }
        for (int i = 0; i < NAMES.length; ++i) {
            int o = i * CHAR_SIZE;
            boolean joined = (chars[o + JOINED] & 0xFF) == 0x11;
            JOINED_NOW[i] = joined;
            cards[i].setVisibility(joined ? View.VISIBLE : View.GONE);
            if (!joined) continue;
            int hp = u32(chars, o + HP), hpMax = u32(chars, o + HP_MAX), mp = u32(chars, o + MP), mpMax = u32(chars, o + MP_MAX);
            int od = chars[o + OD] & 0xFF, odMax = chars[o + OD_MAX] & 0xFF;
            Card c = cards[i];
            c.level.setText("S.LV " + (chars[o + SLV] & 0xFF));
            c.hp.setText("HP  " + hp + " / " + hpMax);
            c.mp.setText("MP  " + mp + " / " + mpMax);
            c.hpBar.set(hpMax > 0 ? hp / (float) hpMax : 0);
            c.mpBar.set(mpMax > 0 ? mp / (float) mpMax : 0);
            c.odBar.set(odMax > 0 ? Math.min(od, odMax) / (float) odMax : 0);
        }
        int seconds = DualActivity.peek1(PLAY_SECONDS, 4);
        time.setText(String.format("%d:%02d", seconds / 3600, seconds / 60 % 60));
        gil.setText(String.valueOf(DualActivity.peek1(GIL, 4) & 0xFFFFFFFFL));
        if (ticks % 10 == 1) refreshPlace();
        if (ticks % 5 == 0) refreshSpeed();

        if (page == CMD_STATUS) {
            int o = statusChar * CHAR_SIZE;
            int hp = u32(chars, o + HP), hpMax = u32(chars, o + HP_MAX), mp = u32(chars, o + MP), mpMax = u32(chars, o + MP_MAX);
            statValues[0].setText(hp + " / " + hpMax);
            statValues[1].setText(mp + " / " + mpMax);
            statValues[2].setText(String.valueOf(chars[o + SLV] & 0xFF));
            int od = chars[o + OD] & 0xFF, odMax = chars[o + OD_MAX] & 0xFF;
            statValues[3].setText(Math.min(od, odMax) + " / " + odMax);
            for (int k = 0; k < STAT_NAMES.length; ++k) statValues[4 + k].setText(String.valueOf(chars[o + STATS + k] & 0xFF));
        }
        if (page == CMD_ITEM && ticks % 5 == 0) refreshItems();
        if (page == CMD_EQUIP && ticks % 5 == 0) refreshEquip(chars);
        if (page == CMD_ABILITY && ticks % 5 == 0) refreshAbilities(chars);
        if (page == CMD_OVERDRIVE && ticks % 5 == 0) refreshOverdrive(chars);
        if (page == CMD_AEONS && ticks % 5 == 0) refreshAeons();
        if (page == CMD_FORMATION && ticks % 5 == 0) refreshFormation(chars);
        if (page == CMD_CONFIG && ticks % 5 == 0) refreshConfig();
        if (page == CMD_MAP) {
            fieldMap.refresh();
            if (ticks % 10 == 1) mapPlace.setText(place.getText());
        }
        if (page == PAGE_SPHERE && ticks % 5 == 0) {
            loadNodeNames();
            sphereGrid.refreshLive();
            sphereNote.setVisibility(sphereGrid.hasLayout() ? View.GONE : View.VISIBLE);
            refreshSphereStats();
        }
    }

    // ------------------------------------------------------------------------------------------------ the blitzball page

    /** The pool, the score and clock, and the numbers of the player picked (or the one with the ball) against the other team's. */
    private void refreshBlitz(Blitz.State s) {
        final int f = blitzPick >= 0 ? blitzPick : s.holder >= 0 ? s.holder : s.lastHolder;
        blitzPool.set(s, f);
        blitzScore.setText(s.ourName + " " + s.ourScore + " - " + s.theirScore + " " + s.theirName);
        blitzTime.setText(String.format(java.util.Locale.US, "Time %d:%02d of %d:%02d", s.clock / 60, s.clock % 60, s.half / 60, s.half % 60));
        if (f < 0) {
            blitzWho.setText("Loose ball");
            blitzWho.setTextColor(TEXT);
            blitzWhat.setText("");
            blitzHp.setText("");
            blitzStats.setText("");
            blitzShot.setText("");
            blitzWhat.setVisibility(View.GONE);
            blitzShot.setVisibility(View.GONE);
            blitzNearTitle.setText("");
            for (TextView t : blitzNear) t.setText("");
            return;
        }
        final Blitz.Player p = s.players[f];
        blitzWho.setText(p.name + "  " + p.positionName());
        blitzWho.setTextColor(p.ours ? BlitzPool.OURS : BlitzPool.THEIRS);
        blitzWhat.setText(f == s.holder ? "Has the ball" : s.holder < 0 && f == s.lastHolder ? "Passed or shot the ball" : "");
        blitzHp.setText("HP " + p.hp + " / " + p.hpMax + "      SP " + p.sp);
        blitzStats.setText("EN " + p.en + "    AT " + p.at + "    PA " + p.pa + "\nBL " + p.bl + "    SH " + p.sh + "    CA " + p.ca);
        final Blitz.Player keeper = s.keeper(!p.ours);
        blitzShot.setText(keeper == null || p.keeper() ? "" : "Shot: SH " + p.sh + " vs " + keeper.name + " CA " + keeper.ca);
        // no gaps where a line has nothing to say
        blitzWhat.setVisibility(blitzWhat.getText().length() > 0 ? View.VISIBLE : View.GONE);
        blitzShot.setVisibility(blitzShot.getText().length() > 0 ? View.VISIBLE : View.GONE);
        // the other team's field players, nearest first: bright when close enough to reach this one
        Integer[] order = new Integer[s.players.length];
        for (int i = 0; i < order.length; ++i) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> Float.compare(p.distance(s.players[a]), p.distance(s.players[b])));
        blitzNearTitle.setText("Nearest " + (p.ours ? s.theirName : s.ourName));
        int row = 0;
        for (int i : order) {
            final Blitz.Player o = s.players[i];
            if (o.ours == p.ours || o.keeper() || row >= blitzNear.length) continue;
            blitzNear[row].setText(o.name + " " + o.positionName() + "   AT " + o.at + "  BL " + o.bl + "  HP " + o.hp);
            blitzNear[row].setTextColor(p.distance(o) < 360 ? TEXT : DIM);
            ++row;
        }
        for (; row < blitzNear.length; ++row) blitzNear[row].setText("");
    }

    // ------------------------------------------------------------------------------------------------ the airship page

    /** The list, the map and the help line as the game's destination menu is now. */
    private void refreshAirship(Airship.State s) {
        // the game builds its list when List is first chosen: until then, the last list it built
        if (s.ids.length > 0 && !java.util.Arrays.equals(s.ids, airshipKnown())) saveAirshipKnown(s.ids);
        final int[] ids = s.ids.length > 0 ? s.ids : airshipKnown();
        if (!java.util.Arrays.equals(ids, airshipIds) || airshipRows.isEmpty()) {
            airshipIds = ids;
            airshipList.removeAllViews();
            airshipRows.clear();
            final boolean none = ids.length == 0;  // no list known yet: one row that opens the game's
            for (int i = 0; i < Math.max(1, ids.length); ++i) {
                final int row = i;
                TextView t = text(none ? "Show the destinations" : airshipName(ids[i]), 17, none ? GOLD : TEXT, true);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setPadding(18, 0, 10, 0);
                t.setOnClickListener(none ? tick(v -> airshipPress(Airship::toList)) : v -> airshipTap(row));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 58);
                lp.setMargins(0, 3, 0, 3);
                airshipList.addView(t, lp);
                airshipRows.add(t);
            }
            airshipRow = -2;  // style every row again
            airshipDepth = -1;  // and the help line
        }
        final int row = Airship.row(s);
        if (row != airshipRow) {
            for (int i = 0; i < airshipRows.size(); ++i) {
                TextView t = airshipRows.get(i);
                t.setBackground(i == row ? panel(Color.rgb(120, 96, 40), Color.rgb(66, 50, 18), GOLD, 10) : panel(PANEL_TOP, PANEL_BOTTOM, RIM, 10));
                if (ids.length > 0) t.setTextColor(i == row ? GOLD : TEXT);
            }
            if (row >= 0 && row < airshipRows.size()) {
                final View v = airshipRows.get(row);
                airshipScroll.post(() -> airshipScroll.smoothScrollTo(0, Math.max(0, v.getTop() - (airshipScroll.getHeight() - v.getHeight()) / 2)));
            }
            airshipRow = row;
        }
        final boolean have = row >= 0 && row < ids.length;
        final String fly = s.top == Airship.TOP_INPUT ? "OK" : s.top == Airship.TOP_SEARCH ? "Search here"
                : have ? "Fly to " + airshipName(ids[row]) : "Fly";
        if (!fly.contentEquals(airshipFly.getText())) {
            airshipFly.setText(fly);
            airshipFly.setAlpha(have || s.top == Airship.TOP_INPUT || s.top == Airship.TOP_SEARCH ? 1f : 0.45f);
        }
        airshipMap.set(ids, row, s.route, s.fromX, s.fromZ, s.markX, s.markZ);
        airshipMap.setSearch(s.top == Airship.TOP_SEARCH, s.searchX, s.searchY);
        if (s.depth != airshipDepth || s.top != airshipTop) {
            airshipDepth = s.depth;
            airshipTop = s.top;
            final boolean listing = s.top != Airship.TOP_INPUT && s.top != Airship.TOP_SEARCH;
            if (!airshipBusy) help.setText(checkOn && s.depth < 2 && listing ? "Tap a thing to pick its destination; tap it again to fly."
                    : s.depth == 0 ? (ids.length == 0 ? "Tap Show the destinations to open the game's list."
                    : "Tap a destination to see the way there on the main screen.")
                    : s.depth == 2 ? "Proceed? Tap Fly to go, or Back."
                    : s.top == Airship.TOP_INPUT ? "Tap OK past the message; the keyboard comes up here."
                    : s.top == Airship.TOP_SEARCH ? "Tap the map to move the cursor, then Search here."
                    : "Tap it again (or Fly) to go there, or tap another destination.");
        }
        if (checkOn) refreshChecklist(ids, row);
    }

    // ------------------------------------------------------------------------------------------------ the checklist

    /** The checklist in place of the destination list (the map narrower beside it), or the list again (List). */
    private void setChecklist(boolean on) {
        checkOn = on;
        airshipScroll.setVisibility(on ? View.GONE : View.VISIBLE);
        checkScroll.setVisibility(on ? View.VISIBLE : View.GONE);
        ((LinearLayout.LayoutParams) airshipMap.getLayoutParams()).weight = on ? 1f : 1.45f;
        airshipMap.requestLayout();
        checkToggle.setText(on ? "List" : "Checklist");
        checkTick = -100;  // read the save now
        checkKey = "";
        airshipDepth = -1;  // and the help line again
    }

    /** What the save holds, read every 2 s (the rows built again when it changes); the rows of the destination the game's cursor is
     *  on are lit. */
    private void refreshChecklist(int[] ids, int row) {
        if (checkData == null || ticks - checkTick >= 20) {
            checkTick = ticks;
            final List<Checklist.Section> data = Checklist.read();
            if (data != null) checkData = data;
        }
        if (checkData == null) return;
        final String key = Checklist.key(checkData) + java.util.Arrays.toString(ids);
        if (!key.equals(checkKey)) {
            checkKey = key;
            buildChecklist(ids);
            checkSel = -2;
        }
        final int sel = row >= 0 && row < ids.length ? ids[row] : -1;
        if (sel != checkSel) {
            checkSel = sel;
            for (int i = 0; i < checkRows.size(); ++i) {
                final boolean lit = checkRowPlace.get(i) == sel;
                checkRows.get(i).setBackground(lit ? panel(Color.rgb(120, 96, 40), Color.rgb(66, 50, 18), GOLD, 10) : panel(PANEL_TOP, PANEL_BOTTOM, RIM, 10));
            }
        }
    }

    private void buildChecklist(int[] ids) {
        checkList.removeAllViews();
        checkRows.clear();
        checkRowPlace.clear();
        boolean first = true;
        for (Checklist.Section s : checkData) {
            LinearLayout head = new LinearLayout(getContext());
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.BOTTOM);
            head.setPadding(8, first ? 2 : 24, 8, 6);
            first = false;
            head.addView(text(s.title, 18, GOLD, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(text(s.progress, 14, DIM, false));
            checkList.addView(head);
            for (Checklist.Item it : s.items) {
                final boolean open = !it.done && !it.gone;
                final int place = open ? checkPlace(it.places, ids) : -1;
                LinearLayout r = new LinearLayout(getContext());
                r.setOrientation(LinearLayout.VERTICAL);
                r.setPadding(16, 8, 14, 10);
                LinearLayout top = new LinearLayout(getContext());
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                TextView title = text((it.done ? "\u2713  " : it.gone ? "\u2717  " : "") + it.title, 15.5f, it.done ? HP_COL : it.gone ? KO_COL : TEXT, true);
                top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (open && it.places.length > 0) {
                    TextView where = text(place >= 0 ? airshipName(place) : "Not in the list yet", 13.5f, place >= 0 ? GOLD : DIM, true);
                    where.setSingleLine(true);
                    where.setPadding(12, 0, 0, 0);
                    top.addView(where);
                }
                r.addView(top);
                if (!it.done && !it.how.isEmpty()) r.addView(text(it.how, 13.5f, DIM, false));
                r.setBackground(open ? panel(PANEL_TOP, PANEL_BOTTOM, RIM, 10) : panel(Color.rgb(26, 32, 80), Color.rgb(12, 14, 42), Color.rgb(96, 104, 160), 10));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 3, 0, 3);
                checkList.addView(r, lp);
                if (place >= 0) {
                    r.setOnClickListener(v -> checkTap(place));
                    checkRows.add(r);
                    checkRowPlace.add(place);
                }
            }
        }
    }

    /** The first of `places` in the airship's list (any of them while no list is known yet), else -1. */
    private static int checkPlace(int[] places, int[] ids) {
        for (int p : places) for (int id : ids) if (id == p) return p;
        return ids.length == 0 && places.length > 0 ? places[0] : -1;
    }

    /** A thing's row tapped: the game's cursor to its destination, or (on it already) the airship flies there. */
    private void checkTap(int place) {
        for (int i = 0; i < airshipIds.length; ++i) {
            if (airshipIds[i] == place) {
                airshipTap(i);
                return;
            }
        }
        airshipRun(() -> Airship.select(place), null);
    }

    private static String airshipName(int id) {
        Airship.Place p = Airship.place(id);
        return p != null ? p.name : "Place " + id;
    }

    /** The destination list the game built last (on any save): shown until it builds it again as List is chosen. */
    private int[] airshipKnown() {
        if (airshipKnown != null) return airshipKnown;
        airshipKnown = new int[0];
        java.io.File f = new java.io.File(getContext().getExternalFilesDir(null), AIRSHIP_FILE);
        if (!f.exists()) return airshipKnown;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            final String line = r.readLine();
            if (line != null && !line.trim().isEmpty()) {
                String[] parts = line.trim().split(",");
                int[] ids = new int[parts.length];
                for (int i = 0; i < parts.length; ++i) ids[i] = Integer.parseInt(parts[i].trim());
                airshipKnown = ids;
            }
        } catch (java.io.IOException | NumberFormatException ignored) {
        }
        return airshipKnown;
    }

    private void saveAirshipKnown(int[] ids) {
        airshipKnown = ids.clone();
        StringBuilder b = new StringBuilder();
        for (int id : ids) b.append(b.length() > 0 ? "," : "").append(id);
        try (java.io.FileWriter w = new java.io.FileWriter(new java.io.File(getContext().getExternalFilesDir(null), AIRSHIP_FILE))) {
            w.write(b.append('\n').toString());
        } catch (java.io.IOException ignored) {
        }
    }

    /** A destination tapped (on the map or in the list): the game's cursor goes there; tapped again, the airship flies. */
    private void airshipTap(int row) {
        if (airshipBusy || row < 0 || row >= airshipIds.length) return;
        final int id = airshipIds[row];
        if (row == airshipRow) airshipFlyTo(row);
        else airshipRun(() -> Airship.select(id), null);
    }

    private void airshipFlyTo(int row) {
        if (airshipBusy || row < 0 || row >= airshipIds.length) return;
        final int id = airshipIds[row];
        airshipRun(() -> Airship.fly(id), "Flying to " + airshipName(id) + "...");
    }

    interface Presses {
        void run() throws InterruptedException;
    }

    /** Presses for the airship's menu: null when they did what they were for, else what went wrong. */
    interface AirshipTask {
        String run() throws InterruptedException;
    }

    private void airshipPress(Presses p) {
        airshipRun(() -> {
            p.run();
            return null;
        }, null);
    }

    /** Presses for the airship's menu, one set at a time, with `doing` on the help line meanwhile (null: leave it). What went wrong
     *  stays on the help line until the menu moves on. */
    private void airshipRun(AirshipTask task, String doing) {
        if (airshipBusy) return;
        airshipBusy = true;
        if (doing != null) help.setText(doing);
        host.presses().execute(() -> {
            String failed;
            try {
                failed = task.run();
            } catch (InterruptedException e) {
                failed = null;
            }
            final String text = failed;
            post(() -> {
                airshipBusy = false;
                if (text != null) {
                    gameSound(SOUND_ERROR);
                    help.setText(text);
                } else if (doing == null) airshipDepth = -1;  // the help line again (a fly keeps its line until the menu closes)
            });
        });
    }

    private void refreshItems() {
        loadItemTable();
        byte[] ids = read(INV_IDS, INV_SLOTS * 2), counts = read(INV_COUNTS, INV_SLOTS);
        for (int slot = 0; slot < INV_SLOTS; ++slot) {
            int id = u16(ids, slot * 2), n = counts[slot] & 0xFF;
            boolean empty = id == 0xFF || id == 0xFFFF || n == 0;
            TextView[] cell = itemCells.get(slot);
            cell[0].setText(empty ? "" : itemName(id));
            cell[1].setText(empty ? "" : String.valueOf(n));
            View box = (View) cell[0].getParent();
            box.setBackground(slot == itemSelected && !empty ? panel(Color.rgb(90, 110, 180), Color.rgb(50, 66, 130), GOLD, 10) : panel(PANEL_TOP, PANEL_BOTTOM, RIM, 10));
            if (slot == itemSelected && helpShowsItem) {
                int k = id - ITEM_FIRST;
                help.setText(empty ? "" : itemDescs != null && k >= 0 && k < itemDescs.length ? itemDescs[k] : itemName(id));
            }
        }
    }
}
