package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MainActivity extends Activity implements AcClient.Listener {
    private static final int INK = Color.rgb(20, 43, 53), MUTED = Color.rgb(94, 115, 123);
    private static final int TEAL = Color.rgb(8, 127, 121), PALE = Color.rgb(229, 242, 239);
    private static final int PAPER = Color.rgb(242, 245, 245), AMBER = Color.rgb(233, 162, 59);
    private final List<Button> controls = new ArrayList<>();
    private final Map<String, Button> modes = new LinkedHashMap<>();
    private final List<Button> tabs = new ArrayList<>();
    private AcClient client;
    private JSONObject state = new JSONObject(), energy = new JSONObject();
    private boolean connected, busy;
    private TextView status, rememberedPower, modeTitle, source, swingState, remoteSummary;
    private TextView systemStatus, systemState, systemEnergy;
    private Button pair, minus, plus, fan, eco, highPower;
    private SetpointView setpoint;
    private EnergyDashboard dashboard;
    private EnergyDialog energyDialog;
    private LinearLayout[] pages;
    private ScrollView scroll;
    private int selectedPage;
    private final int[] pageScroll = new int[3];

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        client = new AcClient(this, this);
        buildUi();
        if (saved != null) showPage(saved.getInt("page", 0));
    }
    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putInt("page", selectedPage);
        super.onSaveInstanceState(saved);
    }
    @Override protected void onResume() {
        super.onResume();
        if (needsLocalPermission()) {
            connection("Allow local network access to find your Pi", false, false, false);
            requestPermissions(new String[]{"android.permission.ACCESS_LOCAL_NETWORK"}, 37);
        } else client.start();
    }
    private boolean needsLocalPermission() {
        return Build.VERSION.SDK_INT >= 37 && getApplicationInfo().targetSdkVersion >= 37
            && checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != PackageManager.PERMISSION_GRANTED;
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 37 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) client.start();
        else if (request == 37) connection("Allow local network access in app Settings", false, false, false);
    }
    @Override protected void onPause() {
        connected = busy = false;
        if (energyDialog != null) energyDialog.failed();
        updateEnabled();
        updateEnergy();
        client.stop();
        super.onPause();
    }
    @Override protected void onDestroy() {
        if (energyDialog != null) energyDialog.dismiss();
        client.close();
        super.onDestroy();
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception ignored) { return "unknown"; }
    }
    private TextView text(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextSize(size); view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL); view.setFontFeatureSettings("tnum");
        view.setLineSpacing(dp(2), 1);
        return view;
    }
    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private GradientDrawable background(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color); drawable.setCornerRadius(dp(radius));
        return drawable;
    }
    private void gap(LinearLayout parent, int height) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height)));
    }
    private Button button(String label, View.OnClickListener click, boolean control) {
        Button view = new Button(this);
        view.setText(label); view.setTextSize(14); view.setAllCaps(false);
        view.setMinWidth(0); view.setMinimumWidth(0);
        view.setMinHeight(dp(48)); view.setMinimumHeight(dp(48));
        view.setPadding(dp(10), dp(7), dp(10), dp(7));
        view.setStateListAnimator(null);
        paintButton(view, PALE, INK);
        view.setOnClickListener(click);
        if (control) controls.add(view);
        return view;
    }
    private void paintButton(Button button, int fill, int ink) {
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25087F79), background(fill, 14), null));
        button.setTextColor(ink);
    }
    private void row(LinearLayout parent, Button... buttons) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int index = 0; index < buttons.length; index++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (index != 0) params.leftMargin = dp(8);
            row.addView(buttons[index], params);
        }
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }
    private LinearLayout card(LinearLayout parent, boolean dark) {
        LinearLayout result = column();
        result.setPadding(dp(20), dp(20), dp(20), dp(20));
        result.setBackground(background(dark ? INK : Color.WHITE, 22));
        parent.addView(result, new LinearLayout.LayoutParams(-1, -2));
        return result;
    }
    private void label(LinearLayout parent, String title) {
        TextView label = text(title, 11, MUTED);
        label.setLetterSpacing(0.1f); label.setTypeface(null, Typeface.BOLD);
        parent.addView(label); gap(parent, 12);
    }
    private void pageHeading(LinearLayout parent, String title, String subtitle) {
        TextView heading = text(title, 28, INK);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        parent.addView(heading); gap(parent, 3);
        parent.addView(text(subtitle, 13, MUTED)); gap(parent, 18);
    }

    private void buildUi() {
        LinearLayout root = column(); root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        LinearLayout header = column();
        header.setPadding(dp(20), dp(12), dp(20), dp(10));
        LinearLayout brand = new LinearLayout(this); brand.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Raspberry AC", 23, INK); title.setTypeface(null, Typeface.BOLD);
        brand.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView local = text("LOCAL / IR", 10, TEAL); local.setLetterSpacing(0.1f);
        local.setTypeface(null, Typeface.BOLD); brand.addView(local);
        header.addView(brand); gap(header, 6);
        status = text("Finding your Pi…", 12, MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(status);
        pair = button("Pair with your Pi", view -> pairingDialog(), false);
        header.addView(pair, new LinearLayout.LayoutParams(-1, -2)); pair.setVisibility(View.GONE);
        gap(header, 12);
        LinearLayout nav = new LinearLayout(this);
        nav.setPadding(dp(4), dp(4), dp(4), dp(4)); nav.setBackground(background(Color.rgb(225, 232, 233), 18));
        String[] names = {"Energy", "Remote", "System"};
        for (int i = 0; i < names.length; i++) {
            final int page = i;
            Button tab = button(names[i], view -> showPage(page), false);
            tab.setTypeface(null, Typeface.BOLD);
            tabs.add(tab); nav.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
        header.addView(nav); root.addView(header);
        scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setClipToPadding(false);
        scroll.setPadding(dp(16), dp(10), dp(16), dp(24));
        LinearLayout content = column(); scroll.addView(content);
        pages = new LinearLayout[]{column(), column(), column()};
        for (LinearLayout page : pages) content.addView(page, new LinearLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        pageHeading(pages[0], "Energy overview", "Spot prices and automatic OFF windows.");
        dashboard = new EnergyDashboard(this, new EnergyDashboard.Callback() {
            @Override public void configure() { energyDialog(); }
            @Override public void pause() { client.pauseEnergy(energyPaused() ? 0 : 24); }
        });
        pages[0].addView(dashboard);
        buildRemote(pages[1]); buildSystem(pages[2]);
        setContentView(root); showPage(0); updateEnabled(); updateEnergy();
    }

    private void showPage(int page) {
        if (page < 0 || page >= pages.length) page = 0;
        pageScroll[selectedPage] = scroll.getScrollY(); selectedPage = page;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
            tabs.get(i).setSelected(i == page);
            paintButton(tabs.get(i), i == page ? INK : Color.TRANSPARENT, i == page ? Color.WHITE : MUTED);
        }
        final int y = pageScroll[page]; scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void buildRemote(LinearLayout content) {
        pageHeading(content, "Climate remote", "Commands go directly to your Pi over Wi-Fi.");
        LinearLayout hero = card(content, true);
        TextView kicker = text("LAST KNOWN SETTINGS", 11, Color.rgb(157, 185, 191));
        kicker.setLetterSpacing(.1f); hero.addView(kicker); gap(hero, 10);
        LinearLayout modeRow = new LinearLayout(this); modeRow.setGravity(Gravity.CENTER_VERTICAL);
        modeTitle = text("Waiting for the Pi", 24, Color.WHITE); modeTitle.setTypeface(null, Typeface.BOLD);
        modeRow.addView(modeTitle, new LinearLayout.LayoutParams(0, -2, 1));
        rememberedPower = text("—", 12, AMBER); rememberedPower.setTypeface(null, Typeface.BOLD);
        modeRow.addView(rememberedPower); hero.addView(modeRow); gap(hero, 10);
        LinearLayout temperatureRow = new LinearLayout(this); temperatureRow.setGravity(Gravity.CENTER_VERTICAL);
        minus = button("−", view -> client.send("temperature", state.optInt("temp", 23) - 1), true);
        plus = button("+", view -> client.send("temperature", state.optInt("temp", 23) + 1), true);
        minus.setTextSize(26); plus.setTextSize(26);
        minus.setContentDescription("Decrease temperature"); plus.setContentDescription("Increase temperature");
        paintButton(minus, 0xff29434d, Color.WHITE); paintButton(plus, 0xff29434d, Color.WHITE);
        temperatureRow.addView(minus, new LinearLayout.LayoutParams(dp(48), dp(52)));
        setpoint = new SetpointView(this);
        temperatureRow.addView(setpoint, new LinearLayout.LayoutParams(0, dp(182), 1));
        temperatureRow.addView(plus, new LinearLayout.LayoutParams(dp(48), dp(52)));
        hero.addView(temperatureRow);
        remoteSummary = text("Fan —  ·  Swing —", 13, 0xffbbced2); remoteSummary.setGravity(Gravity.CENTER);
        hero.addView(remoteSummary); gap(hero, 18);
        Button on = button("Turn on", view -> client.send("on", null), true); paintButton(on, TEAL, Color.WHITE);
        Button off = button("Turn off", view -> client.send("off", null), true); paintButton(off, 0xff29434d, Color.WHITE);
        row(hero, on, off); gap(content, 14);

        LinearLayout operation = card(content, false); label(operation, "OPERATING MODE");
        for (String mode : new String[]{"heat", "cool", "auto", "dry", "fan"})
            modes.put(mode, button(capitalize(mode), view -> client.send("mode", mode), true));
        row(operation, modes.get("heat"), modes.get("cool"), modes.get("auto")); gap(operation, 8);
        row(operation, modes.get("dry"), modes.get("fan")); gap(operation, 10);
        operation.addView(text("A mode change turns power on and clears ECO / Hi Power.", 12, MUTED)); gap(operation, 16);
        fan = button("Fan: Auto", view -> fanDialog(), true); row(operation, fan); gap(content, 14);

        LinearLayout airflow = card(content, false); label(airflow, "AIRFLOW & LOUVRE");
        swingState = text("Swing: unknown", 14, MUTED); airflow.addView(swingState); gap(airflow, 12);
        row(airflow, button("Swing on", view -> client.send("swing", "on"), true),
            button("Swing off", view -> client.send("swing", "off"), true)); gap(airflow, 8);
        row(airflow, button("Toggle swing", view -> client.send("swing", "toggle"), true),
            button("Fix / step", view -> client.send("fix", null), true)); gap(content, 14);

        LinearLayout features = card(content, false); label(features, "PERFORMANCE");
        eco = button("ECO", view -> client.send("eco", "eco".equals(state.optString("boost")) ? "off" : "on"), true);
        highPower = button("Hi Power", view -> client.send("hi-power", "hi-power".equals(state.optString("boost")) ? "off" : "on"), true);
        row(features, eco, highPower); gap(features, 10);
        features.addView(text("Available in Auto, Heat and Cool.", 12, MUTED)); gap(content, 16);
        source = text("", 12, MUTED); content.addView(source); gap(content, 8);
        content.addView(text("Manual controls pause price automation for 24 hours. The heat pump cannot report its settings; handset changes appear when the Pi receives them.", 12, MUTED));
    }

    private void buildSystem(LinearLayout content) {
        pageHeading(content, "System & data", "The evidence behind the dashboard.");
        LinearLayout connection = card(content, false); label(connection, "CONNECTION");
        systemStatus = text("Finding your Pi…", 17, INK); connection.addView(systemStatus); gap(connection, 12);
        row(connection, button("Reconnect", view -> client.reconnect(), false),
            button("Connection details", view -> connectionDetails(), false)); gap(connection, 10);
        connection.addView(text("Automatic discovery · Identity-checked Pi · Local network", 12, MUTED)); gap(content, 14);
        LinearLayout telemetry = card(content, false); label(telemetry, "SCHEDULER HEALTH");
        systemEnergy = text("Connect to load worker diagnostics.", 14, INK); telemetry.addView(systemEnergy); gap(content, 14);
        LinearLayout ir = card(content, false); label(ir, "IR STATE PROVENANCE");
        systemState = text("No saved settings yet.", 14, INK); ir.addView(systemState); gap(ir, 12);
        row(ir, button("Inspect state JSON", view -> jsonDialog("Last known IR state", state), false)); gap(content, 14);
        LinearLayout about = card(content, false); label(about, "ABOUT THIS CONTROLLER");
        about.addView(text("Raspberry AC  " + appVersion(), 17, INK)); gap(about, 8);
        about.addView(text("Toshiba WH-TG01NE · Raspberry Pi 3 B+\n38 kHz infrared · Europe/Stockholm\nNo appliance feedback or room-temperature sensor.\nSpot prices exclude supplier fees, grid fees and taxes. Price shifting does not measure consumption or savings.", 13, MUTED)); gap(about, 16);
        row(about, button("Forget pairing", view -> new AlertDialog.Builder(this).setTitle("Forget this Pi?")
            .setMessage("You'll need a new pairing code to connect again.").setNegativeButton("Keep pairing", null)
            .setPositiveButton("Forget", (dialog, which) -> client.forget()).show(), false));
    }
    private void connectionDetails() {
        new AlertDialog.Builder(this).setTitle("Connection details")
            .setMessage("App " + appVersion() + "\n\n" + client.connectionDetails()).setPositiveButton("Close", null).show();
    }
    private void jsonDialog(String title, JSONObject object) {
        String value;
        try { value = object.toString(2); } catch (Exception ignored) { value = object.toString(); }
        TextView data = text(value, 12, INK); data.setTypeface(Typeface.MONOSPACE); data.setTextIsSelectable(true);
        data.setPadding(dp(20), dp(12), dp(20), dp(16));
        ScrollView scroll = new ScrollView(this); scroll.addView(data);
        new AlertDialog.Builder(this).setTitle(title).setView(scroll).setPositiveButton("Close", null).show();
    }
    private String capitalize(String value) {
        return value.isEmpty() ? value : value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1);
    }
    private void selected(Button view, boolean selected) {
        paintButton(view, selected ? TEAL : PALE, selected ? Color.WHITE : INK);
        view.setSelected(selected);
    }
    private void updateEnabled() {
        boolean enabled = connected && !busy && state.has("temp");
        for (Button control : controls) { control.setEnabled(enabled); control.setAlpha(enabled ? 1f : .38f); }
        int temp = state.optInt("temp", 23);
        minus.setEnabled(enabled && temp > 17); plus.setEnabled(enabled && temp < 30);
        minus.setAlpha(minus.isEnabled() ? 1 : .38f); plus.setAlpha(plus.isEnabled() ? 1 : .38f);
        boolean dry = state.optString("mode").equals("dry");
        fan.setEnabled(enabled && !dry); fan.setAlpha(fan.isEnabled() ? 1 : .38f);
        boolean features = enabled && !dry && !state.optString("mode").equals("fan");
        eco.setEnabled(features); highPower.setEnabled(features);
        eco.setAlpha(features ? 1 : .38f); highPower.setAlpha(features ? 1 : .38f);
        if (dashboard != null) dashboard.update(energy, connected, busy);
        if (energyDialog != null) energyDialog.setAvailable(connected && !busy);
    }
    @Override public void connection(String message, boolean connected, boolean canPair, boolean busy) {
        this.connected = connected; this.busy = busy;
        status.setText(message);
        status.setTextColor(connected ? TEAL : MUTED);
        systemStatus.setText(message);
        pair.setVisibility(canPair ? View.VISIBLE : View.GONE); pair.setEnabled(canPair && !busy);
        if (!connected && energyDialog != null) energyDialog.failed();
        updateEnabled(); updateEnergy();
    }
    @Override public void state(JSONObject value) {
        state = value;
        boolean known = state.has("temp"); setpoint.update(state.optInt("temp", 23), known);
        if (known) {
            modeTitle.setText(capitalize(state.optString("mode")));
            rememberedPower.setText(state.optBoolean("power") ? "LAST: ON" : "LAST: OFF");
            rememberedPower.setTextColor(state.optBoolean("power") ? 0xff7bdfc8 : AMBER);
            String speed = capitalize(state.optString("fan", "auto"));
            fan.setText("Fan: " + speed + (state.optString("mode").equals("dry") ? " (dry mode)" : "  ▾"));
            String swing = state.isNull("swing") ? "unknown" : state.optString("swing");
            swingState.setText("Swing: " + swing); remoteSummary.setText("Fan " + speed + "  ·  Swing " + swing);
            String origin = state.optString("source");
            String from = origin.equals("remote") ? "Original remote" : origin.equals("pi") ? "Pi controller"
                : origin.equals("scheduler") ? "Price schedule" : "Default settings";
            String provenance = "Last known · " + from + "\n" + timestamp(state.optDouble("updated_at", 0));
            source.setText(provenance);
            systemState.setText(capitalize(state.optString("mode")) + " · " + state.optInt("temp") + " °C · Fan " + speed
                + "\nLast power command: " + (state.optBoolean("power") ? "ON" : "OFF") + "\nSwing: " + swing
                + " · Feature: " + state.optString("boost", "none") + "\n" + provenance);
        } else {
            modeTitle.setText("Waiting for the Pi"); rememberedPower.setText("—"); fan.setText("Fan: Auto");
            swingState.setText("Swing: unknown"); remoteSummary.setText("Fan —  ·  Swing —"); source.setText("");
            systemState.setText("No saved settings yet.");
        }
        for (Map.Entry<String, Button> mode : modes.entrySet()) selected(mode.getValue(), mode.getKey().equals(state.optString("mode")));
        selected(eco, "eco".equals(state.optString("boost"))); selected(highPower, "hi-power".equals(state.optString("boost")));
        updateEnabled();
    }
    @Override public void energy(JSONObject value) {
        energy = value; if (energyDialog != null) energyDialog.saved(); updateEnergy(); updateEnabled();
    }
    private boolean energyPaused() {
        JSONObject status = energy.optJSONObject("status");
        return status != null && status.optDouble("paused_until", 0) > System.currentTimeMillis() / 1000.;
    }
    private String timestamp(double seconds) {
        if (seconds <= 0 || !Double.isFinite(seconds)) return "Not available";
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("EEE d MMM HH:mm:ss 'UTC'XXX", Locale.getDefault());
        format.setTimeZone(java.util.TimeZone.getTimeZone("Europe/Stockholm"));
        return format.format(new Date((long) (seconds * 1000)));
    }
    private void updateEnergy() {
        if (dashboard == null) return;
        dashboard.update(energy, connected, busy);
        JSONObject details = energy.optJSONObject("status");
        if (details == null) { systemEnergy.setText("Connect to load worker diagnostics."); return; }
        StringBuilder lines = new StringBuilder(connected ? "Live Pi status" : "Saved data · Offline");
        lines.append("\nClock: ").append(details.optBoolean("clock_ready") ? "Synchronized" : "Waiting for synchronization");
        lines.append("\nPrice refresh: ").append(timestamp(details.optDouble("last_refresh", 0)));
        lines.append("\nWorker tick: ").append(timestamp(details.optDouble("last_tick", 0)));
        lines.append(String.format(Locale.getDefault(), "\nAccounted OFF today: %.2f h", details.optDouble("used_off_hours_today", 0)));
        lines.append("\nScheduler-owned OFF: ").append(details.optBoolean("automation_off") ? "Yes (command record)" : "No");
        if (details.optDouble("recovery_until", 0) > 0) lines.append("\nRecovery deadline: ").append(timestamp(details.optDouble("recovery_until")));
        for (String key : new String[]{"pause_reason", "control_error", "last_error"})
            if (!details.isNull(key) && !details.optString(key).isEmpty()) lines.append("\n").append(key.replace('_', ' ')).append(": ").append(details.optString(key));
        systemEnergy.setText(lines.toString());
    }
    private void energyDialog() {
        if (!connected || busy || energyDialog != null) return;
        JSONObject config = energy.optJSONObject("config"); if (config == null) return;
        energyDialog = new EnergyDialog(this, config, new EnergyDialog.Callback() {
            @Override public void save(JSONObject value) { client.saveEnergy(value); }
            @Override public void closed() { energyDialog = null; }
        });
        energyDialog.show(true); client.refreshEnergy();
    }
    @Override public void error(String message) {
        if (energyDialog != null) energyDialog.failed(); Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
    private void pairingDialog() {
        EditText code = new EditText(this); code.setSingleLine(true); code.setHint("8-character pairing code");
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setFilters(new InputFilter[]{new InputFilter.AllCaps(), new InputFilter.LengthFilter(8)});
        code.setPadding(dp(20), dp(16), dp(20), dp(16));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Pair with your Pi")
            .setMessage("Enter your pairing code once. The app will find this Pi automatically next time.")
            .setView(code).setNegativeButton("Cancel", null).setPositiveButton("Pair", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = code.getText().toString().trim();
            if (value.length() != 8) { code.setError("Enter all 8 characters"); return; }
            client.pair(value); dialog.dismiss();
        })); dialog.show();
    }
    private void fanDialog() {
        String[] values = {"auto", "1", "2", "3", "4", "5", "quiet"};
        String[] labels = {"Auto", "1 · Low", "2", "3", "4", "5 · High", "Quiet"};
        int checked = 0;
        for (int index = 0; index < values.length; index++) if (values[index].equals(state.optString("fan"))) checked = index;
        new AlertDialog.Builder(this).setTitle("Fan speed").setSingleChoiceItems(labels, checked,
            (dialog, which) -> { client.send("fan", values[which]); dialog.dismiss(); }).setNegativeButton("Cancel", null).show();
    }
}
