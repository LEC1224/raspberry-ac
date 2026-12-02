package se.raspberryac.controller;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import org.json.*;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Uses real window tiles/dialogs with forecasts; callbacks cannot send controls. */
public final class WindowEstimateTest extends Instrumentation {
    private Activity activity;
    private EnergyDashboard dashboard;
    private ScrollView scroll;
    private JSONObject data;
    private int checks;
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private void check(boolean condition, String label) { if (!condition) throw new AssertionError(label); checks++; }
    private Object field(Object value, String name) throws Exception {
        Field f = value.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(value);
    }
    private void idle() { android.os.SystemClock.sleep(150); waitForIdleSync(); }
    private JSONObject fixture() throws Exception {
        TimeZone zone = TimeZone.getTimeZone("Europe/Stockholm");
        Calendar day = Calendar.getInstance(zone);
        day.set(Calendar.HOUR_OF_DAY, 0); day.set(Calendar.MINUTE, 0); day.set(Calendar.SECOND, 0); day.set(Calendar.MILLISECOND, 0);
        long start = day.getTimeInMillis()/1000;
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT); format.setTimeZone(zone);
        JSONArray prices = new JSONArray();
        for (int i = 0; i < 96; i++) prices.put(new JSONObject().put("start", start+i*900).put("end", start+(i+1)*900).put("price", 1).put("off", false));
        JSONArray windows = new JSONArray();
        for (int i = 0; i < 3; i++) {
            JSONObject estimate = new JSONObject().put("available", i < 2).put("net_sek", i == 0 ? 2.22 : -.10)
                .put("net_kwh", -.013).put("avoided_sek", 3).put("rebound_sek", .75).put("standby_sek", .005)
                .put("pi_sek", .03).put("price_complete", i == 0).put("recovery_interrupted", i == 1)
                .put("reason", "Heating estimates require last-known HEAT mode")
                .put("assumptions", new JSONObject().put("simple_power_watts", 600).put("simple_reheat_percent", 100)
                     .put("recovery_hours", 2).put("simple_fallback_sek_per_kwh", 1.5)
                     .put("variable_tariff_sek_per_kwh", .4).put("vat_percent", 25));
            windows.put(new JSONObject().put("start", start+(12+i*4)*3600).put("end", start+(13+i*4)*3600)
                        .put("hours", 1).put("average_price", 1).put("savings_estimate", estimate));
        }
        JSONObject plan = new JSONObject().put("date", format.format(day.getTime())).put("intervals", prices)
            .put("windows", windows).put("interval_seconds", 900).put("average_price", 1).put("weekly_average", 1).put("off_hours", 3);
        return new JSONObject().put("config", new JSONObject().put("enabled", false).put("zone", "SE3"))
            .put("status", new JSONObject().put("message", "Disabled; schedule preview only").put("clock_ready", true))
            .put("plans", new JSONArray().put(plan));
    }
    private String accessibleText(AccessibilityNodeInfo node) {
        if (node == null) return "";
        StringBuilder result = new StringBuilder(node.getText() == null ? "" : node.getText().toString());
        for (int i = 0; i < node.getChildCount(); i++) result.append('\n').append(accessibleText(node.getChild(i)));
        return result.toString();
    }
    private boolean close(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.getText() != null && "Close".equalsIgnoreCase(node.getText().toString())) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        for (int i = 0; i < node.getChildCount(); i++) if (close(node.getChild(i))) return true;
        return false;
    }
    private void screenshot(String name) throws Exception {
        try (FileOutputStream output = new FileOutputStream(new File(activity.getExternalFilesDir(null), name))) {
            getUiAutomation().takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        }
    }
    private void largePlanResponse() throws Exception {
        JSONObject large = new JSONObject(data.toString());
        JSONArray windows = large.getJSONArray("plans").getJSONObject(0).getJSONArray("windows");
        JSONObject template = windows.getJSONObject(0);
        for (int i = windows.length(); i < 150; i++) windows.put(new JSONObject(template.toString()));
        byte[] body = large.toString().getBytes(StandardCharsets.UTF_8);
        check(body.length > 65536 && body.length < 262144, "Many-window response crosses old size limit");
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread reply = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    String line; while ((line = input.readLine()) != null && !line.isEmpty()) { }
                    OutputStream output = socket.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    output.write(body); output.flush();
                } catch (IOException error) { throw new RuntimeException(error); }
            }); reply.start();
            java.lang.reflect.Method request = AcClient.class.getDeclaredMethod("request", android.net.Network.class,
                String.class, String.class, JSONObject.class, String.class); request.setAccessible(true);
            JSONObject response = (JSONObject)request.invoke(field(activity,"client"), null, "http://127.0.0.1:" + server.getLocalPort(), "/v1/state", null, "");
            reply.join(3000);
            check(response.getJSONArray("plans").getJSONObject(0).getJSONArray("windows").length() == 150, "Many-window response remains readable");
        }
    }
    private void rollingForecast() throws Exception {
        long start=15*60;
        JSONObject current=new JSONObject().put("start",0).put("end",3600).put("off",false).put("price",-.2);
        JSONObject off=new JSONObject().put("start",3600).put("end",7200).put("off",true).put("price",2);
        JSONObject afterMidnight=new JSONObject().put("start",7200).put("end",8100).put("off",true).put("price",2);
        JSONArray plans=new JSONArray().put(new JSONObject().put("intervals",new JSONArray().put(afterMidnight)))
            .put(new JSONObject().put("intervals",new JSONArray().put(current).put(off)));
        java.util.List<ScheduleStrip.Slot> published=ScheduleStrip.publishedSlots(plans);
        java.util.List<ScheduleStrip.Slot> slots=ScheduleStrip.visibleSlots(published,start), runs=ScheduleStrip.runs(slots);
        check(slots.get(0).price==-20 && slots.get(0).start==start,"Signed prices and clipped horizon start");
        check(runs.size()==3 && "0h45m".equals(ScheduleStrip.duration(runs.get(0))),"Initial partial ON duration");
        check("OFF".equals(runs.get(1).state) && "1h15m".equals(ScheduleStrip.duration(runs.get(1))),"Contiguous OFF across plans merges");
        check("—".equals(runs.get(2).state) && runs.get(2).end==start+86400,"Missing prices retain timeline space");
        java.util.List<ScheduleStrip.Slot> outages=ScheduleStrip.offWindows(published,4100);
        check(outages.size()==1 && outages.get(0).start==3600 && outages.get(0).end==8100,
            "An active OFF shows its full planned range");
        check(ScheduleStrip.timeRange(outages.get(0)).equals("02:00–03:15"),"Start and end in Stockholm time");
        check(ScheduleStrip.offWindows(published,8100).isEmpty(),"Ended OFF windows disappear");
        check(ScheduleStrip.offWindows(published,3600-86400).isEmpty(),"Only windows overlapping the next day appear");
        ScheduleStrip.Slot midnight=new ScheduleStrip.Slot(81000,86400,1,"OFF");
        check(ScheduleStrip.timeRange(midnight).equals("23:30–01:00 (+1d)"),"Overnight end is marked");
        JSONObject firstEstimate=new JSONObject().put("available",true).put("price_complete",true).put("net_sek",8);
        JSONObject secondEstimate=new JSONObject().put("available",true).put("price_complete",false).put("net_sek",-1);
        plans.getJSONObject(1).put("windows",new JSONArray().put(new JSONObject()
            .put("start",3600).put("end",7200).put("savings_estimate",firstEstimate)));
        plans.getJSONObject(0).put("windows",new JSONArray().put(new JSONObject()
            .put("start",7200).put("end",8100).put("savings_estimate",secondEstimate)));
        JSONObject mixed=new JSONObject().put("plans",plans);
        JSONObject onlyOn=new JSONObject().put("plans",new JSONArray().put(new JSONObject().put("intervals",
            new JSONArray().put(new JSONObject().put("start",0).put("end",86400).put("price",1).put("off",false)))));
        runOnMainSync(() -> {
            ScheduleStrip strip=new ScheduleStrip(getTargetContext());
            strip.update(mixed,start);
            String description=strip.getContentDescription().toString();
            check(description.contains("OFF 02:00–03:15, 1h15m") && !description.contains(" ON "),
                "Chart lists only OFF ranges with both times and duration");
            check(strip.estimatedSavings().equals(String.format(Locale.getDefault(),"%+.2f SEK",7.0)
                +" · published hours only · fallback pricing"),"Combine signed estimates from both plans and qualify incomplete prices");
            strip.update(mixed,5400);
            check(strip.estimatedSavings().startsWith(String.format(Locale.getDefault(),"%+.2f SEK",3.0)),
                "Only the remaining half of an active window counts");
            strip.update(mixed,5400-86400);
            check(strip.estimatedSavings().startsWith(String.format(Locale.getDefault(),"%+.2f SEK",4.0)),
                "Count only the part before the end of the rolling day");
            secondEstimate.remove("available");
            strip.update(mixed,0);
            check(strip.estimatedSavings().equals("—"),"Missing active-window estimate cannot count as zero");
            strip.update(onlyOn,0);
            check(strip.estimatedSavings().equals(String.format(Locale.getDefault(),"%+.2f SEK",0.0)),"Fully published day without OFF windows saves zero");
            check(strip.getContentDescription().toString().contains("No planned OFF windows"),"All-ON schedule has a clear empty state");
            strip.update(new JSONObject(),0);
            check(strip.estimatedSavings().equals("—"),"No plan has no savings forecast");
            check(strip.getContentDescription().toString().contains("Waiting for published prices"),"Missing prices are distinguished from all-ON");
        });
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            rollingForecast();
            data = fixture();
            activity = startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(() -> {
                try { ((AcClient)field(activity, "client")).stop(); } catch (Exception error) { throw new RuntimeException(error); }
                dashboard = new EnergyDashboard(activity, paused -> { throw new AssertionError("No pause/control writes"); });
                scroll = new ScrollView(activity); scroll.setPadding(20, 20, 20, 20); scroll.addView(dashboard); activity.setContentView(scroll);
                dashboard.update(data, true, false);
            }); idle();
            LinearLayout windows = (LinearLayout)field(dashboard, "windows");
            check(windows.getChildCount() == 5, "Three windows and two gaps");
            for (int i = 0; i < 3; i++) {
                LinearLayout tile = (LinearLayout)windows.getChildAt(i*2);
                LinearLayout values = (LinearLayout)tile.getChildAt(0);
                TextView number = (TextView)values.getChildAt(2);
                String label = number.getText().toString();
                check(i == 2 ? label.contains("unavailable") : label.contains(String.format(Locale.getDefault(), "%+.2f", i == 0 ? 2.22 : -.10)), "Signed/unavailable estimate " + i);
                check(tile.isClickable() && tile.isFocusable(), "Accessible estimate action " + i);
                check(number.getLayout() != null && number.getHeight() >= number.getLayout().getHeight(), "Estimate text fits " + i);
                if (i == 1) check(((TextView)values.getChildAt(3)).getText().toString().contains("fallback"), "Fallback cue on tile");
                runOnMainSync(() -> tile.performClick()); idle();
                String dialog = "";
                for (int attempt = 0; attempt < 30; attempt++) {
                    dialog = accessibleText(getUiAutomation().getRootInActiveWindow());
                    if (dialog.contains("OFF-window estimate")) break;
                    android.os.SystemClock.sleep(100);
                }
                check(dialog.contains("OFF-window estimate"), "Estimate dialog opens " + i + ": " + dialog);
                if (i == 0) screenshot("window-estimate-detail.png");
                if (i < 2) {
                    check(dialog.contains("Avoided heating:") && dialog.contains("Reheating:") && dialog.contains("Pi electricity:"), "Net cost breakdown " + i);
                    if (i == 1) check(dialog.contains("Fallback price used:"), "Fallback explanation");
                } else check(dialog.contains("require last-known HEAT mode"), "Unavailable reason");
                check(close(getUiAutomation().getRootInActiveWindow()), "Close read-only dialog " + i); idle();
            }
            runOnMainSync(() -> dashboard.update(data, false, false)); idle();
            check(((TextView)field(dashboard, "statusTitle")).getText().toString().contains("Offline"), "Cached plan remains labelled offline");
            runOnMainSync(() -> windows.requestRectangleOnScreen(new android.graphics.Rect(0,0,windows.getWidth(),windows.getHeight()), true)); idle();
            screenshot("window-estimate-qa.png");
            largePlanResponse();
            result.putString("stream", checks + " Window estimate regression checks passed\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "FAILED: " + android.util.Log.getStackTraceString(error) + "\n"); finish(Activity.RESULT_CANCELED, result);
        }
    }
}
