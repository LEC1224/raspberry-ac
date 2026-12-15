package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;

/** Estimate evidence, signed savings, period history and private source backup. */
final class StatsDashboard extends LinearLayout {
    interface Callback { void configure(); void refresh(); void export(); }
    private final Activity activity;
    private final Callback callback;
    private static final int PINE = Ui.PINE, MINT = Ui.MINT, ACCENT = Ui.GREEN,
        INK = Ui.INK, MUTED = Ui.MUTED, SURFACE = 0xffeff4ef, LINE = Ui.LINE,
        CREAM = 0xffffcd88;
    private final TextView total, energy, description, backup, selected, caveat, preparing, historyNote, freshness, coverage, seriesNote;
    private final Button simple, advancedMode, money, electricity, runningTotal, breakdown;
    private final Spinner periods, grouping;
    private final StatsChartView chart;
    private final HorizontalScrollView timeline;
    private final SharedPreferences preferences;
    private static final String[] GROUP_KEYS = {"sessions", "daily", "weekly", "monthly", "yearly"};
    private static final String[] GROUP_LABELS = {"Per OFF session", "Daily", "Weekly", "Monthly", "Yearly"};
    private JSONObject stats = new JSONObject(), backupState = new JSONObject();
    private boolean simpleMode = true, moneyMode = true;
    private int groupIndex = 1;
    private String periodLabels = "", chartGroup = "";
    private boolean connected;
    private String selectedPeriod = "all";
    private boolean liveStats, revealLatest = true;
    private String syncMessage = "Connecting to refresh estimates…", chartEnd = "";

