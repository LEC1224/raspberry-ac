package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.*;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** House model inputs stay local until explicit Save. */
final class StatsDialog {
    interface Callback { void save(JSONObject value); void closed(); }
    private final SettingsForm ui;
    private final AlertDialog dialog;
    private final Callback callback;
    private final LinkedHashMap<String, EditText> fields = new LinkedHashMap<>();
    private final LinkedHashMap<String, double[]> bounds = new LinkedHashMap<>();
    private final Switch calibrated;
    private final TextView note;
    private boolean available, saving;
    StatsDialog(Activity activity, JSONObject config, Callback callback) {
        this.callback = callback;
        ui=new SettingsForm(activity,"Savings model",false);
        LinearLayout simple=ui.group("Simple estimate","Use typical electrical input while heating, rather than heat output. At 100% reheating, all avoided electricity is used again later; cheaper later prices can still save money. The fallback price covers missing intervals and unfinished reheating until actual prices are recorded.",true);
        field(simple,config,"simple_power_watts","Average electrical input","W",600,50,5000);
        field(simple,config,"simple_reheat_percent","Energy used again for reheating","%",100,0,200);
        field(simple,config,"simple_fallback_sek_per_kwh","Fallback price incl. VAT & charges","SEK/kWh",1.5,0,20);
        LinearLayout house=ui.group("House & heat pump","Heat loss describes the part of your house served by the pump. At 100 W/°C, a 30 °C difference costs 3 kW of heat. The time constant describes how quickly the house cools. COP is heat delivered per unit of electricity. A reheating COP multiplier of 0.9 means 10% lower efficiency while reheating. Configure outdoor forecasts under Price automation.",false);
        field(house,config,"heat_loss_w_per_k","House heat loss","W/°C",100,10,2000);
        field(house,config,"thermal_time_constant_hours","Cooling time constant","h",24,1,240);
        field(house,config,"cop_at_7c","COP at +7 °C","×",3.5,1,8);
        field(house,config,"cop_change_per_c","COP change per outdoor degree","/°C",.06,0,.2);
        field(house,config,"rebound_cop_factor","Reheating COP multiplier","×",.9,.3,1);
        field(house,config,"recovery_hours","Reheating duration","h",2,.25,24);
        calibrated=ui.toggle(house,"Calibrated for my house",config.optBoolean("calibrated"));
        LinearLayout power=ui.group("Equipment power","Use wall-plug watts for the controller, including the transceiver and power-supply losses. This is a continuous cost in the model.",false);
        field(power,config,"pi_watts","Controller & transceiver","W",4,0,30);
        field(power,config,"standby_watts","Heat pump standby","W",1,0,100);
        LinearLayout tariff=ui.group("Electricity tariff","Enter variable grid fees, tax and supplier charges before VAT. VAT applies to spot price plus these charges. Exclude fixed monthly fees.",false);
        field(tariff,config,"variable_tariff_sek_per_kwh","Variable charges before VAT","SEK/kWh",0,0,10);
        field(tariff,config,"vat_percent","VAT","%",25,0,100);
        ui.hint(ui.body,"Model changes recalculate history. Tariff changes apply from now on.");
        note=ui.hint(ui.body,"");
        dialog=new AlertDialog.Builder(activity).setCustomTitle(ui.titleView).setView(ui.scroll)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnDismissListener(ignored->callback.closed());
        dialog.setOnShowListener(ignored->{
            ui.prepare(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->save());
            setAvailable(available);
        });
    }
    private void field(LinearLayout form,JSONObject config,String key,String label,String unit,double initial,double min,double max){
        EditText edit=ui.number(form,label,config.optDouble(key,initial),unit);
        fields.put(key,edit); bounds.put(key,new double[]{min,max});
    }
    void show(boolean available) { this.available = available; dialog.show(); }
    void dismiss() { dialog.dismiss(); }
    void saved() { if (saving) dialog.dismiss(); }
    void failed() { saving = false; setAvailable(available); }
    void setAvailable(boolean available) {
        this.available = available;
        if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) != null) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(available && !saving);
        ui.status(note,available,saving);
    }
    private void save() {
        if (!available || saving) return;
        try {
            JSONObject config = new JSONObject();
            for (Map.Entry<String, EditText> field : fields.entrySet()) {
                double value;
                try { value = Double.parseDouble(field.getValue().getText().toString().trim().replace(',', '.')); }
                catch (NumberFormatException error) { value = Double.NaN; }
                double[] range = bounds.get(field.getKey());
                if (!Double.isFinite(value) || value < range[0] || value > range[1]) {
                    field.getValue().setError("Enter a number from " + range[0] + " to " + range[1]); ui.reveal(field.getValue()); return;
                }
                config.put(field.getKey(), value);
            }
            config.put("calibrated", calibrated.isChecked()); saving = true; setAvailable(available); callback.save(config);
        } catch (Exception ignored) { failed(); }
    }
}
