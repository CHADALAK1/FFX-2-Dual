package com.ps2native.ffx;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The app's launcher entry: it finds the disc image and starts the game (DualActivity), or asks for the image.
 *
 *  - disc.iso in the app's files folder (copied there with adb) is used first, as host/android_main.cpp looks there.
 *  - Otherwise the image the player chose before: "Choose your disc image" opens Android's file picker, the file is checked (an
 *    ISO 9660 image whose SYSTEM.CNF boots SLUS_203.12, the US version, and not cut short) and used where it is, not copied.
 *    The app keeps Android's read permission for it (takePersistableUriPermission) and its address in its own settings
 *    (SharedPreferences "setup", private to the app; uninstalling or Clear storage removes both), so later starts go straight
 *    to the game. DualActivity opens it and hands the game the open file (chosenDisc, PS2_DISC=fd:n).
 *  - If that file was moved, renamed or deleted, the screen says so and asks for it again.
 * The image is the player's own; nothing of the game is in the app.
 */
public class SetupActivity extends Activity {
    private static final String TAG = "ps2setup";
    private static final int PICK = 1;
    static final String SERIAL = "SLUS_203.12";  // the US version: the only one the build's code is of
    private static final int SECTOR = 2048;
    private static final String PREFS = "setup", KEY_URI = "disc", KEY_NAME = "disc_name";

    private static final int BG = Color.rgb(14, 14, 26), TEXT = Color.rgb(226, 226, 236), DIM = Color.rgb(150, 150, 172),
            BAD = Color.rgb(255, 128, 112), BTN_TOP = Color.rgb(96, 74, 178), BTN_BOTTOM = Color.rgb(58, 42, 120),
            RIM = Color.rgb(150, 132, 220);

    private TextView status, choose;

    static File discFile(Context c) {
        return new File(c.getExternalFilesDir(null), "disc.iso");
    }

