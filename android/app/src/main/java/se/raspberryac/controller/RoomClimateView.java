package se.raspberryac.controller;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.Locale;

/** Measured room climate beside the remembered IR target; no direct controls. */
final class RoomClimateView extends LinearLayout {
    static final int INK=Ui.INK, TEAL=Ui.GREEN, MUTED=Ui.MUTED;
    private final TextView current, target, roomLabel, humidity, freshness, message, limits;
    private final ImageButton info;
    private final ComfortBand band;
    private JSONObject room, state = new JSONObject(), energy = new JSONObject();
    private boolean connected;
    private long received;
    private final Runnable ageTick = new Runnable() {
        public void run() { render(); if (getWindowVisibility() == VISIBLE) postDelayed(this, 5000); }
    };

    RoomClimateView(Activity context) {
        super(context); setOrientation(VERTICAL); setPadding(dp(16),dp(10),dp(16),dp(16));
        setBackground(Ui.shape(context,Color.WHITE,22));
        LinearLayout heading=row();
        TextView title=text("Room climate",18,INK);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setCompoundDrawablesWithIntrinsicBounds(Ui.icon(context,"climate",TEAL,20),null,null,null);
        title.setCompoundDrawablePadding(dp(6)); heading.addView(title,new LayoutParams(0,-2,1));
        info=Ui.iconButton(context,"info","About room climate",v -> {
            String explanation="The controller measures room temperature and humidity. Target is the last setting the controller saw or sent. The band shows room temperature against the heat floor and cool ceiling for that target.";
            if(room!=null && !room.isNull("message"))explanation+="\n\n"+room.optString("message");
            explanation+="\n\nComfort protection can end a scheduled OFF early. It leaves manual OFF alone. Active price automation can restore a manual OFF at its scheduled interval boundary. Adjust the limits and sensor correction in Settings.";
            new android.app.AlertDialog.Builder(context).setTitle("Room climate").setMessage(explanation).setPositiveButton("Close",null).show();
        }); heading.addView(info,new LayoutParams(dp(48),dp(48))); addView(heading);
        LinearLayout values=row(), left=column(), right=column();
        roomLabel=text("Room now",12,MUTED); left.addView(roomLabel);
        current=text("— °C",30,INK); current.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL)); left.addView(current);
        right.addView(text("Last known target",12,MUTED)); target=text("— °C",25,INK); right.addView(target);
        values.addView(left,new LayoutParams(0,-2,1)); values.addView(right,new LayoutParams(0,-2,1)); addView(values);
        band=new ComfortBand(context); addView(band,new LayoutParams(-1,dp(23)));
        limits=text("",12,MUTED); addView(limits);
        humidity=text("Humidity —",13,INK); humidity.setPadding(0,dp(9),0,0); addView(humidity);
        freshness=text("Waiting for sensor",12,MUTED); addView(freshness);
        message=text("",13,0xff825114); message.setPadding(0,dp(8),0,0); addView(message);
    }
    private LinearLayout row(){LinearLayout v=new LinearLayout(getContext());v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    private final class ComfortBand extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private double value, floor, ceiling, aim; private boolean live;
        ComfortBand(Context context){super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void update(double temperature,double low,double high,double target,boolean fresh){
            value=temperature;floor=low;ceiling=high;aim=target;live=fresh;invalidate();
        }
        private float x(double temp,double low,double high){return (float)((temp-low)/(high-low))*(getWidth()-dp(12))+dp(6);}
        @Override protected void onDraw(Canvas cv){
            if(!Double.isFinite(floor)||!Double.isFinite(ceiling)||ceiling<=floor)return;
            double lo=Math.min(floor,Double.isFinite(value)?value:floor)-1.0,hi=Math.max(ceiling,Double.isFinite(value)?value:ceiling)+1.0;
            float y=getHeight()/2f;
            paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeWidth(dp(5));paint.setColor(Ui.LINE);cv.drawLine(dp(6),y,getWidth()-dp(6),y,paint);
            paint.setColor(0xff9bd4b6);cv.drawLine(x(floor,lo,hi),y,x(ceiling,lo,hi),y,paint);
            paint.setColor(MUTED);paint.setStrokeWidth(dp(1));cv.drawLine(x(aim,lo,hi),y-dp(4),x(aim,lo,hi),y+dp(4),paint);
            if(Double.isFinite(value)){paint.setColor(live?Ui.GREEN:MUTED);cv.drawCircle(x(value,lo,hi),y,dp(5),paint);}
        }
    }
    private int dp(float n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout v=new LinearLayout(getContext()); v.setOrientation(VERTICAL); return v; }
    private TextView text(String s,int size,int color) {
        TextView v=new TextView(getContext()); v.setText(s); v.setTextSize(size); v.setTextColor(color);
        v.setFontFeatureSettings("tnum"); v.setGravity(Gravity.CENTER_VERTICAL); return v;
    }
    void update(JSONObject data, JSONObject settings, boolean online, boolean busy) {
        energy=data; state=settings; connected=online;
        JSONObject value=data.optJSONObject("room");
        if(value!=room) { room=value; received=SystemClock.elapsedRealtime(); }
        render();
    }
    private String degrees(double n) { return Double.isFinite(n)?String.format(Locale.getDefault(),"%.1f °C",n):"— °C"; }
    private String ageText(double age) {
        long seconds = (long)Math.max(0, age);
        if (seconds < 60) return String.format(Locale.getDefault(), "%d s", seconds);
        if (seconds < 3600) return String.format(Locale.getDefault(), "%d min", seconds / 60);
        long hours = seconds / 3600;
        if (hours < 48) return String.format(Locale.getDefault(), "%d h %d min", hours, seconds / 60 % 60);
        return String.format(Locale.getDefault(), "%d d %d h", hours / 24, hours % 24);
    }
    private void render() {
        double sinceReport=(SystemClock.elapsedRealtime()-received)/1000.;
        double age=room==null?Double.NaN:room.optDouble("age_seconds",Double.NaN)+sinceReport;
        double staleAfter=room==null?30:room.optDouble("stale_after_seconds",30);
        boolean recentReport=room!=null && sinceReport<staleAfter;
        boolean piSaysFresh=room!=null && room.optBoolean("fresh");
        boolean fresh=connected && recentReport && piSaysFresh && Double.isFinite(age) && age<staleAfter;
        double temperature=room==null?Double.NaN:room.optDouble("temperature_c",Double.NaN);
        current.setText(degrees(temperature)); current.setTextColor(fresh?INK:MUTED);
        roomLabel.setText(fresh?"Room now":"Last room reading");
        target.setText(state.has("temp")?String.format(Locale.getDefault(),"%d °C",state.optInt("temp")):"— °C");
        double rh=room==null?Double.NaN:room.optDouble("humidity_percent",Double.NaN);
        humidity.setText(Double.isFinite(rh)?String.format(Locale.getDefault(),fresh?"Humidity %.1f %%":"Last humidity %.1f %%",rh):"Humidity —");
        freshness.setText(!connected?"Offline · saved readings":!Double.isFinite(age)?"No room reading yet"
            :(fresh?"Sensor reading · ":"Last good reading · ")+ageText(age)+" ago");
        JSONObject config=energy.optJSONObject("config");
        boolean enabled=config!=null && config.optBoolean("comfort_guard_enabled");
        String detail=room==null?"Room feedback needs the updated controller software.":room.optString("message");
        if(!connected) detail="Connect to see current comfort protection.";
        else if(room!=null && !fresh) {
            // Only the controller knows whether its guard actually blocked a shutoff.
            if(!recentReport || piSaysFresh) detail="Waiting for an update from the Pi. Current comfort status is unknown.";
            else {
                detail=room.isNull("last_error")?"Waiting for a fresh room reading.":"The controller can't read the room sensor. It is retrying.";
                if(!enabled) detail+=" Comfort protection is disabled.";
                else if(room.optBoolean("blocked")) detail+=" Price shutoffs are blocked until a fresh reading arrives.";
                else if(room.has("blocked")) detail+=" The price schedule ignores room temperature until readings return.";
            }
        }
        if(fresh && enabled && (detail.startsWith("Heating resumes at") || detail.startsWith("Cooling resumes at"))) detail="";
        if(!connected)detail="";
        message.setText(detail); message.setVisibility(detail.isEmpty()?GONE:VISIBLE);
        boolean known=config!=null && state.has("temp");
        double aim=known?state.optDouble("temp"):Double.NaN;
        double floor=known?aim-config.optDouble("comfort_heat_drop_c",2):Double.NaN;
        double ceiling=known?aim+config.optDouble("comfort_cool_rise_c",2):Double.NaN;
        limits.setText(known?String.format(Locale.getDefault(),"Heat floor %.1f °C  ·  Cool ceiling %.1f °C",floor,ceiling):"");
        band.update(temperature,floor,ceiling,aim,fresh); band.setVisibility(known?VISIBLE:GONE);
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility); removeCallbacks(ageTick);
        if(visibility==VISIBLE && current!=null) post(ageTick);
    }
    @Override protected void onDetachedFromWindow() { removeCallbacks(ageTick); super.onDetachedFromWindow(); }
}
