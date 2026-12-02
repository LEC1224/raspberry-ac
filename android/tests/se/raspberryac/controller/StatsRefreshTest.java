package se.raspberryac.controller;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.json.*;
import java.lang.reflect.Field;
import java.util.Map;

/** Real Android layout/polling regressions with fixtures; never issues controls. */
public final class StatsRefreshTest extends Instrumentation {
    private Activity activity;
    private StatsDashboard dashboard;
    private int checks, refreshes;

    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private void check(boolean value, String label) {
        if (!value) throw new AssertionError(label); checks++;
    }
    private Object field(Object object, String name) {
        try { Field f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object); }
        catch (Exception error) { throw new RuntimeException(error); }
    }
    private String text(String name) { return ((TextView)field(dashboard, name)).getText().toString(); }
    private JSONObject fixture(int lastDay, double total) {
        try {
            JSONArray days = new JSONArray();
            for (int day = 16; day <= lastDay; day++) days.put(new JSONObject()
                .put("period", "2026-10-" + day).put("net_sek", day == 22 ? 1.54 : -.05)
                .put("net_kwh", .1).put("off_hours", 0));
            JSONObject data = new JSONObject().put("summary", new JSONObject().put("period", "all")
                .put("net_sek", total).put("net_kwh", .2).put("off_hours", 16.25))
                .put("daily", days);
            return new JSONObject(data.toString()).put("simple", data).put("dataset_id", "fixture")
                .put("through_at", 1793185200).put("config", new JSONObject());
        } catch (Exception error) { throw new RuntimeException(error); }
    }
    private void update(int day, double total) {
        runOnMainSync(() -> dashboard.update(fixture(day, total), new JSONObject(), true, false));
        android.os.SystemClock.sleep(150);
        waitForIdleSync();
    }
    private void atLatest(String label) {
        HorizontalScrollView timeline = (HorizontalScrollView)field(dashboard, "timeline");
        View chart = (View)field(dashboard, "chart");
        for (int i = 0; i < 20 && (timeline.getWidth() == 0
             || Math.abs(timeline.getScrollX() - (chart.getWidth() - timeline.getWidth())) > 2); i++) {
            android.os.SystemClock.sleep(50); waitForIdleSync();
        }
        check(timeline.getWidth() > 0 && chart.getWidth() > timeline.getWidth(),
              "Real horizontal layout: " + chart.getWidth() + "/" + timeline.getWidth()
              + " requested=" + chart.getLayoutParams().width + " group=" + field(dashboard, "groupIndex")
              + " description=" + chart.getContentDescription());
        check(Math.abs(timeline.getScrollX() - (chart.getWidth() - timeline.getWidth())) <= 2, label);
    }
    private Button button(View view, String label) {
        if (view instanceof Button && ((Button)view).getText().toString().equals(label)) return (Button)view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)view).getChildCount(); i++) {
            Button result = button(((ViewGroup)view).getChildAt(i), label); if (result != null) return result;
        }
        return null;
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        int outcome = Activity.RESULT_CANCELED;
        SharedPreferences prefs = getTargetContext().getSharedPreferences("savings-view", 0);
        Map<String, ?> previous = prefs.getAll();
        try {
            activity = startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(() -> {
                ((AcClient)field(activity, "client")).stop();
                prefs.edit().putBoolean("simple", true).putInt("group", 1).putString("period", "2026-10-22").commit();
                dashboard = new StatsDashboard(activity, new StatsDashboard.Callback() {
                    public void configure() { throw new AssertionError("No configuration writes"); }
                    public void export() { throw new AssertionError("No exports"); }
                    public void refresh() { refreshes++; }
                });
                ScrollView scroll = new ScrollView(activity);
                int padding = Math.round(16 * activity.getResources().getDisplayMetrics().density);
                scroll.setPadding(padding, padding, padding, padding);
                scroll.addView(dashboard); activity.setContentView(scroll);
            });
            update(23, 1.42);
            check(field(dashboard, "selectedPeriod").equals("all"), "Old saved date cannot pin initial total");
            check(text("description").contains("All tracked time"), "Starts with running total");
            check(((View)field(dashboard, "runningTotal")).getVisibility() == View.GONE,
                  "All-time shortcut is hidden when already viewing all time");
            atLatest("Initial history reveals latest point");
            update(28, 1.20);
            atLatest("Appended periods stay visible at newest edge");
            check(((View)field(dashboard, "chart")).getContentDescription().toString().contains("2026-10-28"), "New dates reach graph");
            check(text("total").contains("1.20"), "Incoming total replaces old estimate");
            runOnMainSync(() -> ((Spinner)field(dashboard, "periods")).setSelection(7));
            waitForIdleSync();
            check(field(dashboard, "selectedPeriod").equals("2026-10-22"), "Historical date selected");
            check(((View)field(dashboard, "runningTotal")).getVisibility() == View.VISIBLE, "Selected period exposes return to total");
            update(28, 1.19);
            check(text("total").contains("1.54"), "Historical selection survives polling");
            runOnMainSync(() -> ((HorizontalScrollView)field(dashboard, "timeline")).scrollTo(0, 0));
            update(29, 1.18);
            check(((HorizontalScrollView)field(dashboard, "timeline")).getScrollX() == 0, "Older browsing survives new data");
            runOnMainSync(() -> dashboard.shown()); waitForIdleSync();
            check(refreshes == 1, "Entering Stats requests fresh data");
            atLatest("Entering Stats reveals newest data");
            runOnMainSync(() -> button(dashboard, "Show running total").performClick()); waitForIdleSync();
            check(field(dashboard, "selectedPeriod").equals("all"), "Running-total button clears historical selection");
            check(text("total").contains("1.18"), "Running-total button shows fresh cumulative value");
            runOnMainSync(() -> {
                ((Spinner)field(dashboard, "periods")).setSelection(1);
                ((HorizontalScrollView)field(dashboard, "timeline")).scrollTo(0, 0);
            }); waitForIdleSync();
            runOnMainSync(() -> dashboard.foreground()); waitForIdleSync();
            check(field(dashboard, "selectedPeriod").equals("all"), "Returning to app resets to running total");
            atLatest("Returning to app reveals latest chart even when its size is unchanged");
            runOnMainSync(() -> dashboard.sync(true, "")); waitForIdleSync();
            check(text("freshness").contains("28 Oct 2026"), "Coverage timestamp is visible");
            check(text("caveat").contains("Live Pi"), "Successful fetch identifies live data");
            check(!text("description").contains("Saved"), "Hero marks only stale totals as saved");
            runOnMainSync(() -> dashboard.sync(false, "Couldn’t refresh estimates · retrying automatically"));
            check(!text("caveat").contains("Live Pi") && text("freshness").contains("retrying"), "Failure identifies retained estimate");
            check(text("description").contains("Saved"), "Retained estimate is labelled before scrolling");
            runOnMainSync(() -> dashboard.update(fixture(29, 1.18), new JSONObject(), false, false));
            check(text("freshness").contains("Offline"), "Offline data is labelled");
            JSONObject gaps = fixture(22, 2.50);
            gaps.getJSONObject("summary").put("net_sek", JSONObject.NULL).put("unpriced_hours", 1.25);
            JSONArray advancedDays=gaps.getJSONArray("daily");
            for (int i=0;i<advancedDays.length();i++) advancedDays.getJSONObject(i).put("net_sek", JSONObject.NULL);
            runOnMainSync(() -> {
                dashboard.update(gaps, new JSONObject(), true, false);
                button(dashboard,"Advanced").performClick();
                ((Button)field(dashboard,"money")).performClick();
            }); waitForIdleSync();
            check(text("description").contains("Missing price intervals") && text("total").contains("—"), "Missing advanced total retains its reason and no invented number");
            check(text("simple").contains("2.50"), "Simple preview uses the same all-time period");
            check(((View)field(dashboard,"seriesNote")).getVisibility()==View.VISIBLE && ((StatsChartView)field(dashboard,"chart")).completePoints()==0, "All-missing history gets one visible explanation");
            runOnMainSync(() -> ((Spinner)field(dashboard,"periods")).setSelection(1)); waitForIdleSync();
            check(text("simple").contains("1.54"), "Choosing a missing day previews only that day's rough estimate");
            runOnMainSync(() -> ((Button)field(dashboard,"electricity")).performClick()); waitForIdleSync();
            check(((View)field(dashboard,"seriesNote")).getVisibility()==View.GONE && ((StatsChartView)field(dashboard,"chart")).completePoints()>0, "Available kWh remain plotted when all corresponding costs are missing");
            result.putString("stream", checks + " Stats refresh/layout regression checks passed\n");
            outcome = Activity.RESULT_OK;
        } catch (Throwable error) {
            result.putString("stream", "FAILED: " + error.toString() + "\n");
        } finally {
            SharedPreferences.Editor edit = prefs.edit().clear();
            for (Map.Entry<String, ?> entry : previous.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof String) edit.putString(entry.getKey(), (String)value);
                else if (value instanceof Boolean) edit.putBoolean(entry.getKey(), (Boolean)value);
                else if (value instanceof Integer) edit.putInt(entry.getKey(), (Integer)value);
            }
            edit.commit();
        }
        finish(outcome, result);
    }
}
