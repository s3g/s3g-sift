package com.s3g.sift;

import android.content.res.ColorStateList;
import android.graphics.drawable.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Working-copy controls on the upper display. Each ranged parameter supports touch and exact entry. */
final class EditDialogs {
    static final class Range extends LinearLayout {
        final TextView label;
        final SeekBar slider;
        final EditText field;
        private final TextView suffix;
        int min, max;
        // Draw the rail inside the original 40 dp touch target.
        private static void styleRail(SeekBar slider) {
            android.content.Context c = slider.getContext();
            LayerDrawable track = new LayerDrawable(new Drawable[]{new ColorDrawable(PopupInk.LINE),
                    new ClipDrawable(new ColorDrawable(SiftActivity.ACCENT), Gravity.START, ClipDrawable.HORIZONTAL)});
            track.setId(0, android.R.id.background);
            track.setId(1, android.R.id.progress);
            for (int layer = 0; layer < 2; layer++) {
                track.setLayerGravity(layer, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
                track.setLayerHeight(layer, SiftPopup.dp(c, 2));
            }
            slider.setProgressTintList(null);
            slider.setProgressBackgroundTintList(null);
            slider.setProgressDrawable(track);
            GradientDrawable marker = new GradientDrawable();
            marker.setColor(SiftActivity.ACCENT);
            marker.setSize(SiftPopup.dp(c, 4), SiftPopup.dp(c, 19));
            slider.setThumbTintList(null);
            slider.setThumb(marker);
            slider.setSplitTrack(false);
            slider.setBackground(null);
        }

        Range(SiftActivity app) {
            super(app);
            suffix = SiftPopup.text(app, "", 16, SiftActivity.TEXT);
            label = new TextView(app);
            label.setTypeface(app.mono);
            label.setTextColor(SiftActivity.MUTED);
            slider = new SeekBar(app);
            styleRail(slider);
            field = SiftPopup.input(app, "");
            field.setInputType(
                android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
            field.setTypeface(app.mono);
            layoutCard(app);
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

        private void layoutCard(SiftActivity app) {
            setOrientation(VERTICAL);
            setAddStatesFromChildren(true);
            setBackground(PopupInk.parameterCard(app));
            int inset = SiftPopup.dp(app, 9);
            setPadding(inset, SiftPopup.dp(app, 7), inset, 0);
            label.setTextSize(11);
            label.setIncludeFontPadding(false);
            addView(label, new LayoutParams(-1, -2));

            LinearLayout readout = new LinearLayout(app);
            readout.setAddStatesFromChildren(true);
            readout.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            field.setBackground(null);
            field.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            field.setIncludeFontPadding(false);
            field.setPadding(0, 0, 0, 0);
            field.setMinWidth(0);
            readout.addView(field, new LayoutParams(-2, -2));
            suffix.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams suffixBox = new LayoutParams(-2, -2);
            suffixBox.setMarginStart(SiftPopup.dp(app, 4));
            readout.addView(suffix, suffixBox);
            readout.setOnClickListener(v -> {
                field.requestFocusFromTouch();
                app.getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            });
            readout.setFocusable(false);
            readout.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(readout, new LayoutParams(-1, -2));

            int railInset = SiftPopup.dp(app, 3);
            slider.setPadding(railInset, 0, railInset, 0);
            addView(slider, new LayoutParams(-1, SiftPopup.dp(app, 40)));
        }

        void configure(String name, int min, int max, int value) {
            this.min = min;
            this.max = max;
            int units = name.endsWith(")") ? name.lastIndexOf(" (") : -1;
            String caption = units < 0 ? name : name.substring(0, units);
            label.setText(caption.toUpperCase(Locale.ROOT));
            suffix.setText(units < 0 ? "" : name.substring(units + 2, name.length() - 1));
            suffix.setVisibility(units < 0 ? GONE : VISIBLE);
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
    static LinearLayout cardRow(LinearLayout form, Range... cards) {
        LinearLayout row = new LinearLayout(form.getContext());
        row.setBaselineAligned(false);
        for (Range card : cards) {
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
            if (row.getChildCount() > 0) cell.setMarginStart(SiftPopup.dp(form.getContext(), 5));
            row.addView(card, cell);
        }
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        if (form.getChildCount() > 0) place.topMargin = SiftPopup.dp(form.getContext(), 5);
        form.addView(row, place);
        return row;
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
    static void fades(SiftActivity app) {
        TimeEdges edges = app.edges;
        if (edges == null || !app.ready()) return;
        app.showEditorDialog(fadeDialog(app, edges));
    }

    static SiftPopup fadeDialog(SiftActivity app, TimeEdges edges) {
        int perMs = Wave.RATE / 1000;
        int span = edges.to - edges.from;
        int maxMs = (span + perMs - 1) / perMs;
        int inMs = (edges.inLength() + perMs - 1) / perMs;
        int outMs = (edges.outLength() + perMs - 1) / perMs;
        SiftPopup popup = new SiftPopup(app, "Fades", "Preview the envelope with Play in Trim/Fade.");
        LinearLayout form = popup.form();
        Range in = new Range(app), out = new Range(app);
        cardRow(form, in, out);
        in.configure("Fade in (ms)", 0, maxMs, inMs);
        out.configure("Fade out (ms)", 0, maxMs, outMs);
        popup.cancelAction();
        popup.action("Set fades", true, () -> {
            Integer head = in.value(true);
            if (head == null) return;
            Integer tail = out.value(true);
            if (tail == null) return;
            if (app.edges == edges && app.ready() && (head != inMs || tail != outMs)) {
                // Keep the sample-accurate handle position of an untouched endpoint.
                if (head != inMs) edges.fadeIn = Math.min(span, head * perMs);
                if (tail != outMs) edges.fadeOut = Math.min(span, tail * perMs);
                app.edgeRange(edges.from, edges.to);
            }
            popup.dismiss();
        });
        return popup;
    }
    static void process(SiftActivity app) {
        process(app, app.effect);
    }
    static void process(SiftActivity app, Transforms.Effect initialEffect) {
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
        cardRow(box, setting, tail);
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
        picker.setSelection(initialEffect.ordinal());
        select.accept(initialEffect.ordinal());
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
