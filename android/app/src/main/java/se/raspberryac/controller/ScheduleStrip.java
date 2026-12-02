package se.raspberryac.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** A true elapsed-time axis. Missing prices keep their share of the 24-hour horizon. */
final class ScheduleStrip extends View {
    private static final long DAY = 86400;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm")
        .withZone(ZoneId.of("Europe/Stockholm"));
    private static final int OFF = 0xffa16415, ON = Ui.GREEN;
    static final class Slot {
        final long start,end;
        final double price;
        final String state;
        Slot(long start,long end,double price,String state) {
            this.start=start; this.end=end; this.price=price; this.state=state;
        }
    }

    static List<Slot> slots(JSONArray plans,long start) {
        long end=start+DAY;
        List<Slot> found=new ArrayList<>(), result=new ArrayList<>();
        if (plans!=null) for(int p=0;p<plans.length();p++) {
            JSONArray rows=PriceChartView.rows(plans.optJSONObject(p));
            if(rows==null) continue;
            for(int i=0;i<rows.length();i++) {
                JSONObject r=rows.optJSONObject(i);
                if(r==null || !Double.isFinite(r.optDouble("price"))) continue;
                long a=Math.max(start,r.optLong("start")), b=Math.min(end,r.optLong("end"));
                if(b>a) found.add(new Slot(a,b,r.optDouble("price")*100,r.optBoolean("off")?"OFF":"ON"));
            }
        }
        found.sort(Comparator.comparingLong(s -> s.start));
        long cursor=start;
        for(Slot slot:found) {
            if(slot.end<=cursor) continue;
            if(slot.start>cursor) result.add(new Slot(cursor,slot.start,Double.NaN,"—"));
            result.add(new Slot(Math.max(cursor,slot.start),slot.end,slot.price,slot.state));
            cursor=slot.end;
        }
        if(cursor<end) result.add(new Slot(cursor,end,Double.NaN,"—"));
        return result;
    }

    static List<Slot> runs(List<Slot> slots) {
        List<Slot> runs=new ArrayList<>();
        for(Slot s:slots) {
            if(!runs.isEmpty() && runs.get(runs.size()-1).state.equals(s.state)) {
                Slot prior=runs.remove(runs.size()-1);
                runs.add(new Slot(prior.start,s.end,Double.NaN,s.state));
            } else runs.add(s);
        }
        return runs;
    }
    static String duration(Slot s) {
        long minutes=(s.end-s.start)/60;
        return minutes/60+"h"+minutes%60+"m";
    }

