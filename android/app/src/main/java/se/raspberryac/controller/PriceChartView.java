package se.raspberryac.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Read-only, timestamp-based price chart. An amber bar is a plan, never appliance feedback. */
final class PriceChartView extends View {
    interface OnIntervalSelected { void selected(JSONObject interval, int index); }
    private static final int INK = Color.rgb(20, 43, 53);
    private static final int TEAL = Color.rgb(8, 127, 121);
    private static final int AMBER = Color.rgb(233, 162, 59);
    private static final int MUTED = Color.rgb(94, 115, 123);
    private static final TimeZone STOCKHOLM = TimeZone.getTimeZone("Europe/Stockholm");
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<JSONObject> intervals = new ArrayList<>();
    private final RectF plot = new RectF();
    private final float density;
    private final int touchSlop;
    private int selected = -1;
    private String date = "";
    private double average = Double.NaN, lower, upper;
    private float downX, downY;
    private boolean dragging;
    private OnIntervalSelected listener;

    PriceChartView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription("Electricity prices. Select an interval with arrow keys or accessibility actions. The price table provides all values.");
    }

    void setOnIntervalSelected(OnIntervalSelected value) { listener = value; }

    /** The API's intervals field is canonical. Old cached hourly plans remain readable. */
    static JSONArray rows(JSONObject plan) {
        if (plan == null) return null;
        JSONArray values = plan.optJSONArray("intervals");
        return values == null ? plan.optJSONArray("hours") : values;
    }

    static int intervalSeconds(JSONObject plan) {
        JSONArray values = rows(plan);
        int observed = 0;
        if (values != null) for (int index = 0; index < values.length(); index++) {
            JSONObject value = values.optJSONObject(index);
            if (value == null) continue;
            double duration = value.optDouble("end", Double.NaN) - value.optDouble("start", Double.NaN);
            if (!Double.isFinite(duration) || duration <= 0 || duration != Math.rint(duration)) return 0;
            if (observed > 0 && observed != (int) duration) return 0;
            observed = (int) duration;
        }
        // Inspect actual rows first: stale hourly data must never be labelled quarter-hourly.
        return observed > 0 ? observed : plan == null ? 0 : plan.optInt("interval_seconds", 0);
    }

    static String resolution(JSONObject plan) {
        int seconds = intervalSeconds(plan);
        return seconds == 900 ? "15-minute" : seconds == 3600 ? "Hourly"
            : seconds > 0 && seconds % 60 == 0 ? (seconds / 60) + "-minute" : "Interval";
    }

    void refreshClock() { invalidate(); }

    void setPlan(JSONObject plan) {
        double previousStart = selected >= 0 && selected < intervals.size()
            ? intervals.get(selected).optDouble("start", -1) : -1;
        String nextDate = plan == null ? "" : plan.optString("date");
        boolean sameDay = date.equals(nextDate);
        date = nextDate;
        intervals.clear();
        JSONArray supplied = plan == null ? null : rows(plan);
        if (supplied != null) for (int index = 0; index < supplied.length(); index++) {
            JSONObject interval = supplied.optJSONObject(index);
            if (interval == null) continue;
            double start = interval.optDouble("start", Double.NaN);
            double end = interval.optDouble("end", Double.NaN);
            double price = interval.optDouble("price", Double.NaN);
            if (finite(start) && finite(end) && end > start && finite(price)) intervals.add(interval);
        }
        average = plan == null || plan.isNull("average_price") ? Double.NaN
            : plan.optDouble("average_price", Double.NaN);
        selected = -1;
        if (sameDay) for (int index = 0; index < intervals.size(); index++)
            if (intervals.get(index).optDouble("start") == previousStart) selected = index;
        if (selected < 0 && !intervals.isEmpty()) {
            double now = System.currentTimeMillis() / 1000.0;
            selected = 0;
            for (int index = 0; index < intervals.size(); index++) {
                JSONObject interval = intervals.get(index);
                if (interval.optDouble("start") <= now && now < interval.optDouble("end")) selected = index;
            }
        }
        announceSelection(false);
        invalidate();
    }

    private boolean finite(double value) { return !Double.isNaN(value) && !Double.isInfinite(value); }
    private float dp(float value) { return density * value; }
    private float sp(float value) { return value * getResources().getDisplayMetrics().scaledDensity; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int height = Math.round(dp(224));
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), resolveSize(height, heightSpec));
    }

    private float y(double value) {
        return (float) (plot.bottom - (value - lower) / (upper - lower) * plot.height());
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (intervals.isEmpty()) {
            paint.setColor(MUTED);
            paint.setTextSize(sp(13));
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("Waiting for published prices", getWidth() / 2f, getHeight() / 2f, paint);
            return;
        }
        double minimum = 0, maximum = 0;
        for (JSONObject interval : intervals) {
            double price = interval.optDouble("price") * 100;
            minimum = Math.min(minimum, price);
            maximum = Math.max(maximum, price);
        }
        if (finite(average)) {
            minimum = Math.min(minimum, average * 100);
            maximum = Math.max(maximum, average * 100);
        }
        double span = Math.max(10, maximum - minimum);
        lower = minimum < 0 ? minimum - span * .08 : 0;
        upper = Math.max(10, maximum + span * .16);
        plot.set(dp(39), dp(25), getWidth() - dp(9), getHeight() - dp(32));
        float zero = y(0);

        paint.setTextSize(sp(10));
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setColor(MUTED);
        canvas.drawText(String.format(Locale.getDefault(), "%.0f", maximum), plot.left - dp(7), y(maximum) + dp(3), paint);
        canvas.drawText("0", plot.left - dp(7), zero + dp(3), paint);
        if (minimum < 0) canvas.drawText(String.format(Locale.getDefault(), "%.0f", minimum), plot.left - dp(7), y(minimum) + dp(3), paint);
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("öre/kWh", 0, dp(12), paint);
        paint.setColor(Color.rgb(220, 229, 230));
        paint.setStrokeWidth(dp(1));
        canvas.drawLine(plot.left, zero, plot.right, zero, paint);
        canvas.drawLine(plot.left, plot.bottom, plot.right, plot.bottom, paint);

        double first = intervals.get(0).optDouble("start"), end = intervals.get(intervals.size() - 1).optDouble("end");
        double duration = end - first;
        for (int index = 0; index < intervals.size(); index++) {
            JSONObject interval = intervals.get(index);
            float left = plot.left + (float) ((interval.optDouble("start") - first) / duration) * plot.width();
            float right = plot.left + (float) ((interval.optDouble("end") - first) / duration) * plot.width();
            float priceY = y(interval.optDouble("price") * 100);
            float gap = Math.min(dp(2), (right - left) * .16f);
            float top = Math.min(zero, priceY), bottom = Math.max(zero, priceY);
            if (bottom - top < dp(2)) top = bottom - dp(2);
            paint.setColor(interval.optBoolean("off") ? AMBER : TEAL);
            paint.setAlpha(index == selected ? 255 : 195);
            canvas.drawRoundRect(left + gap, top, right - gap, bottom, dp(2), dp(2), paint);
            paint.setAlpha(255);
            if (index == selected) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(INK);
                paint.setStrokeWidth(dp(1.5f));
                canvas.drawRoundRect(left + gap - dp(1), top - dp(2), right - gap + dp(1), bottom + dp(2), dp(3), dp(3), paint);
                paint.setStyle(Paint.Style.FILL);
            }
        }
        if (finite(average)) {
            paint.setColor(MUTED);
            paint.setStrokeWidth(dp(1));
            paint.setPathEffect(new DashPathEffect(new float[]{dp(4), dp(3)}, 0));
            canvas.drawLine(plot.left, y(average * 100), plot.right, y(average * 100), paint);
            paint.setPathEffect(null);
        }
        double now = System.currentTimeMillis() / 1000.0;
        if (first <= now && now < end) {
            float x = plot.left + (float) ((now - first) / duration) * plot.width();
            paint.setColor(INK);
            paint.setStrokeWidth(dp(1.5f));
            canvas.drawLine(x, plot.top, x, plot.bottom, paint);
            canvas.drawCircle(x, plot.top, dp(3), paint);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(sp(9));
            canvas.drawText("NOW", Math.max(plot.left + dp(12), Math.min(plot.right - dp(12), x)), plot.top - dp(8), paint);
        }
        paint.setTextSize(sp(10));
        paint.setColor(MUTED);
        paint.setTextAlign(Paint.Align.CENTER);
        float lastLabelX = -getWidth();
        for (int index = 0; index < intervals.size(); index++) {
            JSONObject interval = intervals.get(index);
            int wallHour;
            try { wallHour = Integer.parseInt(time(interval.optDouble("start"), "HH")); }
            catch (NumberFormatException ignored) { wallHour = index; }
            float x = plot.left + (float) ((interval.optDouble("start") - first) / duration) * plot.width();
            if (index == 0 || wallHour % 6 == 0 && "00".equals(time(interval.optDouble("start"), "mm"))
                && x - lastLabelX >= dp(30)) {
                canvas.drawText(time(interval.optDouble("start"), "HH"), x, plot.bottom + dp(19), paint);
                lastLabelX = x;
            }
        }
        paint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(time(end, "HH"), plot.right, plot.bottom + dp(19), paint);
    }

    private String time(double seconds, String pattern) {
        SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.getDefault());
        format.setTimeZone(STOCKHOLM);
        return format.format(new Date((long) (seconds * 1000)));
    }

    private void choose(float x, boolean announce) {
        if (intervals.isEmpty() || plot.width() <= 0) return;
        double first = intervals.get(0).optDouble("start"), end = intervals.get(intervals.size() - 1).optDouble("end");
        double instant = first + Math.max(0, Math.min(.999999, (x - plot.left) / plot.width())) * (end - first);
        int index = 0;
        for (int candidate = 0; candidate < intervals.size(); candidate++)
            if (intervals.get(candidate).optDouble("start") <= instant) index = candidate;
        if (selected != index) {
            selected = index;
            announceSelection(announce);
            invalidate();
        }
    }

    private void announceSelection(boolean announce) {
        if (selected < 0 || selected >= intervals.size()) {
            setContentDescription("Price chart. No published interval data is available.");
            if (listener != null) listener.selected(null, -1);
            return;
        }
        JSONObject interval = intervals.get(selected);
        String summary = time(interval.optDouble("start"), "EEE HH:mm 'UTC'XXX") + " to "
            + time(interval.optDouble("end"), "HH:mm 'UTC'XXX") + ", "
            + String.format(Locale.getDefault(), "%.1f öre per kWh", interval.optDouble("price") * 100)
            + (interval.optBoolean("off") ? ", planned OFF" : ", no planned OFF");
        setContentDescription(summary + ". Interval " + (selected + 1) + " of " + intervals.size()
            + ". Swipe to change interval. Full values in the Prices table.");
        if (listener != null) listener.selected(interval, selected);
        if (announce) sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (intervals.isEmpty()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                requestFocus();
                downX = event.getX(); downY = event.getY(); dragging = false;
                // Wait for a tap or horizontal drag. A vertical page scroll
                // must not replace the interval the user was inspecting.
                return true;
            case MotionEvent.ACTION_MOVE:
                float deltaX = Math.abs(event.getX() - downX), deltaY = Math.abs(event.getY() - downY);
                if (!dragging && deltaX > touchSlop && deltaX > deltaY) {
                    dragging = true;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) choose(event.getX(), false);
                return true;
            case MotionEvent.ACTION_UP:
                choose(event.getX(), true);
                performClick();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default: return super.onTouchEvent(event);
        }
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    boolean canMove(int amount) {
        return selected >= 0 && selected + amount >= 0 && selected + amount < intervals.size();
    }

    boolean moveSelection(int amount) {
        int next = Math.max(0, Math.min(intervals.size() - 1, selected + amount));
        if (intervals.isEmpty() || next == selected) return false;
        selected = next;
        announceSelection(true);
        invalidate();
        return true;
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return moveSelection(1);
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return moveSelection(-1);
        return super.onKeyDown(keyCode, event);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.SeekBar");
        if (!intervals.isEmpty()) {
            info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, intervals.size() - 1, Math.max(0, selected)));
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
        }
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return moveSelection(1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return moveSelection(-1);
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId() && arguments != null
            && arguments.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)) {
            float progress = arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE);
            return Float.isFinite(progress) && moveSelection(Math.round(progress) - selected);
        }
        return super.performAccessibilityAction(action, arguments);
    }
}
