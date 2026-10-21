package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.Locale;

/** Local form edits are sent only by the explicit Save button. */
final class EnergyDialog {
    private static final int INK = Color.rgb(20, 43, 53);
    private static final int TEAL = Color.rgb(8, 127, 121);
    private static final int MUTED = Color.rgb(94, 115, 123);
    private static final int CANVAS = Color.rgb(242, 245, 245);
    private static final int LINE = Color.rgb(220, 230, 231);

    interface Callback {
        void save(JSONObject config);
        void closed();
    }

    private final Activity activity;
    private final Callback callback;
    private final AlertDialog dialog;
    private final Spinner zone;
    private final Switch enabled, splitEnabled, expensiveEnabled;
    private final EditText normalHours, normalConsecutive, splitHours, recoveryHours;
    private final EditText multiplier, expensiveHours, expensiveConsecutive, minimumPrice;
    private final TextView connectionNote;
    private boolean available, saving;

    EnergyDialog(Activity activity, JSONObject config, Callback callback) {
        this.activity = activity;
        this.callback = callback;
        ScrollView scroll = new ScrollView(activity);
        scroll.setBackgroundColor(CANVAS);
        scroll.setClipToPadding(false);
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(16));
        scroll.addView(form);
        TextView introduction = addText(form,
            "Avoid expensive 15-minute periods, then restore your last known settings. Durations use hours in 0.25 h (15-minute) steps.", 14, false);
        introduction.setPadding(dp(2), dp(4), dp(2), dp(12));
        LinearLayout general = section(form, "01", "Automation", "Choose your electricity area and when the Pi may act.");
        enabled = switchField(general, "Enable automatic price control", config.optBoolean("enabled", false));
        addText(general, "Electricity zone", 14, true);
        zone = new Spinner(activity);
        ArrayAdapter<String> zones = new ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item,
            new String[]{"Choose your electricity zone", "SE1 · Luleå", "SE2 · Sundsvall", "SE3 · Stockholm", "SE4 · Malmö"}) {
            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                TextView text = (TextView) super.getView(position, recycled, parent);
                text.setSingleLine(false);
                text.setTextSize(16);
                text.setTextColor(INK);
                text.setPadding(dp(12), dp(12), dp(28), dp(12));
                return text;
            }
        };
        zones.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        zone.setAdapter(zones);
        zone.setMinimumHeight(dp(52));
        zone.setBackgroundTintList(ColorStateList.valueOf(TEAL));
        zone.setContentDescription("Electricity zone");
        String configured = config.optString("zone", "");
        int selected = configured.matches("SE[1-4]") ? configured.charAt(2) - '0' : 0;
        zone.setSelection(selected);
        general.addView(zone, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout normal = section(form, "02", "Normal days", "Your everyday OFF budget.");
        normalHours = numberField(normal, "Maximum OFF hours per day", config.optDouble("normal_hours", 4), true, "h / day");
        normalConsecutive = numberField(normal, "Maximum consecutive OFF hours", config.optDouble("normal_consecutive_hours", 4), true, "h");
        addText(normal, "The most expensive quarter-hours are used only when they fit these elapsed-time limits. Set the daily limit to 0 to select no OFF time.", 13, false);
        LinearLayout split = section(form, "03", "Two separated peaks", "Allow more OFF time when the day has two distinct peaks.");
        splitEnabled = switchField(split, "Allow two separated peaks", config.optBoolean("split_peak_enabled", true));
        splitHours = numberField(split, "Maximum OFF hours with two peaks", config.optDouble("split_peak_hours", 8), true, "h / day");
        recoveryHours = numberField(split, "Minimum recovery hours between peaks", config.optDouble("min_recovery_hours", 2), true, "h");
        addText(split, "The extra time applies only when the highest-priced quarter-hours form two peaks. Each peak must fit the consecutive limit. Recovery is elapsed ON time; 2 h still means two full hours.", 13, false);
        LinearLayout expensive = section(form, "04", "Expensive days", "Compare the day's average with the previous seven complete days.");
        expensiveEnabled = switchField(expensive, "Increase limits on expensive days", config.optBoolean("expensive_day_enabled", true));
        multiplier = numberField(expensive, "Day-average threshold × previous 7-day average", config.optDouble("expensive_day_multiplier", 1.5), true, "×");
        expensiveHours = numberField(expensive, "Maximum OFF hours on expensive days", config.optDouble("expensive_hours", 12), true, "h / day");
        expensiveConsecutive = numberField(expensive, "Maximum consecutive OFF hours", config.optDouble("expensive_consecutive_hours", 6), true, "h");
        addText(expensive, "For example, 1.5 means the day's average is at least 50% above the previous week's average. Missing history keeps the normal limits.", 13, false);
        LinearLayout floor = section(form, "05", "Price floor", "Only prices above this floor are eligible for OFF periods.");
        minimumPrice = numberField(floor, "Minimum price for an OFF period", config.optDouble("minimum_price", 0.0) * 100, true, "öre/kWh");
        TextView caution = addText(form, "These are maximum OFF limits; your house may cool while heating is paused. "
            + "Wholesale prices exclude supplier fees, grid fees and taxes. The schedule does not measure room temperature, energy use or savings.", 13, false);
        caution.setPadding(dp(4), dp(6), dp(4), dp(10));
        connectionNote = addText(form, "", 13, true);
        connectionNote.setPadding(dp(12), dp(12), dp(12), dp(12));
        connectionNote.setBackground(surface(Color.rgb(229, 242, 240), 12, 0));
        LinearLayout title = new LinearLayout(activity);
        title.setOrientation(LinearLayout.VERTICAL);
        title.setPadding(dp(24), dp(20), dp(24), dp(14));
        TextView eyebrow = addText(title, "YOUR PLAN · YOUR LIMITS", 11, true);
        eyebrow.setTextColor(TEAL);
        eyebrow.setLetterSpacing(.1f);
        eyebrow.setPadding(0, 0, 0, dp(5));
        TextView heading = addText(title, "Price automation", 23, true);
        heading.setPadding(0, 0, 0, dp(2));
        dialog = new AlertDialog.Builder(activity).setCustomTitle(title)
            .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnDismissListener(ignored -> callback.closed());
        dialog.setOnShowListener(ignored -> {
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(surface(Color.WHITE, 24, 0));
                int width = Math.min(dp(600), activity.getResources().getDisplayMetrics().widthPixels - dp(24));
                window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            styleAction(save, true);
            styleAction(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), false);
            save.setOnClickListener(view -> save());
            setAvailable(available);
        });
    }

    void show(boolean available) {
        this.available = available;
        dialog.show();
    }

    void setAvailable(boolean available) {
        this.available = available;
        if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) != null)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(available && !saving);
        connectionNote.setTextColor(available ? TEAL : MUTED);
        connectionNote.setText(saving ? "Saving settings on your Pi…"
            : available ? "Save applies these settings to your Pi." : "Connect to your Pi to save. Edits are kept here until you save or cancel.");
    }

    void saved() { if (saving) dialog.dismiss(); }

    void failed() { saving = false; setAvailable(available); }

    void dismiss() { dialog.dismiss(); }

    private int dp(float value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    private GradientDrawable surface(int color, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (stroke != 0) shape.setStroke(dp(1), stroke);
        return shape;
    }

    private void styleAction(Button button, boolean primary) {
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(null, Typeface.BOLD);
        button.setMinHeight(dp(48));
        button.setPadding(dp(20), dp(8), dp(20), dp(8));
        int[][] states = new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}};
        button.setTextColor(new ColorStateList(states, new int[]{MUTED, primary ? Color.WHITE : TEAL}));
        if (primary) {
            // AlertDialog actions use a borderless drawable: tint alone leaves it transparent.
            StateListDrawable fill = new StateListDrawable();
            fill.addState(states[0], surface(LINE, 12, 0));
            fill.addState(states[1], surface(TEAL, 12, 0));
            button.setBackgroundTintList(null);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), fill, null));
        }
    }

    private TextView addText(LinearLayout parent, String value, int size, boolean bold) {
        TextView text = new TextView(activity);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(bold ? INK : MUTED);
        text.setLineSpacing(dp(2), 1f);
        text.setPadding(0, dp(8), 0, dp(4));
        if (bold) text.setTypeface(null, Typeface.BOLD);
        parent.addView(text);
        return text;
    }

    private LinearLayout section(LinearLayout parent, String index, String title, String description) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(16));
        card.setBackground(surface(Color.WHITE, 18, LINE));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(12);
        parent.addView(card, params);
        LinearLayout heading = new LinearLayout(activity);
        heading.setOrientation(LinearLayout.HORIZONTAL);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView number = new TextView(activity);
        number.setText(index);
        number.setTextSize(11);
        number.setTextColor(TEAL);
        number.setTypeface(null, Typeface.BOLD);
        number.setPadding(dp(8), dp(6), dp(8), dp(6));
        number.setBackground(surface(Color.rgb(229, 242, 240), 8, 0));
        heading.addView(number, new LinearLayout.LayoutParams(-2, -2));
        TextView text = new TextView(activity);
        text.setText(title);
        text.setTextSize(19);
        text.setTextColor(INK);
        text.setTypeface(null, Typeface.BOLD);
        text.setPadding(dp(10), 0, 0, 0);
        heading.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(-1, -2);
        headingParams.bottomMargin = dp(8);
        card.addView(heading, headingParams);
        TextView help = addText(card, description, 13, false);
        help.setPadding(0, 0, 0, dp(10));
        return card;
    }

    private Switch switchField(LinearLayout parent, String label, boolean checked) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(8));
        TextView caption = new TextView(activity);
        caption.setText(label);
        caption.setTextSize(15);
        caption.setTextColor(INK);
        caption.setTypeface(null, Typeface.BOLD);
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        caption.setPadding(0, dp(8), dp(8), dp(8));
        row.addView(caption, new LinearLayout.LayoutParams(0, -2, 1));
        Switch value = new Switch(activity);
        value.setContentDescription(label);
        value.setShowText(false);
        value.setMinimumHeight(dp(48));
        value.setMinWidth(dp(52));
        int[][] states = new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}};
        value.setThumbTintList(new ColorStateList(states, new int[]{TEAL, MUTED}));
        value.setTrackTintList(new ColorStateList(states, new int[]{Color.rgb(179, 218, 212), LINE}));
        value.setChecked(checked);
        row.addView(value, new LinearLayout.LayoutParams(-2, -2));
        caption.setOnClickListener(view -> value.setChecked(!value.isChecked()));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return value;
    }

    private EditText numberField(LinearLayout parent, String label, double initial, boolean decimal, String unit) {
        TextView caption = addText(parent, label, 14, true);
        caption.setPadding(0, dp(12), 0, dp(6));
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), 0, dp(12), 0);
        row.setBackground(surface(CANVAS, 12, LINE));
        EditText value = new EditText(activity);
        value.setSingleLine(true);
        value.setTextSize(20);
        value.setTextColor(INK);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setMinimumHeight(dp(52));
        value.setPadding(0, dp(12), dp(8), dp(12));
        value.setBackgroundColor(Color.TRANSPARENT);
        value.setOnFocusChangeListener((view, focused) -> row.setBackground(surface(CANVAS, 12, focused ? TEAL : LINE)));
        value.setSelectAllOnFocus(true);
        value.setInputType(InputType.TYPE_CLASS_NUMBER | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
        value.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        value.setText(decimal ? String.format(Locale.ROOT, "%.2f", initial) : Integer.toString((int) initial));
        value.setContentDescription(label + ", " + unit);
        row.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
        TextView units = new TextView(activity);
        units.setText(unit);
        units.setTextSize(13);
        units.setTextColor(MUTED);
        units.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(units, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        caption.setOnClickListener(view -> { value.requestFocus(); value.selectAll(); });
        return value;
    }

    private Double decimal(EditText field, double minimum, double maximum) {
        try {
            double value = Double.parseDouble(field.getText().toString().trim().replace(',', '.'));
            if (!Double.isNaN(value) && !Double.isInfinite(value) && value >= minimum && value <= maximum) {
                field.setError(null);
                return value;
            }
        } catch (NumberFormatException ignored) { }
        field.setError("Enter a number from " + minimum + " to " + maximum);
        field.requestFocus();
        return null;
    }

    private Double duration(EditText field, double minimum, double maximum) {
        Double value = decimal(field, minimum, maximum);
        if (value == null) return null;
        if (Math.abs(value * 4 - Math.rint(value * 4)) < 0.000001) return value;
        field.setError("Use 0.25 h (15-minute) steps, for example 0.25, 0.5 or 1.75");
        field.requestFocus();
        return null;
    }

    private boolean relation(EditText field, boolean valid, String error) {
        if (!valid) { field.setError(error); field.requestFocus(); }
        return valid;
    }

    private void save() {
        if (!available || saving) return;
        if (zone.getSelectedItemPosition() == 0) {
            new AlertDialog.Builder(activity).setMessage("Choose your electricity zone before saving settings.")
                .setPositiveButton("OK", null).show();
            return;
        }
        Double normal = duration(normalHours, 0, 24);
        if (normal == null) return;
        Double consecutive = duration(normalConsecutive, .25, 12);
        if (consecutive == null) return;
        Double split = duration(splitHours, 0, 24);
        if (split == null) return;
        Double recovery = duration(recoveryHours, .25, 6);
        if (recovery == null) return;
        Double threshold = decimal(multiplier, 1.01, 10);
        if (threshold == null) return;
        Double expensive = duration(expensiveHours, 0, 24);
        if (expensive == null) return;
        Double expensiveStreak = duration(expensiveConsecutive, .25, 12);
        if (expensiveStreak == null) return;
        Double floor = decimal(minimumPrice, -1000, 2000);
        if (floor == null) return;
        if (!relation(normalConsecutive, normal == 0 || consecutive <= normal,
            "Cannot exceed the normal daily limit")) return;
        if (!relation(splitHours, split >= normal, "Cannot be lower than the normal daily limit")) return;
        if (!relation(expensiveHours, expensive >= normal, "Cannot be lower than the normal daily limit")) return;
        if (!relation(expensiveConsecutive, expensiveStreak >= consecutive,
            "Cannot be lower than the normal consecutive limit")) return;
        if (!relation(expensiveConsecutive, expensive == 0 || expensiveStreak <= expensive,
            "Cannot exceed the expensive-day daily limit")) return;
        try {
            int selection = zone.getSelectedItemPosition();
            JSONObject config = new JSONObject().put("enabled", enabled.isChecked())
                .put("zone", selection == 0 ? JSONObject.NULL : "SE" + selection)
                .put("normal_hours", normal).put("normal_consecutive_hours", consecutive)
                .put("split_peak_enabled", splitEnabled.isChecked()).put("split_peak_hours", split)
                .put("min_recovery_hours", recovery).put("expensive_day_enabled", expensiveEnabled.isChecked())
                .put("expensive_day_multiplier", threshold).put("expensive_hours", expensive)
                .put("expensive_consecutive_hours", expensiveStreak).put("minimum_price", floor / 100.0);
            saving = true;
            setAvailable(available);
            callback.save(config);
        } catch (Exception error) {
            failed();
            new AlertDialog.Builder(activity).setMessage("Check the values and try saving again.")
                .setPositiveButton("OK", null).show();
        }
    }
}
