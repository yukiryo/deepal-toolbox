package dev.deepal.apk.dpi.v1;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** Resource-independent native implementation of Material 3 dialog and control tokens. */
final class MaterialDpiDialog extends Dialog {
    interface OnApply { void apply(Dialog dialog, DpiSettings value); }

    private final Activity owner;
    private final Context ui;
    private final Palette colors;
    private final OnApply onApply;
    private final EditText input;
    private final TextView fieldLabel;
    private final TextView supporting;
    private final View indicator;
    private final SeekBar pageScale;
    private final TextView scaleValue;
    private final TextView[] choices = new TextView[4];
    private final int[] values = { 240, 320, 480, 0 };
    private boolean invalid;

    MaterialDpiDialog(Activity owner, Context ui, DpiSettings selected, OnApply onApply) {
        super(ui);
        this.owner = owner;
        this.ui = ui;
        this.colors = new Palette(ui);
        this.onApply = onApply;
        setOwnerActivity(owner);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setTitle("应用 DPI");
        setCanceledOnTouchOutside(true);

        BoundedColumn card = new BoundedColumn(ui, owner);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(ui, 24), dp(ui, 24), dp(ui, 24), dp(ui, 24));
        card.setBackground(shape(colors.surface, dp(ui, 28)));
        card.setElevation(dp(ui, 6));
        card.setClipToOutline(true);

