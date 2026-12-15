package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.widget.Switch;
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
    interface Callback { void pause(boolean paused); }
    private static final int INK=0xff142f2a, PINE=0xff123b35, MINT=0xffa7f3cf, TEAL=0xff116c52;
    private static final int AMBER=0xffd99c40, MUTED=0xff50675e, PALE=0xffe5f1e8, PAPER=0xfff2f5f0, WARNING=0xff875b1f;
    private static final TimeZone STOCKHOLM = TimeZone.getTimeZone("Europe/Stockholm");
    private static final Pattern ISO_TIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2})");
    private final Activity activity;
    private final Callback callback;
    private final TextView badge, statusTitle, statusMessage, nextWindow, dateLabel;
    private final TextView average, weekly, offHours, policy, selectedTime, selectedPrice, selectedState;
    private final TextView currentPrice, currentCaption, rangeCaption, weatherSummary;
    private final PriceRange range;
    private final Button today, tomorrow, previousInterval, nextInterval;
    private final Switch runSchedule;
    private final LinearLayout windows, roomSlot;
    private boolean binding, reportedRunning;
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
        LinearLayout hero = vertical();
        hero.setPadding(dp(20), dp(15), dp(20), dp(18));
        hero.setBackground(background(PINE,24));
        LinearLayout heading=horizontal();
        TextView eyebrow=text("SPOT PRICE NOW",11,MINT);
        eyebrow.setLetterSpacing(.12f); eyebrow.setTypeface(null,Typeface.BOLD);
        heading.addView(eyebrow,new LayoutParams(0,-2,1));
        badge=text("SE—",12,MINT); badge.setTypeface(null,Typeface.BOLD);
        badge.setPadding(dp(11),dp(5),dp(11),dp(5)); badge.setBackground(background(0xff265247,16));
        heading.addView(badge); hero.addView(heading); gap(hero,4);
        LinearLayout live=horizontal(), price=vertical(), dayRange=vertical();
        currentPrice=text("—",42,Color.WHITE);
        currentPrice.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL)); price.addView(currentPrice);
        currentCaption=text("öre/kWh",12,0xffd2e6d9); price.addView(currentCaption);
        live.addView(price,new LayoutParams(0,-2,1.35f));
        dayRange.addView(text("Today's range",11,0xffcaddd2));
        range=new PriceRange(context); dayRange.addView(range,new LayoutParams(-1,dp(19)));
        rangeCaption=text("—",12,Color.WHITE); dayRange.addView(rangeCaption);
        LayoutParams rangeParams=new LayoutParams(0,-2,1); rangeParams.leftMargin=dp(12);
        live.addView(dayRange,rangeParams); hero.addView(live); addView(hero); gap(this,12);

        LinearLayout market=panel(), titleRow=horizontal();
        titleRow.addView(title("Price curve"),new LayoutParams(0,-2,1));
        Button allData=button("All data  ›",view->details("Plans"),false);
        titleRow.addView(allData,new LayoutParams(-2,dp(48)));
        titleRow.addView(Ui.info(context,"Spot prices","Prices are shown in öre per kWh before VAT, taxes, grid and supplier fees, in Stockholm time.\n\nTap, drag, or use the arrows to inspect published intervals. Amber marks planned OFF; the dotted line marks the day average. Source and worker records are in All data."));
        market.addView(titleRow); gap(market,6);
        LinearLayout days=horizontal();
        days.setPadding(dp(3),dp(3),dp(3),dp(3)); days.setBackground(background(PAPER,14));
        today=button("Today",view->{day=0;renderDay();},false); tomorrow=button("Tomorrow",view->{day=1;renderDay();},false);
        days.addView(today,new LayoutParams(0,dp(48),1)); days.addView(tomorrow,new LayoutParams(0,dp(48),1));
        market.addView(days); gap(market,11);
        dateLabel=text("",12,MUTED); market.addView(dateLabel);
        chart=new PriceChartView(context); chart.setOnIntervalSelected((interval,index)->showInterval(interval));
        market.addView(chart,new LayoutParams(-1,dp(178)));
        LinearLayout legend=horizontal(); legend.addView(legend(TEAL,"Price")); legend.addView(legend(AMBER,"Planned OFF"));
        legend.addView(text("┄  Day avg",11,MUTED)); market.addView(legend); gap(market,10);
        LinearLayout selection=horizontal();
        selection.setPadding(dp(2),dp(4),dp(2),dp(4)); selection.setBackground(background(PAPER,14));
        previousInterval=button("‹",view->chart.moveSelection(-1),false); nextInterval=button("›",view->chart.moveSelection(1),false);
        for(Button arrow:new Button[]{previousInterval,nextInterval}) {arrow.setTextSize(24);arrow.setBackground(press(Color.TRANSPARENT,12));}
        selection.addView(previousInterval,new LayoutParams(dp(48),dp(52)));
        LinearLayout readout=vertical(); readout.setGravity(Gravity.CENTER_HORIZONTAL);
        selectedPrice=text("",17,INK); selectedPrice.setTypeface(null,Typeface.BOLD);
        selectedTime=text("",12,INK); selectedState=text("",11,MUTED);
        for(TextView line:new TextView[]{selectedTime,selectedPrice,selectedState}){line.setGravity(Gravity.CENTER);readout.addView(line);}
        selection.addView(readout,new LayoutParams(0,-2,1)); selection.addView(nextInterval,new LayoutParams(dp(48),dp(52)));
        market.addView(selection); gap(market,12);
        LinearLayout metrics=horizontal();
        average=metric(metrics,"Day avg · öre",false); weekly=metric(metrics,"7-day avg · öre",false);
        offHours=metric(metrics,"Planned OFF",true); market.addView(metrics);

        LinearLayout automation=panel(), automationRow=horizontal(), automationText=vertical();
        automationText.addView(title("Run price schedule")); statusTitle=text("",13,TEAL); automationText.addView(statusTitle);
        automationRow.addView(automationText,new LayoutParams(0,-2,1));
        runSchedule=new Switch(context); runSchedule.setContentDescription("Run price schedule"); runSchedule.setShowText(false);
        runSchedule.setSwitchMinWidth(dp(48)); runSchedule.setMinHeight(dp(48)); runSchedule.setMinWidth(dp(56)); runSchedule.setSplitTrack(false);
        GradientDrawable track=background(Color.WHITE,15);track.setSize(dp(50),dp(30));
        runSchedule.setTrackDrawable(track);
        // An InsetDrawable advertises optical insets to Switch, which also insets
        // its track and leaves a crescent. Paint the inset without changing layout.
        runSchedule.setThumbDrawable(new android.graphics.drawable.Drawable() {
            final Paint knob=new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(Canvas c) {
                android.graphics.Rect b=getBounds();
                float r=Math.min(b.width(),b.height())*.5f-dp(2);
                knob.setColor(Color.WHITE);c.drawCircle(b.exactCenterX(),b.exactCenterY(),r,knob);
            }
            @Override public int getIntrinsicWidth(){return dp(28);}
            @Override public int getIntrinsicHeight(){return dp(30);}
            @Override public void setAlpha(int a){knob.setAlpha(a);invalidateSelf();}
            @Override public void setColorFilter(android.graphics.ColorFilter f){knob.setColorFilter(f);invalidateSelf();}
            @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
        });
        runSchedule.setThumbTintList(null);
        runSchedule.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{TEAL,0xff75877b}));
        runSchedule.setOnCheckedChangeListener((button,checked)->{
            if(binding)return;
            // Polling and failures leave the switch at its last authenticated controller state.
            binding=true; runSchedule.setChecked(reportedRunning); binding=false;
            if(runSchedule.isEnabled() && checked!=reportedRunning)callback.pause(!checked);
        });
        automationRow.addView(runSchedule,new LayoutParams(-2,-2)); automation.addView(automationRow);
        statusMessage=text("",12,WARNING); statusMessage.setPadding(0,dp(6),0,0); automation.addView(statusMessage);
        nextWindow=text("",13,INK); nextWindow.setPadding(0,dp(8),0,0); automation.addView(nextWindow);
        addView(automation); gap(this,12); addView(market); gap(this,12); roomSlot=vertical(); addView(roomSlot);
        LinearLayout planning=panel(), windowHeading=horizontal();
        windowHeading.addView(title("OFF windows"),new LayoutParams(0,-2,1));
        Button prices=button("Price table  ›",view->details("Prices"),false);
        windowHeading.addView(prices,new LayoutParams(-2,dp(48))); planning.addView(windowHeading);
        windows=vertical(); planning.addView(windows);
        policy=text("",12,MUTED); policy.setPadding(0,dp(8),0,0); planning.addView(policy);
        weatherSummary=text("",12,MUTED); weatherSummary.setPadding(0,dp(6),0,0); planning.addView(weatherSummary);
        addView(planning);
        update(new JSONObject(), false, false);
    }

    void update(JSONObject value, boolean isConnected, boolean isBusy) {
        energy = value == null ? new JSONObject() : value;
        connected = isConnected;
        busy = isBusy;
        JSONObject config = energy.optJSONObject("config"), status = energy.optJSONObject("status");
        boolean hasConfig = config != null, enabled = hasConfig && config.optBoolean("enabled");
        boolean paused = status != null && (status.optBoolean("paused") || status.optDouble("paused_until", 0) > now());
        boolean ownedOff = status != null && status.optBoolean("automation_off");
        boolean clockReady = status == null || status.optBoolean("clock_ready", true);
        String message = status == null ? "" : string(status, "message");
        String zone = hasConfig ? string(config, "zone") : "";
        badge.setText(zone.isEmpty()?"SE—":zone);
        String error=status==null?"":string(status,"last_error");
        boolean known=status!=null && (status.has("paused") || status.has("paused_until"));
        String headline=!hasConfig || status==null ? "Awaiting schedule" : !enabled ? "Disabled in Settings"
            : ownedOff ? (message.startsWith("OFF result uncertain") ? "OFF result uncertain" : "Automatic OFF sent")
            : paused ? "Automation paused" : !clockReady ? "Waiting for clock sync" : !known ? "Status unavailable" : "Schedule active";
        if(!connected && hasConfig)headline+=" · Offline";
        statusTitle.setText(headline);
        statusTitle.setTextColor(connected && enabled && !paused && clockReady ? TEAL : MUTED);
        if(message.equals("Automatic price schedule enabled") || message.equals("Disabled; schedule preview only")
            || message.equals("Paused until you resume automation") || message.startsWith("Manual ON;")
            || message.startsWith("Manual OFF;"))message="";
        if(!error.isEmpty())message+=(message.isEmpty()?"":"\n")+"Price update: "+error;
        statusMessage.setText(humanizeTimes(message)); statusMessage.setVisibility(message.isEmpty()?GONE:VISIBLE);
        nextWindow.setText(nextWindowText(enabled,paused,ownedOff)); nextWindow.setVisibility(hasConfig?VISIBLE:GONE);
        reportedRunning=enabled && known && !paused;
        binding=true; runSchedule.setChecked(reportedRunning); binding=false;
        runSchedule.setEnabled(connected && !busy && enabled && known && status.optBoolean("armed", true));
        runSchedule.setAlpha(runSchedule.isEnabled()?1f:.46f);
        JSONObject weather=energy.optJSONObject("weather");
        if(weather!=null && weather.optBoolean("configured")){
            double outdoor=weather.optDouble("temperature_c",Double.NaN);
            String temp=Double.isFinite(outdoor)?String.format(Locale.getDefault(),"%.1f °C",outdoor):"unavailable";
            String cap=!weather.optBoolean("guard_enabled")?"No weather cap":number(weather,"guard_limit_hours")
                ?"OFF cap "+hours(weather.optDouble("guard_limit_hours")):"Cap unavailable";
            String warning=!weather.optBoolean("ready")?string(weather,"message"):string(weather,"last_error");
            weatherSummary.setText("Outdoor forecast: "+temp+"  ·  "+cap+(warning.isEmpty()?"":"\n"+warning));
            weatherSummary.setVisibility(VISIBLE);
        } else weatherSummary.setVisibility(GONE);
        renderCurrentPrice();
        renderDay();
    }

    void setRoomCard(RoomClimateView room) { roomSlot.removeAllViews(); roomSlot.addView(room); gap(roomSlot,12); }
    private LinearLayout panel() {
        LinearLayout panel=vertical(); panel.setPadding(dp(16),dp(14),dp(16),dp(16));
        panel.setBackground(background(Color.WHITE,22)); return panel;
    }
    private TextView title(String name) {
        TextView v=text(name,18,INK); v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL)); return v;
    }
    private RippleDrawable press(int color,int radius){
        return new RippleDrawable(ColorStateList.valueOf(0x24116c52),background(color,radius),background(Color.WHITE,radius));
    }
    /** Position of the current spot price within today's actual low and high. */
    private final class PriceRange extends View {
        private final Paint stroke=new Paint(Paint.ANTI_ALIAS_FLAG);
        private double position=Double.NaN;
        PriceRange(Activity owner){ super(owner); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        void update(double min,double max,double current) {
            position=!Double.isFinite(min)||!Double.isFinite(max)||!Double.isFinite(current)?Double.NaN:max>min?(current-min)/(max-min):.5;
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            float pad=dp(5),w=getWidth()-2*pad,y=getHeight()/2f; if(w<1)return;
            stroke.setStrokeCap(Paint.Cap.ROUND); stroke.setStrokeWidth(dp(3)); stroke.setColor(0xff497363); canvas.drawLine(pad,y,pad+w,y,stroke);
            if(!Double.isFinite(position))return;
            stroke.setColor(MINT); float x=pad+w*(float)Math.max(0,Math.min(1,position)); canvas.drawLine(pad,y,x,y,stroke); canvas.drawCircle(x,y,dp(5),stroke);
        }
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
        view.setBackground(press(filled ? TEAL : PALE, 12));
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
        double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY,instant=now();
        if (rows != null) for (int index=0; index<rows.length(); index++) {
            JSONObject row=rows.optJSONObject(index); if(!number(row,"price"))continue;
            min=Math.min(min,row.optDouble("price")); max=Math.max(max,row.optDouble("price"));
            if(row.optDouble("start")<=instant && instant<row.optDouble("end"))current=row;
        }
        double spot=current==null?Double.NaN:current.optDouble("price");
        currentPrice.setText(Double.isFinite(spot)?price(spot):"—");
        currentCaption.setText("öre/kWh"+(current==null?"":" · "+window(current,false)+sourceNote(current))+(!connected && plan!=null?" · cached":""));
        rangeCaption.setText(Double.isFinite(min)?price(min)+" – "+price(max)+" öre":"—"); range.update(min,max,spot);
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
        JSONObject status = energy.optJSONObject("status");
        JSONObject override = status == null ? null : status.optJSONObject("manual_override");
        if (enabled && !paused && override != null) {
            if (override.optBoolean("power")) return "Manual ON · current OFF interval skipped";
            JSONObject block = override.optJSONObject("block");
            return block == null ? "Manual OFF · waiting for the next OFF interval"
                : "Manual OFF · ON after " + time(block.optDouble("end"), "EEE HH:mm");
        }
        if (next == null) return "No remaining OFF windows in published plans";
        String prefix = !enabled || paused ? "Preview OFF · "
            : next.optDouble("start") <= now() ? "Current planned window · " : "Next planned OFF · ";
        return prefix + time(next.optDouble("start"), "EEE ") + window(next, false);
    }

    private void renderDay() {
        today.setBackground(press(day == 0 ? PINE : Color.TRANSPARENT, 11));
        today.setTextColor(day == 0 ? Color.WHITE : MUTED);
        today.setSelected(day == 0);
        tomorrow.setBackground(press(day == 1 ? PINE : Color.TRANSPARENT, 11));
        tomorrow.setTextColor(day == 1 ? Color.WHITE : MUTED);
        tomorrow.setSelected(day == 1);
        selectedPlan = planFor(date(day));
        JSONArray supplied = PriceChartView.rows(selectedPlan);
        dateLabel.setText(date(day)+(selectedPlan==null?"":"  ·  "+(supplied==null?0:supplied.length())+" × "+PriceChartView.resolution(selectedPlan).toLowerCase(Locale.ROOT)));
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
            row.setBackground(press(0xfffaf5e9,14));
            LinearLayout values = vertical();
            TextView range = text(window(interval, false), 14, INK);
            range.setTypeface(null, Typeface.BOLD); values.addView(range);
            String timing = interval.optDouble("end") <= now() ? "Elapsed planned window"
                : interval.optDouble("start") <= now() ? "Current planned window" : "Planned OFF";
            TextView timingLabel = text(timing + " · " + hours(interval.optDouble("hours",
                (interval.optDouble("end") - interval.optDouble("start")) / 3600)), 10, WARNING);
            timingLabel.setTag(interval);
            values.addView(timingLabel);
            JSONObject estimate = interval.optJSONObject("savings_estimate");
            TextView saving = text(estimateLabel(interval), 13,
                estimate != null && estimate.optDouble("net_sek", 0) < 0 ? WARNING : TEAL);
            saving.setTypeface(null, Typeface.BOLD); values.addView(saving);
            if(estimate!=null && estimate.optBoolean("available") && !estimate.optBoolean("price_complete"))
                values.addView(text("Includes fallback price",11,WARNING));
            row.setOnClickListener(view -> windowEstimate(interval));
            row.setFocusable(true);
            row.setContentDescription("OFF window " + window(interval, true) + ". " + estimateLabel(interval));
            row.addView(values, new LayoutParams(0, -2, 1));
            TextView rate = text(number(interval, "average_price") ? price(interval.optDouble("average_price")) : "—", 16, INK);
            rate.setTypeface(null, Typeface.BOLD);
            rate.setContentDescription(number(interval, "average_price") ? ore(interval.optDouble("average_price")) : "Average price unavailable");
            LinearLayout rateColumn=vertical(); rateColumn.setGravity(Gravity.END); rateColumn.addView(rate); rateColumn.addView(text("öre/kWh",10,MUTED));
            row.addView(rateColumn); row.addView(text("  ›",20,MUTED));
            windows.addView(row, new LayoutParams(-1, -2));
            if (index < rows.length() - 1) gap(windows, 6);
        }
        policy.setText(selectedPlan==null?"":policyName(selectedPlan.optString("policy"))); policy.setVisibility(selectedPlan==null?GONE:VISIBLE);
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
    private String estimateLabel(JSONObject window) {
        JSONObject estimate = window.optJSONObject("savings_estimate");
        return estimate != null && estimate.optBoolean("available") && number(estimate, "net_sek")
            ? String.format(Locale.getDefault(), "Est. net: %+.2f SEK", estimate.optDouble("net_sek"))
            : "Estimate unavailable";
    }
    private void windowEstimate(JSONObject window) {
        JSONObject estimate = window.optJSONObject("savings_estimate");
        String detail = window(window, true) + "\n\n";
        if (estimate == null || !estimate.optBoolean("available")) {
            detail += estimate == null ? "Connect to refresh this window's estimate."
                : estimate.optString("reason", "Estimate unavailable");
        } else {
            JSONObject assumptions = estimate.optJSONObject("assumptions");
            detail += "ROUGH PLAN ESTIMATE · Simple\nIf the full planned heating OFF window runs, with the assumed reheating afterwards.\n\n";
            detail += String.format(Locale.getDefault(),
                "Estimated net: %+.2f SEK · %+.3f kWh\n\nAvoided heating: %.2f SEK\nReheating: %.2f SEK\nStandby: %.2f SEK\nPi electricity: %.2f SEK\n\n",
                estimate.optDouble("net_sek"), estimate.optDouble("net_kwh"), estimate.optDouble("avoided_sek"),
                estimate.optDouble("rebound_sek"), estimate.optDouble("standby_sek"), estimate.optDouble("pi_sek"));
            if (assumptions != null) {
                detail += String.format(Locale.getDefault(),
                    "Uses your estimate settings: %.0f W average pump input, %.0f%% reheating over %.2f h.\nVariable charges: %.2f SEK/kWh before %.0f%% VAT.\n\n",
                    assumptions.optDouble("simple_power_watts"), assumptions.optDouble("simple_reheat_percent"),
                    assumptions.optDouble("recovery_hours"), assumptions.optDouble("variable_tariff_sek_per_kwh"), assumptions.optDouble("vat_percent"));
                if (!estimate.optBoolean("price_complete")) detail += String.format(Locale.getDefault(),
                    "Fallback price used: %.2f SEK/kWh all-in for missing prices or interrupted reheating. Published prices replace missing-price allowances.\n\n",
                    assumptions.optDouble("simple_fallback_sek_per_kwh"));
            }
            if (estimate.optBoolean("recovery_interrupted")) detail += "The next planned OFF interrupts recovery; remaining reheating is charged at the fallback price.\n\n";
            detail += "Net = avoided heating − reheating − standby − controller. Controller cost covers this OFF and its recovery only. Negative means estimated added cost.\n\n";
        }
        detail += "This is a conditional plan estimate, not recorded or metered savings. The window may be paused, skipped or shortened. Recorded OFF-session estimates are in Stats.";
        TextView body = text(detail, 14, INK); body.setTextIsSelectable(true);
        body.setPadding(dp(20), dp(14), dp(20), dp(18));
        ScrollView scroll = new ScrollView(activity); scroll.addView(body);
        new AlertDialog.Builder(activity).setTitle("OFF-window estimate").setView(scroll).setPositiveButton("Close", null).show();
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
            selectedState.setText(""); return;
        }
        selectedTime.setText(window(interval, false));
        selectedPrice.setText(ore(interval.optDouble("price")));
        boolean off = interval.optBoolean("off");
        double average = selectedPlan == null ? Double.NaN : selectedPlan.optDouble("average_price", Double.NaN);
        String comparison = Double.isFinite(average) ? String.format(Locale.getDefault(), " · %+.1f öre vs avg", (interval.optDouble("price") - average) * 100) : "";
        selectedState.setText((off ? "Planned OFF" : "No planned OFF") + comparison + sourceNote(interval));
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
                    result.append("\n").append(estimateLabel(row)).append(" · Simple plan estimate");
                    JSONObject estimate = row.optJSONObject("savings_estimate");
                    if (estimate != null && estimate.optBoolean("available") && !estimate.optBoolean("price_complete"))
                        result.append(" · fallback price used");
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
            result.append("Paused until Resume: ").append(status.optBoolean("paused_indefinitely") ? "yes" : "no").append("\n");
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
        result.append("\nAutomation runs on the controller while the phone is closed. Manual settings keep automation running; power overrides last until a scheduled window boundary. Pause lasts until Resume. Planned hours are separate from elapsed OFF accounting. Electricity use and savings are estimates.");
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
