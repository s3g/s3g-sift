package com.s3g.sift;

import android.app.Dialog;
import android.media.MediaPlayer;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** The upper-screen library follows the select, audition, then open workflow of the Thor sound browsers. */
final class TakeBrowser {
    private final SiftActivity app;
    private final TakeLibrary library;
    final Dialog dialog;
    private final LinearLayout content;
    private final EditText query;
    private final TextView details;
    private final ListView list;
    private final Rows rows = new Rows();
    private static final class Row {
        final File take;
        final SiftFolder.Entry wav;
        Row(File take, SiftFolder.Entry wav) { this.take = take; this.wav = wav; }
        boolean shared() { return wav != null; }
    }
    private final ArrayList<Row> visible = new ArrayList<>(), entries = new ArrayList<>();
    private String scanError;
    private MediaPlayer sharedPlayer;
    private final String[] categories = {"All", "Sources", "Canvases", "Archived", "Folder WAVs"};
    private final Button[] filters = new Button[categories.length];
    private final Button preview, open, rename, archive;
    private int category;
    private Row selected;
    private Audition player;
    private SiftPopup editor;

    TakeBrowser(SiftActivity owner, TakeLibrary library) {
        app = owner;
        this.library = library;
        for (File f : library.all()) {
            Row r = new Row(f, null);
            entries.add(r);
            if (f.equals(app.take)) selected = r;
        }
        dialog = new Dialog(app);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        content = new LinearLayout(app);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(SiftActivity.BG);
        content.setPadding(dp(12), dp(5), dp(12), dp(5));
        content.setFocusableInTouchMode(true);
        LinearLayout header = row();
        TextView title = label("TAKE LIBRARY");
        title.setTypeface(app.medium);
        header.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        button(header, "Close", this::dismiss);
        query = new EditText(app);
        query.setTypeface(app.mono);
        query.setTextSize(15);
        query.setSingleLine(true);
        query.setTextColor(SiftActivity.TEXT);
        query.setHintTextColor(SiftActivity.MUTED);
        query.setHint("Search takes");
        query.setContentDescription("Search takes");
        content.addView(query, new LinearLayout.LayoutParams(-1, dp(40)));
        LinearLayout strip = row();
        for (int i = 0; i < filters.length; i++) {
            final int n = i;
            filters[i] = button(strip, categories[i], () -> {
                category = n;
                filter();
            });
        }
        list = new ListView(app);
        list.setContentDescription("Take list");
        list.setAdapter(rows);
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setOnItemClickListener((parent, view, at, id) -> {
            select(visible.get(at));
            rows.notifyDataSetChanged();
        });
        details = label("");
        details.setTextSize(12);
        content.addView(details, new LinearLayout.LayoutParams(-1, dp(25)));
        LinearLayout actions = row();
        preview = button(actions, "Audition", this::audition);
        open = button(actions, "Open", () -> {
            if (selected == null) return;
            Row row = selected;
            dismiss();
            if (row.shared()) app.openShared(row.wav);
            else app.openSavedTake(row.take);
        });
        rename = button(actions, "Rename", this::nameDialog);
        archive = button(actions, "Archive", () -> {
            if (selected == null)
                return;
            library.archive(selected.take, !library.archived(selected.take));
            filter();
        });
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                filter();
            }
            public void afterTextChanged(Editable s) {}
        });
        dialog.setContentView(content);
        dialog.setOnKeyListener((d, k, e) -> {
            if (k == KeyEvent.KEYCODE_BUTTON_B) {
                if (e.getAction() == KeyEvent.ACTION_UP)
                    dismiss();
                return true;
            }
            if (k == KeyEvent.KEYCODE_BUTTON_A)
                return dialog.getWindow().superDispatchKeyEvent(new KeyEvent(e.getDownTime(),
                    e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER, e.getRepeatCount()));
            return false;
        });
        dialog.setOnDismissListener(d -> {
            stop();
            if (editor != null)
                editor.dismiss();
            app.browserClosed();
        });
    }
    void show() {
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(SiftActivity.BG));
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        w.getDecorView().setSystemUiVisibility(app.getWindow().getDecorView().getSystemUiVisibility());
        dialog.show();
        w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        filter();
        content.requestFocus();
    }
    void dismiss() {
        dialog.dismiss();
    }
    void sharedFiles(List<SiftFolder.Entry> files) {
        entries.removeIf(Row::shared);
        for (SiftFolder.Entry wav : files) entries.add(new Row(null, wav));
        scanError = null;
        filter();
    }
    void scanFailed(String problem) {
        scanError = problem;
        filter();
    }
    private String title(Row row) {
        return row.shared() ? row.wav.path : library.name(row.take) + "  ·  " + TakeLibrary.kind(row.take);
    }
    private void filter() {
        String q = query.getText().toString().trim().toLowerCase(Locale.ROOT);
        visible.clear();
        for (Row row : entries) {
            if (row.shared()) {
                if (category != 0 && category != 4) continue;
            } else {
                if (category == 4 || library.archived(row.take) != (category == 3)) continue;
                boolean canvas = !Takes.canvasKind(row.take).isEmpty();
                if ((category == 1 && canvas) || (category == 2 && !canvas)) continue;
            }
            if (title(row).toLowerCase(Locale.ROOT).contains(q)) visible.add(row);
        }
        for (int i = 0; i < filters.length; i++) {
            filters[i].setSelected(category == i);
            filters[i].setTextColor(category == i ? SiftActivity.ACCENT : SiftActivity.MUTED);
        }
        select(visible.contains(selected) ? selected : visible.isEmpty() ? null : visible.get(0));
        rows.notifyDataSetChanged();
        if (selected != null)
            list.setSelection(visible.indexOf(selected));
    }
    private void select(Row f) {
        if (!Objects.equals(selected, f))
            stop();
        selected = f;
        boolean has = f != null;
        open.setEnabled(has && (f.shared() || !library.archived(f.take)));
        preview.setEnabled(has);
        rename.setEnabled(has && !f.shared());
        archive.setEnabled(has && !f.shared());
        caption(archive, category == 3 ? "Restore" : "Archive");
        if (!has) {
            details.setText(category == 4 && scanError != null ? scanError
                : category == 4 && !app.folderLinked() ? "Setup → Library folder to link Documents/s3g SIFT"
                : "No matching takes");
            return;
        }
        if (f.shared()) {
            details.setText(f.wav.path);
            return;
        }
        try (Wave.Reader wav = new Wave.Reader(audio(f.take))) {
            details.setText(String.format(Locale.US, "%d / %d   ·   %s   ·   %.1f s   ·   %s",
                visible.indexOf(f) + 1, visible.size(), TakeLibrary.kind(f.take), wav.count / (double) Wave.RATE,
                wav.channels == 2 ? "Stereo" : "Mono"));
        } catch (IOException e) {
            details.setText("Audio unavailable");
            preview.setEnabled(false);
            open.setEnabled(false);
        }
    }
    private static File audio(File f) {
        return new File(TakeEditor.active(f), "take.wav");
    }
    private void audition() {
        if (player != null || sharedPlayer != null) {
            stop();
            return;
        }
        if (selected == null)
            return;
        try {
            if (selected.shared()) {
                MediaPlayer media = new MediaPlayer();
                sharedPlayer = media;
                media.setOnPreparedListener(p -> { if (sharedPlayer == p) p.start(); });
                media.setOnCompletionListener(p -> { if (sharedPlayer == p) stop(); });
                media.setOnErrorListener((p, what, extra) -> {
                    if (sharedPlayer == p) { stop(); app.notice("Could not audition WAV"); }
                    return true;
                });
                media.setDataSource(app, selected.wav.uri);
                caption(preview, "Stop");
                media.prepareAsync();
                return;
            }
            File wav = audio(selected.take);
            player = new Audition(
                wav, 0, Wave.samples(wav), null, Spectrum.N, 1, (done, error) -> app.runOnUiThread(() -> {
                    if (player != done)
                        return;
                    player = null;
                    caption(preview, "Audition");
                    if (error != null)
                        app.notice(error);
                }));
            caption(preview, "Stop");
            player.start();
        } catch (IOException | RuntimeException e) {
            stop();
            app.notice(e.getMessage());
        }
    }
    private void stop() {
        if (sharedPlayer != null) {
            MediaPlayer media = sharedPlayer;
            sharedPlayer = null;
            media.release();
            caption(preview, "Audition");
        }
        if (player != null) {
            player.halt();
            player = null;
            caption(preview, "Audition");
        }
    }
    private void nameDialog() {
        if (selected == null)
            return;
        final File target = selected.take;
        SiftPopup dialog = new SiftPopup(app, "Rename take", null);
        EditText name = SiftPopup.input(app, "Take name");
        dialog.form().addView(name);
        name.setText(library.name(target));
        name.selectAll();
        name.setFilters(new InputFilter[] {new InputFilter.LengthFilter(80)});
        editor = dialog;
        dialog.setOnDismissListener(d -> {
            if (editor == dialog)
                editor = null;
        });
        dialog.cancelAction();
        dialog.action("Save", true, () -> {
            String value = name.getText().toString().trim();
            if (value.isEmpty()) {
                name.setError("Enter a name");
                return;
            }
            library.rename(target, value);
            dialog.dismiss();
            filter();
        });
        dialog.show();
    }
    private int dp(int n) {
        return Math.round(app.getResources().getDisplayMetrics().density * n);
    }
    private TextView label(String s) {
        TextView t = new TextView(app);
        t.setText(s);
        t.setTextColor(SiftActivity.TEXT);
        t.setTypeface(app.mono);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }
    private LinearLayout row() {
        LinearLayout r = new LinearLayout(app);
        content.addView(r, new LinearLayout.LayoutParams(-1, dp(40)));
        return r;
    }
    private static void caption(Button b, String name) {
        b.setText(name);
        b.setContentDescription(name);
    }
    private Button button(LinearLayout row, String name, Runnable action) {
        Button b = new Button(app, null, android.R.attr.borderlessButtonStyle);
        caption(b, name);
        b.setTypeface(app.medium);
        b.setSingleLine(true);
        b.setAllCaps(true);
        b.setIncludeFontPadding(false);
        b.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        b.setPadding(0, 0, 0, 0);
        b.setTextSize(14);
        b.setTextColor(
            new ColorStateList(new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {0xff777d71, SiftActivity.TEXT}));
        b.setOnClickListener(v -> action.run());
        row.addView(b, new LinearLayout.LayoutParams(0, -1, 1));
        return b;
    }
    private final class Rows extends BaseAdapter {
        public int getCount() {
            return visible.size();
        }
        public Row getItem(int i) {
            return visible.get(i);
        }
        public long getItemId(int i) {
            return i;
        }
        public View getView(int i, View reuse, ViewGroup parent) {
            TextView t = reuse instanceof TextView ? (TextView) reuse : label("");
            Row f = getItem(i);
            t.setText(title(f));
            t.setTextSize(15);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(dp(9), 0, dp(9), 0);
            t.setMinHeight(dp(37));
            boolean chosen = f.equals(selected);
            t.setBackgroundColor(chosen ? SiftPopup.SELECTED : SiftPopup.SURFACE);
            t.setTextColor(chosen ? SiftActivity.ACCENT : SiftActivity.TEXT);
            return t;
        }
    }
}