        TextView title = text("应用 DPI", 24, colors.onSurface, false);
        card.addView(title, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(ui);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(ui);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollParams = spaced(-1, -2, 16);
        scrollParams.weight = 1;
        card.addView(scroll, scrollParams);
        TextView description = text("调整此应用的显示密度与页面大小", 14, colors.onSurfaceVariant, false);
        body.addView(description, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout scaleHeading = new LinearLayout(ui);
        scaleHeading.setGravity(Gravity.CENTER_VERTICAL);
        TextView scaleLabel = text("整体页面缩放", 14, colors.onSurface, true);
        scaleHeading.addView(scaleLabel, new LinearLayout.LayoutParams(0, -2, 1));
        scaleValue = text(selected.scalePercent + "%", 14, colors.primary, true);
        scaleHeading.addView(scaleValue, new LinearLayout.LayoutParams(-2, -2));
        body.addView(scaleHeading, spaced(-1, -2, 24));

        pageScale = new SeekBar(ui);
        pageScale.setId(View.generateViewId());
        scaleLabel.setLabelFor(pageScale.getId());
        pageScale.setMax(100);
        pageScale.setKeyProgressIncrement(1);
        pageScale.setProgress(selected.scalePercent - 100);
        pageScale.setMinHeight(dp(ui, 48));
        pageScale.setPadding(dp(ui, 16), 0, dp(ui, 16), 0);
        pageScale.setSplitTrack(false);
        pageScale.setThumbTintList(ColorStateList.valueOf(colors.primary));
        pageScale.setProgressTintList(ColorStateList.valueOf(colors.primary));
        pageScale.setProgressBackgroundTintList(ColorStateList.valueOf(colors.secondaryContainer));
        pageScale.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                        AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 100, 200, 100 + pageScale.getProgress()));
            }
            @Override public boolean performAccessibilityAction(View host, int action, Bundle arguments) {
                if (!host.isEnabled()) return false;
                int progress = pageScale.getProgress();
                int wanted;
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) wanted = progress + 1;
                else if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) wanted = progress - 1;
                else if (Build.VERSION.SDK_INT >= 24 && action ==
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId()) {
                    if (arguments == null) return false;
                    float percent = arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN);
                    if (Float.isNaN(percent) || percent < 100 || percent > 200) return false;
                    wanted = Math.round(percent) - 100;
                } else return super.performAccessibilityAction(host, action, arguments);
                if (wanted < 0 || wanted > 100 || wanted == progress) return false;
                pageScale.setProgress(wanted);
                host.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
                return true;
            }
        });
        pageScale.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                updateScale();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        body.addView(pageScale, new LinearLayout.LayoutParams(-1, dp(ui, 48)));
        LinearLayout scaleRange = new LinearLayout(ui);
        scaleRange.addView(text("100%", 12, colors.onSurfaceVariant, false), new LinearLayout.LayoutParams(0, -2, 1));
        scaleRange.addView(text("200%", 12, colors.onSurfaceVariant, false), new LinearLayout.LayoutParams(-2, -2));
        body.addView(scaleRange, new LinearLayout.LayoutParams(-1, -2));
        body.addView(text("按当前 DPI 放大文字、按钮和布局", 12, colors.onSurfaceVariant, false), spaced(-1, -2, 4));
        updateScale();

        FrameLayout field = new FrameLayout(ui);
        GradientDrawable fieldBackground = shape(colors.field, 0);
        float corner = dp(ui, 4);
        fieldBackground.setCornerRadii(new float[] { corner, corner, corner, corner, 0, 0, 0, 0 });
        field.setBackground(fieldBackground);
        body.addView(field, spaced(-1, dp(ui, 56), 24));

        fieldLabel = text("显示密度", 12, colors.onSurfaceVariant, false);
        FrameLayout.LayoutParams labelParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        labelParams.leftMargin = dp(ui, 16);
        labelParams.topMargin = dp(ui, 7);
        field.addView(fieldLabel, labelParams);

        input = new EditText(ui);
        input.setId(View.generateViewId());
        fieldLabel.setLabelFor(input.getId());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setFilters(new InputFilter[] { new InputFilter.LengthFilter(4) });
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        input.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        input.setIncludeFontPadding(false);
        input.setTextColor(colors.onSurface);
        input.setHighlightColor(alpha(colors.primary, 64));
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = shape(colors.primary, 0);
            cursor.setSize(dp(ui, 2), dp(ui, 24));
            input.setTextCursorDrawable(cursor);
        }
        input.setBackground(null);
        int labelSpace = dp(ui, 12) + fieldLabel.getLineHeight();
        android.graphics.Paint.FontMetrics valueMetrics = input.getPaint().getFontMetrics();
        int valueSpace = (int) Math.ceil(valueMetrics.descent - valueMetrics.ascent);
        int fieldHeight = Math.max(dp(ui, 56), labelSpace + valueSpace + dp(ui, 8));
        field.getLayoutParams().height = fieldHeight;
        input.setPadding(dp(ui, 16), labelSpace, dp(ui, 64), dp(ui, 8));
        input.setGravity(Gravity.BOTTOM | Gravity.LEFT);
        input.setSelectAllOnFocus(true);
        input.setContentDescription("DPI 数值");
        input.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setContentInvalid(invalid);
                if (invalid) info.setError("请输入 80–1280，或填 0 跟随系统");
            }
        });
        input.setText(Integer.toString(selected.dpi));
        FrameLayout.LayoutParams inputParams = new FrameLayout.LayoutParams(-1, -1);
        field.addView(input, inputParams);
        TextView suffix = text("DPI", 16, colors.onSurfaceVariant, false);
        FrameLayout.LayoutParams suffixParams = new FrameLayout.LayoutParams(-2, -1, Gravity.BOTTOM | Gravity.RIGHT);
        suffixParams.rightMargin = dp(ui, 16);
        suffix.setPadding(0, 0, 0, dp(ui, 8));
        suffix.setGravity(Gravity.BOTTOM);
        field.addView(suffix, suffixParams);
        indicator = new View(ui);
        field.addView(indicator, new FrameLayout.LayoutParams(-1, dp(ui, 1), Gravity.BOTTOM));

        supporting = text("80–1280 · 0 跟随系统", 12, colors.onSurfaceVariant, false);
        supporting.setPadding(dp(ui, 16), 0, dp(ui, 12), 0);
        supporting.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(supporting, spaced(-1, -2, 4));

        TextView presetsLabel = text("快捷选择", 12, colors.onSurfaceVariant, true);
        body.addView(presetsLabel, spaced(-1, -2, 20));
        ChoiceGroup presets = new ChoiceGroup(ui);
        body.addView(presets, spaced(-1, -2, 0));
        for (int i = 0; i < choices.length; i++) {
            choices[i] = chip(values[i] == 0 ? "跟随系统" : Integer.toString(values[i]), values[i]);
            presets.addView(choices[i], new ViewGroup.LayoutParams(-2, -2));
        }

        ActionGroup actions = new ActionGroup(ui);
        card.addView(actions, spaced(-1, -2, 20));
        TextView cancel = action("取消", false);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { dismiss(); }
        });
        actions.addView(cancel, new ViewGroup.LayoutParams(-2, -2));
        TextView apply = action("应用", false);
        apply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { commit(); }
        });
        actions.addView(apply, new ViewGroup.LayoutParams(-2, -2));

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                invalid = false;
                updateField();
                updateChoices();
            }
            @Override public void afterTextChanged(Editable text) { }
        });
        input.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View view, boolean focused) { updateField(); }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView view, int action, android.view.KeyEvent event) {
                if (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER) {
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) commit();
                    return true;
                }
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                commit(); return true;
            }
        });
        updateField();
        updateChoices();
        setContentView(card, new ViewGroup.LayoutParams(-1, -2));
        input.requestFocus();
    }

    @Override protected void onStart() {
        super.onStart();
        Window window = getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.32f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN |
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        int available = owner.getWindow().getDecorView().getWidth() - dp(ui, 48);
        window.setLayout(Math.max(1, Math.min(dp(ui, 360), available)), -2);
    }

    private void commit() {
        if (!isShowing()) return;
        int value = readValue();
        if (value != 0 && (value < 80 || value > 1280)) {
            invalid = true;
            updateField();
            supporting.announceForAccessibility("请输入 80 至 1280，或填 0 跟随系统");
            return;
        }
        onApply.apply(this, new DpiSettings(value, 100 + pageScale.getProgress()));
    }

    private void updateScale() {
        int percent = 100 + pageScale.getProgress();
        scaleValue.setText(percent + "%");
        pageScale.setContentDescription("整体页面缩放，" + percent + "%");
        if (Build.VERSION.SDK_INT >= 30) pageScale.setStateDescription(percent + "%");
    }

    private int readValue() {
        try { return Integer.parseInt(input.getText().toString().trim()); }
        catch (NumberFormatException ignored) { return -1; }
    }

    private void updateField() {
        int color = invalid ? colors.error : input.hasFocus() ? colors.primary : colors.onSurfaceVariant;
        fieldLabel.setTextColor(color);
        indicator.setBackgroundColor(color);
        ViewGroup.LayoutParams indicatorParams = indicator.getLayoutParams();
        indicatorParams.height = dp(ui, invalid || input.hasFocus() ? 2 : 1);
        indicator.setLayoutParams(indicatorParams);
        supporting.setTextColor(invalid ? colors.error : colors.onSurfaceVariant);
        supporting.setText(invalid ? "请输入 80–1280，或填 0 跟随系统" :
                readValue() == 0 ? "以系统显示密度为基准" : "80–1280 · 0 跟随系统");
    }

    private TextView chip(final String label, final int value) {
        TextView chip = text(label, 14, colors.onSurfaceVariant, true);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(ui, 12), 0, dp(ui, 12), 0);
        chip.setMinWidth(dp(ui, value == 0 ? 104 : 80));
        chip.setMinHeight(Math.max(dp(ui, 48), chip.getLineHeight() + dp(ui, 16)));
        chip.setClickable(true);
        chip.setFocusable(true);
        chip.setContentDescription(value == 0 ? "跟随系统" : label + " DPI");
        chip.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.CompoundButton");
                info.setCheckable(true);
                info.setChecked(host.isSelected());
            }
        });
        chip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                input.setText(Integer.toString(value));
                input.setSelection(input.length());
            }
        });
        return chip;
    }

    private void updateChoices() {
        int current = readValue();
        for (int i = 0; i < choices.length; i++) {
            TextView chip = choices[i];
            boolean selected = current == values[i];
            chip.setSelected(selected);
            chip.setText((selected ? "✓  " : "") + (values[i] == 0 ? "跟随系统" : Integer.toString(values[i])));
            chip.setTextColor(selected ? colors.onSecondaryContainer : colors.onSurfaceVariant);
            GradientDrawable background = shape(selected ? colors.secondaryContainer : Color.TRANSPARENT, dp(ui, 8));
            if (!selected) background.setStroke(dp(ui, 1), colors.outline);
            GradientDrawable mask = shape(Color.WHITE, dp(ui, 8));
            RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(alpha(colors.primary, 31)), background, mask);
            chip.setBackground(new InsetDrawable(ripple, 0, dp(ui, 8), 0, dp(ui, 8)));
            // InsetDrawable supplies padding; preserve the Material chip's own horizontal inset.
            chip.setPadding(dp(ui, 12), 0, dp(ui, 12), 0);
        }
    }

    private TextView action(String label, boolean filled) {
        TextView button = text(label, 14, filled ? colors.onPrimary : colors.primary, true);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(dp(ui, 64));
        button.setMinHeight(Math.max(dp(ui, 48), button.getLineHeight() + dp(ui, 8)));
        button.setPadding(dp(ui, filled ? 24 : 12), 0, dp(ui, filled ? 24 : 12), 0);
        button.setClickable(true);
        button.setFocusable(true);
        buttonRole(button);
        GradientDrawable shape = shape(filled ? colors.primary : Color.TRANSPARENT, dp(ui, 20));
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(alpha(filled ? colors.onPrimary : colors.primary, 31)), shape,
                shape(Color.WHITE, dp(ui, 20)));
        button.setBackground(new InsetDrawable(ripple, 0, dp(ui, 4), 0, dp(ui, 4)));
        button.setPadding(dp(ui, filled ? 24 : 12), 0, dp(ui, filled ? 24 : 12), 0);
        return button;
    }

    private TextView text(String value, int size, int color, boolean medium) {
        TextView text = new TextView(ui);
        text.setText(value);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        text.setTextColor(color);
        text.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        text.setIncludeFontPadding(false);
        int line = size == 24 ? 32 : size == 12 ? 16 : 20;
        android.graphics.Paint.FontMetrics metrics = text.getPaint().getFontMetrics();
        float desired = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, line, ui.getResources().getDisplayMetrics());
        text.setLineSpacing(Math.max(0, desired - (metrics.descent - metrics.ascent)), 1);
        return text;
    }

    private LinearLayout.LayoutParams spaced(int width, int height, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.topMargin = dp(ui, top);
        return params;
    }

    static TextView entry(Context ui) {
        Entry entry = new Entry(ui);
        entry.setText("DPI");
        entry.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        entry.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        entry.setGravity(Gravity.CENTER);
        entry.setIncludeFontPadding(false);
        entry.setContentDescription("调整此应用 DPI");
        entry.setClickable(true);
        entry.setFocusable(true);
        buttonRole(entry);
        entry.refresh(ui);
        return entry;
    }

    static void refreshEntry(View entry, Context current) {
        if (entry instanceof Entry) ((Entry) entry).refresh(current);
    }

    private static final class Entry extends TextView {
        private int lastNight = -1;
        Entry(Context context) { super(context); }
        void refresh(Context current) {
            int night = current.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            if (night == lastNight) return;
            lastNight = night;
            Palette colors = new Palette(current);
            setTextColor(colors.onSecondaryContainer);
            Context ui = getContext();
            RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(alpha(colors.primary, 31)),
                    shape(colors.secondaryContainer, dp(ui, 20)), shape(Color.WHITE, dp(ui, 20)));
            setBackground(new InsetDrawable(ripple, 0, dp(ui, 4), 0, dp(ui, 4)));
        }
    }

    private static void buttonRole(View button) {
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
    }

    private static int alpha(int color, int amount) { return color & 0x00ffffff | amount << 24; }
    private static int dp(Context ui, int value) {
        return Math.round(value * ui.getResources().getDisplayMetrics().density);
    }
    private static GradientDrawable shape(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    private static final class Palette {
        final int surface, field, onSurface, onSurfaceVariant, primary, onPrimary;
        final int secondaryContainer, onSecondaryContainer, outline, error;
        Palette(Context ui) {
            boolean dark = (ui.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            surface = Color.parseColor(dark ? "#2B2930" : "#ECE6F0");
            field = Color.parseColor(dark ? "#36343B" : "#E6E0E9");
            onSurface = Color.parseColor(dark ? "#E6E0E9" : "#1D1B20");
            onSurfaceVariant = Color.parseColor(dark ? "#CAC4D0" : "#49454F");
            primary = Color.parseColor(dark ? "#D0BCFF" : "#6750A4");
            onPrimary = Color.parseColor(dark ? "#381E72" : "#FFFFFF");
            secondaryContainer = Color.parseColor(dark ? "#4A4458" : "#E8DEF8");
            onSecondaryContainer = Color.parseColor(dark ? "#E8DEF8" : "#1D192B");
            outline = Color.parseColor(dark ? "#938F99" : "#79747E");
            error = Color.parseColor(dark ? "#F2B8B5" : "#B3261E");
        }
    }

    private static final class BoundedColumn extends LinearLayout {
        final Activity owner;
        BoundedColumn(Context context, Activity owner) { super(context); this.owner = owner; }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            Rect visible = new Rect();
            getWindowVisibleDisplayFrame(visible);
            int height = visible.height();
            if (height <= 0) height = owner.getWindow().getDecorView().getHeight();
            int maximum = Math.max(dp(getContext(), 120), height - dp(getContext(), 48));
            if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED)
                maximum = Math.min(maximum, MeasureSpec.getSize(heightSpec));
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maximum, MeasureSpec.AT_MOST));
        }
    }

    /** Material chips wrap naturally, including when accessibility text is enlarged. */
    private static final class ChoiceGroup extends ViewGroup {
        ChoiceGroup(Context context) { super(context); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int available = MeasureSpec.getSize(widthSpec);
            int gap = dp(getContext(), 8), x = 0, y = 0, row = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                child.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int width = child.getMeasuredWidth(), height = child.getMeasuredHeight();
                if (x > 0 && x + width > available) { x = 0; y += row; row = 0; }
                x += width + gap;
                row = Math.max(row, height);
            }
            setMeasuredDimension(resolveSize(available, widthSpec), resolveSize(y + row, heightSpec));
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int available = right - left, gap = dp(getContext(), 8), x = 0, y = 0, row = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int width = child.getMeasuredWidth(), height = child.getMeasuredHeight();
                if (x > 0 && x + width > available) { x = 0; y += row; row = 0; }
                child.layout(x, y, x + width, y + height);
                x += width + gap;
                row = Math.max(row, height);
            }
        }
    }

    /** Dialog text actions stack at narrow widths instead of clipping enlarged labels. */
    private static final class ActionGroup extends ViewGroup {
        boolean stacked;
        ActionGroup(Context context) { super(context); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int available = MeasureSpec.getSize(widthSpec), width = 0, height = 0, maximum = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                child.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                width += child.getMeasuredWidth();
                height += child.getMeasuredHeight();
                maximum = Math.max(maximum, child.getMeasuredHeight());
            }
            stacked = width + dp(getContext(), 8) > available;
            setMeasuredDimension(resolveSize(available, widthSpec), resolveSize(stacked ? height : maximum, heightSpec));
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int x = right - left, y = 0;
            for (int i = getChildCount() - 1; i >= 0; i--) {
                View child = getChildAt(i);
                int width = child.getMeasuredWidth(), height = child.getMeasuredHeight();
                child.layout(x - width, y, x, y + height);
                if (stacked) y += height;
                else x -= width + dp(getContext(), 8);
            }
        }
    }
}