    private List<Slot> bars=new ArrayList<>(), segments=new ArrayList<>();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Float> labelX=new ArrayList<>();
    private final List<Integer> lanes=new ArrayList<>();
    private JSONObject lastEnergy;
    private long start;
    private int laneCount;
    private double lower,upper;
    ScheduleStrip(Context context) { super(context); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES); }

    void update(JSONObject energy,long now) {
        long minute=now-now%60;
        if(energy==lastEnergy && minute==start) return;
        lastEnergy=energy; start=minute;
        bars=slots(energy.optJSONArray("plans"),start); segments=runs(bars);
        lower=0; upper=0;
        for(Slot s:bars) if(Double.isFinite(s.price)) { lower=Math.min(lower,s.price); upper=Math.max(upper,s.price); }
        if(upper==lower) upper=lower+1;
        StringBuilder text=new StringBuilder("Plan, next 24 hours.");
        for(Slot s:segments) text.append(" ").append(clock(s.start)).append(" ")
            .append(s.state.equals("—")?"Unpublished":s.state).append(" ").append(duration(s)).append(".");
        setContentDescription(text.toString()); requestLayout(); invalidate();
    }
    private static String clock(long seconds) {
        ZonedDateTime time=Instant.ofEpochSecond(seconds).atZone(CLOCK.getZone());
        String label=CLOCK.format(time);
        if(time.getZone().getRules().getValidOffsets(time.toLocalDateTime()).size()>1)
            label+=time.getOffset().getId();
        return label;
    }
    private float dp(float n) { return getResources().getDisplayMetrics().density*n; }
    private float sp(float n) { return getResources().getDisplayMetrics().scaledDensity*n; }
    private float x(long time,int width) { return dp(1)+(width-dp(2))*(time-start)/DAY; }
    private String label(Slot s) { return clock(s.start)+" "+(s.state.equals("—")?"· —":s.state); }
    private void measureLabels(int width) {
        labelX.clear(); lanes.clear();
        List<Float> ends=new ArrayList<>();
        paint.setTypeface(Typeface.DEFAULT_BOLD); paint.setTextSize(sp(11));
        for(Slot s:segments) {
            float w=Math.max(paint.measureText(label(s)),paint.measureText(duration(s)))+dp(3);
            float left=Math.max(0,Math.min(x(s.start,width),width-w));
            int lane=0;
            while(lane<ends.size() && left<ends.get(lane)+dp(5)) lane++;
            if(lane==ends.size()) ends.add(left+w); else ends.set(lane,left+w);
            labelX.add(left); lanes.add(lane);
        }
        laneCount=ends.size();
    }
    @Override protected void onMeasure(int ws,int hs) {
        int w=MeasureSpec.getSize(ws); measureLabels(w);
        setMeasuredDimension(w,(int)Math.ceil(dp(73)+sp(17)+laneCount*sp(31)));
    }
    @Override protected void onDraw(Canvas c) {
        int w=getWidth(); float top=sp(17), bottom=top+dp(55);
        float zero=y(0,top,bottom);
        paint.setTypeface(Typeface.DEFAULT); paint.setTextSize(sp(11)); paint.setColor(Ui.MUTED);
        String caption = "24 h plan";
        if (!bars.isEmpty() && !(bars.size()==1 && !Double.isFinite(bars.get(0).price)))
            caption+=String.format(Locale.getDefault(),"  ·  %.0f to %.0f öre/kWh",lower,upper);
        c.drawText(caption,0,sp(12),paint);
        String end=clock(start+DAY); c.drawText(end,w-paint.measureText(end),sp(12),paint);
        paint.setColor(Ui.LINE); c.drawLine(0,zero,w,zero,paint);
        for(Slot s:bars) {
            float left=x(s.start,w), right=x(s.end,w);
            if(!Double.isFinite(s.price)) {
                paint.setColor(0xffeff2ef); c.drawRect(left,top,right,bottom,paint);
                continue;
            }
            float bar=y(s.price,top,bottom);
            paint.setColor(s.state.equals("OFF")?0xffdda64d:0xff69aa8a);
            c.drawRect(left,Math.min(zero,bar),Math.max(left+1,right-dp(.5f)),Math.max(zero,bar)+1,paint);
        }
        if(bars.size()==1 && !Double.isFinite(bars.get(0).price)) {
            paint.setColor(Ui.MUTED); c.drawText("Waiting for published prices",dp(6),top+dp(30),paint);
        }
        if(lanes.size()!=segments.size()) measureLabels(w);
        for(int i=0;i<segments.size();i++) {
            Slot s=segments.get(i);
            float at=x(s.start,w), left=labelX.get(i);
            float baseline=bottom+dp(6)+sp(12)+lanes.get(i)*sp(31);
            paint.setColor(Ui.MUTED); c.drawLine(at,top,at,bottom+dp(3),paint);
            paint.setTypeface(Typeface.DEFAULT_BOLD); paint.setTextSize(sp(11));
            paint.setColor(s.state.equals("OFF")?OFF:s.state.equals("ON")?ON:Ui.MUTED);
            c.drawText(label(s),left,baseline,paint);
            paint.setTypeface(Typeface.DEFAULT); paint.setColor(Ui.MUTED);
            c.drawText(duration(s),left,baseline+sp(14),paint);
        }
    }
    private float y(double price,float top,float bottom) {
        return bottom-(float)((price-lower)/(upper-lower))*(bottom-top);
    }
}
