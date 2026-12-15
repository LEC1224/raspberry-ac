package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.content.Intent;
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
import android.widget.ImageButton;
import android.widget.ImageView;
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
    private static final int INK = Ui.INK, MUTED = Ui.MUTED, TEAL = Ui.GREEN, PALE = 0xffeaf1e9;
    private static final int PAPER = Ui.PAPER, AMBER = 0xffffd192;
    private static final int ENERGY=0, STATS=1, REMOTE=2, SYSTEM=3, HOME=4;
    private View brandLogo, back;
    private Button quickMinus, quickPlus, quickFan;
    private TextView quickTarget, quickRoom, netSavings, plannedSavings;
    private android.widget.Switch schedule;
    private ProfilePicker homeProfiles;
    private ScheduleStrip forecast;
    private SavingsStrip savings;
    private final List<Button> controls = new ArrayList<>();
    private final Map<String, Button> modes = new LinkedHashMap<>();
    private AcClient client;
    private JSONObject state = new JSONObject(), energy = new JSONObject(), stats = new JSONObject(), backup = new JSONObject();
    private boolean connected, busy;
    private TextView status, rememberedPower, modeTitle, source, swingState, remoteSummary;
    private TextView systemStatus, systemState, systemEnergy, workerClock, workerOff, workerTick, workerRefresh, workerTotal, workerRecovery;
    private LinearLayout workerMetrics;
    private View connectionDot;
    private Button pair, minus, plus, fan, eco, highPower;
    private PresenceProfiles profiles;
    private ProfilePicker remoteProfiles;
    private SetpointView setpoint;
    private EnergyDashboard dashboard;
    private EnergyDialog energyDialog;
    private ComfortDialog comfortDialog;
    private RoomClimateView energyRoom, remoteRoom;
    private StatsDashboard statsDashboard;
    private StatsDialog statsDialog;
    private SettingsPanel settingsPanel;
    private ProfileDialog profileDialog;
    private LinearLayout[] pages;
    private ScrollView scroll;
    private int selectedPage = HOME;
    private final int[] pageScroll = new int[5];

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        profiles = new PresenceProfiles(this);
        client = new AcClient(this, this);
        buildUi();
        if (saved != null) showPage(saved.getInt("page", HOME));
    }
    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putInt("page", selectedPage);
        super.onSaveInstanceState(saved);
    }
    @Override protected void onResume() {
        super.onResume();
        statsDashboard.foreground();
        if (profiles.prefs.getBoolean(PresenceProfiles.TRACK,false)) {
            if (HomeZone.read(profiles.prefs).configured() && ArrivalMonitor.allowed(this)) startTracking();
            else disableTracking();
        }
        if (needsLocalPermission()) {
            connection("Allow local network access to find your controller", false, false, false);
            requestPermissions(new String[]{"android.permission.ACCESS_LOCAL_NETWORK"}, 37);
        } else client.start();
    }
    private void configureTracking(boolean enabled) {
        if (!enabled) { disableTracking(); return; }
        if (!client.remoteSettings().configured() || !profiles.prefs.contains("token")) {
            disableTracking();
            Toast.makeText(this,"Para telefonen och konfigurera Remote access innan du aktiverar platsautomatiken.",Toast.LENGTH_LONG).show();
            return;
        }
        if (ArrivalMonitor.allowed(this)) { startTracking(); return; }
        ArrayList<String> permissions = new ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
            permissions.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permissions.add(android.Manifest.permission.POST_NOTIFICATIONS);
        if (!permissions.isEmpty()) requestPermissions(permissions.toArray(new String[0]), 41);
        else trackingDenied();
    }
    private void trackingDenied() {
        disableTracking();
        Toast.makeText(this,"Tillåt exakt plats och aviseringar för Raspberry AC i Androids inställningar.",Toast.LENGTH_LONG).show();
    }
    private void disableTracking() {
        android.content.SharedPreferences.Editor edit = profiles.prefs.edit().putBoolean(PresenceProfiles.TRACK,false);
        ArrivalMonitor.clearVisit(edit);
        edit.putString(ArrivalMonitor.GENERATION,java.util.UUID.randomUUID().toString()).apply();
        ArrivalReceiver.unregister(this);
        stopService(new Intent(this,ArrivalService.class));
        android.app.NotificationManager n = getSystemService(android.app.NotificationManager.class);
        n.cancel(ArrivalMonitor.WATCH_ID); n.cancel(ArrivalMonitor.EVENT_ID);
    }
    private void startTracking() {
        profiles.prefs.edit().putBoolean(PresenceProfiles.TRACK,true).apply();
        try {
            if (ArrivalMonitor.background(this)) {
                stopService(new Intent(this,ArrivalService.class));
                ArrivalReceiver.register(this,new ArrivalMonitor(this));
            } else {
                ArrivalReceiver.unregister(this);
                getSystemService(android.app.NotificationManager.class).cancel(ArrivalMonitor.WATCH_ID);
                startForegroundService(new Intent(this,ArrivalService.class));
            }
        } catch (IllegalArgumentException | IllegalStateException | SecurityException error) {
            disableTracking();
            Toast.makeText(this,"Kunde inte starta platsautomatiken. Kontrollera platsinställningarna.",Toast.LENGTH_LONG).show();
        }
    }

    void backgroundSettings() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION,
                android.Manifest.permission.ACCESS_FINE_LOCATION},43);
        } else if (Build.VERSION.SDK_INT == 29 && !ArrivalMonitor.background(this)) {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_BACKGROUND_LOCATION},44);
        } else {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package",getPackageName(),null)));
        }
    }

    private boolean needsLocalPermission() {
        return Build.VERSION.SDK_INT >= 37 && getApplicationInfo().targetSdkVersion >= 37
            && checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != PackageManager.PERMISSION_GRANTED;
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 42 && profileDialog != null && profileDialog.dialog.isShowing()) {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                profileDialog.zone.locate();
            else profileDialog.zone.finished("Platsåtkomst saknas. Välj hemplats på kartan.");
            return;
        }
        if (request == 43 && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            backgroundSettings(); return;
        }
        if (request == 41) {
            if (ArrivalMonitor.allowed(this)) startTracking(); else trackingDenied();
            return;
        }
        if (request == 37 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) client.start();
        else if (request == 37) connection("Allow local network access in app Settings", false, false, false);
    }
    @Override protected void onPause() {
        connected = busy = false;
        if (energyDialog != null) energyDialog.failed();
        if (comfortDialog != null) comfortDialog.failed();
        if (statsDialog != null) statsDialog.failed();
        updateEnabled();
        updateEnergy();
        client.stop();
        if (client.esp32) AcWidgets.redraw(this);
        super.onPause();
    }
    @Override protected void onDestroy() {
        if (profileDialog != null) profileDialog.dialog.dismiss();
        if (settingsPanel != null) settingsPanel.dismiss();
        if (energyDialog != null) energyDialog.dismiss();
        if (comfortDialog != null) comfortDialog.dismiss();
        if (statsDialog != null) statsDialog.dismiss();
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
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30116c52), background(fill, 14), null));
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
        result.setBackground(background(dark ? Ui.PINE : Color.WHITE, 22));
        parent.addView(result, new LinearLayout.LayoutParams(-1, -2));
        return result;
    }
    private void label(LinearLayout parent, String title) {
        TextView label = text(title, 11, MUTED);
        label.setLetterSpacing(0.1f); label.setTypeface(null, Typeface.BOLD);
        parent.addView(label); gap(parent, 12);
    }
    private void pageHeading(LinearLayout parent, String title) {
        TextView heading = text(title, 28, INK);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); heading.setLetterSpacing(-.032f);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        parent.addView(heading); gap(parent, 12);
    }

    private void buildUi() {
        LinearLayout root = column(); root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        LinearLayout header = column();
        header.setPadding(dp(18), dp(4), dp(12), dp(4));
        LinearLayout brand = new LinearLayout(this); brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this); logo.setScaleType(ImageView.ScaleType.CENTER);
        logo.setImageDrawable(Ui.icon(this,"brand",Ui.MINT,26)); logo.setBackground(background(Ui.PINE,12));
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        brand.addView(logo, new LinearLayout.LayoutParams(dp(40),dp(40)));
        brandLogo = logo;
        back = Ui.iconButton(this,"chevron","Back",v -> onBackPressed());
        back.setRotation(180); brand.addView(back,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout identity = column(); identity.setPadding(dp(10),0,dp(4),0);
        TextView title = text(client.esp32 ? "ESP32 AC" : "Raspberry AC", 17, INK); title.setTypeface(null, Typeface.BOLD);
        identity.addView(title);
        LinearLayout connectionLine = new LinearLayout(this); connectionLine.setGravity(Gravity.CENTER_VERTICAL);
        connectionDot = new View(this); connectionDot.setBackground(background(MUTED,4));
        connectionLine.addView(connectionDot, new LinearLayout.LayoutParams(dp(6),dp(6)));
        status = text("Finding your controller…", 12, MUTED); status.setPadding(dp(5),0,0,0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        connectionLine.addView(status); identity.addView(connectionLine);
        brand.addView(identity, new LinearLayout.LayoutParams(0,-2,1));
        settingsPanel = new SettingsPanel(this, this::energyDialog, this::comfortDialog, this::statsDialog,
            () -> RemoteDialog.show(this, client), () -> profileDialog = new ProfileDialog(this, profiles, this::configureTracking), () -> { settingsPanel.dismiss(); showPage(SYSTEM); });
        ImageButton gear = Ui.iconButton(this,"settings","Settings",v -> { updateSettingsPanel(); settingsPanel.show(); });
        gear.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30116c52),background(Color.WHITE,24),null));
        brand.addView(gear,new LinearLayout.LayoutParams(dp(48),dp(48)));
        header.addView(brand); root.addView(header);
        pair = button("Pair with your controller", view -> pairingDialog(), false);
        header.addView(pair, new LinearLayout.LayoutParams(-1, -2)); pair.setVisibility(View.GONE);
        scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setClipToPadding(false);
        scroll.setPadding(dp(16), dp(8), dp(16), dp(20));
        LinearLayout content = column(); scroll.addView(content);
        pages = new LinearLayout[]{column(), column(), column(), column(), column()};
        for (LinearLayout page : pages)
            content.addView(page, new LinearLayout.LayoutParams(-1,-2,page==pages[HOME]?1f:0f));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHeading(pages[0], "Energy overview");
        energyRoom = new RoomClimateView(this);
        dashboard = new EnergyDashboard(this, paused -> client.pauseEnergy(paused));
        dashboard.setRoomCard(energyRoom);
        pages[0].addView(dashboard);
        pageHeading(pages[1], "Savings estimates");
        statsDashboard = new StatsDashboard(this, new StatsDashboard.Callback() {
            @Override public void configure() { statsDialog(); }
            @Override public void refresh() { client.refreshStats(); }
            @Override public void export() { exportStats(); }
        });
        pages[1].addView(statsDashboard);
        buildRemote(pages[2]); buildSystem(pages[3]);
        buildHome(pages[HOME]);
        setContentView(root); showPage(HOME); updateEnabled(); updateEnergy();
    }

    private void showPage(int page) {
        if (page < 0 || page >= pages.length) page = HOME;
        pageScroll[selectedPage] = scroll.getScrollY(); selectedPage = page;
        scroll.setPadding(dp(16),dp(8),dp(16),dp(page==HOME?8:20));
        for (int i = 0; i < pages.length; i++) pages[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
        back.setVisibility(page == HOME ? View.GONE : View.VISIBLE);
        brandLogo.setVisibility(page == HOME ? View.VISIBLE : View.GONE);
        if (page == HOME) updateHome();
        final int y = pageScroll[page]; scroll.post(() -> scroll.scrollTo(0, y));
        if (page == 1) statsDashboard.shown();
    }
    @Override public void onBackPressed() {
        if (selectedPage == SYSTEM) { showPage(HOME); updateSettingsPanel(); settingsPanel.show(); }
        else if (selectedPage != HOME) showPage(HOME);
        else super.onBackPressed();
    }

    private LinearLayout homeCard(LinearLayout page,String title,String icon,int destination) {
        boolean dark=destination==REMOTE;
        LinearLayout card=card(page,dark);
        // Keep natural heights in a scrolling viewport. On taller displays use spare
        // height for the price curve and temperature controls, keeping the card gaps even.
        float weight=destination==ENERGY ? 2f : dark ? 1f : 0f;
        card.setLayoutParams(new LinearLayout.LayoutParams(-1,-2,weight));
        int color=dark?Color.WHITE:INK, accent=dark?Ui.MINT:TEAL;
        GradientDrawable surface=background(dark?0xff163d36:destination==STATS?0xffe6f0e7:Color.WHITE,22);
        surface.setStroke(dp(1),dark?0xff244d42:destination==STATS?0xffd5e5d7:0xffe2e8e1);
        card.setBackground(surface); card.setPadding(0,0,0,0);
        Button open=button(title,v -> showPage(destination),false);
        open.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        open.setTextSize(20); open.setTypeface(Typeface.create("sans-serif-medium",0));
        open.setLetterSpacing(-.025f); open.setPadding(dp(16),dp(5),dp(16),0); open.setCompoundDrawablePadding(dp(7));
        open.setCompoundDrawables(Ui.icon(this,icon,accent,20),null,Ui.icon(this,"chevron",accent,14),null);
        paintButton(open,Color.TRANSPARENT,color);
        open.setMinimumHeight(dp(55));
        card.addView(open,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout body=column();
        body.setPadding(dp(16),0,dp(16),dp(15));
        card.addView(body,new LinearLayout.LayoutParams(-1,-2,1));
        return body;
    }

    private void buildHome(LinearLayout page) {
        schedule=new android.widget.Switch(this);
        schedule.setText("Run price schedule"); schedule.setTextSize(13); schedule.setTextColor(INK);
        schedule.setSwitchPadding(dp(8)); schedule.setMinimumHeight(dp(48)); schedule.setContentDescription("Run price schedule");
        int[][] states={new int[]{android.R.attr.state_checked},new int[]{}};
        schedule.setThumbTintList(new ColorStateList(states,new int[]{TEAL,0xff74857b}));
        schedule.setTrackTintList(new ColorStateList(states,new int[]{0xffa6d8b7,0xffd5ded6}));
        LinearLayout energyCard=homeCard(page,"Energy","energy",ENERGY);
        schedule.setOnClickListener(v -> {
            if (!schedule.isEnabled()) { updateHome(); return; }
            boolean requested=schedule.isChecked();
            updateHome(); // Wait for controller confirmation before displaying the new state.
            client.pauseEnergy(!requested);
        });
        forecast=new ScheduleStrip(this); energyCard.addView(forecast,new LinearLayout.LayoutParams(-1,-2,1));
        View rule=new View(this); rule.setBackgroundColor(Ui.LINE);
        energyCard.addView(rule,new LinearLayout.LayoutParams(-1,dp(1)));
        LinearLayout energyFooter=new LinearLayout(this); energyFooter.setGravity(Gravity.CENTER_VERTICAL);
        energyFooter.setPadding(0,dp(6),0,0);
        LinearLayout estimate=column();
        estimate.addView(text("Est 24h savings",13,MUTED));
        plannedSavings=text("",16,Ui.PINE); plannedSavings.setTypeface(Typeface.create("sans-serif-medium",0));
        estimate.addView(plannedSavings); estimate.setPadding(0,0,dp(8),0);
        energyFooter.addView(estimate,new LinearLayout.LayoutParams(0,-2,1));
        energyFooter.addView(schedule,new LinearLayout.LayoutParams(0,-2,1.1f));
        energyCard.addView(energyFooter); gap(page,10);

        LinearLayout statsCard=homeCard(page,"Stats","stats",STATS);
        LinearLayout summary=new LinearLayout(this); summary.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout figure=column();
        TextView caption=text("NET SAVINGS",10,MUTED); caption.setTypeface(null,Typeface.BOLD); caption.setLetterSpacing(.11f); figure.addView(caption);
        netSavings=text("— SEK",27,Ui.PINE); netSavings.setLetterSpacing(-.035f); netSavings.setTypeface(Typeface.create("sans-serif-medium",0));
        figure.addView(netSavings); summary.addView(figure,new LinearLayout.LayoutParams(0,-2,1.1f));
        savings=new SavingsStrip(this);
        summary.addView(savings,new LinearLayout.LayoutParams(0,dp(43),1));
        statsCard.addView(summary); gap(page,10);

        quickFan=button("Fan —",v -> fanDialog(),true);
        quickFan.setCompoundDrawables(Ui.icon(this,"fan",Ui.MINT,16),null,null,null); quickFan.setCompoundDrawablePadding(dp(5));
        paintButton(quickFan,0xff284f46,Color.WHITE);
        LinearLayout remote=homeCard(page,"Remote","remote",REMOTE);
        gap(remote,6);
        LinearLayout temp=new LinearLayout(this); temp.setGravity(Gravity.CENTER_VERTICAL);
        quickMinus=button("−",v -> client.send("temperature",state.optInt("temp")-1),true);
        quickPlus=button("+",v -> client.send("temperature",state.optInt("temp")+1),true);
        quickMinus.setContentDescription("Decrease temperature"); quickPlus.setContentDescription("Increase temperature");
        for(Button step:new Button[]{quickMinus,quickPlus}) {
            step.setTextSize(26); step.setPadding(0,0,0,0);
            GradientDrawable shape=background(0xff284f46,24); shape.setStroke(dp(1),0xff41665b);
            step.setBackground(new RippleDrawable(ColorStateList.valueOf(0x407de1b0),shape,null));
            step.setTextColor(Color.WHITE);
        }
        temp.addView(quickMinus,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout readings=column(); readings.setGravity(Gravity.CENTER);
        quickTarget=text("— °C",37,Color.WHITE); quickTarget.setLetterSpacing(-.045f); quickTarget.setTypeface(Typeface.create("sans-serif-medium",0));
        quickRoom=text("Room —",12,0xffbfccc5); quickTarget.setGravity(Gravity.CENTER); quickRoom.setGravity(Gravity.CENTER);
        readings.addView(quickTarget); readings.addView(quickRoom);
        temp.addView(readings,new LinearLayout.LayoutParams(0,-2,1));
        temp.addView(quickPlus,new LinearLayout.LayoutParams(dp(48),dp(48)));
        remote.addView(temp,new LinearLayout.LayoutParams(-1,-2,1)); gap(remote,14);
        LinearLayout remoteFooter=new LinearLayout(this); remoteFooter.setGravity(Gravity.CENTER_VERTICAL);
        homeProfiles=new ProfilePicker(this,client::profile,true);
        remoteFooter.addView(homeProfiles,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams fanParams=new LinearLayout.LayoutParams(-2,-2); fanParams.leftMargin=dp(8);
        remoteFooter.addView(quickFan,fanParams); remote.addView(remoteFooter);
    }

    private void updateHome() {
        if(homeProfiles==null) return;
        boolean known=state.has("temp"), ready=connected && !busy && known && armed();
        int target=state.optInt("temp");
        quickTarget.setText(known ? target+" °C" : "— °C");
        quickMinus.setEnabled(ready && target>17); quickPlus.setEnabled(ready && target<30);
        quickFan.setText("Fan " + capitalize(state.optString("fan","—"))+" ▾");
        quickFan.setEnabled(ready && !"dry".equals(state.optString("mode")));
        homeProfiles.bind(profiles.prefs.getString(PresenceProfiles.SELECTED,""),ready);
        JSONObject room=energy.optJSONObject("room");
        double degrees=room==null ? Double.NaN : room.optDouble("temperature_c");
        boolean fresh=Double.isFinite(degrees) && connected && room.optBoolean("fresh");
        quickRoom.setText(!Double.isFinite(degrees) ? "Room —" : String.format(Locale.getDefault(),
            fresh ? "Room %.1f °C" : "Last room %.1f °C",degrees));

        JSONObject config=energy.optJSONObject("config"), status=energy.optJSONObject("status");
        long now=System.currentTimeMillis()/1000;
        boolean enabled=config!=null && config.optBoolean("enabled");
        boolean reported=status!=null && (status.has("paused") || status.has("paused_until"));
        schedule.setChecked(enabled && reported && !status.optBoolean("paused") && status.optDouble("paused_until",0)<=now);
        schedule.setEnabled(connected && !busy && enabled && reported && armed());
        forecast.update(energy,now);
        plannedSavings.setText(forecast.estimatedSavings());
        boolean simple=getSharedPreferences("savings-view",MODE_PRIVATE).getBoolean("simple",true);
        JSONObject data=simple ? stats.optJSONObject("simple") : stats;
        JSONObject total=data==null ? null : data.optJSONObject("summary");
        double net=total==null ? Double.NaN : total.optDouble("net_sek");
        String amount=Double.isFinite(net)?String.format(Locale.getDefault(),"%+.2f",net):"—";
        android.text.SpannableString figure=new android.text.SpannableString(amount+" SEK");
        figure.setSpan(new android.text.style.RelativeSizeSpan(.55f),amount.length(),figure.length(),0);
        netSavings.setText(figure);
        netSavings.setContentDescription("Estimated net savings, all tracked time, "+netSavings.getText());
        savings.update(data==null?null:data.optJSONArray("daily"));
    }

    private void buildRemote(LinearLayout content) {
        pageHeading(content, "Climate remote");
        LinearLayout hero = card(content, true);
        TextView kicker = text("LAST KNOWN SETTINGS", 11, Ui.MINT);
        kicker.setLetterSpacing(.12f); kicker.setTypeface(null,Typeface.BOLD); hero.addView(kicker); gap(hero, 6);
        LinearLayout modeRow = new LinearLayout(this); modeRow.setGravity(Gravity.CENTER_VERTICAL);
        modeTitle = text("Waiting for the controller", 24, Color.WHITE); modeTitle.setTypeface(null, Typeface.BOLD);
        modeRow.addView(modeTitle, new LinearLayout.LayoutParams(0, -2, 1));
        rememberedPower = text("—", 12, AMBER); rememberedPower.setTypeface(null, Typeface.BOLD);
        modeRow.addView(rememberedPower); hero.addView(modeRow); gap(hero, 10);
        LinearLayout temperatureRow = new LinearLayout(this); temperatureRow.setGravity(Gravity.CENTER_VERTICAL);
        minus = button("−", view -> client.send("temperature", state.optInt("temp", 23) - 1), true);
        plus = button("+", view -> client.send("temperature", state.optInt("temp", 23) + 1), true);
        minus.setTextSize(26); plus.setTextSize(26);
        minus.setContentDescription("Decrease temperature"); plus.setContentDescription("Increase temperature");
        paintButton(minus, 0xff285348, Color.WHITE); paintButton(plus, 0xff285348, Color.WHITE);
        temperatureRow.addView(minus, new LinearLayout.LayoutParams(dp(48), dp(52)));
        setpoint = new SetpointView(this);
        temperatureRow.addView(setpoint, new LinearLayout.LayoutParams(0, dp(182), 1));
        temperatureRow.addView(plus, new LinearLayout.LayoutParams(dp(48), dp(52)));
        hero.addView(temperatureRow);
        remoteSummary = text("Fan —  ·  Swing —", 13, 0xffcee2d7); remoteSummary.setGravity(Gravity.CENTER);
        hero.addView(remoteSummary); gap(hero, 18);
        Button on = button("Turn on", view -> client.send("on", null), true); paintButton(on, Ui.MINT, Ui.PINE);
        Button off = button("Turn off", view -> client.send("off", null), true); paintButton(off, 0xff285348, Color.WHITE);
        row(hero, on, off); gap(content, 14);

        remoteProfiles = new ProfilePicker(this, client::profile);
        content.addView(remoteProfiles); gap(content, 14);
        LinearLayout operation = card(content, false);
        infoLabel(operation, "Operating mode", "A mode change turns power on and clears ECO and Hi Power. Temperature and fan changes keep automation running. Dry mode sets the fan to Auto.");
        for (String mode : new String[]{"heat", "cool", "auto", "dry", "fan"})
            modes.put(mode, button(capitalize(mode), view -> client.send("mode", mode), true));
        row(operation, modes.get("heat"), modes.get("cool"), modes.get("auto")); gap(operation, 8);
        row(operation, modes.get("dry"), modes.get("fan")); gap(operation, 12);
        fan = button("Fan: Auto", view -> fanDialog(), true); row(operation, fan); gap(content, 14);

        remoteRoom = new RoomClimateView(this);
        content.addView(remoteRoom); gap(content, 14);
        LinearLayout airflow = card(content, false); label(airflow, "AIRFLOW & LOUVRE");
        swingState = text("Swing: unknown", 14, MUTED); airflow.addView(swingState); gap(airflow, 12);
        row(airflow, button("Swing on", view -> client.send("swing", "on"), true),
            button("Swing off", view -> client.send("swing", "off"), true)); gap(airflow, 8);
        row(airflow, button("Toggle swing", view -> client.send("swing", "toggle"), true),
            button("Fix / step", view -> client.send("fix", null), true)); gap(content, 14);

        LinearLayout features = card(content, false);
        infoLabel(features, "Performance", "ECO and Hi Power are available in Auto, Heat and Cool.");
        eco = button("ECO", view -> client.send("eco", "eco".equals(state.optString("boost")) ? "off" : "on"), true);
        highPower = button("Hi Power", view -> client.send("hi-power", "hi-power".equals(state.optString("boost")) ? "off" : "on"), true);
        row(features, eco, highPower); gap(content, 14);
        LinearLayout provenance = new LinearLayout(this); provenance.setGravity(Gravity.CENTER_VERTICAL);
        source = text("", 12, MUTED); provenance.addView(source,new LinearLayout.LayoutParams(0,-2,1));
        provenance.addView(Ui.info(this,"Last known settings","The controller records the last command it sent or heard from the handset. Infrared does not report the heat pump’s actual state. Manual power overrides last until a scheduled window boundary; an explicit pause lasts until you resume."));
        content.addView(provenance);
    }
    private void infoLabel(LinearLayout parent,String label,String explanation) {
        LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(label,18,INK); title.setTypeface(Typeface.create("sans-serif-medium",0));
        r.addView(title,new LinearLayout.LayoutParams(0,-2,1)); r.addView(Ui.info(this,label,explanation));
        parent.addView(r); gap(parent,4);
    }

    private void buildSystem(LinearLayout content) {
        pageHeading(content, "System & data");
        LinearLayout connection = card(content, true);
        TextView eyebrow = text(client.esp32 ? "ESP32" : "RASPBERRY PI  /  3 B+",11,Ui.MINT); eyebrow.setLetterSpacing(.12f);
        eyebrow.setTypeface(null,Typeface.BOLD); connection.addView(eyebrow); gap(connection,8);
        systemStatus = text("Finding your controller…", 22, Color.WHITE); connection.addView(systemStatus); gap(connection, 18);
        Button details = button("Connection details",view -> connectionDetails(),false);
        Button reconnect = button("Reconnect",view -> client.reconnect(),false);
        paintButton(details,Ui.MINT,Ui.PINE); paintButton(reconnect,0xff285348,Color.WHITE);
        row(connection,details,reconnect); gap(content,14);
        LinearLayout telemetry = card(content, false); label(telemetry, "SCHEDULER HEALTH");
        systemEnergy = text("Waiting for the controller", 13, MUTED); telemetry.addView(systemEnergy);
        workerMetrics = column(); telemetry.addView(workerMetrics);
        workerClock = reading(workerMetrics,"Clock"); workerOff = reading(workerMetrics,"Schedule owns OFF");
        workerTotal = reading(workerMetrics,"Accounted OFF today"); workerRefresh = reading(workerMetrics,"Price refresh");
        workerTick = reading(workerMetrics,"Worker tick"); workerRecovery = reading(workerMetrics,"Recovery deadline"); gap(content,14);
        LinearLayout ir = card(content, false); label(ir, "LAST KNOWN IR STATE");
        systemState = text("No saved settings yet.", 14, INK); ir.addView(systemState); gap(ir, 12);
        row(ir, button("Inspect state JSON", view -> jsonDialog("Last known IR state", state), false)); gap(content, 14);
        LinearLayout about = card(content, false); label(about, "CONTROLLER");
        reading(about,"App version").setText(appVersion()); reading(about,"Remote").setText("Toshiba WH-TG01NE");
        reading(about,"Infrared").setText("38 kHz"); reading(about,"Room sensor").setText("DHT22");
        reading(about,"Time zone").setText("Europe/Stockholm"); gap(about, 12);
        row(about, button("Forget pairing", view -> new AlertDialog.Builder(this).setTitle("Forget this controller?")
            .setMessage("You'll need a new pairing code to connect again.").setNegativeButton("Keep pairing", null)
            .setPositiveButton("Forget", (dialog, which) -> client.forget()).show(), false));
    }
    private TextView reading(LinearLayout parent,String name) {
        View divider=new View(this); divider.setBackgroundColor(Ui.LINE); parent.addView(divider,new LinearLayout.LayoutParams(-1,1));
        LinearLayout r=new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(0,dp(9),0,dp(9));
        r.addView(text(name,13,MUTED),new LinearLayout.LayoutParams(0,-2,.86f));
        TextView value=text("—",14,INK); value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        value.setTypeface(Typeface.create("sans-serif-medium",0));
        r.addView(value,new LinearLayout.LayoutParams(0,-2,1.14f)); parent.addView(r); return value;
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
    private boolean armed() {
        JSONObject details = energy.optJSONObject("status");
        return !client.esp32 || (details != null && details.optBoolean("armed"));
    }

    private void updateEnabled() {
        updateSettingsPanel();
        boolean enabled = connected && !busy && state.has("temp") && armed();
        for (Button control : controls) { control.setEnabled(enabled); control.setAlpha(enabled ? 1f : .38f); }
        remoteProfiles.bind(profiles.prefs.getString(PresenceProfiles.SELECTED, ""), enabled);
        int temp = state.optInt("temp", 23);
        minus.setEnabled(enabled && temp > 17); plus.setEnabled(enabled && temp < 30);
        minus.setAlpha(minus.isEnabled() ? 1 : .38f); plus.setAlpha(plus.isEnabled() ? 1 : .38f);
        boolean dry = state.optString("mode").equals("dry");
        fan.setEnabled(enabled && !dry); fan.setAlpha(fan.isEnabled() ? 1 : .38f);
        boolean features = enabled && !dry && !state.optString("mode").equals("fan");
        eco.setEnabled(features); highPower.setEnabled(features);
        eco.setAlpha(features ? 1 : .38f); highPower.setAlpha(features ? 1 : .38f);
        if (energyDialog != null) energyDialog.setAvailable(connected && !busy);
        if (comfortDialog != null) comfortDialog.setAvailable(connected && !busy);
        if (energyRoom != null) energyRoom.update(energy, state, connected, busy);
        if (remoteRoom != null) remoteRoom.update(energy, state, connected, busy);
        if (statsDashboard != null) statsDashboard.update(stats, backup, connected, busy);
        if (statsDialog != null) statsDialog.setAvailable(connected && !busy);
        updateHome();
    }
    @Override public void connection(String message, boolean connected, boolean canPair, boolean busy) {
        this.connected = connected; this.busy = busy;
        if (connected && !busy && !armed())
            message = client.connectedRemotely() ? "Remote · IR disabled" : "Bench mode · IR disabled";
        if (!message.contentEquals(status.getText())) status.setText(message);
        connectionDot.setBackground(background(connected ? (busy ? 0xffad7118 : TEAL) : MUTED,4));
        status.setTextColor(connected ? TEAL : MUTED);
        systemStatus.setText(message);
        pair.setVisibility(canPair ? View.VISIBLE : View.GONE); pair.setEnabled(canPair && !busy);
        if (!connected && energyDialog != null) energyDialog.failed();
        if (!connected && comfortDialog != null) comfortDialog.failed();
        if (!connected && statsDialog != null) statsDialog.failed();
        updateEnabled(); updateEnergy();
    }
    @Override public void state(JSONObject value) {
        state = value;
        boolean known = state.has("temp"); setpoint.update(state.optInt("temp", 23), known);
        if (known) {
            modeTitle.setText(capitalize(state.optString("mode")));
            boolean power = state.optBoolean("power");
            rememberedPower.setText(power ? "Power on" : "Power off");
            rememberedPower.setTextColor(power ? Ui.MINT : AMBER);
            rememberedPower.setPadding(dp(10),dp(5),dp(10),dp(5));
            rememberedPower.setBackground(background(0xff285348,16));
            String speed = capitalize(state.optString("fan", "auto"));
            fan.setText("Fan: " + speed + (state.optString("mode").equals("dry") ? " (dry mode)" : "  ▾"));
            String swing = state.isNull("swing") ? "unknown" : state.optString("swing");
            swingState.setText("Swing: " + swing); remoteSummary.setText("Fan " + speed + "  ·  Swing " + swing);
            String origin = state.optString("source");
            String from = origin.equals("remote") ? "Original remote" : origin.equals("esp32") ? "ESP32" : origin.equals("imported") ? "Imported settings" : origin.equals("pi") ? "Pi controller"
                : origin.equals("scheduler") ? "Price schedule" : "Default settings";
            String provenance = "Last known · " + from + "\n" + timestamp(state.optDouble("updated_at", 0));
            source.setText(provenance);
            systemState.setText(capitalize(state.optString("mode")) + " · " + state.optInt("temp") + " °C · Fan " + speed
                + "\nLast power command: " + (state.optBoolean("power") ? "ON" : "OFF") + "\nSwing: " + swing
                + " · Feature: " + state.optString("boost", "none") + "\n" + provenance);
        } else {
            modeTitle.setText("Waiting for the controller"); rememberedPower.setText("—"); fan.setText("Fan: Auto");
            swingState.setText("Swing: unknown"); remoteSummary.setText("Fan —  ·  Swing —"); source.setText("");
            systemState.setText("No saved settings yet.");
        }
        for (Map.Entry<String, Button> mode : modes.entrySet()) {
            boolean active = mode.getKey().equals(state.optString("mode"));
            Button b = mode.getValue(); selected(b,active);
            b.setCompoundDrawables(null,Ui.icon(this,mode.getKey(),active ? Color.WHITE : TEAL,19),null,null);
            b.setCompoundDrawablePadding(dp(3));
        }
        selected(eco, "eco".equals(state.optString("boost"))); selected(highPower, "hi-power".equals(state.optString("boost")));
        updateEnabled();
    }
    @Override public void energy(JSONObject value) {
        energy = value; if (energyDialog != null) energyDialog.saved();
        if (comfortDialog != null) comfortDialog.saved(); updateEnergy(); updateEnabled();
    }
    @Override public void stats(JSONObject value) {
        stats = value;
        updateHome();
        updateSettingsPanel();
        if (statsDashboard != null) statsDashboard.update(stats, backup, connected, busy);
    }
    @Override public void statsSync(boolean live, String message) { statsDashboard.sync(live, message); }
    @Override public void statsSaved() { if (statsDialog != null) statsDialog.saved(); }
    @Override public void backup(JSONObject value) {
        backup = value;
        if (statsDashboard != null) statsDashboard.update(stats, backup, connected, busy);
    }
    private void statsDialog() {
        if (!connected || busy || statsDialog != null) return;
        JSONObject config = stats.optJSONObject("config"); if (config == null) return;
        statsDialog = new StatsDialog(this, config, new StatsDialog.Callback() {
            @Override public void save(JSONObject value) { client.saveStats(value); }
            @Override public void closed() { statsDialog = null; }
        });
        statsDialog.show(true);
    }
    private void exportStats() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, "raspberry-ac-stats-" + new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date()) + ".zip");
        try { startActivityForResult(intent, 82); }
        catch (Exception error) { Toast.makeText(this, "No file destination is available.", Toast.LENGTH_LONG).show(); }
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 82 && result == RESULT_OK && data != null && data.getData() != null) client.exportStats(data.getData());
    }
    private void updateSettingsPanel() {
        if (settingsPanel != null) settingsPanel.update(connected,busy,energy.optJSONObject("config"),stats.optJSONObject("config"));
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
        workerMetrics.setVisibility(details == null ? View.GONE : View.VISIBLE);
        systemEnergy.setVisibility(View.VISIBLE);
        if (details == null) { systemEnergy.setText("Waiting for the controller"); return; }
        workerClock.setText(details.optBoolean("clock_ready") ? "Synchronized" : "Waiting for sync");
        workerOff.setText(details.optBoolean("automation_off") ? "Yes · command recorded" : "No");
        workerTotal.setText(String.format(Locale.getDefault(),"%.2f h",details.optDouble("used_off_hours_today",0)));
        workerRefresh.setText(timestamp(details.optDouble("last_refresh",0)));
        workerTick.setText(timestamp(details.optDouble("last_tick",0)));
        double recovery = details.optDouble("recovery_until",0);
        workerRecovery.setText(recovery > 0 ? timestamp(recovery) : "None");
        java.util.ArrayList<String> notices = new java.util.ArrayList<>();
        if (!connected) notices.add("Offline · saved readings");
        for (String key : new String[]{"pause_reason", "control_error", "last_error"})
            if (!details.isNull(key) && !details.optString(key).isEmpty()) notices.add(details.optString(key));
        systemEnergy.setText(android.text.TextUtils.join("\n",notices));
        systemEnergy.setVisibility(notices.isEmpty() ? View.GONE : View.VISIBLE);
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
    private void comfortDialog() {
        if (!connected || busy || comfortDialog != null) return;
        JSONObject config = energy.optJSONObject("config"); if (config == null) return;
        comfortDialog = new ComfortDialog(this, config, new EnergyDialog.Callback() {
            @Override public void save(JSONObject value) { client.saveEnergy(value); }
            @Override public void closed() { comfortDialog = null; }
        });
        comfortDialog.show(true);
    }
    @Override public void error(String message) {
        if (energyDialog != null) energyDialog.failed(); Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        if (comfortDialog != null) comfortDialog.failed();
        if (statsDialog != null) statsDialog.failed();
    }
    private void pairingDialog() {
        EditText code = new EditText(this); code.setSingleLine(true); code.setHint("8-character pairing code");
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setFilters(new InputFilter[]{new InputFilter.AllCaps(), new InputFilter.LengthFilter(8)});
        code.setPadding(dp(20), dp(16), dp(20), dp(16));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Pair with your controller")
            .setMessage("Enter your pairing code once. The app will find this controller automatically next time.")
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
