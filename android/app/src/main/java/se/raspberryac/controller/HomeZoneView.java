package se.raspberryac.controller;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Scaled cross-section of the selected zone, with the five-kilometre leg in green. */
final class HomeZoneView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int radius;
    HomeZoneView(Context context) { super(context); }

    void radius(int value) {
        radius = value;
        setContentDescription("Hemmet i mitten. Zongräns "+value+" km. Efter 5 km inåt återstår "+(value-5)+" km.");
        invalidate();
    }

    private void ink(int color,float width) {
        p.setColor(color);
        p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStyle(width == 0 ? Paint.Style.FILL : Paint.Style.STROKE);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w=getWidth(), h=getHeight(), u=Math.min(w/280f,h/164f);
        c.save(); c.translate(w/2,h/2); c.scale(u,u);
        ink(0xffedf5ed,0); c.drawRoundRect(-w/(2*u),-h/(2*u),w/(2*u),h/(2*u),12,12,p);
        ink(0xffd9e7da,0);
        for(int x=-180;x<=180;x+=12) for(int y=-96;y<=96;y+=12) c.drawCircle(x,y,.8f,p);
        float outer=68, inner=outer*(radius-5f)/radius;
        ink(0xffd8eadc,0); c.drawCircle(0,0,outer,p);
        ink(0xfff0f7ed,0); c.drawCircle(0,0,inner,p);
        ink(0xff749981,1.3f); c.drawCircle(0,0,outer,p);
        p.setPathEffect(new DashPathEffect(new float[]{3,4},0)); c.drawCircle(0,0,inner,p); p.setPathEffect(null);
        c.save(); c.rotate(-26);
        ink(0xffa4b7a9,2); c.drawLine(outer,0,109,0,p);
        ink(Ui.GREEN,5); c.drawLine(inner,0,outer,0,p);
        ink(Ui.GREEN,0); c.drawCircle(outer,0,4,p);
        Path arrow=new Path(); arrow.moveTo(inner-4,0); arrow.lineTo(inner+4,-5);
        arrow.lineTo(inner+4,5); arrow.close(); c.drawPath(arrow,p);
        c.restore();
        // Labels sit outside the rings so even a narrow 5 km band stays legible.
        ink(0xff789781,1);
        c.drawLine(-inner,0,-88,0,p); c.drawLine(outer,0,88,0,p);
        p.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        p.setTextAlign(Paint.Align.RIGHT); ink(Ui.MUTED,0); p.setTextSize(8);
        c.drawText("HEMMA",-90,-3,p);
        ink(Ui.INK,0); p.setTextSize(13); c.drawText((radius-5)+" km",-90,11,p);
        p.setTextAlign(Paint.Align.LEFT); ink(Ui.MUTED,0); p.setTextSize(8); c.drawText("GRÄNS",90,-3,p);
        ink(Ui.INK,0); p.setTextSize(13); c.drawText(radius+" km",90,11,p);
        ink(Ui.GREEN,0); c.drawCircle(0,0,11,p);
        ink(Color.WHITE,1.6f); c.drawLine(-6,0,0,-5,p); c.drawLine(0,-5,6,0,p);
        Path house=new Path(); house.moveTo(-4,-1); house.lineTo(-4,5); house.lineTo(4,5); house.lineTo(4,-1);
        c.drawPath(house,p); c.restore();
    }
}