    /** The image chosen in this screen before, or null. */
    static Uri chosenDisc(Context c) {
        final String s = c.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_URI, null);
        return s == null ? null : Uri.parse(s);
    }

    private static String chosenName(Context c) {
        return c.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_NAME, "the disc image");
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (discFile(this).isFile()) {
            startGame();
            return;
        }
        final Uri uri = chosenDisc(this);
        String why = null;
        if (uri != null) {
            why = checkUri(uri);
            if (why == null) {
                startGame();
                return;
            }
        }
        buildScreen();
        if (why != null) say(why, true);
    }

    private void startGame() {
        startActivity(new Intent(this, DualActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
        overridePendingTransition(0, 0);
    }

    // ------------------------------------------------------------------------------------------------ the screen

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private TextView button(String s) {
        TextView b = text(s, 18, Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(28), dp(14), dp(28), dp(14));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BTN_TOP, BTN_BOTTOM});
        g.setCornerRadius(dp(12));
        g.setStroke(dp(2), RIM);
        b.setBackground(g);
        b.setClickable(true);
        return b;
    }

    private void buildScreen() {
        // the shared storage's own path is what adb users know it by
        final String folder = getExternalFilesDir(null).getAbsolutePath().replaceFirst("^/storage/emulated/0/", "/sdcard/");
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(40), dp(32), dp(40), dp(32));

        TextView title = text("Final Fantasy X needs its disc", 26, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        TextView body = text("This app plays your own copy of Final Fantasy X, the US version (SLUS-20312), from a disc image (.iso) "
                + "made from your disc. Copy the image to this device (for example into Download), then choose it here. The app "
                + "plays it from where it is and remembers it, so leave it there: if it is moved or deleted, the app asks for it "
                + "again.", 16, TEXT);
        body.setPadding(0, dp(12), 0, dp(20));
        col.addView(body);

        choose = button("Choose your disc image");
        choose.setOnClickListener(v -> pick());
        col.addView(choose, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        status = text("", 16, TEXT);
        status.setPadding(0, dp(16), 0, 0);
        col.addView(status);

        TextView pc = text("Or put it in the app's own folder from a PC with adb:\nadb push disc.iso " + folder + "/disc.iso", 14, DIM);
        pc.setTypeface(Typeface.MONOSPACE);
        pc.setTextIsSelectable(true);
        pc.setPadding(0, dp(28), 0, 0);
        col.addView(pc);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.addView(col);
        setContentView(scroll);
    }

    private void say(String s, boolean bad) {
        status.setText(s);
        status.setTextColor(bad ? BAD : TEXT);
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)  // a cloud file would be downloaded on every read
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, PICK);
        } catch (android.content.ActivityNotFoundException e) {
            say("This device has no file picker; put the image in the app's folder with adb instead (below).", true);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        choose.setEnabled(false);
        choose.setAlpha(0.5f);
        say("Checking the image...", false);
        new Thread(() -> {
            final String why = checkUri(uri);
            final String kept = why == null ? keep(uri) : why;
            runOnUiThread(() -> {
                if (kept == null) {
                    startGame();
                    return;
                }
                choose.setEnabled(true);
                choose.setAlpha(1f);
                say(kept, true);
            });
        }, "disc check").start();
    }

    /** Keeps the read permission and the address of the chosen image (and gives up any older one); why not, or null. */
    private String keep(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(TAG, "no lasting permission for " + uri, e);
            return "That file can't be kept for later. Choose it from the device's own storage, for example Download.";
        }
        for (UriPermission p : getContentResolver().getPersistedUriPermissions())
            if (!p.getUri().equals(uri)) getContentResolver().releasePersistableUriPermission(p.getUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_URI, uri.toString()).putString(KEY_NAME, displayName(uri)).apply();
        Log.i(TAG, "disc image: " + uri);
        return null;
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException e) {
            Log.w(TAG, "no name for " + uri, e);
        }
        return "the disc image";
    }

    // ------------------------------------------------------------------------------------------------ checking

    /** Why the image at uri can't be played, or null. A chosen image that can't be opened any more is forgotten. */
    private String checkUri(Uri uri) {
        try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r");
             FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
            final FileChannel ch = in.getChannel();
            return check(ch, pfd.getStatSize() >= 0 ? pfd.getStatSize() : ch.size());
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "can't open " + uri, e);
            if (uri.equals(chosenDisc(this))) {
                final String name = chosenName(this);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().clear().apply();
                try {
                    getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException ignored) {
                    // already gone with the file
                }
                return "The disc image you chose before, " + name + ", can't be opened any more: it was moved, renamed or deleted. "
                        + "Choose it again.";
            }
            return "That file can't be read" + (e.getMessage() != null ? " (" + e.getMessage() + ")." : ".");
        }
    }

    private static int u32(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24;
    }

    private static byte[] read(FileChannel ch, long at, int n) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(n);
        while (buf.hasRemaining()) if (ch.read(buf, at + buf.position()) < 0) break;
        return buf.array();
    }

    private static String gb(long bytes) {
        return String.format(Locale.US, "%.1f GB", bytes / 1e9);
    }

    /** Why the image can't be used, or null when it is the US disc and whole. `size` is the file's length. */
    static String check(FileChannel ch, long size) throws IOException {
        if (size < 17L * SECTOR) return "That file is too small to be a disc image.";
        final byte[] pvd = read(ch, 16L * SECTOR, SECTOR);
        if (pvd[0] != 1 || !new String(pvd, 1, 5, StandardCharsets.US_ASCII).equals("CD001"))
            return "That isn't a disc image (.iso): it has no ISO 9660 volume.";
        final long discBytes = (u32(pvd, 80) & 0xFFFFFFFFL) * SECTOR;  // the volume's size: the game also reads sectors outside the files
        final long rootAt = (u32(pvd, 156 + 2) & 0xFFFFFFFFL) * SECTOR;
        final int rootLen = Math.min(u32(pvd, 156 + 10), 64 * SECTOR);
        if (rootLen <= 0 || rootAt + rootLen > size) return "That disc image is damaged: its file list is missing.";
        final byte[] root = read(ch, rootAt, rootLen);
        String cnf = null;
        for (int p = 0; p < root.length; ) {
            final int len = root[p] & 0xFF;
            if (len == 0) {  // records don't cross sectors: the rest of this one is padding
                p = (p / SECTOR + 1) * SECTOR;
                continue;
            }
            if (p + 33 > root.length) break;
            final int nameLen = root[p + 32] & 0xFF;
            final String name = new String(root, p + 33, Math.min(nameLen, root.length - p - 33), StandardCharsets.US_ASCII);
            if (name.toUpperCase(Locale.US).startsWith("SYSTEM.CNF")) {
                final long at = (u32(root, p + 2) & 0xFFFFFFFFL) * SECTOR;
                final int n = Math.min(u32(root, p + 10), 4096);
                if (n > 0 && at + n <= size) cnf = new String(read(ch, at, n), StandardCharsets.US_ASCII);
                break;
            }
            p += len;
        }
        if (cnf == null) return "That is a disc image, but not of a PS2 game (it has no SYSTEM.CNF).";
        if (!cnf.contains(SERIAL)) {
            Matcher m = Pattern.compile("S[A-Z]{3}[_-]\\d{3}\\.?\\d{2}").matcher(cnf);
            final String which = m.find() ? m.group().replace('_', '-').replace(".", "") : "another game";
            return "That is " + which + ". This app plays only the US version of Final Fantasy X, SLUS-20312.";
        }
        if (size < discBytes)
            return "That image is cut short: " + gb(size) + " of the disc's " + gb(discBytes) + ". Make the image again.";
        return null;
    }
}
