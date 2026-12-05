package com.ps2native.ffx;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The app's launcher entry. When the disc image is in place (disc.iso in the app's files folder, where host/android_main.cpp
 * looks for it) it starts the game at once; otherwise it asks for the image: "Choose your disc image" opens Android's file
 * picker, the file is checked (an ISO 9660 image whose SYSTEM.CNF boots SLUS_203.12, the US version, and not cut short) and
 * copied into place, then the game starts. A PC with adb works too (the screen shows the command). The image is the player's
 * own; nothing of the game is in the app.
 */
public class SetupActivity extends Activity {
    private static final String TAG = "ps2setup";
    private static final int PICK = 1;
    static final String SERIAL = "SLUS_203.12";  // the US version: the only one the build's code is of
    private static final int SECTOR = 2048;
    private static final long MARGIN = 64L << 20;  // room to leave free beyond the image

    private static final int BG = Color.rgb(14, 14, 26), TEXT = Color.rgb(226, 226, 236), DIM = Color.rgb(150, 150, 172),
            BAD = Color.rgb(255, 128, 112), BTN_TOP = Color.rgb(96, 74, 178), BTN_BOTTOM = Color.rgb(58, 42, 120),
            RIM = Color.rgb(150, 132, 220);

    private TextView status, choose, start;
    private ProgressBar bar;
    private volatile boolean cancel;

    static File discFile(Activity a) {
        return new File(a.getExternalFilesDir(null), "disc.iso");
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (discFile(this).isFile()) {
            startGame();
            return;
        }
        buildScreen();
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
                + "made from your disc. Choose the image and it is copied into the app's folder (it can take a few minutes, and "
                + "needs about 4.6 GB free).", 16, TEXT);
        body.setPadding(0, dp(12), 0, dp(20));
        col.addView(body);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        choose = button("Choose your disc image");
        choose.setOnClickListener(v -> pick());
        buttons.addView(choose);
        start = button("Start the game");
        start.setVisibility(View.GONE);
        start.setOnClickListener(v -> startGame());
        buttons.addView(start);
        col.addView(buttons, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(RIM));
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(16));
        lp.topMargin = dp(20);
        col.addView(bar, lp);
        status = text("", 16, TEXT);
        status.setPadding(0, dp(12), 0, 0);
        col.addView(status);

        TextView pc = text("Or copy it there from a PC with adb:\nadb push disc.iso " + folder + "/disc.iso", 14, DIM);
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
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(i, PICK);
        } catch (android.content.ActivityNotFoundException e) {
            say("This device has no file picker; copy the image with adb instead (below).", true);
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
        new Thread(() -> copy(uri), "disc copy").start();
    }

    @Override
    protected void onDestroy() {
        cancel = true;  // a copy still going stops and removes its part file
        super.onDestroy();
    }

    // ------------------------------------------------------------------------------------------------ checking and copying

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

    private void copy(Uri uri) {
        final File disc = discFile(this), part = new File(disc.getPath() + ".part");
        String name = "the file";
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) name = c.getString(0);
        } catch (RuntimeException e) {
            Log.w(TAG, "no name for " + uri, e);
        }
        final String picked = name;
        try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r");
             FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
            final FileChannel src = in.getChannel();
            final long size = pfd.getStatSize() >= 0 ? pfd.getStatSize() : src.size();
            final String why = check(src, size);
            if (why != null) {
                fail(why);
                return;
            }
            if (part.exists() && !part.delete()) Log.w(TAG, "can't remove an old " + part);
            final long free = disc.getParentFile().getUsableSpace();
            if (free < size + MARGIN) {
                fail("There isn't room: the copy needs " + gb(size + MARGIN) + " free and there are " + gb(free) + ".");
                return;
            }
            runOnUiThread(() -> {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                bar.setProgress(0);
                bar.setVisibility(View.VISIBLE);
            });
            final long t0 = SystemClock.elapsedRealtime();
            long done = 0, shown = 0;
            final ByteBuffer buf = ByteBuffer.allocateDirect(4 << 20);
            try (FileOutputStream out = new FileOutputStream(part)) {
                final FileChannel dst = out.getChannel();
                while (done < size) {
                    if (cancel) throw new IOException("stopped");
                    buf.clear();
                    final int n = src.read(buf, done);
                    if (n < 0) break;
                    buf.flip();
                    while (buf.hasRemaining()) dst.write(buf);
                    done += n;
                    final long now = SystemClock.elapsedRealtime();
                    if (now - shown >= 250 || done >= size) {
                        shown = now;
                        final long d = done, secs = (now - t0) / 1000;
                        final long left = d > 0 && secs > 2 ? (size - d) * secs / d : -1;
                        runOnUiThread(() -> {
                            bar.setProgress((int) (d * 1000 / size));
                            say(String.format(Locale.US, "Copying %s: %.1f of %.1f GB (%d%%)%s", picked, d / 1e9, size / 1e9,
                                    d * 100 / size, left < 0 ? "" : left >= 90 ? ", about " + (left + 30) / 60 + " min left"
                                    : ", about " + Math.max(5, left) + " s left"), false);
                        });
                    }
                }
                out.getFD().sync();
            }
            if (done != size || part.length() != size) throw new IOException("only " + gb(part.length()) + " of " + gb(size) + " arrived");
            if (!part.renameTo(disc)) throw new IOException("can't rename " + part.getName() + " to disc.iso");
            Log.i(TAG, "copied " + size + " bytes in " + (SystemClock.elapsedRealtime() - t0) + " ms");
            runOnUiThread(() -> {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                bar.setProgress(1000);
                choose.setVisibility(View.GONE);
                start.setVisibility(View.VISIBLE);
                say("The disc image is in place. " + picked + " is still where you picked it from: delete it in the Files app "
                        + "to get " + gb(size) + " back.", false);
            });
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "copy failed", e);
            if (part.exists() && !part.delete()) Log.w(TAG, "can't remove " + part);
            if (!cancel) fail("The copy stopped: " + e.getMessage());
        }
    }

    private void fail(String why) {
        runOnUiThread(() -> {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            bar.setVisibility(View.GONE);
            choose.setEnabled(true);
            choose.setAlpha(1f);
            say(why, true);
        });
    }
}
