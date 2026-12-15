package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import org.json.JSONObject;

/** Local form edits are sent only by the explicit Save button. */
final class EnergyDialog {
    private final SettingsForm ui;
    interface Callback {
        void save(JSONObject config);
        void closed();
    }

    private final Activity activity;
    private final Callback callback;
    private final AlertDialog dialog;
    private final Spinner zone;
    private final Switch enabled, splitEnabled, expensiveEnabled, weatherEnabled;
    private final EditText normalHours, normalConsecutive, splitHours, recoveryHours;
    private final EditText multiplier, expensiveHours, expensiveConsecutive, minimumPrice, minimumDifference;
    private final EditText latitude, longitude, warmC, coldC, warmMax, coldMax;
    private final TextView connectionNote;
    private boolean available, saving;

    EnergyDialog(Activity activity, JSONObject config, Callback callback) {
        this.activity = activity;
        this.callback = callback;
        ui=new SettingsForm(activity,"Price automation",false);
        LinearLayout general=ui.flatSection("Schedule","When enabled, the controller can turn the heat pump off during costly quarters and restore it afterward. Pausing from the dashboard keeps these settings.");
        enabled=ui.toggle(general,"Enable automatic price control",config.optBoolean("enabled",false));
        TextView caption=ui.text("Electricity zone",14,SettingsForm.INK,true); general.addView(caption);
        zone = new Spinner(activity);
        ArrayAdapter<String> zones = new ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item,
            new String[]{"Select zone", "SE1 · Luleå", "SE2 · Sundsvall", "SE3 · Stockholm", "SE4 · Malmö"}) {
            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                TextView text = (TextView) super.getView(position, recycled, parent);
                text.setSingleLine(false);
                text.setTextSize(16);
                text.setTextColor(SettingsForm.INK);
                text.setPadding(dp(4), dp(8), dp(24), dp(8));
                return text;
            }
        };
        zones.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        zone.setAdapter(zones);
        zone.setMinimumHeight(dp(52));
        zone.setBackgroundTintList(ColorStateList.valueOf(SettingsForm.ACCENT));
        zone.setContentDescription("Electricity zone");
        String configured = config.optString("zone", "");
        int selected = configured.matches("SE[1-4]") ? configured.charAt(2) - '0' : 0;
        zone.setSelection(selected);
        general.addView(zone, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout normal=ui.group("Normal days","The planner selects the most expensive eligible quarters within these limits. Enter durations in 0.25 h steps. A daily limit of 0 selects no OFF time.",false);
        normalHours=ui.number(normal,"Daily OFF limit",config.optDouble("normal_hours",4),"h/day");
        normalConsecutive=ui.number(normal,"Longest OFF interval",config.optDouble("normal_consecutive_hours",4),"h");
        LinearLayout split=ui.group("Two separated peaks","A larger daily limit applies only when the highest-priced quarters form two separate peaks. Each peak must fit the consecutive limit, with the full recovery time between them.",false);
        splitEnabled=ui.toggle(split,"Allow two peaks",config.optBoolean("split_peak_enabled",true));
        splitHours=ui.number(split,"Daily OFF limit with two peaks",config.optDouble("split_peak_hours",8),"h/day");
        recoveryHours=ui.number(split,"Minimum recovery between peaks",config.optDouble("min_recovery_hours",2),"h");
        LinearLayout expensive=ui.group("Expensive days","A threshold of 1.5 means the day's average price must be at least 50% above the previous seven complete days' average. Missing history keeps the normal limits.",false);
        expensiveEnabled=ui.toggle(expensive,"Increase OFF limits",config.optBoolean("expensive_day_enabled",true));
        multiplier=ui.number(expensive,"Threshold vs. 7-day average",config.optDouble("expensive_day_multiplier",1.5),"×");
        expensiveHours=ui.number(expensive,"Daily OFF limit",config.optDouble("expensive_hours",12),"h/day");
        expensiveConsecutive=ui.number(expensive,"Longest OFF interval",config.optDouble("expensive_consecutive_hours",6),"h");
        LinearLayout floor=ui.group("Price filters","Both limits apply to every plan. For example, a floor of 50 and a gap of 30 require a spot price above 50 öre/kWh and at least 30 öre/kWh above the day's average. A gap of 0 removes the gap check.",false);
        minimumPrice=ui.number(floor,"Minimum spot price",ore(config.optDouble("minimum_price",.5)),"öre/kWh");
        minimumDifference=ui.number(floor,"Minimum gap above daily average",ore(config.optDouble("minimum_price_difference",.3)),"öre/kWh");
        LinearLayout weather=ui.group("Outdoor weather","The cap shortens the longest OFF interval as the forecast gets colder, interpolating between your two limits. Set the cold limit to 0 to block OFF at that temperature or below. With this cap enabled, missing or stale weather blocks new OFF periods and ends scheduler-owned OFF. The indoor limit is separate, under Room comfort.",false);
        weatherEnabled=ui.toggle(weather,"Limit OFF time in cold weather",config.optBoolean("weather_guard_enabled",false));
        ui.hint(weather,"The controller shares town coordinates with Open-Meteo for forecasts and estimates, even when the cap is off.");
        latitude=ui.number(weather,"Town latitude",config.optDouble("weather_latitude",Double.NaN),"° N");
        longitude=ui.number(weather,"Town longitude",config.optDouble("weather_longitude",Double.NaN),"° E");
        warmC=ui.number(weather,"Mild temperature",config.optDouble("weather_warm_c",5),"°C");
        warmMax=ui.number(weather,"OFF limit in mild weather",config.optDouble("weather_warm_max_hours",4),"h");
        coldC=ui.number(weather,"Cold temperature",config.optDouble("weather_cold_c",-15),"°C");
        coldMax=ui.number(weather,"OFF limit in cold weather",config.optDouble("weather_cold_max_hours",.5),"h");
        connectionNote=ui.hint(ui.body,"");
        dialog=new AlertDialog.Builder(activity).setCustomTitle(ui.titleView).setView(ui.scroll)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnDismissListener(ignored->callback.closed());
        dialog.setOnShowListener(ignored->{
            ui.prepare(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->save());
            setAvailable(available);
        });
    }
    void show(boolean available){this.available=available; dialog.show();}
    void setAvailable(boolean available){
        this.available=available; Button save=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if(save!=null)save.setEnabled(available && !saving);
        ui.status(connectionNote,available,saving);
    }
    void saved(){if(saving)dialog.dismiss();}
    void failed(){saving=false; setAvailable(available);}
    void dismiss(){dialog.dismiss();}
    private int dp(float n){return ui.dp(n);}
    private static double ore(double sek){
        return Double.isFinite(sek)?java.math.BigDecimal.valueOf(sek).movePointRight(2).doubleValue():Double.NaN;
    }

    private Double decimal(EditText field, double minimum, double maximum) {
        try {
            double value = Double.parseDouble(field.getText().toString().trim().replace(',', '.'));
            if (!Double.isNaN(value) && !Double.isInfinite(value) && value >= minimum && value <= maximum) {
                field.setError(null);
                return value;
            }
        } catch (NumberFormatException ignored) { }
        field.setError("Enter a number from " + minimum + " to " + maximum);
        ui.reveal(field);
        return null;
    }

    private Double duration(EditText field, double minimum, double maximum) {
        Double value = decimal(field, minimum, maximum);
        if (value == null) return null;
        if (Math.abs(value * 4 - Math.rint(value * 4)) < 0.000001) return value;
        field.setError("Use 0.25 h (15-minute) steps, for example 0.25, 0.5 or 1.75");
        ui.reveal(field);
        return null;
    }

    private boolean relation(EditText field, boolean valid, String error) {
        if (!valid) { field.setError(error); ui.reveal(field); }
        return valid;
    }

    private void save() {
        if (!available || saving) return;
        if (zone.getSelectedItemPosition() == 0) {
            new AlertDialog.Builder(activity).setMessage("Choose your electricity zone before saving settings.")
                .setPositiveButton("OK", null).show();
            return;
        }
        Double normal = duration(normalHours, 0, 24);
        if (normal == null) return;
        Double consecutive = duration(normalConsecutive, .25, 12);
        if (consecutive == null) return;
        Double split = duration(splitHours, 0, 24);
        if (split == null) return;
        Double recovery = duration(recoveryHours, .25, 6);
        if (recovery == null) return;
        Double threshold = decimal(multiplier, 1.01, 10);
        if (threshold == null) return;
        Double expensive = duration(expensiveHours, 0, 24);
        if (expensive == null) return;
        Double expensiveStreak = duration(expensiveConsecutive, .25, 12);
        if (expensiveStreak == null) return;
        Double floor = decimal(minimumPrice, -1000, 2000);
        if (floor == null) return;
        Double gap = decimal(minimumDifference, 0, 2000);
        if (gap == null) return;
        boolean hasCoordinates = !latitude.getText().toString().trim().isEmpty() || !longitude.getText().toString().trim().isEmpty();
        if (weatherEnabled.isChecked() && !hasCoordinates) { latitude.setError("Enter both town coordinates to enable the weather cap"); ui.reveal(latitude); return; }
        Double lat = null, lon = null;
        if (hasCoordinates) {
            lat = decimal(latitude, -90, 90); if (lat == null) return;
            lon = decimal(longitude, -180, 180); if (lon == null) return;
        }
        Double warm = decimal(warmC, -60, 40); if (warm == null) return;
        Double cold = decimal(coldC, -60, 40); if (cold == null) return;
        Double warmHours = duration(warmMax, .25, 12); if (warmHours == null) return;
        Double coldHours = duration(coldMax, 0, 12); if (coldHours == null) return;
        if (!relation(coldC, cold < warm, "Cold temperature must be below the milder temperature")) return;
        if (!relation(coldMax, coldHours <= warmHours, "Cold-weather OFF time cannot exceed milder-weather OFF time")) return;
        if (!relation(normalConsecutive, normal == 0 || consecutive <= normal,
            "Cannot exceed the normal daily limit")) return;
        if (!relation(splitHours, split >= normal, "Cannot be lower than the normal daily limit")) return;
        if (!relation(expensiveHours, expensive >= normal, "Cannot be lower than the normal daily limit")) return;
        if (!relation(expensiveConsecutive, expensiveStreak >= consecutive,
            "Cannot be lower than the normal consecutive limit")) return;
        if (!relation(expensiveConsecutive, expensive == 0 || expensiveStreak <= expensive,
            "Cannot exceed the expensive-day daily limit")) return;
        try {
            int selection = zone.getSelectedItemPosition();
            JSONObject config = new JSONObject().put("enabled", enabled.isChecked())
                .put("zone", selection == 0 ? JSONObject.NULL : "SE" + selection)
                .put("normal_hours", normal).put("normal_consecutive_hours", consecutive)
                .put("split_peak_enabled", splitEnabled.isChecked()).put("split_peak_hours", split)
                .put("min_recovery_hours", recovery).put("expensive_day_enabled", expensiveEnabled.isChecked())
                .put("expensive_day_multiplier", threshold).put("expensive_hours", expensive)
                .put("expensive_consecutive_hours", expensiveStreak).put("minimum_price", floor / 100.0)
                .put("minimum_price_difference", gap / 100.0)
                .put("weather_guard_enabled", weatherEnabled.isChecked())
                .put("weather_latitude", lat == null ? JSONObject.NULL : lat)
                .put("weather_longitude", lon == null ? JSONObject.NULL : lon)
                .put("weather_warm_c", warm).put("weather_cold_c", cold)
                .put("weather_warm_max_hours", warmHours).put("weather_cold_max_hours", coldHours);
            saving = true;
            setAvailable(available);
            callback.save(config);
        } catch (Exception error) {
            failed();
            new AlertDialog.Builder(activity).setMessage("Check the values and try saving again.")
                .setPositiveButton("OK", null).show();
        }
    }
}