    StatsDashboard(Activity activity, Callback callback) {
        super(activity); this.activity = activity; this.callback = callback;
        preferences = activity.getSharedPreferences("savings-view", Activity.MODE_PRIVATE);
        simpleMode = preferences.getBoolean("simple", true);
        moneyMode = preferences.getBoolean("money", true);
        groupIndex = Math.max(0, Math.min(4, preferences.getInt("group", 1)));
        setOrientation(VERTICAL);
        LinearLayout hero = card(PINE);
        LinearLayout heroHead = row(hero);
        heading(heroHead, "NET SAVINGS", MINT);
        ImageButton model = Ui.iconButton(activity, "info", "About the savings model", v -> showModel());
        model.setImageDrawable(Ui.icon(activity, "info", MINT, 22)); heroHead.addView(model);
        total = addText(hero, "— SEK", 38, true); total.setTextColor(Color.WHITE);
        total.setFontFeatureSettings("tnum"); total.setIncludeFontPadding(false);
        description = addText(hero, "All tracked time", 13, false); description.setTextColor(0xffd7e8dd);
        LinearLayout facts = row(hero);
        energy = fact(facts, "NET ENERGY"); selected = fact(facts, "AUTO OFF");
        LinearLayout mode = segmented(hero, 0xff244e46);
        simple = button(mode, "Simple", v -> setMode(true));
        simple.setSingleLine(false); simple.setMaxLines(3);
        advancedMode = button(mode, "Advanced", v -> setMode(false));
        LinearLayout history = card(Color.WHITE), chartHead = row(history);
        title(chartHead, "Net history");
        chartHead.addView(Ui.info(activity, "Reading net history",
            "Above zero is a saving; below zero is added cost or electricity use. Missing estimates appear as gaps.\n\n"
            + "Tap a point or choose a period below to inspect its breakdown. Swipe for older points. Weeks begin on Monday. "
            + "Session totals charge controller power during OFF and recovery; calendar totals include all tracked controller runtime."));
        LinearLayout filters = row(history);
        grouping = new Spinner(activity, Spinner.MODE_DIALOG); grouping.setMinimumHeight(dp(48)); grouping.setPrompt("Group history points");
        grouping.setContentDescription("History grouping"); filters.addView(grouping, new LayoutParams(0, -2, 1));
        ArrayAdapter<String> groups = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, GROUP_LABELS);
        groups.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        grouping.setAdapter(groups); grouping.setSelection(groupIndex);
        LinearLayout metric = new LinearLayout(activity); metric.setBackground(Ui.shape(activity, SURFACE, 15));
        metric.setPadding(dp(2), dp(2), dp(2), dp(2));
        filters.addView(metric, new LayoutParams(dp(110), -2));
        money = button(metric, "SEK", v -> { moneyMode = true; saveView(); renderChart(); });
        electricity = button(metric, "kWh", v -> { moneyMode = false; saveView(); renderChart(); });
        seriesNote = addText(history, "", 14, false);
        seriesNote.setPadding(0,dp(14),0,0); seriesNote.setVisibility(View.GONE);
        timeline = new HorizontalScrollView(activity); timeline.setFillViewport(true);
        chart = new StatsChartView(activity, period -> { selectedPeriod = period; saveView(); render(); });
        timeline.addView(chart, new HorizontalScrollView.LayoutParams(dp(280), dp(202)));
        history.addView(timeline, new LayoutParams(-1, -2));
        timeline.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (revealLatest && timeline.isShown() && timeline.getWidth() > 0 && chart.getWidth() > 0) {
                timeline.fullScroll(View.FOCUS_RIGHT); revealLatest = false;
            }
        });
        historyNote = addText(history, "", 12, false);
        separator(history);
        periods = new Spinner(activity, Spinner.MODE_DIALOG); periods.setMinimumHeight(dp(48));
        periods.setPrompt("Select a period"); periods.setContentDescription("Estimate period"); history.addView(periods);
        periods.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) { }
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                JSONArray rows = rows(); JSONObject value = position == 0 ? viewData().optJSONObject("summary") : rows.optJSONObject(rows.length() - position);
                if (value != null && !selectedPeriod.equals(value.optString("period"))) {
                    selectedPeriod = value.optString("period"); saveView(); renderNumbers(value); renderChart();
                }
            }
        });
        runningTotal = button(row(history), "Show running total", v -> { selectedPeriod = "all"; revealLatest = true; render(); });
        breakdown = button(row(history), "Savings breakdown", v -> advanced());
        LinearLayout quality = card(Color.WHITE), coverageHead = row(quality);
        title(coverageHead, "Data coverage");
        coverageHead.addView(Ui.info(activity, "Data coverage", "Estimates only credit recorded, automatic heating shutoffs. The model includes reheating, standby and controller electricity. It does not measure consumption.\n\nStatistics refresh every 30 seconds while open. The current quarter is provisional; saved checkpoints can lag by up to 15 minutes."));
        caveat = addText(quality, "", 15, true);
        freshness = addText(quality, "", 13, false); freshness.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        preparing = addText(quality, "", 13, false); preparing.setTextColor(0xff935514);
        preparing.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        preparing.setVisibility(View.GONE);
        coverage = addText(quality, "", 13, false);
        button(row(quality), "Refresh", v -> callback.refresh());
        LinearLayout source = card(Color.WHITE), backupHead = row(source); title(backupHead, "Phone backup");
        backupHead.addView(Ui.info(activity, "Phone backups", "Prices, weather, settings and command records are copied while the app is open. Saved estimates are available offline. Export a ZIP before uninstalling or clearing app storage to keep a separate copy."));
        backup = addText(source, "No phone backup yet.", 13, false);
        button(row(source), "Export backup", v -> callback.export());
        grouping.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) { }
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (groupIndex != position) { groupIndex = position; selectedPeriod = "all"; periodLabels = ""; saveView(); render(); }
            }
        });
    }

    private void saveView() {
        preferences.edit().putBoolean("simple", simpleMode).putBoolean("money", moneyMode)
            .putInt("group", groupIndex).remove("period").apply();
    }
    void foreground() {
        selectedPeriod = "all"; liveStats = false; revealLatest = true;
        syncMessage = "Connecting to refresh estimates…"; render();
    }
    void shown() { revealLatest = true; timeline.requestLayout(); callback.refresh(); }
    void sync(boolean live, String message) { liveStats = live; syncMessage = message; render(); }
    private void setMode(boolean value) { simpleMode = value; saveView(); render(); }
    private JSONObject viewData() {
        JSONObject result = simpleMode ? stats.optJSONObject("simple") : stats;
        return result == null ? new JSONObject() : result;
    }

    void update(JSONObject stats, JSONObject backup, boolean connected, boolean busy) {
        this.stats = stats == null ? new JSONObject() : stats;
        this.backupState = backup == null ? new JSONObject() : backup;
        this.connected = connected;
        if (!connected) liveStats = false;
        render();
    }
    private JSONArray rows() { JSONArray rows = viewData().optJSONArray(GROUP_KEYS[groupIndex]); return rows == null ? new JSONArray() : rows; }
    private void render() {
        segment(simple, simpleMode, true); segment(advancedMode, !simpleMode, true);
        JSONArray rows = rows(); String[] labels = new String[rows.length() + 1];
        int selection = 0;
        labels[0] = "All tracked time";
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(rows.length() - 1 - i);
            labels[i + 1] = row.optString("label", row.optString("period"));
            if (row.optString("period").equals(selectedPeriod)) selection = i + 1;
        }
        String signature = java.util.Arrays.toString(labels);
        if (!signature.equals(periodLabels)) {
            ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, labels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            periods.setAdapter(adapter); periodLabels = signature;
        }
        periods.setSelection(selection);
        JSONObject value = selection == 0 ? viewData().optJSONObject("summary") : rows.optJSONObject(rows.length() - selection);
        renderNumbers(value);
        renderChart();
        String nextGroup = simpleMode + ":" + groupIndex;
        if (!nextGroup.equals(chartGroup)) { chartGroup = nextGroup; revealLatest = true; timeline.requestLayout(); }
        JSONObject counts = viewData().optJSONObject("history_counts");
        int available = counts == null ? rows.length() : counts.optInt(GROUP_KEYS[groupIndex], rows.length());
        String unit = new String[]{"sessions", "days", "weeks", "months", "years"}[groupIndex];
        historyNote.setText((available > rows.length() ? rows.length() + " of " + available : "" + rows.length()) + " " + unit
            + (groupIndex == 2 ? " · Weeks start Monday" : ""));
        boolean recalculating = stats.optBoolean("preparing");
        preparing.setVisibility(recalculating ? View.VISIBLE : View.GONE);
        preparing.setText(stats.optDouble("computed_at", 0) > 0
            ? "Recalculating estimates… showing last completed result" : "Preparing estimates…");
        caveat.setText(connected && liveStats ? "Live" : stats.has("summary") ? "Saved estimate" : "No saved estimate");
        double through = stats.optDouble("through_at", 0);
        String status = !connected ? "Offline" : syncMessage;
        freshness.setText((through > 0 ? "Through " + timestamp(through) + " · Stockholm" : "")
                + (through > 0 && !status.isEmpty() ? "\n" : "") + status);
        JSONObject quality = viewData().optJSONObject("quality");
        JSONArray warnings = quality == null ? null : quality.optJSONArray("warnings");
        coverage.setVisibility(!simpleMode && warnings != null && warnings.length() > 0 ? View.VISIBLE : View.GONE);
        if (coverage.getVisibility() == View.VISIBLE) coverage.setText(warnings.optString(0)
                + (warnings.length() > 1 ? " · +" + (warnings.length() - 1) + " in breakdown" : ""));
        this.backup.setText(backupState.optString("message", "No phone backup yet.")
            + "\nLast copied source record: " + backupState.optLong("last_id", 0)
            + (stats.optBoolean("provisional_live") ? "\nCurrent quarter provisional" : ""));
    }
    private void showModel() {
        JSONObject config = stats.optJSONObject("config");
        String detail = qualityText(viewData().optJSONObject("quality"));
        String assumptions = simpleMode && config != null ? String.format(Locale.getDefault(),
            "Simple assumes %.0f W of heating and %.0f%% reheating over %.1f h. Missing prices and unfinished reheating use the fallback of %.2f SEK/kWh.\n\n",
            config.optDouble("simple_power_watts", 600), config.optDouble("simple_reheat_percent", 100),
            config.optDouble("recovery_hours", 2), config.optDouble("simple_fallback_sek_per_kwh", 1.5))
            : simpleMode ? "Simple uses fixed pump input and a reheating allowance.\n\n"
            : "Advanced uses outdoor weather, heat loss, cooling time, heat-pump efficiency and later reheating prices. If data or recovery is incomplete, try Simple for a rough estimate.\n\n";
        new AlertDialog.Builder(activity).setTitle(simpleMode ? "Simple savings model" : "Advanced savings model")
            .setMessage(assumptions + "Both models include variable charges and VAT, and count controller power continuously. Savings are modelled from observed automatic heating shutoffs, not a meter or room-temperature history."
            + (detail.isEmpty() ? "" : "\n\n" + detail)).setPositiveButton("Close", null).show();
    }
    private void renderChart() {
        JSONArray values = rows();
        String end = values.length() == 0 ? "" : values.optJSONObject(values.length() - 1).optString("period");
        boolean atEnd = timeline.getScrollX() >= chart.getWidth() - timeline.getWidth() - dp(24);
        if (!end.equals(chartEnd) && atEnd) revealLatest = true;
        chartEnd = end;
        chart.update(values, moneyMode, selectedPeriod);
        boolean missing = values.length() > 0 && chart.completePoints() == 0;
        seriesNote.setVisibility(missing ? View.VISIBLE : View.GONE);
        if (missing) seriesNote.setText(moneyMode ? "No complete cost estimates for these periods." : "No complete energy estimates for these periods.");
        if (revealLatest) timeline.requestLayout();
        segment(money, moneyMode, false); segment(electricity, !moneyMode, false);
    }
    private String timestamp(double at) {
        java.text.SimpleDateFormat date = new java.text.SimpleDateFormat("d MMM yyyy HH:mm:ss", Locale.getDefault());
        date.setTimeZone(java.util.TimeZone.getTimeZone("Europe/Stockholm"));
        return date.format(new java.util.Date((long)(at * 1000)));
    }
    private void renderNumbers(JSONObject value) {
        runningTotal.setVisibility(value != null && !"all".equals(value.optString("period")) ? View.VISIBLE : View.GONE);
        breakdown.setEnabled(value != null); breakdown.setAlpha(value == null ? .45f : 1);
        simple.setText("Simple"); simple.setContentDescription("Simple");
        if (android.os.Build.VERSION.SDK_INT >= 30) simple.setStateDescription(null);
        if (value == null) {
            total.setText("— SEK"); total.setTextColor(Color.WHITE); energy.setText("— kWh"); selected.setText("— h");
            description.setText(connected ? "Preparing estimates…" : "Connect to load estimates"); return;
        }
        selectedPeriod = value.optString("period");
        double net = value.optDouble("net_sek", Double.NaN), kwh = value.optDouble("net_kwh", Double.NaN);
        if (Double.isFinite(net)) {
            String number = String.format(Locale.getDefault(), "%+.2f", net);
            android.text.SpannableString figure = new android.text.SpannableString(number + " SEK");
            figure.setSpan(new android.text.style.RelativeSizeSpan(.48f), number.length(), figure.length(), 0);
            total.setText(figure);
        } else total.setText("— SEK");
        total.setTextColor(Double.isFinite(net) && net < 0 ? CREAM : Color.WHITE);
        energy.setText(Double.isFinite(kwh) ? String.format(Locale.getDefault(), "%+.2f kWh", kwh) : "— kWh");
        String period = selectedPeriod.equals("all") ? "All tracked time" : value.optString("label", selectedPeriod);
        String basis = simpleMode ? "Rough estimate" : "Model estimate";
        if (!simpleMode && !Double.isFinite(net)) {
            if (value.optDouble("unmodelled_off_hours",0) + value.optDouble("unmodelled_recovery_hours",0) > 0)
                basis = "Incomplete heating records";
            else if (value.optDouble("unpriced_hours",0) > 0) basis = "Missing price intervals";
            else if (value.optDouble("pending_rebound_kwh",0) > 0) basis = "Reheating still in progress";
            else basis = "Net cost unavailable";
            JSONObject rough = stats.optJSONObject("simple");
            JSONObject same = rough == null ? null : rough.optJSONObject("summary");
            if (!"all".equals(selectedPeriod)) {
                JSONArray candidates = rough == null ? null : rough.optJSONArray(GROUP_KEYS[groupIndex]); same=null;
                for (int i=0; candidates!=null && i<candidates.length(); i++) {
                    JSONObject candidate=candidates.optJSONObject(i);
                    if(candidate!=null && selectedPeriod.equals(candidate.optString("period"))) {same=candidate;break;}
                }
            }
            double estimate = same == null ? Double.NaN : same.optDouble("net_sek");
            if (Double.isFinite(estimate)) {
                String hint=String.format(Locale.getDefault(), "≈ %+.2f SEK", estimate);
                android.text.SpannableString label=new android.text.SpannableString("Simple\n"+hint);
                label.setSpan(new android.text.style.RelativeSizeSpan(.87f),7,label.length(),0);
                simple.setText(label);
                if (android.os.Build.VERSION.SDK_INT>=30) simple.setStateDescription("Rough estimate: "+hint);
                else simple.setContentDescription("Simple, rough estimate: "+hint);
            }
        }
        description.setText(period + " · " + basis
            + (connected && liveStats ? "" : " · Saved"));
        selected.setText(String.format(Locale.getDefault(), "%.2f h", value.optDouble("off_hours", 0)));
    }
    private void advanced() {
        JSONArray rows = rows(); JSONObject row = null;
        for (int i = 0; i < rows.length(); i++) if (selectedPeriod.equals(rows.optJSONObject(i).optString("period"))) row = rows.optJSONObject(i);
        if (row == null) row = viewData().optJSONObject("summary");
        if (row == null) return;
        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity); body.setOrientation(VERTICAL);
        body.setPadding(dp(20), dp(12), dp(20), dp(18)); scroll.addView(body);
        LinearLayout headline = new LinearLayout(activity); headline.setOrientation(VERTICAL);
        headline.setBackground(Ui.shape(activity, PINE, 16)); headline.setPadding(dp(16),dp(12),dp(16),dp(12));
        body.addView(headline);
        String period = "all".equals(selectedPeriod) ? "All tracked time" : row.optString("label", selectedPeriod);
        TextView caption = addText(headline, period + " · Net estimate", 13, false); caption.setTextColor(MINT);
        TextView net = addText(headline, metric(row, "net_sek", 1, 2, "SEK") + "  /  " + metric(row, "net_kwh", 1, 3, "kWh"), 20, true);
        net.setTextColor(Color.WHITE);
        String[] names = {"Avoided heating", "Reheating", "Controller electricity", "Standby"};
        String[] keys = {"avoided", "rebound", "pi", "standby"};
        double scale = 0;
        for (String key : keys) {
            double n = row.optDouble(key+"_kwh");
            if (Double.isFinite(n)) scale = Math.max(scale, Math.abs(n));
        }
        LinearLayout titleRow = row(body); title(titleRow, "Contributions");
        String notes = "Bars compare the absolute kWh of each contribution on one scale. Signs show how each affects net savings. Cheaper reheating can save money even when it uses all the electricity avoided.\n\n"
            + "Session totals include controller power during OFF and recovery. Calendar totals include all tracked controller runtime. ";
        if (simpleMode) notes += "Simple charges unfinished reheating at the fallback price until later prices arrive.";
        titleRow.addView(Ui.info(activity, "Estimate contributions", notes + "\n\n" + qualityText(viewData().optJSONObject("quality"))));
        for (int i = 0; i < keys.length; i++) {
            int sign = i == 0 ? 1 : -1;
            double used = row.optDouble(keys[i] + "_kwh");
            TextView name = addText(body, names[i], 15, true); name.setPadding(0, dp(7), 0, 0);
            TextView numbers = addText(body, metric(row, keys[i]+"_kwh", sign, 3, "kWh") + "  ·  " + metric(row, keys[i]+"_sek", sign, 2, "SEK"), 14, false);
            numbers.setFontFeatureSettings("tnum");
            if (!Double.isFinite(used)) continue;
            LinearLayout track = new LinearLayout(activity); track.setBackground(Ui.shape(activity, SURFACE, 4));
            track.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            track.setWeightSum(1); body.addView(track, new LayoutParams(-1, dp(5)));
            if (scale > 0 && used != 0) {
                View bar = new View(activity); bar.setBackground(Ui.shape(activity, used * sign >= 0 ? ACCENT : 0xffae7b35, 4));
                track.addView(bar, new LayoutParams(0, -1, (float)(Math.abs(used) / scale)));
            }
        }
        separator(body);
        addText(body, "Unfinished reheating reserve: " + metric(row, "pending_rebound_kwh", -1, 3, "kWh"), 13, false);
        if (simpleMode) {
            addText(body, "Unfinished reheating at fallback: " + unsignedMetric(row, "assumed_rebound_kwh", 3, "kWh")
                + "\nAll fallback-priced energy: " + unsignedMetric(row, "fallback_priced_kwh", 3, "kWh"), 13, false);
        } else {
            if (!row.optBoolean("cost_complete", true)) addText(body, "Known-price subtotal (incomplete): " + metric(row, "known_net_sek", 1, 2, "SEK"), 14, true);
            addText(body, "Unpriced: " + unsignedMetric(row, "unpriced_hours", 2, "h")
                + " · Unmodelled OFF: " + unsignedMetric(row, "unmodelled_off_hours", 2, "h"), 13, false);
        }
        new AlertDialog.Builder(activity).setTitle(simpleMode ? "Simple savings breakdown" : "Advanced savings breakdown").setView(scroll).setPositiveButton("Close", null).show();
    }
    private String metric(JSONObject value, String key, int sign, int digits, String unit) {
        double number = value.optDouble(key, Double.NaN);
        if (!Double.isFinite(number)) return "Pending " + unit;
        return String.format(Locale.getDefault(), (number == 0 ? "%." : "%+.") + digits + "f %s", number == 0 ? 0 : sign * number, unit);
    }
    private String unsignedMetric(JSONObject value, String key, int digits, String unit) {
        double number = value.optDouble(key, Double.NaN);
        return Double.isFinite(number) ? String.format(Locale.getDefault(), "%."+digits+"f %s", number, unit) : "Pending";
    }
    private String qualityText(JSONObject quality) {
        if (quality == null) return "";
        StringBuilder result = new StringBuilder();
        double start = quality.optDouble("coverage_start", 0);
        if (start > 0) {
            java.text.SimpleDateFormat date = new java.text.SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault());
            date.setTimeZone(java.util.TimeZone.getTimeZone("Europe/Stockholm"));
            result.append("Collection began ").append(date.format(new java.util.Date((long)(start * 1000)))).append(" (Stockholm).\n");
        }
        JSONArray warnings = quality.optJSONArray("warnings");
        if (warnings != null) for (int i = 0; i < warnings.length(); i++) result.append(warnings.optString(i)).append(".\n");
        return result.toString().trim();
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout card(int color) {
        LinearLayout card = new LinearLayout(activity); card.setOrientation(VERTICAL); card.setPadding(dp(18), dp(10), dp(18), dp(16));
        card.setBackground(Ui.shape(activity, color, 22));
        LayoutParams params = new LayoutParams(-1, -2); params.bottomMargin = dp(12); addView(card, params); return card;
    }
    private void title(LinearLayout row, String value) {
        TextView title = addText(row, value, 19, true); title.setLayoutParams(new LayoutParams(0, -2, 1));
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
    }
    private void heading(LinearLayout row, String value, int color) {
        TextView title = addText(row, value, 11, true); title.setLetterSpacing(.12f); title.setTextColor(color);
        title.setLayoutParams(new LayoutParams(0, -2, 1));
    }
    private TextView fact(LinearLayout row, String caption) {
        LinearLayout column = new LinearLayout(activity); column.setOrientation(VERTICAL);
        row.addView(column, new LayoutParams(0, -2, 1)); column.setPadding(0, dp(9), dp(4), dp(10));
        TextView label = addText(column, caption, 10, true); label.setLetterSpacing(.10f); label.setTextColor(MINT);
        TextView value = addText(column, "—", 19, true); value.setTextColor(Color.WHITE); value.setFontFeatureSettings("tnum");
        return value;
    }
    private LinearLayout segmented(LinearLayout parent, int fill) {
        LinearLayout row = row(parent); row.setBackground(Ui.shape(activity, fill, 16));
        row.setPadding(dp(3), dp(3), dp(3), dp(3)); return row;
    }
    private void segment(Button item, boolean active, boolean dark) {
        if (item.getTag() != null && item.isSelected() == active) return;
        item.setTag(Boolean.TRUE); item.setSelected(active);
        int fill = active ? (dark ? MINT : PINE) : Color.TRANSPARENT;
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(0x557fa58e), Ui.shape(activity, fill, 13), null));
        item.setTextColor(dark ? (active ? PINE : Color.WHITE) : (active ? Color.WHITE : MUTED));
    }
    private void separator(LinearLayout parent) {
        View rule = new View(activity); rule.setBackgroundColor(LINE); LayoutParams params = new LayoutParams(-1, dp(1));
        params.topMargin = dp(7); params.bottomMargin = dp(4); parent.addView(rule, params);
    }
    private LinearLayout row(LinearLayout parent) { LinearLayout row = new LinearLayout(activity); row.setGravity(Gravity.CENTER_VERTICAL); parent.addView(row, new LayoutParams(-1, -2)); return row; }
    private TextView addText(LinearLayout parent, String value, int size, boolean bold) {
        TextView text = new TextView(activity); text.setText(value); text.setTextSize(size); text.setTextColor(bold ? INK : MUTED);
        text.setPadding(0, dp(2), 0, dp(3)); if (bold) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); parent.addView(text); return text;
    }
    private Button button(LinearLayout parent, String value, View.OnClickListener click) {
        Button button = new Button(activity); button.setText(value); button.setAllCaps(false); button.setTextSize(13);
        button.setMinWidth(0); button.setMinimumWidth(0); button.setMinHeight(dp(48)); button.setPadding(dp(6), dp(6), dp(6), dp(6));
        button.setMinimumHeight(dp(48)); button.setStateListAnimator(null); button.setLetterSpacing(0f);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25116c52), Ui.shape(activity, SURFACE, 13), null));
        button.setTextColor(ACCENT); button.setOnClickListener(click); parent.addView(button, new LayoutParams(0, -2, 1)); return button;
    }
}
