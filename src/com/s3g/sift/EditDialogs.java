package com.s3g.sift;

import android.content.res.ColorStateList;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Working-copy controls on the upper display. Each ranged parameter supports touch and exact entry. */
final class EditDialogs {
    private static final class Range extends LinearLayout {
        final TextView label;
        final SeekBar slider;
        final EditText field;
        int min, max;
        Range(SiftActivity app) {
            super(app);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(SiftPopup.dp(app, 49));
            label = new TextView(app);
            label.setTextSize(14);
            label.setTypeface(app.medium);
            label.setTextColor(SiftActivity.ACCENT);
            addView(label, new LayoutParams(0, -2, 1.25f));
            slider = new SeekBar(app);
            slider.setThumbTintList(ColorStateList.valueOf(SiftActivity.ACCENT));
            slider.setProgressTintList(ColorStateList.valueOf(SiftActivity.ACCENT));
            slider.setProgressBackgroundTintList(ColorStateList.valueOf(SiftPopup.SELECTED));
            slider.setBackground(SiftPopup.face(app, SiftActivity.BG));
            slider.setPadding(SiftPopup.dp(app, 11), 0, SiftPopup.dp(app, 11), 0);
            addView(slider, new LayoutParams(0, SiftPopup.dp(app, 40), 1.8f));
            field = SiftPopup.input(app, "");
            field.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            field.setInputType(
                android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
            field.setTypeface(app.mono);
            LayoutParams cell = new LayoutParams(0, -2, .8f);
            cell.leftMargin = SiftPopup.dp(app, 7);
            addView(field, cell);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar s) {}
                public void onStopTrackingTouch(SeekBar s) {}
                public void onProgressChanged(SeekBar s, int progress, boolean user) {
                    if (user) {
                        field.setText(Integer.toString(min + progress));
                        field.setSelection(field.length());
                    }
                }
            });
            field.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence t, int start, int count, int after) {}
                public void onTextChanged(CharSequence t, int start, int before, int count) {
                    Integer v = value(false);
                    if (v != null) {
                        slider.setProgress(v - min);
                        field.setError(null);
                    }
                }
                public void afterTextChanged(Editable t) {}
            });
        }
        void configure(String name, int min, int max, int value) {
            this.min = min;
            this.max = max;
            label.setText(name);
            field.setContentDescription(name);
            slider.setContentDescription(name + " slider");
            slider.setMax(max - min);
            field.setError(null);
            field.setText(Integer.toString(value));
            slider.setProgress(value - min);
        }
        Integer value(boolean report) {
            try {
                int v = Integer.parseInt(field.getText().toString().trim());
                if (v >= min && v <= max)
                    return v;
            } catch (NumberFormatException ignored) {
            }
            if (report) {
                field.setError("Enter " + min + " to " + max);
                field.requestFocus();
            }
            return null;
        }
    }
    static void number(SiftActivity app, String name, int min, int max, int value, IntConsumer applied) {
        SiftPopup popup = new SiftPopup(app, "Parameter", null);
        Range row = new Range(app);
        popup.form().addView(row);
        row.configure(name, min, max, value);
        popup.cancelAction();
        popup.action("Apply", true, () -> {
            Integer n = row.value(true);
            if (n == null)
                return;
            popup.dismiss();
            applied.accept(n);
        });
        app.showEditorDialog(popup);
    }
    static void process(SiftActivity app) {
        java.io.File revision = app.working;
        String context = String.format(Locale.US, "%s  ·  %s  ·  %.2f s", Controls.LAYERS[app.selectedLayer],
            app.end > app.start ? (app.selection == null ? "Time selection" : "Spectral selection")
                                : "Whole take",
            (app.end > app.start ? app.end - app.start : app.frames) / (double) Wave.RATE);
        SiftPopup popup = new SiftPopup(app, "Process", context);
        LinearLayout box = popup.form();
        Spinner picker = new Spinner(app, Spinner.MODE_DROPDOWN);
        picker.setContentDescription("Processor");
        Transforms.Effect[] effects = Transforms.Effect.values();
        String[] labels = new String[effects.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = effects[i].label;
        SiftPopup.processorPicker(app, picker, labels);
        box.addView(picker);
        Range setting = new Range(app), tail = new Range(app);
        box.addView(setting);
        box.addView(tail);
        tail.configure("Tail (ms)", 0, 30000, app.tailMs);
        CheckBox ir = new CheckBox(app);
        ir.setText("Use clipboard impulse");
        ir.setTypeface(app.mono);
        ir.setTextColor(
            new ColorStateList(new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {SiftActivity.MUTED, SiftActivity.TEXT}));
        ir.setButtonTintList(ColorStateList.valueOf(SiftActivity.ACCENT));
        ir.setContentDescription("Use clipboard impulse");
        ir.setEnabled(app.clipboard != null);
        ir.setChecked(app.clipboardIR && app.clipboard != null);
        box.addView(ir);
        int[] values = app.processValues.clone();
        int[] displayed = {-1};
        IntConsumer select = index -> {
            if (displayed[0] == index)
                return;
            if (displayed[0] >= 0) {
                Integer last = setting.value(false);
                if (last != null)
                    values[displayed[0]] = last;
            }
            displayed[0] = index;
            Transforms.Effect e = effects[index];
            setting.configure(e.parameter, e.min, e.max, values[index]);
            tail.setVisibility(e == Transforms.Effect.ACCUMULATE ? View.VISIBLE : View.GONE);
            ir.setVisibility(e == Transforms.Effect.CONVOLVE ? View.VISIBLE : View.GONE);
        };
        picker.setSelection(app.effect.ordinal());
        select.accept(app.effect.ordinal());
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> a, View v, int n, long id) {
                select.accept(n);
            }
            public void onNothingSelected(AdapterView<?> a) {}
        });
        popup.cancelAction();
        popup.action("Apply to take", true, () -> {
            if (!app.ready() || !revision.equals(app.working)) {
                popup.dismiss();
                app.notice("Working take changed");
                return;
            }
            Integer number = setting.value(true);
            if (number == null)
                return;
            Transforms.Effect e = effects[picker.getSelectedItemPosition()];
            if (e == Transforms.Effect.ACCUMULATE) {
                Integer ms = tail.value(true);
                if (ms == null)
                    return;
                app.tailMs = ms;
            }
            if (e == Transforms.Effect.CONVOLVE)
                app.clipboardIR = ir.isChecked();
            app.effect = e;
            app.processValues[e.ordinal()] = number;
            popup.dismiss();
            app.renderAudio(e, null, null);
        });
        app.showEditorDialog(popup);
    }
    static void save(SiftActivity app) {
        if (!app.ready())
            return;
        SiftPopup save = new SiftPopup(app, "Save work", app.library.name(app.take));
        boolean[] keep = {true};
        save.choices(new String[] {"Keep undo and redo history", "Remove intermediate edit files"}, 0,
            i -> keep[0] = i == 0);
        save.action("Revert…", false, () -> {
            save.dismiss();
            SiftPopup revert = new SiftPopup(app, "Revert working audio", app.library.name(app.take));
            revert.choices(new String[] {"Last saved audio", "Original recording"}, -1,
                i
                -> app.historyAction(
                    i == 0 ? SiftActivity.HistoryAction.SAVED : SiftActivity.HistoryAction.ORIGINAL));
            revert.cancelAction();
            app.showEditorDialog(revert);
        });
        save.cancelAction();
        save.action("Save", true, () -> {
            save.dismiss();
            app.historyAction(
                keep[0] ? SiftActivity.HistoryAction.SAVE_KEEP : SiftActivity.HistoryAction.SAVE_CLEAN);
        });
        app.showEditorDialog(save);
    }
}
