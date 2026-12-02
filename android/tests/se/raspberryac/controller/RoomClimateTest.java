package se.raspberryac.controller;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.io.*;

/** Real Android views and dialog, with intercepted Save; never sends IR/config to a Pi. */
public final class RoomClimateTest extends Instrumentation {
    private Activity activity;
    private RoomClimateView card;
    private ComfortDialog dialog;
    private JSONObject energy, state, saved;
    private int checks, saves;
    private Object field(Object object,String name) throws Exception {
        Field f=object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    private TextView text(Object object,String name) throws Exception { return (TextView)field(object,name); }
    private void check(boolean condition,String label) { if(!condition)throw new AssertionError(label); checks++; }
    private void idle() { android.os.SystemClock.sleep(180); waitForIdleSync(); }
    private void update(boolean connected) { runOnMainSync(() -> card.update(energy,state,connected,false)); idle(); }
    private void screenshot(String name) throws Exception {
        try(FileOutputStream out=new FileOutputStream(new File(activity.getExternalFilesDir(null),name))) {
            getUiAutomation().takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        }
    }
    private void layout(View view) {
        if(view instanceof TextView && !(view instanceof EditText)) {
            TextView t=(TextView)view;
            if(t.getLayout()!=null && t.getVisibility()==View.VISIBLE) {
                check(t.getLayout().getHeight()<=t.getHeight()-t.getCompoundPaddingTop()-t.getCompoundPaddingBottom(),"Text height fits: "+t.getText());
                for(int i=0;i<t.getLayout().getLineCount();i++)
                    check(t.getLayout().getLineMax(i)<=t.getWidth()-t.getCompoundPaddingLeft()-t.getCompoundPaddingRight()+2,"Text width fits: "+t.getText());
            }
        }
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)layout(((ViewGroup)view).getChildAt(i));
    }
    private void openDialog() {
        runOnMainSync(() -> {
            dialog=new ComfortDialog(activity,energy.optJSONObject("config"),new EnergyDialog.Callback() {
                public void save(JSONObject value) { saved=value; saves++; }
                public void closed() { }
            }); dialog.show(true);
        }); idle();
    }
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result=new Bundle();
        try {
            activity=startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            state=new JSONObject().put("temp",24).put("mode","heat").put("power",true);
            energy=new JSONObject().put("config",new JSONObject().put("enabled",true).put("comfort_guard_enabled",true)
                .put("comfort_heat_drop_c",2).put("comfort_cool_rise_c",2).put("room_temperature_offset_c",0))
                .put("status",new JSONObject().put("automation_off",false))
                .put("room",new JSONObject().put("temperature_c",23.6).put("humidity_percent",47.3)
                    .put("fresh",true).put("age_seconds",1).put("stale_after_seconds",30)
                    .put("message","Heating resumes at or below 22.0 °C"));
            runOnMainSync(() -> {
                try { ((AcClient)field(activity,"client")).stop(); } catch(Exception error) { throw new RuntimeException(error); }
                card=new RoomClimateView(activity);
                ScrollView scroll=new ScrollView(activity); scroll.setPadding(16,16,16,16); scroll.addView(card); activity.setContentView(scroll);
            }); update(true);
            check(text(card,"current").getText().toString().contains("23.6"),"Measured temperature visible");
            check(text(card,"target").getText().toString().contains("24"),"Last-known target beside room");
            check(text(card,"humidity").getText().toString().contains("47.3"),"Humidity visible");
            check(text(card,"limits").getText().toString().contains("22.0") && text(card,"limits").getText().toString().contains("26.0"),"Both thresholds shown");
            layout(card); screenshot("room-climate-qa.png");
            check(((View)field(card,"info")).getContentDescription().toString().equals("About room climate"),"Information icon has an accessible purpose");
            check(text(card,"message").getVisibility()==View.GONE,"Routine guard explanation is disclosed on demand");
            update(false);
            check(text(card,"freshness").getText().toString().contains("Offline"),"Offline clearly labelled");
            check(((View)field(card,"info")).isEnabled(),"Offline context remains readable");
            check(text(card,"roomLabel").getText().toString().contains("Last"),"Retained value not called live");
            JSONObject reading=energy.getJSONObject("room");
            reading.put("age_seconds",107037).put("fresh",false).put("blocked",false)
                .put("last_error","Room sensor read failed; retrying"); update(true);
            check(text(card,"freshness").getText().toString().contains("29 h 43 min ago"),"Long outage shows age of last good reading in hours and minutes");
            check(text(card,"humidity").getText().toString().startsWith("Last humidity"),"Old humidity is labelled too");
            String outage=text(card,"message").getText().toString();
            check(outage.contains("retrying") && outage.contains("ignores room temperature") && !outage.contains("blocked"),"Sensor failure does not imply the schedule is blocked");
            reading.put("blocked",true); update(true);
            check(text(card,"message").getText().toString().contains("shutoffs are blocked"),"An older Pi can report that its guard is blocking shutoffs");
            layout(card); screenshot("room-climate-outage-qa.png");
            energy.getJSONObject("config").put("comfort_guard_enabled",false); update(true);
            check(!text(card,"message").getText().toString().contains("blocked"),"Sensor outage with protection disabled does not claim a block");
            energy.getJSONObject("config").put("comfort_guard_enabled",true);
            JSONObject recovered=new JSONObject(reading.toString()).put("fresh",true).put("last_error",JSONObject.NULL).put("age_seconds",1);
            energy.put("room",recovered); update(true);
            check(text(card,"roomLabel").getText().toString().equals("Room now") && !text(card,"message").getText().toString().contains("retrying"),"A new good reading can have the same temperature");
            // No new Pi report: age locally without changing the reported guard state.
            Field received=card.getClass().getDeclaredField("received"); received.setAccessible(true);
            runOnMainSync(() -> { try { received.setLong(card,android.os.SystemClock.elapsedRealtime()-45000); }catch(Exception e){throw new RuntimeException(e);} });
            update(true);
            String pending=text(card,"message").getText().toString();
            check(text(card,"roomLabel").getText().toString().contains("Last") && pending.contains("update from the Pi") && !pending.contains("blocked"),"Delayed phone poll does not blame the sensor or claim price shutoffs were blocked");
            energy.put("room",new JSONObject().put("fresh",false).put("last_error","Room sensor read failed; retrying")); update(true);
            check(text(card,"freshness").getText().toString().equals("No room reading yet") && text(card,"message").getText().toString().contains("retrying"),"Failed first read shows retry without inventing an age");
            state.put("power",false); update(true);
            check(text(card,"message").getText().toString().contains("retrying"),"Manual OFF does not hide sensor faults");
            energy.put("room",JSONObject.NULL); update(true);
            check(text(card,"current").getText().toString().contains("—"),"Unavailable sensor not zero");
            openDialog(); screenshot("room-comfort-dialog-qa.png");
            AlertDialog actual=(AlertDialog)field(dialog,"dialog");
            layout(actual.getWindow().getDecorView());
            check(saves==0,"Opening form never saves");
            runOnMainSync(() -> actual.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()); idle();
            check(saves==0,"Cancel never saves");
            openDialog(); AlertDialog form=(AlertDialog)field(dialog,"dialog");
            EditText heat=(EditText)field(dialog,"heat"), cool=(EditText)field(dialog,"cool"), offset=(EditText)field(dialog,"offset");
            runOnMainSync(() -> { heat.setText("0"); form.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); }); idle();
            check(saves==0 && heat.getError()!=null,"Invalid limit blocks Save");
            runOnMainSync(() -> { heat.setText("1,5"); cool.setText("3"); offset.setText("-0.4"); form.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); }); idle();
            check(saves==1,"Explicit Save sends one patch");
            check(saved.length()==4,"Price settings not overwritten");
            check(saved.getDouble("comfort_heat_drop_c")==1.5 && saved.getDouble("comfort_cool_rise_c")==3,"Separate limits and decimal comma accepted");
            check(saved.getDouble("room_temperature_offset_c")==-.4,"Calibration saved");
            runOnMainSync(() -> { dialog.failed(); dialog.setAvailable(false); }); idle();
            check(!form.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled(),"Disconnect disables Save and retains edits");
            runOnMainSync(() -> dialog.dismiss());
            result.putString("stream",checks+" Room climate regression checks passed\n"); finish(Activity.RESULT_OK,result);
        } catch(Throwable error) { result.putString("stream","FAILED: "+error+"\n"); finish(Activity.RESULT_CANCELED,result); }
    }
}
