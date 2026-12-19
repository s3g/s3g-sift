package com.s3g.sift;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.io.File;

/** A/B starts at the same position on each press, including after parameter changes. */
final class StereoDialog {
    private final SiftActivity app;
    private final File revision;
    private final SharedPreferences prefs;
    private final SiftPopup popup;
    private final int from, to, at, rate;
    private final SpectralRegion region;
    private final TextView description;
    private final EditDialogs.Range width, reference, upper, period;
    private final LinearLayout pans;
    private final CheckBox mirror;
    private final EditText[] pan = new EditText[3];
    private final int[] refs = new int[StereoField.Recipe.values().length];
    private StereoField.Recipe recipe;

    StereoDialog(SiftActivity app) {
        this.app = app;
        app.stopAudio();
        revision = app.working;
        prefs = app.getPreferences(Context.MODE_PRIVATE);
        boolean selected = app.end > app.start;
        from = selected ? app.start : 0;
        to = selected ? app.end : app.frames;
        region = selected ? app.selection : null;
        rate = app.captureRate;
        int cursor = app.playFrame();
        at = cursor >= from && cursor < to ? cursor : from;
        String scope = !selected ? "Whole take" : region == null ? "Time selection" : "Spectral selection";
        popup = new SiftPopup(app, "Stereo field", scope + "  ·  " +
            (app.channels == 1 ? "Mono → stereo" : "Linked stereo") +
            (rate == Wave.RATE ? "" : "  ·  Original acoustic Hz"));
        LinearLayout form = popup.form();
        Spinner picker = new Spinner(app, Spinner.MODE_DROPDOWN);
        picker.setContentDescription("Stereo recipe");
        StereoField.Recipe[] recipes = StereoField.Recipe.values();
        String[] labels = new String[recipes.length];
        for (int i = 0; i < recipes.length; i++) {
            labels[i] = recipes[i].label;
            int initial = recipes[i] == StereoField.Recipe.CUSTOM ? 350
                : recipes[i] == StereoField.Recipe.HARMONICS ? 250 : 1000;
            refs[i] = frequency("stereoRef" + recipes[i].name(), initial);
        }
        SiftPopup.processorPicker(app, picker, labels);
        form.addView(picker);
        description = SiftPopup.text(app, "", 13, SiftActivity.MUTED);
        form.addView(description);
        width = row(form, "Width (%)", 0, 100, prefs.getInt("stereoWidth", 65));
        reference = new EditDialogs.Range(app);
        form.addView(reference);
        upper = row(form, "High crossover (Hz)", 2, rate / 2, frequency("stereoUpper", 3500));
        period = row(form, "Cycle (ms)", 100, 30000, prefs.getInt("stereoCycle", 4000));
        pans = new LinearLayout(app);
        form.addView(pans);
        String[] band = {"Low pan", "Mid pan", "High pan"};
        for (int i = 0; i < pan.length; i++) {
            LinearLayout column = new LinearLayout(app);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setPadding(0, 0, SiftPopup.dp(app, 5), 0);
            pans.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
            column.addView(SiftPopup.text(app, band[i], 13, SiftActivity.ACCENT));
            pan[i] = SiftPopup.input(app, band[i]);
            pan[i].setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
            pan[i].setText(Integer.toString(prefs.getInt("stereoPan" + i, (i - 1) * 100)));
            column.addView(pan[i]);
        }
        mirror = new CheckBox(app);
        mirror.setText("Mirror left / right");
        mirror.setChecked(prefs.getBoolean("stereoMirror", false));
        mirror.setTextColor(SiftActivity.TEXT);
        mirror.setTypeface(app.mono);
        mirror.setButtonTintList(ColorStateList.valueOf(SiftActivity.ACCENT));
        form.addView(mirror);
        int initial = Math.max(0, Math.min(recipes.length - 1, prefs.getInt("stereoRecipe", 0)));
        picker.setSelection(initial);
        select(recipes[initial]);
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int index, long id) {
                select(recipes[index]);
            }
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        popup.cancelAction();
        popup.action("Original", false, () -> { if (current()) app.previewStereo(at, to, null); });
        popup.action("Preview", false, () -> act(false));
        popup.action("Stop", false, app::stopAudio);
        popup.action("Apply", true, () -> act(true));
    }

    private int frequency(String key, int initial) {
        return Math.max(1, Math.min(rate / 2, prefs.getInt(key, initial)));
    }
    private EditDialogs.Range row(LinearLayout form, String name, int min, int max, int value) {
        EditDialogs.Range row = new EditDialogs.Range(app);
        row.configure(name, min, max, value);
        form.addView(row);
        return row;
    }
    private void select(StereoField.Recipe next) {
        if (recipe == next) return;
        if (recipe != null) {
            Integer last = reference.value(false);
            if (last != null) refs[recipe.ordinal()] = last;
        }
        recipe = next;
        boolean custom = next == StereoField.Recipe.CUSTOM;
        String name = custom ? "Low crossover (Hz)" : next == StereoField.Recipe.TILT ? "Pivot (Hz)"
            : next == StereoField.Recipe.HARMONICS ? "Fundamental (Hz)" : "Reference (Hz)";
        reference.configure(name, 1, rate / 2, refs[next.ordinal()]);
        description.setText(next.description);
        upper.setVisibility(custom ? View.VISIBLE : View.GONE);
        pans.setVisibility(custom ? View.VISIBLE : View.GONE);
        period.setVisibility(next == StereoField.Recipe.ORBIT ? View.VISIBLE : View.GONE);
    }
    private boolean current() {
        if (app.ready() && revision.equals(app.working) && app.selectedLayer == 0) return true;
        popup.dismiss();
        app.notice("Working take changed");
        return false;
    }
    private void act(boolean apply) {
        if (!current()) return;
        boolean custom = recipe == StereoField.Recipe.CUSTOM;
        Integer w = width.value(true), ref = reference.value(true);
        if (w == null || ref == null) return;
        Integer top = custom ? upper.value(true) : Integer.valueOf(3500);
        Integer ms = recipe == StereoField.Recipe.ORBIT ? period.value(true) : Integer.valueOf(4000);
        if (top == null || ms == null) return;
        int[] balances = {-100, 0, 100};
        if (custom) {
            if (top <= ref) {
                upper.field.setError("Enter a frequency above the low crossover");
                upper.field.requestFocus();
                return;
            }
            for (int i = 0; i < pan.length; i++) {
                try {
                    int n = Integer.parseInt(pan[i].getText().toString().trim());
                    if (n < -100 || n > 100) throw new NumberFormatException();
                    balances[i] = n;
                } catch (NumberFormatException e) {
                    pan[i].setError("Enter −100 to 100");
                    pan[i].requestFocus();
                    return;
                }
            }
        }
        StereoField field = new StereoField(recipe, from, to, region, app.fftSize(), rate, w,
            mirror.isChecked(), ref, top, balances[0], balances[1], balances[2], ms);
        if (!apply) {
            app.previewStereo(at, to, field);
            return;
        }
        SharedPreferences.Editor settings = prefs.edit().putInt("stereoRecipe", recipe.ordinal())
            .putInt("stereoWidth", w).putBoolean("stereoMirror", field.mirror)
            .putInt("stereoRef" + recipe.name(), ref);
        if (custom) {
            settings.putInt("stereoUpper", top);
            for (int i = 0; i < pan.length; i++) settings.putInt("stereoPan" + i, balances[i]);
        }
        if (recipe == StereoField.Recipe.ORBIT) settings.putInt("stereoCycle", ms);
        settings.apply();
        popup.dismiss();
        app.applyStereo(field);
    }
    void show() {
        app.showEditorDialog(popup, app::stopAudio);
    }
}
