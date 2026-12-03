package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.widget.*;
import org.json.JSONObject;
import java.util.Arrays;

final class ProfileDialog {
    private final SettingsForm form;
    private final PresenceProfiles profiles;
    final HomeZoneEditor zone;
    final AlertDialog dialog;
    private final String[] modes = {"heat","auto","cool"};
    private final String[] fans = {"auto","1","2","3","4","5","quiet"};
    private final String[] temps = new String[14];

    private Spinner pick(LinearLayout group, String title, String[] choices, String value) {
        group.addView(form.text(title,14,Ui.MUTED,false));
        Spinner spinner = new Spinner(form.host);
        ArrayAdapter<String> list = new ArrayAdapter<>(form.host, android.R.layout.simple_spinner_item, choices);
        list.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(list); spinner.setSelection(Math.max(0,Arrays.asList(choices).indexOf(value)));
        spinner.setContentDescription(title); spinner.setMinimumHeight(form.dp(48)); group.addView(spinner);
        return spinner;
    }

    private class Draft {
        final String name;
        final Spinner temp, fan, mode, performance;
        Draft(String name) {
            this.name = name;
            JSONObject settings = profiles.settings(name);
            LinearLayout group = form.group(name, null, name.equals(PresenceProfiles.HOME));
            mode = pick(group,"Operating mode",modes,settings.optString("mode"));
            performance = pick(group,"Performance",new String[]{"NORMAL","ECO"},
                "on".equals(settings.optString("eco")) ? "ECO" : "NORMAL");
            temp = pick(group,"Temperature (°C)",temps,settings.optString("temp"));
            fan = pick(group,"Fan",fans,settings.optString("fan"));
        }
        void save(SharedPreferences.Editor editor) {
            editor.putInt(name+"_temp",17+temp.getSelectedItemPosition())
                .putString(name+"_mode",modes[mode.getSelectedItemPosition()])
                .putString(name+"_fan",fans[fan.getSelectedItemPosition()])
                .putBoolean(name+"_eco",performance.getSelectedItemPosition()==1);
        }
    }

    ProfileDialog(Activity host, PresenceProfiles profiles, java.util.function.Consumer<Boolean> tracking) {
        this.profiles = profiles;
        form = new SettingsForm(host,"Hemma / Borta",false);
        for (int i=0; i<temps.length; i++) temps[i] = String.valueOf(17+i);
        zone = new HomeZoneEditor(form,profiles);
        Draft home = new Draft(PresenceProfiles.HOME), away = new Draft(PresenceProfiles.AWAY);
        dialog = new AlertDialog.Builder(host).setCustomTitle(form.titleView).setView(form.scroll)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnDismissListener(d -> zone.dismiss());
        dialog.setOnShowListener(d -> {
            form.prepare(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                SharedPreferences.Editor edit = profiles.prefs.edit();
                if (!zone.save(profiles.prefs,edit)) return;
                home.save(edit); away.save(edit); edit.apply();
                dialog.dismiss();
                tracking.accept(zone.enabled.isChecked());
            });
        });
        dialog.show();
    }
}
