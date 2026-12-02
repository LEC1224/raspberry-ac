package se.raspberryac.controller;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.widget.*;
import org.json.JSONObject;
import java.lang.reflect.*;
import java.io.*;

/** Isolated real Android views; callbacks are intercepted and the network client is stopped. */
public final class AutomationPauseTest extends Instrumentation {
    private Activity activity;
    private EnergyDashboard dashboard;
    private ScrollView scroll;
    private JSONObject energy, status;
    private int checks, clicks;
    private Object field(Object object, String name) throws Exception {
        Field f=object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    private TextView text(String name) throws Exception { return (TextView)field(dashboard,name); }
    private void check(boolean value, String label) { if(!value)throw new AssertionError(label); checks++; }
    private void update(boolean online) { runOnMainSync(() -> dashboard.update(energy,online,false)); waitForIdleSync(); }
    private boolean requestedPause;
    private void click(Switch control){ runOnMainSync(control::performClick);waitForIdleSync(); }
    private void screenshot(String name) throws Exception {
        runOnMainSync(() -> {try {
            Switch toggle=(Switch)field(dashboard,"runSchedule");
            toggle.requestRectangleOnScreen(new android.graphics.Rect(0,0,toggle.getWidth(),toggle.getHeight()),true);
        }catch(Exception error){throw new RuntimeException(error);}});waitForIdleSync();
        android.os.SystemClock.sleep(200);
        try(FileOutputStream out=new FileOutputStream(new File(activity.getExternalFilesDir(null),name))) {
            getUiAutomation().takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        }
    }
    private void requirePause(boolean desired,int count){check(clicks==count && requestedPause==desired,"One request for intended pause state "+desired);}
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result=new Bundle();
        try {
            activity=startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            status=new JSONObject().put("paused",false).put("paused_indefinitely",false)
                .put("paused_until",JSONObject.NULL).put("clock_ready",true).put("message","Automatic price schedule enabled");
            energy=new JSONObject().put("config",new JSONObject().put("enabled",true).put("zone","SE3")).put("status",status);
            runOnMainSync(() -> {
                try { ((AcClient)field(activity,"client")).stop(); } catch(Exception e) { throw new RuntimeException(e); }
                dashboard=new EnergyDashboard(activity, paused -> { clicks++; requestedPause=paused; });
                scroll=new ScrollView(activity); scroll.addView(dashboard); activity.setContentView(scroll);
            }); update(true);
            Switch toggle=(Switch)field(dashboard,"runSchedule");
            check(toggle.isEnabled() && toggle.isChecked(),"Active schedule switch is on");
            check(clicks==0,"Binding does not send a pause or resume");
            click(toggle); requirePause(true,1);
            check(toggle.isChecked(),"A request leaves the last confirmed switch state visible");
            status.put("paused",true).put("paused_indefinitely",true).put("message","Paused until you resume automation"); update(true);
            check(!toggle.isChecked() && toggle.isEnabled(),"Indefinite pause is off and resumable");
            check(clicks==1,"Confirmed state update does not echo a write");
            check(text("statusTitle").getText().toString().contains("paused"),"Paused headline visible");
            screenshot("automation-pause-qa.png");
            update(false); check(!toggle.isEnabled(),"Offline Resume disabled"); click(toggle);check(clicks==1,"Offline accessibility click cannot write");
            update(true); click(toggle);requirePause(false,2);
            check(!toggle.isChecked(),"Resume is not presented as acknowledged until the Pi replies");
            status.put("paused",false).put("paused_indefinitely",false).put("paused_until",System.currentTimeMillis()/1000.+3600); update(true);
            check(!toggle.isChecked() && toggle.isEnabled(),"Clock safety pause remains resumable");
            runOnMainSync(() -> dashboard.update(energy,true,true));waitForIdleSync();
            check(!toggle.isEnabled(),"Busy control disabled");click(toggle);check(clicks==2,"Busy control cannot write");
            energy.getJSONObject("config").put("enabled",false);update(true);check(!toggle.isEnabled() && !toggle.isChecked(),"Disabled configuration stays in preview");
            click(toggle);check(clicks==2,"Preview cannot enable automation through pause endpoint");
            energy.getJSONObject("config").put("enabled",true);energy.remove("status");update(true);
            check(!toggle.isEnabled(),"Missing Pi status cannot arm a toggle");energy.put("status",status);
            status.put("paused_until",JSONObject.NULL).put("manual_override",new JSONObject().put("power",false)
                .put("block",new JSONObject().put("end",System.currentTimeMillis()/1000.+3600))); update(true);
            check(text("nextWindow").getText().toString().contains("Manual OFF"),"Pending automatic ON shown separately from owned OFF");
            check(toggle.isChecked(),"Power override is not a pause");
            status.getJSONObject("manual_override").put("power",true); update(true);
            check(text("nextWindow").getText().toString().contains("interval skipped"),"Manual ON explains whole-interval override");
            screenshot("automation-override-qa.png");
            result.putString("stream",checks+" Automation pause regression checks passed\n"); finish(Activity.RESULT_OK,result);
        } catch(Throwable error) { result.putString("stream","FAILED: "+error+"\n"); finish(Activity.RESULT_CANCELED,result); }
    }
}
