package se.raspberryac.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Read-only setpoint gauge. Commands remain on the explicit +/- buttons. */
final class SetpointView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int temperature = 23;
    private boolean known;
    SetpointView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        update(23, false);
    }
    void update(int temperature, boolean known) {
        this.temperature = temperature; this.known = known;
        setContentDescription(known ? "Last known set temperature " + temperature + " degrees Celsius, range 17 to 30"
            : "Set temperature unavailable");
        invalidate();
    }
    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float radius = Math.min(getWidth(), getHeight()) / 2f - dp(10);
        if (radius <= 0) return;
        RectF ring = new RectF(cx - radius, cy - radius, cx + radius, cy + radius);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(4)); paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(0xff35515b); canvas.drawArc(ring, 135, 270, false, paint);
        if (known) {
            paint.setColor(0xff70d9c2);
            float sweep = Math.max(0, Math.min(1, (temperature - 17) / 13f)) * 270;
            canvas.drawArc(ring, 135, sweep, false, paint);
            double angle = Math.toRadians(135 + sweep);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx + radius * (float)Math.cos(angle), cy + radius * (float)Math.sin(angle), dp(5), paint);
        }
        paint.setStyle(Paint.Style.FILL); paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL)); paint.setColor(0xffffffff);
        paint.setTextSize(Math.min(54 * getResources().getDisplayMetrics().scaledDensity, radius * .88f));
        float numeralBaseline = cy + dp(13);
        float captionBaseline = numeralBaseline + paint.ascent() - dp(6);
        canvas.drawText(known ? temperature + "°" : "—", cx, numeralBaseline, paint);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); paint.setColor(0xffbbced2);
        paint.setTextSize(Math.min(10 * getResources().getDisplayMetrics().scaledDensity, radius * .19f));
        canvas.drawText("SETPOINT", cx, captionBaseline, paint);
        canvas.drawText("17–30 °C", cx, cy + radius - dp(2), paint);
    }
}
