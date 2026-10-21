package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.time.OffsetDateTime;
import java.util.Calendar;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Native price dashboard; all actions are delegated to the existing authenticated client. */
final class EnergyDashboard extends LinearLayout {
    interface Callback { void configure(); void pause(); }
    private static final int INK = Color.rgb(20, 43, 53);
    private static final int TEAL = Color.rgb(8, 127, 121);
    private static final int AMBER = Color.rgb(233, 162, 59);
    private static final int MUTED = Color.rgb(94, 115, 123);
    private static final int PALE = Color.rgb(231, 242, 240);
    private static final int PAPER = Color.rgb(242, 245, 245);
    private static final int WARNING = Color.rgb(117, 74, 10);
    private static final TimeZone STOCKHOLM = TimeZone.getTimeZone("Europe/Stockholm");
    private static final Pattern ISO_TIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2})");
    private final Activity activity;
    private final Callback callback;
    private final TextView badge, statusTitle, statusMessage, nextWindow, dateLabel;
    private final TextView average, weekly, offHours, policy, selectedTime, selectedPrice, selectedState, source;
    private final TextView currentPrice, currentCaption;
    private final Button today, tomorrow, configure, pause, previousInterval, nextInterval;
    private final LinearLayout windows;
    private final PriceChartView chart;
    private JSONObject energy = new JSONObject();
    private JSONObject selectedPlan;
    private boolean connected, busy;
    private int day;
    private String renderedDay = "";

    EnergyDashboard(Activity context, Callback value) {
        super(context);
        activity = context;
        callback = value;
        setOrientation(VERTICAL);
        setPadding(dp(20), dp(20), dp(20), dp(20));
        setBackground(background(Color.WHITE, 24));

        LinearLayout heading = horizontal();
        TextView eyebrow = text("ELECTRICITY PRICES", 11, MUTED);
        eyebrow.setLetterSpacing(.11f);
        eyebrow.setTypeface(null, Typeface.BOLD);
        heading.addView(eyebrow, new LayoutParams(0, -2, 1));
        badge = text("SE—", 11, TEAL);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(dp(10), dp(6), dp(10), dp(6));
        badge.setBackground(background(PALE, 16));
        heading.addView(badge);
        addView(heading);
        gap(this, 14);

        LinearLayout live = horizontal();
        LinearLayout price = vertical();
        price.addView(text("Spot price now", 12, MUTED));
        currentPrice = text("—", 32, INK);
        currentPrice.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        price.addView(currentPrice);
        currentCaption = text("öre/kWh · waiting for prices", 11, MUTED);
        price.addView(currentCaption);
        live.addView(price, new LayoutParams(0, -2, 1));
        Button allData = button("All data  ↗", view -> details("Plans"), false);
        live.addView(allData, new LayoutParams(dp(104), dp(48)));
        addView(live);
        gap(this, 12);

        LinearLayout statusPanel = vertical();
        statusPanel.setPadding(dp(14), dp(12), dp(14), dp(12));
        statusPanel.setBackground(background(INK, 16));
        statusTitle = text("Waiting for your Pi", 16, Color.WHITE);
        statusTitle.setTypeface(null, Typeface.BOLD);
        statusPanel.addView(statusTitle);
        gap(statusPanel, 4);
        statusMessage = text("Connect to load the price schedule.", 12, Color.rgb(216, 231, 234));
        statusPanel.addView(statusMessage);
        gap(statusPanel, 8);
        nextWindow = text("", 12, Color.rgb(250, 201, 122));
        statusPanel.addView(nextWindow);
        addView(statusPanel);
        gap(this, 14);

        LinearLayout days = horizontal();
        days.setPadding(dp(4), dp(4), dp(4), dp(4));
        days.setBackground(background(PAPER, 14));
        today = button("Today", view -> { day = 0; renderDay(); }, false);
        tomorrow = button("Tomorrow", view -> { day = 1; renderDay(); }, false);
        days.addView(today, new LayoutParams(0, dp(48), 1));
        LayoutParams tomorrowParams = new LayoutParams(0, dp(48), 1);
        tomorrowParams.leftMargin = dp(4);
        days.addView(tomorrow, tomorrowParams);
        addView(days);
        gap(this, 12);
        dateLabel = text("", 12, MUTED);
        addView(dateLabel);
        gap(this, 12);
        LinearLayout metrics = horizontal();
        average = metric(metrics, "Day average", false);
        weekly = metric(metrics, "7-day average", false);
        offHours = metric(metrics, "Planned OFF", true);
        addView(metrics);
        gap(this, 6);
        chart = new PriceChartView(context);
        chart.setOnIntervalSelected((interval, index) -> showInterval(interval));
        addView(chart, new LayoutParams(-1, dp(208)));

        LinearLayout legend = horizontal();
        legend.addView(legend(TEAL, "Price"));
        legend.addView(legend(AMBER, "Planned OFF"));
        TextView baseline = text("- -  Day average", 10, MUTED);
        legend.addView(baseline);
        addView(legend);
        gap(this, 10);
        LinearLayout selection = vertical();
        selection.setPadding(dp(12), dp(10), dp(12), dp(10));
        selection.setBackground(background(PAPER, 12));
        LinearLayout selectionTop = horizontal();
        selectedTime = text("Select an interval", 12, INK);
        selectedTime.setTypeface(null, Typeface.BOLD);
        selectionTop.addView(selectedTime, new LayoutParams(0, -2, 1));
        selectedPrice = text("", 16, INK);
        selectedPrice.setTypeface(null, Typeface.BOLD);
        selectionTop.addView(selectedPrice);
        selection.addView(selectionTop);
        selectedState = text("Tap or drag across the chart to inspect prices.", 11, MUTED);
        selection.addView(selectedState);
        gap(selection, 8);
        previousInterval = button("‹ Previous", view -> chart.moveSelection(-1), false);
        nextInterval = button("Next ›", view -> chart.moveSelection(1), false);
        row(selection, previousInterval, nextInterval);
        addView(selection);
        gap(this, 12);

        LinearLayout windowHeading = horizontal();
        TextView windowTitle = text("OFF windows", 14, INK);
        windowTitle.setTypeface(null, Typeface.BOLD);
        windowHeading.addView(windowTitle, new LayoutParams(0, -2, 1));
        Button prices = button("Price table  ↗", view -> details("Prices"), false);
        prices.setTextSize(11);
        windowHeading.addView(prices, new LayoutParams(dp(126), dp(48)));
        addView(windowHeading);
        windows = vertical();
        addView(windows);
        gap(this, 8);
        policy = text("", 12, MUTED);
        addView(policy);
        gap(this, 16);
        configure = button("Configure", view -> callback.configure(), false);
        pause = button("Pause 24 h", view -> callback.pause(), true);
        row(this, configure, pause);
        gap(this, 12);
        source = text("", 10, MUTED);
        addView(source);
        update(new JSONObject(), false, false);
    }

    void update(JSONObject value, boolean isConnected, boolean isBusy) {
        energy = value == null ? new JSONObject() : value;
        connected = isConnected;
        busy = isBusy;
        JSONObject config = energy.optJSONObject("config"), status = energy.optJSONObject("status");
        boolean hasConfig = config != null, enabled = hasConfig && config.optBoolean("enabled");
        boolean paused = status != null && status.optDouble("paused_until", 0) > now();
        boolean ownedOff = status != null && status.optBoolean("automation_off");
        boolean clockReady = status == null || status.optBoolean("clock_ready", true);
        String message = status == null ? "" : string(status, "message");
        String zone = hasConfig ? string(config, "zone") : "";
        badge.setText((zone.isEmpty() ? "SE—" : zone) + (hasConfig ? " · " + (enabled ? "ENABLED" : "PREVIEW") : ""));
        badge.setTextColor(enabled ? TEAL : MUTED);
        badge.setBackground(background(enabled ? PALE : PAPER, 16));
        String headline = !hasConfig ? "Waiting for your Pi"
            : ownedOff ? (message.startsWith("OFF result uncertain") ? "OFF result uncertain" : "Automatic OFF sent")
            : !enabled ? "Schedule preview"
            : paused ? "Automation paused"
            : !clockReady ? "Waiting for clock sync" : "Automation enabled";
        if (!connected && hasConfig) headline += " · Offline";
        statusTitle.setText(headline);
        if (message.isEmpty()) message = hasConfig ? "The Pi runs the schedule even when this app is closed."
            : "Connect to load the price schedule.";
        String error = status == null ? "" : string(status, "last_error");
        statusMessage.setText((!connected && hasConfig ? "Saved snapshot. " : "") + humanizeTimes(message)
            + (!error.isEmpty() ? "\nPrice update: " + humanizeTimes(error) : ""));
        nextWindow.setText(nextWindowText(enabled, paused, ownedOff));
        nextWindow.setVisibility(hasConfig ? VISIBLE : GONE);
        configure.setEnabled(connected && !busy && hasConfig);
        configure.setAlpha(configure.isEnabled() ? 1f : .4f);
        pause.setText(paused ? "Resume" : "Pause 24 h");
        pause.setEnabled(connected && !busy && enabled);
        pause.setAlpha(pause.isEnabled() ? 1f : .4f);
        JSONObject origin = energy.optJSONObject("source");
        String originName = origin == null ? "Elprisetjustnu / ENTSO-E" : origin.optString("name", "Elprisetjustnu / ENTSO-E");
        source.setText(originName + " · Europe/Stockholm\nSpot prices; VAT, energy tax, grid and supplier fees excluded.\nManual controls pause automation for 24 h. No room-temperature or savings measurement.");
        renderCurrentPrice();
        renderDay();
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private double now() { return System.currentTimeMillis() / 1000.0; }
    private LinearLayout vertical() { LinearLayout v = new LinearLayout(activity); v.setOrientation(VERTICAL); return v; }
    private LinearLayout horizontal() { LinearLayout v = new LinearLayout(activity); v.setOrientation(HORIZONTAL); v.setGravity(Gravity.CENTER_VERTICAL); return v; }
    private TextView text(String value, float size, int color) {
        TextView view = new TextView(activity);
        view.setText(value); view.setTextSize(size); view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL); view.setFontFeatureSettings("tnum");
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(2), 1);
        return view;
    }
    private GradientDrawable background(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color); drawable.setCornerRadius(dp(radius)); return drawable;
    }
    private void gap(LinearLayout parent, int height) { parent.addView(new View(activity), new LayoutParams(1, dp(height))); }
    private Button button(String label, View.OnClickListener listener, boolean filled) {
        Button view = new Button(activity);
        view.setText(label); view.setAllCaps(false); view.setTextSize(13);
        view.setMinWidth(0); view.setMinimumWidth(0); view.setMinimumHeight(dp(48));
        view.setPadding(dp(8), 0, dp(8), 0); view.setStateListAnimator(null);
        view.setBackground(background(filled ? TEAL : PALE, 12));
        view.setTextColor(filled ? Color.WHITE : INK);
        view.setOnClickListener(listener); return view;
    }
    private void row(LinearLayout parent, Button... buttons) {
        LinearLayout row = horizontal();
        for (int index = 0; index < buttons.length; index++) {
            LayoutParams params = new LayoutParams(0, dp(50), 1);
            if (index > 0) params.leftMargin = dp(8);
            row.addView(buttons[index], params);
        }
        parent.addView(row);
    }
    private TextView metric(LinearLayout parent, String label, boolean amber) {
        LinearLayout column = vertical();
        column.setPadding(dp(3), dp(3), dp(3), dp(3));
        TextView value = text("—", 18, amber ? WARNING : INK);
        value.setTypeface(null, Typeface.BOLD);
        column.addView(value);
        gap(column, 4);
        column.addView(text(label, 10, MUTED));
        parent.addView(column, new LayoutParams(0, -2, 1));
        return value;
    }
    private View legend(int color, String label) {
        LinearLayout row = horizontal();
        View dot = new View(activity); dot.setBackground(background(color, 2));
        row.addView(dot, new LayoutParams(dp(7), dp(7)));
        TextView caption = text(label, 10, MUTED); caption.setPadding(dp(4), 0, dp(12), 0);
        row.addView(caption); return row;
    }
    private String date(int offset) {
        Calendar calendar = Calendar.getInstance(STOCKHOLM);
        calendar.add(Calendar.DAY_OF_MONTH, offset);
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        format.setTimeZone(STOCKHOLM); return format.format(calendar.getTime());
    }
    private String time(double seconds, String pattern) {
        if (!Double.isFinite(seconds) || seconds <= 0) return "—";
        SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.getDefault());
        format.setTimeZone(STOCKHOLM); return format.format(new Date((long) (seconds * 1000)));
    }
    private String string(JSONObject object, String key) {
        return object == null || object.isNull(key) ? "" : object.optString(key, "");
    }
    private String humanizeTimes(String message) {
        Matcher matcher = ISO_TIME.matcher(message);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String replacement = matcher.group();
            try {
                double seconds = OffsetDateTime.parse(replacement).toInstant().toEpochMilli() / 1000.0;
                String day = time(seconds, "yyyy-MM-dd");
                String prefix = day.equals(date(0)) ? "today at " : day.equals(date(1)) ? "tomorrow at " : time(seconds, "EEE d MMM ");
                replacement = prefix + time(seconds, "HH:mm '(UTC'XXX')'");
            } catch (RuntimeException ignored) { /* Preserve a server message if its timestamp is unfamiliar. */ }
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }
    private boolean number(JSONObject object, String key) {
        return object != null && object.has(key) && !object.isNull(key) && Double.isFinite(object.optDouble(key, Double.NaN));
    }
    private String price(double value) { return String.format(Locale.getDefault(), "%.1f", value * 100); }
    private String ore(double value) { return price(value) + " öre/kWh"; }
    private String hours(double value) { return String.format(Locale.getDefault(), "%.2f h", value); }
    private String sourceNote(JSONObject interval) {
        if (interval == null) return "";
        double duration = interval.optDouble("end") - interval.optDouble("start");
        return duration == 900 && interval.optInt("source_interval_seconds", 900) == 3600
            ? " · hourly source price" : "";
    }
    private JSONObject planFor(String date) {
        JSONArray plans = energy.optJSONArray("plans");
        if (plans != null) for (int index = 0; index < plans.length(); index++) {
            JSONObject plan = plans.optJSONObject(index);
            if (plan != null && date.equals(plan.optString("date"))) return plan;
        }
        return null;
    }
    private String window(JSONObject row, boolean offsets) {
        double start = row.optDouble("start"), end = row.optDouble("end");
        boolean sameDay = time(start, "yyyy-MM-dd").equals(time(end, "yyyy-MM-dd"));
        String startOffset = time(start, "XXX"), endOffset = time(end, "XXX");
        String finish = time(end, sameDay ? "HH:mm" : "EEE HH:mm");
        if (!startOffset.equals(endOffset)) return time(start, "HH:mm") + " UTC" + startOffset + "–" + finish + " UTC" + endOffset;
        return time(start, "HH:mm") + "–" + finish + (offsets ? " (UTC" + startOffset + ")" : "");
    }
    private void renderCurrentPrice() {
        JSONObject plan = planFor(date(0));
        JSONArray rows = PriceChartView.rows(plan);
        JSONObject current = null;
        if (rows != null) for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.optJSONObject(index);
            if (row != null && row.optDouble("start") <= now() && now() < row.optDouble("end")) current = row;
        }
        currentPrice.setText(current == null || !number(current, "price") ? "—" : price(current.optDouble("price")));
        currentCaption.setText(current == null ? "öre/kWh · awaiting current price"
            : "öre/kWh · " + window(current, false) + "\n" + PriceChartView.resolution(plan)
                + " price" + sourceNote(current) + (!connected ? " · cached" : ""));
    }
    private String nextWindowText(boolean enabled, boolean paused, boolean ownedOff) {
        JSONObject next = null;
        JSONArray plans = energy.optJSONArray("plans");
        if (plans != null) for (int index = 0; index < plans.length(); index++) {
            JSONObject plan = plans.optJSONObject(index);
            JSONArray rows = plan == null ? null : plan.optJSONArray("windows");
            if (rows == null) continue;
            for (int rowIndex = 0; rowIndex < rows.length(); rowIndex++) {
                JSONObject row = rows.optJSONObject(rowIndex);
                if (row != null && row.optDouble("end") > now()
                    && (next == null || row.optDouble("start") < next.optDouble("start"))) next = row;
            }
        }
        if (ownedOff) return "Scheduler-owned OFF · IR response unconfirmed";
        if (next == null) return "No remaining OFF windows in published plans";
        String prefix = !enabled || paused ? "Preview OFF · "
            : next.optDouble("start") <= now() ? "Current planned window · " : "Next planned OFF · ";
        return prefix + time(next.optDouble("start"), "EEE ") + window(next, false);
    }

    private void renderDay() {
        today.setBackground(background(day == 0 ? INK : Color.TRANSPARENT, 11));
        today.setTextColor(day == 0 ? Color.WHITE : MUTED);
        today.setSelected(day == 0);
        tomorrow.setBackground(background(day == 1 ? INK : Color.TRANSPARENT, 11));
        tomorrow.setTextColor(day == 1 ? Color.WHITE : MUTED);
        tomorrow.setSelected(day == 1);
        selectedPlan = planFor(date(day));
        JSONArray supplied = PriceChartView.rows(selectedPlan);
        dateLabel.setText((day == 0 ? "Today" : "Tomorrow") + " · " + date(day) + " · Stockholm time"
            + (selectedPlan == null ? "" : "\n" + PriceChartView.resolution(selectedPlan) + " prices · "
                + (supplied == null ? 0 : supplied.length()) + " intervals"));
        String signature = date(day) + ":" + (selectedPlan == null ? "" : selectedPlan.toString());
        boolean changed = !signature.equals(renderedDay);
        if (!changed) {
            chart.refreshClock();
            refreshWindowTiming();
            return;
        }
        renderedDay = signature;
        average.setText(number(selectedPlan, "average_price") ? price(selectedPlan.optDouble("average_price")) : "—");
        weekly.setText(number(selectedPlan, "weekly_average") ? price(selectedPlan.optDouble("weekly_average")) : "—");
        offHours.setText(number(selectedPlan, "off_hours") ? hours(selectedPlan.optDouble("off_hours")) : "—");
        average.setContentDescription("Day average " + (number(selectedPlan, "average_price") ? ore(selectedPlan.optDouble("average_price")) : "unavailable"));
        weekly.setContentDescription("Previous seven complete days' average " + (number(selectedPlan, "weekly_average") ? ore(selectedPlan.optDouble("weekly_average")) : "unavailable"));
        chart.setPlan(selectedPlan);
        windows.removeAllViews();
        JSONArray rows = selectedPlan == null ? null : selectedPlan.optJSONArray("windows");
        if (rows == null || rows.length() == 0) {
            TextView empty = text(selectedPlan == null ? "Waiting for published prices." : "No OFF windows selected.", 12, MUTED);
            empty.setPadding(0, dp(6), 0, dp(8)); windows.addView(empty);
        } else for (int index = 0; index < rows.length(); index++) {
            JSONObject interval = rows.optJSONObject(index);
            if (interval == null) continue;
            LinearLayout row = horizontal();
            row.setPadding(dp(10), dp(10), dp(10), dp(10));
            row.setBackground(background(Color.rgb(253, 246, 234), 10));
            LinearLayout values = vertical();
            TextView range = text(window(interval, false), 14, INK);
            range.setTypeface(null, Typeface.BOLD); values.addView(range);
            String timing = interval.optDouble("end") <= now() ? "Elapsed planned window"
                : interval.optDouble("start") <= now() ? "Current planned window" : "Planned OFF";
            TextView timingLabel = text(timing + " · " + hours(interval.optDouble("hours",
                (interval.optDouble("end") - interval.optDouble("start")) / 3600)), 10, WARNING);
            timingLabel.setTag(interval);
            values.addView(timingLabel);
            row.addView(values, new LayoutParams(0, -2, 1));
            TextView rate = text(number(interval, "average_price") ? price(interval.optDouble("average_price")) : "—", 16, INK);
            rate.setTypeface(null, Typeface.BOLD);
            rate.setContentDescription(number(interval, "average_price") ? ore(interval.optDouble("average_price")) : "Average price unavailable");
            row.addView(rate);
            windows.addView(row, new LayoutParams(-1, -2));
            if (index < rows.length() - 1) gap(windows, 6);
        }
        policy.setText(selectedPlan == null ? "Plans appear when the feed publishes a complete, validated day."
            : policyName(selectedPlan.optString("policy")) + " · " + string(selectedPlan, "explanation"));
    }
    private void refreshWindowTiming() {
        for (int index = 0; index < windows.getChildCount(); index++) {
            View child = windows.getChildAt(index);
            if (!(child instanceof LinearLayout)) continue;
            LinearLayout row = (LinearLayout) child;
            if (row.getChildCount() == 0 || !(row.getChildAt(0) instanceof LinearLayout)) continue;
            LinearLayout values = (LinearLayout) row.getChildAt(0);
            if (values.getChildCount() < 2 || !(values.getChildAt(1) instanceof TextView)) continue;
            TextView label = (TextView) values.getChildAt(1);
            if (!(label.getTag() instanceof JSONObject)) continue;
            JSONObject interval = (JSONObject) label.getTag();
            String timing = interval.optDouble("end") <= now() ? "Elapsed planned window"
                : interval.optDouble("start") <= now() ? "Current planned window" : "Planned OFF";
            label.setText(timing + " · " + hours(interval.optDouble("hours",
                (interval.optDouble("end") - interval.optDouble("start")) / 3600)));
        }
    }
    private String policyName(String value) {
        if ("expensive".equals(value)) return "Expensive-day policy";
        if ("split_peak".equals(value)) return "Two-peak policy";
        if ("normal".equals(value)) return "Normal policy";
        if ("disabled".equals(value)) return "No OFF hours";
        return value.isEmpty() ? "Schedule policy" : value.replace('_', ' ');
    }
    private void showInterval(JSONObject interval) {
        previousInterval.setEnabled(chart.canMove(-1));
        nextInterval.setEnabled(chart.canMove(1));
        String step = PriceChartView.intervalSeconds(selectedPlan) == 900 ? "15-minute interval" : "price interval";
        previousInterval.setContentDescription("Inspect previous " + step);
        nextInterval.setContentDescription("Inspect next " + step);
        if (interval == null) {
            selectedTime.setText("No price intervals yet"); selectedPrice.setText("");
            selectedState.setText("Published values will appear here. No missing prices are estimated."); return;
        }
        selectedTime.setText(window(interval, true));
        selectedPrice.setText(ore(interval.optDouble("price")));
        boolean off = interval.optBoolean("off");
        double average = selectedPlan == null ? Double.NaN : selectedPlan.optDouble("average_price", Double.NaN);
        String comparison = Double.isFinite(average) ? String.format(Locale.getDefault(), " · %+.1f vs day average", (interval.optDouble("price") - average) * 100) : "";
        selectedState.setText((off ? "Planned OFF" : "No planned OFF") + comparison
            + "\nTap, drag or step through each " + step + " · öre/kWh" + sourceNote(interval));
        selectedState.setTextColor(off ? WARNING : MUTED);
    }

    private void details(String firstPage) {
        JSONObject snapshot = energy;
        LinearLayout root = vertical(); root.setPadding(dp(20), dp(6), dp(20), dp(8));
        TextView caption = text("Read-only snapshot · " + time(now(), "HH:mm:ss 'UTC'XXX"), 11, MUTED);
        root.addView(caption); gap(root, 10);
        TextView body = text("", 13, INK);
        body.setTextIsSelectable(true); body.setGravity(Gravity.TOP); body.setPadding(0, dp(12), 0, dp(16));
        ScrollView scroll = new ScrollView(activity); scroll.setFillViewport(true); scroll.addView(body);
        Button[] tabs = new Button[5];
        String[] labels = {"Plans", "Prices", "Worker", "Events", "Raw JSON"};
        for (int index = 0; index < tabs.length; index++) {
            final String page = labels[index];
            tabs[index] = button(page, view -> {
                body.setTypeface(Typeface.create("Prices".equals(page) || "Raw JSON".equals(page) ? "monospace" : "sans-serif", Typeface.NORMAL));
                body.setText(detailText(snapshot, page));
                scroll.scrollTo(0, 0);
                for (int other = 0; other < tabs.length; other++) {
                    boolean active = page.equals(labels[other]);
                    tabs[other].setBackground(background(active ? INK : PALE, 10));
                    tabs[other].setTextColor(active ? Color.WHITE : INK);
                    tabs[other].setSelected(active);
                }
            }, false);
        }
        row(root, tabs[0], tabs[1]); gap(root, 6); row(root, tabs[2], tabs[3], tabs[4]);
        int available = getResources().getDisplayMetrics().heightPixels;
        root.addView(scroll, new LayoutParams(-1, Math.max(dp(200), Math.min(dp(430), available - dp(320)))));
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Energy data").setView(root)
            .setPositiveButton("Close", null).create();
        dialog.show();
        for (int index = 0; index < tabs.length; index++) if (firstPage.equals(labels[index])) tabs[index].performClick();
    }
    private String detailText(JSONObject snapshot, String page) {
        if ("Raw JSON".equals(page)) {
            try { return snapshot.toString(2); } catch (Exception ignored) { return snapshot.toString(); }
        }
        if ("Events".equals(page)) return eventText(snapshot);
        if ("Worker".equals(page)) return workerText(snapshot);
        JSONArray plans = snapshot.optJSONArray("plans");
        if (plans == null || plans.length() == 0) return "No published price plans available.\n\n" + workerText(snapshot);
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < plans.length(); index++) {
            JSONObject plan = plans.optJSONObject(index); if (plan == null) continue;
            if (result.length() > 0) result.append("\n\n──────────────────\n\n");
            result.append(plan.optString("date")).append(" · Europe/Stockholm\n");
            if ("Prices".equals(page)) {
                result.append(PriceChartView.resolution(plan)).append(" spot prices · öre/kWh\nUTC offsets identify repeated DST intervals.\nAmber chart bars = planned OFF.\n\n");
                JSONArray rows = PriceChartView.rows(plan);
                if (rows == null || rows.length() == 0) result.append("No interval data supplied.");
                else for (int slot = 0; slot < rows.length(); slot++) {
                    JSONObject hour = rows.optJSONObject(slot); if (hour == null) continue;
                    result.append(window(hour, true)).append("\n")
                        .append(number(hour, "price") ? ore(hour.optDouble("price")) : "Price unavailable")
                        .append(sourceNote(hour))
                        .append(hour.optBoolean("off") ? " · Planned OFF" : " · No planned OFF").append("\n\n");
                }
            } else {
                result.append(policyName(plan.optString("policy"))).append("\n");
                if (number(plan, "average_price")) result.append("Day average: ").append(ore(plan.optDouble("average_price"))).append("\n");
                result.append("Previous seven complete days: ").append(number(plan, "weekly_average") ? ore(plan.optDouble("weekly_average")) : "unavailable").append("\n");
                result.append("Planned OFF total: ").append(number(plan, "off_hours") ? hours(plan.optDouble("off_hours")) : "unavailable").append("\n");
                JSONArray rows = plan.optJSONArray("windows");
                if (rows == null || rows.length() == 0) result.append("No OFF windows selected.\n");
                else for (int interval = 0; interval < rows.length(); interval++) {
                    JSONObject row = rows.optJSONObject(interval); if (row == null) continue;
                    result.append("\n").append(window(row, true));
                    if (number(row, "hours")) result.append(" · ").append(hours(row.optDouble("hours")));
                    if (number(row, "average_price")) result.append("\nWindow average: ").append(ore(row.optDouble("average_price")));
                    result.append("\n");
                }
                result.append("\n").append(string(plan, "explanation"));
            }
        }
        return result.append("\n\nThese are planned windows. The worker status and event log report software execution; IR provides no appliance feedback.").toString();
    }
    private String workerText(JSONObject snapshot) {
        StringBuilder result = new StringBuilder("WORKER STATUS\n");
        JSONObject status = snapshot.optJSONObject("status");
        if (status == null) result.append("No status supplied.\n");
        else {
            result.append(string(status, "message")).append("\n\n");
            result.append("Clock synchronized this boot: ").append(status.has("clock_ready") ? status.optBoolean("clock_ready") ? "yes" : "no" : "unavailable").append("\n");
            result.append("Scheduler owns an OFF: ").append(status.optBoolean("automation_off") ? "yes" : "no").append("\n");
            result.append("Accounted automatic OFF today: ").append(number(status, "used_off_hours_today") ? hours(status.optDouble("used_off_hours_today")) : "unavailable").append("\n");
            for (String key : new String[]{"paused_until", "recovery_until", "last_refresh", "last_tick"})
                result.append(label(key)).append(": ").append(number(status, key) && status.optDouble(key) > 0 ? time(status.optDouble(key), "yyyy-MM-dd HH:mm:ss 'UTC'XXX") : "none recorded").append("\n");
            for (String key : new String[]{"pause_reason", "control_error", "last_error"})
                result.append(label(key)).append(": ").append(string(status, key).isEmpty() ? "none" : string(status, key)).append("\n");
        }
        result.append("\nCONFIGURATION\n");
        JSONObject config = snapshot.optJSONObject("config");
        if (config != null) {
            Iterator<String> keys = config.keys();
            while (keys.hasNext()) { String key = keys.next(); result.append(label(key)).append(": ").append(config.opt(key)).append("\n"); }
            result.append("Price values in configuration use SEK/kWh; charts use öre/kWh.\n");
        } else result.append("No configuration supplied.\n");
        JSONObject origin = snapshot.optJSONObject("source");
        result.append("\nSOURCE\n");
        if (origin != null) {
            Iterator<String> keys = origin.keys();
            while (keys.hasNext()) { String key = keys.next(); result.append(label(key)).append(": ").append(origin.opt(key)).append("\n"); }
        }
        result.append("\nAutomation runs on the Pi while the phone is closed. Manual controls pause automation for 24 hours. Planned hours are separate from elapsed OFF accounting. No consumption, savings or room temperature is measured.");
        return result.toString();
    }
    private String eventText(JSONObject snapshot) {
        JSONObject status = snapshot.optJSONObject("status");
        JSONArray events = status == null ? null : status.optJSONArray("events");
        StringBuilder result = new StringBuilder("WORKER EVENTS\nNewest recorded event first. Software transmissions do not confirm heat-pump response.\n");
        if (events == null || events.length() == 0) return result.append("\nNo events supplied.").toString();
        for (int index = events.length() - 1; index >= 0; index--) {
            JSONObject event = events.optJSONObject(index); if (event == null) continue;
            result.append("\n").append(time(event.optDouble("at"), "EEE d MMM HH:mm:ss 'UTC'XXX"))
                .append("\n").append(label(event.optString("kind"))).append("\n").append(string(event, "message")).append("\n");
            Iterator<String> keys = event.keys();
            while (keys.hasNext()) {
                String key = keys.next(); if ("at".equals(key) || "kind".equals(key) || "message".equals(key)) continue;
                Object value = event.opt(key);
                if ((key.endsWith("_start") || key.endsWith("_end")) && value instanceof Number)
                    value = time(((Number) value).doubleValue(), "yyyy-MM-dd HH:mm:ss 'UTC'XXX") + " (" + value + ")";
                result.append(label(key)).append(": ").append(value).append("\n");
            }
        }
        return result.toString();
    }
    private String label(String value) {
        String words = value.replace('_', ' ');
        return words.isEmpty() ? words : words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
    }
}
