package se.raspberryac.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;

/** Recent daily estimates on a shared zero baseline, with gaps for unavailable days. */
final class SavingsStrip extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private JSONArray days;
    SavingsStrip(Context c) { super(c); }
    void update(JSONArray values) {
        days=values; setContentDescription("Daily estimated net savings, latest "+Math.min(30,days==null?0:days.length())+" recorded days");
        invalidate();
    }
    @Override protected void onDraw(Canvas c) {
        int end=days==null?0:days.length(), begin=Math.max(0,end-30);
        double low=0, high=0;
        boolean known=false;
        for(int i=begin;i<end;i++) {
            double n=value(i);
            if(Double.isFinite(n)) { low=Math.min(low,n); high=Math.max(high,n); known=true; }
        }
        if(!known) {
            paint.setColor(Ui.MUTED); paint.setTextSize(getResources().getDisplayMetrics().scaledDensity*12);
            c.drawText("No daily estimates",0,getHeight()*.6f,paint); return;
        }
        double scale=(getHeight()-4)/Math.max(.01,high-low);
        float zero=(float)(2+high*scale), step=(float)getWidth()/(end-begin);
        paint.setColor(Ui.LINE); c.drawLine(0,zero,getWidth(),zero,paint);
        for(int i=begin;i<end;i++) {
            double n=value(i); if(!Double.isFinite(n)) continue;
            float y=(float)(zero-n*scale), left=(i-begin)*step;
            paint.setColor(n>=0?Ui.GREEN:0xffb7792d);
            c.drawRoundRect(left,Math.min(y,zero),left+step*.8f,Math.max(y,zero)+1,2,2,paint);
        }
    }
    private double value(int index) {
        JSONObject row=days.optJSONObject(index); return row==null?Double.NaN:row.optDouble("net_sek");
    }
}
