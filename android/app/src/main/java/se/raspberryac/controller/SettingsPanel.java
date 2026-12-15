package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.text.NumberFormat;

/** One settings index for all screens; the editors own and validate their drafts. */
final class SettingsPanel {
    private final SettingsForm ui;
    private final AlertDialog dialog;
    private final Row energy,comfort,savings;
    private final TextView status;
    private final class Row {
        final String name; final LinearLayout view; final TextView subtitle;
        Row(LinearLayout group,String title,String icon,Runnable open,boolean divider){
            name=title;
            view=new LinearLayout(ui.host); view.setGravity(Gravity.CENTER_VERTICAL);
            view.setPadding(ui.dp(12),ui.dp(10),ui.dp(8),ui.dp(10));
            view.setMinimumHeight(ui.dp(68)); view.setFocusable(true); view.setContentDescription(title);
            view.setBackground(ui.ripple(Color.TRANSPARENT,14,0));
            ImageView image=new ImageView(ui.host); image.setImageDrawable(Ui.icon(ui.host,icon,SettingsForm.ACCENT,20));
            image.setPadding(ui.dp(8),ui.dp(8),ui.dp(8),ui.dp(8)); image.setBackground(ui.shape(SettingsForm.PALE,11,0));
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            view.addView(image,new LinearLayout.LayoutParams(ui.dp(38),ui.dp(38)));
            LinearLayout labels=ui.column(); labels.setPadding(ui.dp(12),0,ui.dp(4),0);
            labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            TextView heading=ui.text(title,16,SettingsForm.INK,true); labels.addView(heading);
            subtitle=ui.text("",13,SettingsForm.MUTED,false); labels.addView(subtitle);
            view.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
            ImageView chevron=new ImageView(ui.host); chevron.setImageDrawable(Ui.icon(ui.host,"chevron",SettingsForm.MUTED,16));
            chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            view.addView(chevron,new LinearLayout.LayoutParams(ui.dp(20),ui.dp(20)));
            view.setOnClickListener(v -> open.run()); group.addView(view);
            if(divider){View rule=new View(ui.host); rule.setBackgroundColor(SettingsForm.LINE);
                LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,ui.dp(1)); p.leftMargin=ui.dp(62); group.addView(rule,p);}
        }
        void set(boolean enabled,String summary){
            view.setEnabled(enabled); view.setAlpha(enabled?1f:.64f);
            if(!summary.contentEquals(subtitle.getText())){
                subtitle.setText(summary);
                if(Build.VERSION.SDK_INT>=30)view.setStateDescription(summary);
                else view.setContentDescription(name+", "+summary);
            }
        }
    }
    SettingsPanel(Activity host,Runnable price,Runnable room,Runnable model,Runnable access,Runnable profiles,Runnable system){
        ui=new SettingsForm(host,"Settings",true);
        LinearLayout climate=section("CONTROLLER");
        energy=new Row(climate,"Price automation","energy",price,true);
        comfort=new Row(climate,"Room comfort","comfort",room,true);
        savings=new Row(climate,"Savings model","stats",model,false);
        LinearLayout phone=section("THIS PHONE");
        new Row(phone,"Hemma / Borta","remote",profiles,true).set(true,"Profile settings");
        Row remote=new Row(phone,"Remote access","network",access,false); remote.set(true,"Connect away from home");
        new Row(phone,"System","system",system,false).set(true,"Connection and scheduler health");
        status=ui.hint(ui.body,"");
        dialog=new AlertDialog.Builder(host).setCustomTitle(ui.titleView).setView(ui.scroll)
            .setPositiveButton("Done",null).create();
        dialog.setOnShowListener(d->ui.prepare(dialog));
        update(false,false,null,null);
    }
    private LinearLayout section(String label){
        TextView text=ui.text(label,11,SettingsForm.MUTED,true); text.setLetterSpacing(.10f);
        text.setPadding(ui.dp(5),ui.dp(4),0,ui.dp(6)); ui.body.addView(text); return ui.card(ui.body);
    }
    private static String degrees(JSONObject config,String key){
        double n=config.optDouble(key);
        return Double.isFinite(n)?NumberFormat.getNumberInstance().format(n)+"°":"—";
    }
    void update(boolean connected,boolean busy,JSONObject price,JSONObject stats){
        boolean ready=connected && !busy;
        String pending=connected?"Loading settings…":"Offline";
        energy.set(ready && price!=null,price==null?pending:
            (price.isNull("zone")?"No zone selected":price.optString("zone"))+" · "+(price.optBoolean("enabled")?"Enabled":"Disabled"));
        comfort.set(ready && price!=null,price==null?pending:price.optBoolean("comfort_guard_enabled")?
            "Heat −"+degrees(price,"comfort_heat_drop_c")+" · Cool +"+degrees(price,"comfort_cool_rise_c"):"Protection off");
        savings.set(ready && stats!=null,stats==null?pending:stats.optBoolean("calibrated")?
            "House calibrated · tariff":"Model inputs · tariff");
        status.setVisibility(connected?View.GONE:View.VISIBLE);
        status.setText(connected?"":"Connect to your controller to edit controller settings.");
    }
    void show(){ if(!dialog.isShowing()){ui.scroll.scrollTo(0,0); dialog.show();} }
    void dismiss(){dialog.dismiss();}
}
