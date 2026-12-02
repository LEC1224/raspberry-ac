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
        float arc = radius * .86f;
        RectF ring = new RectF(cx - arc, cy - arc, cx + arc, cy + arc);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(1.5f)); paint.setStrokeCap(Paint.Cap.ROUND);
        for (int tick=0;tick<=26;tick++) {
            double angle=Math.toRadians(135+270*tick/26f);
            float x=(float)Math.cos(angle), y=(float)Math.sin(angle), outer=radius*(tick%2==0?1:.97f);
            paint.setColor(known && tick<=(temperature-17)*2 ? 0xff7eb39a : 0xff486c5f);
            canvas.drawLine(cx+x*radius*.94f,cy+y*radius*.94f,cx+x*outer,cy+y*outer,paint);
        }
        paint.setStrokeWidth(dp(4)); paint.setColor(0xff355c4f); canvas.drawArc(ring, 135, 270, false, paint);
        if (known) {
            paint.setColor(Ui.MINT);
            float sweep = Math.max(0, Math.min(1, (temperature - 17) / 13f)) * 270;
            canvas.drawArc(ring, 135, sweep, false, paint);
            double angle = Math.toRadians(135 + sweep);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx + arc * (float)Math.cos(angle), cy + arc * (float)Math.sin(angle), dp(4.5f), paint);
        }
        paint.setStyle(Paint.Style.FILL); paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL)); paint.setColor(0xffffffff);
        paint.setTextSize(Math.min(54 * getResources().getDisplayMetrics().scaledDensity, radius * .84f));
        // Anchor all three labels inside the dial at any width. Font ascent includes
        // unused headroom and previously pushed SETPOINT onto the arc at 320 dp.
        float numeralBaseline = cy + radius * .31f;
        float captionBaseline = cy - radius * .44f;
        canvas.drawText(known ? temperature + "°" : "—", cx, numeralBaseline, paint);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); paint.setColor(0xffc6dfcd);
        paint.setTextSize(Math.min(10 * getResources().getDisplayMetrics().scaledDensity, radius * .19f));
        canvas.drawText("SETPOINT", cx, captionBaseline, paint);
        canvas.drawText("17–30 °C", cx, cy + radius - dp(2), paint);
    }
}
