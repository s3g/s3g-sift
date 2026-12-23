package com.s3g.sift;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.function.IntConsumer;

/** SIFT's upper-display dialog surface, with a fixed header and action row around a resizable body. */
final class SiftPopup extends Dialog {
    static final int SURFACE = 0xff22281f, SELECTED = 0xff414b36;
    private final SiftActivity app;
    private final LinearLayout panel, footer;
    private final boolean upperEditor;

    SiftPopup(SiftActivity app, String title, String context) {
        this(app, title, context, false);
    }
    SiftPopup(SiftActivity app, String title, String context, boolean upperEditor) {
        super(app, upperEditor ? android.R.style.Theme_Material_NoActionBar_Fullscreen : 0);
        this.app = app;
        this.upperEditor = upperEditor;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        panel = upperEditor ? new LinearLayout(app) : new LinearLayout(app) {
            @Override protected void onMeasure(int width, int height) {
                int ceiling = Math.round(getResources().getDisplayMetrics().heightPixels * .91f);
                if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED)
                    ceiling = Math.min(ceiling, MeasureSpec.getSize(height));
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(ceiling, MeasureSpec.AT_MOST));
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setFocusableInTouchMode(true);
        if (upperEditor) panel.setBackgroundColor(SiftActivity.BG);
        else panel.setBackground(PopupInk.frame(app));
        int pad = dp(app, upperEditor ? 18 : 16);
        panel.setPadding(pad, dp(app, 10), pad, dp(app, 8));
        TextView heading = text(app, title.toUpperCase(Locale.ROOT), 16, SiftActivity.ACCENT);
        heading.setTypeface(app.medium);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setMinHeight(dp(app, 28));
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        if (upperEditor) {
            LinearLayout header = new LinearLayout(app);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.addView(heading, new LinearLayout.LayoutParams(0, -1, 4));
            Button back = command("Back", false, this::cancel);
            back.setBackground(PopupInk.parameterCard(app));
            header.addView(back, new LinearLayout.LayoutParams(0, -1, 1));
            panel.addView(header, new LinearLayout.LayoutParams(-1, dp(app, 46)));
        } else panel.addView(heading);
        if (context != null) {
            TextView sub = text(app, context, 13, SiftActivity.MUTED);
            sub.setMaxLines(2);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setPadding(0, 0, 0, dp(app, 6));
            panel.addView(sub);
        }
        panel.addView(rule());
        footer = new LinearLayout(app);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        footer.setPadding(0, dp(app, 6), 0, 0);
        panel.addView(footer, new LinearLayout.LayoutParams(-1, dp(app, 50)));
        setContentView(panel);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.36f);
        window.getDecorView().setSystemUiVisibility(app.getWindow().getDecorView().getSystemUiVisibility());
        if (upperEditor) {
            Window editorWindow = getWindow();
            View decor = editorWindow.getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                WindowManager.LayoutParams bounds = editorWindow.getAttributes();
                bounds.setFitInsetsTypes(0);
                editorWindow.setAttributes(bounds);
                editorWindow.setDecorFitsSystemWindows(false);
                int bottom = panel.getPaddingBottom();
                panel.setOnApplyWindowInsetsListener((view, insets) -> {
                    int keyboard = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                    view.setPadding(view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(), bottom + keyboard);
                    return insets;
                });
            }
        }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        setOnKeyListener((d, k, e) -> {
            if (k == KeyEvent.KEYCODE_BUTTON_B) {
                if (e.getAction() == KeyEvent.ACTION_UP)
                    cancel();
                return true;
            }
            if (k == KeyEvent.KEYCODE_BUTTON_A)
                return window.superDispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(),
                    e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER, e.getRepeatCount(), e.getMetaState(),
                    e.getDeviceId(), e.getScanCode(), e.getFlags(), e.getSource()));
            return false;
        });
    }
    private View rule() {
        View rule = new View(app);
        rule.setBackgroundColor(PopupInk.LINE);
        rule.setLayoutParams(new LinearLayout.LayoutParams(-1, PopupInk.hairline(app)));
        return rule;
    }
    @Override
    public void show() {
        super.show();
        if (upperEditor) {
            getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            return;
        }
        int display = app.getWindow().getDecorView().getWidth();
        if (display <= 0)
            display = app.getResources().getDisplayMetrics().widthPixels;
        getWindow().setLayout(
            Math.min(dp(app, 602), display - dp(app, 16)), WindowManager.LayoutParams.WRAP_CONTENT);
    }
    private void body(View view, int height) {
        int index = panel.indexOfChild(footer);
        panel.addView(view, index, new LinearLayout.LayoutParams(-1, height, 1));
        panel.addView(rule(), index + 1);
    }
    LinearLayout form() {
        LinearLayout form = new LinearLayout(app);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(0, dp(app, 8), 0, dp(app, 8));
        ScrollView scroll = new ScrollView(app);
        scroll.addView(form);
        body(scroll, upperEditor ? 0 : -2);
        return form;
    }
    void choices(String[] names, int initial, IntConsumer choose) {
        ListView list = new ListView(app);
        list.setContentDescription("Choices");
        list.setDivider(new ColorDrawable(PopupInk.LINE));
        list.setDividerHeight(PopupInk.hairline(app));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setDrawSelectorOnTop(false);
        boolean single = initial >= 0;
        if (single)
            list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        list.setAdapter(new ArrayAdapter<String>(app, android.R.layout.simple_list_item_1, names) {
            @Override
            public View getView(int pos, View reusable, ViewGroup parent) {
                CheckedTextView row =
                    reusable == null ? new CheckedTextView(app) : (CheckedTextView) reusable;
                row.setTypeface(app.mono);
                row.setTextSize(15);
                row.setTextColor(SiftActivity.TEXT);
                row.setText(getItem(pos));
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(app, 12), 0, dp(app, 10), 0);
                if (single) {
                    TypedValue mark = new TypedValue();
                    if (app.getTheme().resolveAttribute(android.R.attr.listChoiceIndicatorSingle, mark, true))
                        row.setCheckMarkDrawable(mark.resourceId);
                    row.setCheckMarkTintList(ColorStateList.valueOf(SiftActivity.ACCENT));
                }
                row.setBackground(PopupInk.row(app));
                row.setMinHeight(dp(app, 44));
                row.setChecked(single && list.isItemChecked(pos));
                return row;
            }
        });
        list.setOnItemClickListener((parent, view, pos, id) -> {
            if (!single)
                dismiss();
            choose.accept(pos);
        });
        if (single)
            list.setItemChecked(initial, true);
        body(list, -2);
    }
    private Button command(String label, boolean primary, Runnable click) {
        Button b = new Button(app);
        b.setIncludeFontPadding(false);
        b.setText(label);
        b.setContentDescription(label);
        b.setTextSize(14);
        b.setTypeface(app.medium);
        b.setTextColor(primary ? SiftActivity.ACCENT : SiftActivity.TEXT);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setSingleLine();
        b.setAllCaps(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setStateListAnimator(null);
        b.setBackgroundTintList(null);
        PopupInk.action(b, primary);
        b.setPadding(dp(app, 8), 0, dp(app, 8), 0);
        b.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
        b.setOnClickListener(v -> click.run());
        return b;
    }
    void action(String label, boolean primary, Runnable click) {
        Button b = command(label, primary, click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        if (footer.getChildCount() > 0)
            lp.leftMargin = dp(app, 5);
        footer.addView(b, lp);
    }
    void cancelAction() {
        action("Cancel", false, this::cancel);
    }
    static int dp(Context c, int n) {
        return Math.round(n * c.getResources().getDisplayMetrics().density);
    }
    static TextView text(SiftActivity app, String value, int sp, int color) {
        TextView t = new TextView(app);
        t.setIncludeFontPadding(false);
        t.setText(value);
        t.setTypeface(app.mono);
        t.setTextColor(color);
        t.setTextSize(sp);
        return t;
    }
    static EditText input(SiftActivity app, String name) {
        EditText field = new EditText(app);
        field.setContentDescription(name);
        field.setSingleLine(true);
        field.setTypeface(app.mono);
        field.setTextColor(SiftActivity.TEXT);
        field.setTextSize(16);
        field.setHintTextColor(SiftActivity.MUTED);
        field.setHighlightColor(0xff4b6657);
        field.setMinHeight(dp(app, 40));
        field.setBackgroundTintList(null);
        field.setBackground(PopupInk.field(app));
        field.setPadding(dp(app, 9), 0, dp(app, 9), 0);
        field.setSelectAllOnFocus(true);
        return field;
    }
    static void processorPicker(SiftActivity app, Spinner picker, String[] names) {
        picker.setPopupBackgroundDrawable(PopupInk.frame(app));
        picker.setBackground(PopupInk.field(app));
        picker.setPadding(0, 0, 0, 0);
        picker.setAdapter(new ArrayAdapter<String>(app, android.R.layout.simple_spinner_item, names) {
            @Override
            public View getView(int pos, View reuse, ViewGroup parent) {
                LinearLayout row = new LinearLayout(app);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(app, 12), 0, dp(app, 12), 0);
                row.setMinimumHeight(dp(app, 40));
                row.addView(
                    text(app, getItem(pos), 16, SiftActivity.TEXT), new LinearLayout.LayoutParams(0, -2, 1));
                TextView arrow = text(app, "▾", 16, SiftActivity.ACCENT);
                arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                row.addView(arrow);
                return row;
            }
            @Override
            public View getDropDownView(int pos, View reuse, ViewGroup parent) {
                TextView row =
                    reuse instanceof TextView ? (TextView) reuse : text(app, "", 15, SiftActivity.TEXT);
                row.setText(getItem(pos));
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinHeight(dp(app, 40));
                row.setPadding(dp(app, 12), 0, dp(app, 12), 0);
                row.setBackground(PopupInk.row(app));
                row.setActivated(pos == picker.getSelectedItemPosition());
                return row;
            }
        });
    }
}
