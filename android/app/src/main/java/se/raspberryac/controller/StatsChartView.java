package se.raspberryac.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;

/** Horizontal time series; older periods on the left, one selectable point per period. */
final class StatsChartView extends View {
    interface Selection { void select(String period); }
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path fill = new Path();
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final int POS = Ui.GREEN, NEG = 0xff96601e;
    private final Selection selection;
    private JSONArray rows = new JSONArray();
    private boolean money = true;
    private int selected = -1, complete;
    private float downX, downY;
    StatsChartView(Context context, Selection selection) {
        super(context); this.selection = selection; setFocusable(true); setFocusableInTouchMode(true); setClickable(true);
    }
    void update(JSONArray values, boolean money, String period) {
        rows = values == null ? new JSONArray() : values; this.money = money; selected = -1; complete = 0;
        StringBuilder description = new StringBuilder("Estimated net ").append(money ? "SEK" : "kWh")
            .append(". Horizontal timeline. ").append(rows.length()).append(" periods");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i); if (row == null) continue;
            if (period.equals(row.optString("period"))) selected = i;
            if (Double.isFinite(row.optDouble(money ? "net_sek" : "net_kwh"))) complete++;
        }
        if (complete < rows.length()) description.append(", ").append(rows.length() - complete).append(" with incomplete estimates");
        if (rows.length() > 0) description.append(", through ").append(fullLabel(rows.length() - 1));
        if (selected >= 0) {
            double value = rows.optJSONObject(selected).optDouble(money ? "net_sek" : "net_kwh", Double.NaN);
            description.append(". ").append(Double.isFinite(value) ? String.format(Locale.getDefault(), "%+.2f %s", value, money ? "SEK" : "kWh") : "Incomplete");
        }
        description.append(". Selected: ").append(selected < 0 ? "All tracked time"
            : rows.optJSONObject(selected).optString("label", rows.optJSONObject(selected).optString("period")));
        setContentDescription(description);
        android.view.ViewGroup.LayoutParams layout = getLayoutParams();
        if (layout != null) {
            int width = desiredWidth(), height = desiredHeight();
            if (layout.width != width || layout.height != height) { layout.width = width; layout.height = height; setLayoutParams(layout); }
        }
        invalidate();
    }
    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // HorizontalScrollView gives its child an UNSPECIFIED width. View's
        // default measurement discards the requested timeline width, clipping
        // every point past the first screen instead of enabling scrolling.
        setMeasuredDimension(resolveSize(desiredWidth(), widthSpec), resolveSize(desiredHeight(), heightSpec));
    }
    private float font() { return getResources().getConfiguration().fontScale; }
    private float cell() { return dp(84) * Math.max(1, font()); }
    int completePoints() { return complete; }
    private int desiredHeight() { return (int)(complete == 0 ? dp(76) * Math.max(1, font()) : dp(202)); }
    private int desiredWidth() { return (int)(Math.max(1, rows.length()) * cell()); }
    private float step() { return Math.max(cell(), (float)getWidth() / Math.max(1, rows.length())); }
    private float pointX(int index) { return (index + .5f) * step(); }
    private String fullLabel(int index) { JSONObject row = rows.optJSONObject(index); return row.optString("label", row.optString("period")); }
    private void choose(int index) {
        if (rows.length() == 0) return;
        requestFocus();
        selected = Math.max(0, Math.min(rows.length() - 1, index));
        selection.select(rows.optJSONObject(selected).optString("period"));
        requestRectangleOnScreen(new android.graphics.Rect((int)pointX(selected) - (int)dp(50), 0,
            (int)pointX(selected) + (int)dp(50), getHeight()));
        invalidate();
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) { downX = event.getX(); downY = event.getY(); return true; }
        if (event.getAction() == MotionEvent.ACTION_UP) {
            if (Math.abs(event.getX() - downX) < dp(12) && Math.abs(event.getY() - downY) < dp(12)) {
                choose((int)(event.getX() / step())); performClick();
            }
            return true;
        }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info); info.setScrollable(rows.length() > 1);
        if (rows.length() > 0 && selected != rows.length()-1) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, "Next period"));
        if (rows.length() > 0 && selected != 0) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, "Previous period"));
    }
    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (rows.length() > 0 && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            choose(selected < 0 ? (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 0 : rows.length() - 1)
                : selected + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1)); return true;
        }
        return super.performAccessibilityAction(action, args);
    }
    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            choose((selected < 0 ? rows.length() - 1 : selected) + (key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1)); return true;
        }
        return super.onKeyDown(key, event);
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float font = font();
        paint.setTextSize(dp(11) * font); paint.setColor(Ui.MUTED);
        paint.setTextAlign(Paint.Align.CENTER); paint.setTypeface(Typeface.DEFAULT);
        if (rows.length() == 0) { canvas.drawText("No recorded periods yet", getWidth() / 2f, getHeight() / 2f, paint); return; }
        double low = 0, high = 0;
        for (int i = 0; i < rows.length(); i++) {
            double value = rows.optJSONObject(i).optDouble(money ? "net_sek" : "net_kwh", Double.NaN);
            if (Double.isFinite(value)) { low = Math.min(low, value); high = Math.max(high, value); }
        }
        if (high - low < .01) { high += .005; low -= .005; }
        float top = dp(28) * font, bottom = getHeight() - dp(44) * font, range = Math.max(dp(16), bottom - top);
        float zero = bottom - (float)((-low) / (high - low)) * range;
        paint.setStrokeWidth(dp(1));
        for (int i=0; complete > 0 && i<=3; i++) {
            float y = bottom - range * i / 3;
            paint.setColor(0xffe7ede7); canvas.drawLine(0, y, getWidth(), y, paint);
        }
        if (complete > 0) {
            paint.setColor(0xffa9bcb0); canvas.drawLine(0, zero, getWidth(), zero, paint);
            paint.setColor(Ui.MUTED); canvas.drawText("0", dp(6), zero - dp(4), paint);
        }
        if (complete > 0 && selected >= 0) {
            paint.setColor(0xffcadbd0);
            canvas.drawLine(pointX(selected), top, pointX(selected), bottom, paint);
        }
        float previousX = 0, previousY = 0; boolean previous = false;
        String key = money ? "net_sek" : "net_kwh";
        for (int i = 0; i < rows.length(); i++) {
            double value = rows.optJSONObject(i).optDouble(key, Double.NaN);
            if (!Double.isFinite(value)) { previous = false; continue; }
            float x = pointX(i), y = bottom - (float)((value-low)/(high-low))*range;
            if (previous) {
                if ((previousY < zero && y > zero) || (previousY > zero && y < zero)) {
                    float cross = previousX + (x - previousX) * (zero - previousY) / (y - previousY);
                    section(canvas, previousX, previousY, cross, zero, zero, previousY < zero);
                    section(canvas, cross, zero, x, y, zero, value >= 0);
                } else section(canvas, previousX, previousY, x, y, zero, previousY <= zero && y <= zero);
            }
            previousX = x; previousY = y; previous = true;
        }
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            double value = row.optDouble(key, Double.NaN);
            float x = pointX(i);
            paint.setTypeface(medium); paint.setTextSize(dp(12) * font);
            if (Double.isFinite(value)) {
                float y = bottom - (float)((value - low) / (high - low)) * range;
                paint.setColor(value < 0 ? 0xfff3e1ca : 0xffcee9d8);
                if (selected == i) canvas.drawCircle(x, y, dp(10), paint);
                paint.setColor(value < 0 ? NEG : POS);
                canvas.drawCircle(x, y, dp(selected == i ? 5 : 3.5f), paint);
                canvas.drawText(String.format(Locale.getDefault(), "%+.2f", value), x, y - dp(11), paint);
            } else {
                float y=bottom+dp(2);
                if (selected == i) { paint.setColor(0xffe0eae2); canvas.drawCircle(x,y,dp(9),paint); }
                paint.setColor(selected == i ? Ui.GREEN : 0xff899d91);
                canvas.drawRoundRect(x-dp(4), y-dp(1), x+dp(4), y+dp(1), dp(1), dp(1), paint);
            }
            paint.setColor(selected == i ? Ui.GREEN : Ui.MUTED); paint.setTextSize(dp(11) * font);
            paint.setTypeface(selected == i ? medium : Typeface.DEFAULT);
            String label = fullLabel(i);
            if (row.has("start")) {
                int split = label.lastIndexOf(' ');
                canvas.drawText(split > 0 ? label.substring(0, split) : label, x, bottom + dp(20) * font, paint);
                if (split > 0) canvas.drawText(label.substring(split + 1), x, bottom + dp(35) * font, paint);
            } else canvas.drawText(label, x, bottom + dp(20) * font, paint);
        }
        paint.setTextAlign(Paint.Align.LEFT);
    }
    private void section(Canvas canvas, float x1, float y1, float x2, float y2, float zero, boolean positive) {
        fill.rewind(); fill.moveTo(x1, zero); fill.lineTo(x1, y1); fill.lineTo(x2, y2); fill.lineTo(x2, zero); fill.close();
        paint.setColor(positive ? 0x326bc48d : 0x32e5ae6c); canvas.drawPath(fill, paint);
        paint.setColor(positive ? POS : NEG); paint.setStrokeWidth(dp(2.5f)); canvas.drawLine(x1, y1, x2, y2, paint);
    }
}
