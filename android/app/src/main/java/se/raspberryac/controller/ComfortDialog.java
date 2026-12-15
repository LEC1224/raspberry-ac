package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.*;
import org.json.JSONObject;

/** Separate comfort form; only Save submits a patch to the existing energy API. */
final class ComfortDialog {
    private final SettingsForm ui;
    private final EnergyDialog.Callback callback;
    private final AlertDialog dialog;
    private final Switch enabled;
    private final EditText heat, cool, offset;
    private final TextView note;
    private boolean available, saving;
    ComfortDialog(Activity context,JSONObject config,EnergyDialog.Callback callback) {
        this.callback=callback;
        ui=new SettingsForm(context,"Room comfort",false);
        LinearLayout form=ui.flatSection("Temperature limits","During a price-scheduled OFF, Heat resumes when the room falls to its lower limit and Cool resumes when it reaches its upper limit. With a 24 °C target and 2 °C margins, those limits are 22 °C and 26 °C. Comfort protection leaves manual OFF alone. After it ends a scheduled OFF, later windows require 0.5 °C of recovery and the minimum recovery time. The room card shows whether readings are current and whether comfort protection is affecting the schedule.");
        enabled=ui.toggle(form,"Protect room comfort",config.optBoolean("comfort_guard_enabled"));
        heat=ui.number(form,"Allowed drop below heat target",config.optDouble("comfort_heat_drop_c",2),"°C");
        cool=ui.number(form,"Allowed rise above cool target",config.optDouble("comfort_cool_rise_c",2),"°C");
        LinearLayout sensor=ui.flatSection("Room sensor","The correction is added to the sensor reading. Compare with a trusted thermometer away from controller heat, direct sunlight and airflow. The supported adjustment is −5 to +5 °C.");
        offset=ui.number(sensor,"Temperature correction",config.optDouble("room_temperature_offset_c",0),"°C");
        note=ui.hint(ui.body,"");
        dialog=new AlertDialog.Builder(context).setCustomTitle(ui.titleView).setView(ui.scroll)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnDismissListener(v->callback.closed());
        dialog.setOnShowListener(v->{
            ui.prepare(dialog); dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button->save());
            setAvailable(available);
        });
    }
    private Double parse(EditText edit,double low,double high) {
        try {
            double v=Double.parseDouble(edit.getText().toString().trim().replace(',','.'));
            if(Double.isFinite(v) && v>=low && v<=high) { edit.setError(null); return v; }
        } catch(NumberFormatException ignored) { }
        edit.setError("Enter "+low+" to "+high+" °C"); edit.requestFocus(); return null;
    }
    private void save() {
        if(!available || saving)return;
        Double h=parse(heat,.5,10); if(h==null)return;
        Double c=parse(cool,.5,10); if(c==null)return;
        Double o=parse(offset,-5,5); if(o==null)return;
        try {
            JSONObject patch=new JSONObject().put("comfort_guard_enabled",enabled.isChecked())
                .put("comfort_heat_drop_c",h).put("comfort_cool_rise_c",c).put("room_temperature_offset_c",o);
            saving=true; setAvailable(available); callback.save(patch);
        } catch(Exception error) { failed(); }
    }
    void show(boolean online) { available=online; dialog.show(); }
    void setAvailable(boolean online) {
        available=online; Button save=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if(save!=null)save.setEnabled(online && !saving);
        ui.status(note,online,saving);
    }
    void saved() { if(saving)dialog.dismiss(); }
    void failed() { saving=false; setAvailable(available); }
    void dismiss() { dialog.dismiss(); }
}
