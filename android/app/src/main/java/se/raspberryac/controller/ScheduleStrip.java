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

    static List<Slot> publishedSlots(JSONArray plans) {
        List<Slot> found=new ArrayList<>(), result=new ArrayList<>();
        if (plans!=null) for(int p=0;p<plans.length();p++) {
            JSONArray rows=PriceChartView.rows(plans.optJSONObject(p));
            if(rows==null) continue;
            for(int i=0;i<rows.length();i++) {
                JSONObject r=rows.optJSONObject(i);
                if(r==null || !Double.isFinite(r.optDouble("price"))) continue;
                long a=r.optLong("start"), b=r.optLong("end");
                if(b>a) found.add(new Slot(a,b,r.optDouble("price")*100,r.optBoolean("off")?"OFF":"ON"));
            }
        }
        found.sort(Comparator.comparingLong(s -> s.start));
        long cursor=Long.MIN_VALUE;
        for(Slot slot:found) {
            if(slot.end<=cursor) continue;
            result.add(new Slot(Math.max(cursor,slot.start),slot.end,slot.price,slot.state));
            cursor=slot.end;
        }
        return result;
    }

    static List<Slot> visibleSlots(List<Slot> published,long start) {
        long end=start+DAY, cursor=start;
        List<Slot> result=new ArrayList<>();
        for(Slot slot:published) {
            long a=Math.max(start,slot.start), b=Math.min(end,slot.end);
            if(a>=b) continue;
            if(a>cursor) result.add(new Slot(cursor,a,Double.NaN,"—"));
            result.add(new Slot(a,b,slot.price,slot.state));
            cursor=b;
        }
        if(cursor<end) result.add(new Slot(cursor,end,Double.NaN,"—"));
        return result;
    }

    static List<Slot> runs(List<Slot> slots) {
        List<Slot> runs=new ArrayList<>();
        for(Slot s:slots) {
            if(!runs.isEmpty() && runs.get(runs.size()-1).end==s.start && runs.get(runs.size()-1).state.equals(s.state)) {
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

    static List<Slot> offWindows(List<Slot> published,long start) {
        List<Slot> visible=new ArrayList<>();
        for(Slot s:runs(published))
            if(s.state.equals("OFF") && s.end>start && s.start<start+DAY) visible.add(s);
        return visible;
    }

    static String timeRange(Slot s) {
        ZonedDateTime from=Instant.ofEpochSecond(s.start).atZone(CLOCK.getZone());
        ZonedDateTime to=Instant.ofEpochSecond(s.end).atZone(CLOCK.getZone());
        long days=to.toLocalDate().toEpochDay()-from.toLocalDate().toEpochDay();
        return clock(s.start)+"–"+clock(s.end)+(days>0?" (+"+days+"d)":"");
    }

    private List<Slot> outages=new ArrayList<>();
    private boolean hasPrices;
    private String savings="—";

    String estimatedSavings() { return savings; }

    /** Attribute the Pi's net window estimates to the OFF time visible in this chart. */
    private static String estimatedSavings(JSONArray plans,List<Slot> segments,boolean hasPrices,boolean missing) {
        if(!hasPrices) return "—";
        List<JSONObject> windows=new ArrayList<>();
        for(int p=0;p<plans.length();p++) {
            JSONObject plan=plans.optJSONObject(p);
            JSONArray rows=plan==null ? null : plan.optJSONArray("windows");
            if(rows==null) continue;
            for(int i=0;i<rows.length();i++) {
                JSONObject window=rows.optJSONObject(i);
                if(window!=null) windows.add(window);
            }
        }
        windows.sort(Comparator.comparingLong(w -> w.optLong("start")));
        double total=0;
        boolean fallback=false;
        for(Slot period:segments) {
            if(!period.state.equals("OFF")) continue;
            long cursor=period.start;
            for(JSONObject window:windows) {
                long start=window.optLong("start"), end=window.optLong("end");
                long left=Math.max(start,period.start), right=Math.min(end,period.end);
                if(left>=right) continue;
                JSONObject estimate=window.optJSONObject("savings_estimate");
                if(left!=cursor || estimate==null || !estimate.optBoolean("available")) return "—";
                double net=estimate.optDouble("net_sek");
                if(!Double.isFinite(net)) return "—";
                total+=net*((double)(right-left)/(end-start));
                fallback|=!estimate.optBoolean("price_complete",true);
                cursor=right;
            }
            if(cursor!=period.end) return "—";
        }
        String amount=String.format(Locale.getDefault(),"%+.2f SEK",total);
        if(missing) amount+=" · published hours only";
        if(fallback) amount+=" · fallback pricing";
        return amount;
    }
    private String emptyLabel="";
    private List<Slot> bars=new ArrayList<>(), segments=new ArrayList<>();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path curve=new android.graphics.Path();
    private JSONObject lastEnergy;
    private long start;
    private int columns;
    private float plotHeight;
    private double lower,upper;
    ScheduleStrip(Context context) { super(context); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES); }

    void update(JSONObject energy,long now) {
        long minute=now-now%60;
        if(energy==lastEnergy && minute==start) return;
        lastEnergy=energy; start=minute;
        JSONArray plans=energy.optJSONArray("plans");
        List<Slot> published=publishedSlots(plans);
        bars=visibleSlots(published,start); segments=runs(bars);
        outages=offWindows(published,start);
        hasPrices=false;
        boolean missing=false;
        for(Slot s:segments) {
            if(s.state.equals("—")) missing=true; else hasPrices=true;
        }
        savings=estimatedSavings(plans,segments,hasPrices,missing);
        emptyLabel=!hasPrices ? "Waiting for published prices"
            : missing ? "No OFF windows in published hours" : "No planned OFF windows";
        lower=0; upper=0;
        for(Slot s:bars) if(Double.isFinite(s.price)) { lower=Math.min(lower,s.price); upper=Math.max(upper,s.price); }
        if(upper==lower) upper=lower+1;
        StringBuilder text=new StringBuilder("Plan, next 24 hours.");
        for(Slot s:outages) text.append(" OFF ").append(timeRange(s)).append(", ").append(duration(s)).append(".");
        if(outages.isEmpty()) text.append(" ").append(emptyLabel).append(".");
        else if(missing) text.append(" Some prices are unpublished.");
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
    private float x(long time,int width) {
        float left=dp(3), right=width-dp(3);
        return left+(right-left)*(time-start)/DAY;
    }
    private int columns(int width) {
        // Leave enough room for both signed UTC offsets in the repeated autumn hour.
        paint.setTypeface(Typeface.DEFAULT_BOLD); paint.setTextSize(sp(13));
        float label=paint.measureText("00:00");
        for (Slot s:outages) label=Math.max(label,paint.measureText(timeRange(s)));
        paint.setTypeface(Typeface.DEFAULT); paint.setTextSize(sp(10));
        float cell=Math.max(label,paint.measureText("OFF · 23h59m"))+dp(13);
        return Math.max(1,Math.min(4,(int)(width/Math.max(dp(78),cell))));
    }
    private float plotTop() { return sp(14)+dp(12); }
    private float plotBottom() { return plotTop()+plotHeight; }
    private float eventsTop() { return plotBottom()+sp(14)+dp(12); }
    private float eventHeight() { return sp(28)+dp(10); }

    @Override protected void onMeasure(int ws,int hs) {
        int width=MeasureSpec.getSize(ws); columns=columns(width);
        int rows=outages.isEmpty() ? (hasPrices?1:0) : (outages.size()+columns-1)/columns;
        plotHeight=dp(68);
        int natural=(int)Math.ceil(eventsTop()+rows*eventHeight());
        int height=resolveSize(natural,hs);
        plotHeight+=Math.max(0,height-natural);
        setMeasuredDimension(width,height);
    }

    private float y(double price) {
        return plotBottom()-(float)((price-lower)/(upper-lower))*(plotBottom()-plotTop()-dp(4));
    }
    @Override protected void onDraw(Canvas c) {
        int w=getWidth();
        paint.setTypeface(Typeface.DEFAULT); paint.setStyle(Paint.Style.FILL); paint.setTextSize(sp(11));
        paint.setColor(Ui.MUTED);
        c.drawText("Next 24 hours",0,sp(12),paint);
        if(hasPrices) {
            String scale=String.format(Locale.getDefault(),"%.0f–%.0f öre/kWh",lower,upper);
            c.drawText(scale,w-paint.measureText(scale),sp(12),paint);
        }

        for(Slot s:segments) {
            float left=x(s.start,w),right=x(s.end,w);
            paint.setColor(s.state.equals("OFF")?0xfffff2dc:s.state.equals("ON")?0xfff0f7f0:0xfff0f1ee);
            c.drawRect(left,plotTop(),right,plotBottom(),paint);
        }
        paint.setColor(0xffcbd9ce); paint.setStrokeWidth(dp(.7f));
        c.drawLine(x(start,w),y(0),x(start+DAY,w),y(0),paint);
        double previous=Double.NaN;
        for(Slot s:bars) {
            if(!Double.isFinite(s.price)) { previous=Double.NaN; continue; }
            float left=x(s.start,w),right=x(s.end,w), level=y(s.price);
            boolean off=s.state.equals("OFF");
            paint.setStyle(Paint.Style.FILL); paint.setColor(off?0x38d79732:0x38559d75);
            c.drawRect(left,Math.min(y(0),level),right,Math.max(y(0),level),paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(1.7f)); paint.setColor(off?OFF:ON);
            curve.reset(); curve.moveTo(left,Double.isFinite(previous)?y(previous):level);
            curve.lineTo(left,level); curve.lineTo(right,level); c.drawPath(curve,paint);
            previous=s.price;
        }
        paint.setStyle(Paint.Style.FILL);
        for(Slot s:segments) {
            int color=s.state.equals("ON")?ON:s.state.equals("OFF")?OFF:Ui.MUTED;
            float left=x(s.start,w);
            paint.setColor(color); c.drawRect(left-dp(.6f),plotTop(),left+dp(.6f),plotTop()+dp(7),paint);
            c.drawCircle(left,plotTop(),dp(2.5f),paint);
        }
        paint.setColor(Ui.MUTED); paint.setTextSize(sp(10));
        for(int i=0;i<3;i++) {
            long t=start+DAY*i/2; String time=clock(t);
            float left=Math.max(0,Math.min(w-paint.measureText(time),x(t,w)-paint.measureText(time)/2));
            c.drawText(time,left,plotBottom()+sp(12),paint);
        }
        if(outages.isEmpty()) {
            paint.setTextSize(sp(12));
            c.drawText(emptyLabel,dp(3),hasPrices ? eventsTop()+sp(13) : plotBottom()-dp(25),paint);
        }
        float cell=(float)w/Math.max(1,columns);
        for(int i=0;i<outages.size();i++) {
            Slot s=outages.get(i);
            float left=(i%columns)*cell+dp(1), top=eventsTop()+(i/columns)*eventHeight();
            paint.setColor(OFF); c.drawRoundRect(left,top+dp(2),left+dp(2.5f),top+sp(27),dp(2),dp(2),paint);
            left+=dp(8);
            paint.setTypeface(Typeface.DEFAULT_BOLD); paint.setTextSize(sp(13)); paint.setColor(Ui.INK);
            c.drawText(timeRange(s),left,top+sp(12),paint);
            paint.setTypeface(Typeface.DEFAULT); paint.setTextSize(sp(10)); paint.setColor(OFF);
            c.drawText(s.state+" · "+duration(s),left,top+sp(26),paint);
        }
    }
}
