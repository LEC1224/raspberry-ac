package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputType;
import android.view.View;
import android.widget.*;

/** Local phone settings only; saving performs discovery, never a control request. */
final class RemoteDialog {
    static AlertDialog show(Activity activity, AcClient client) {
        RemoteEndpoint saved=client.remoteSettings();
        SettingsForm ui=new SettingsForm(activity,"Remote access",false);
        LinearLayout setup=ui.flatSection("Automatic setup","On your home Wi-Fi, import the remote address and any access credentials from your paired controller. This saves the connection on this phone immediately.");
        Button load=action(ui,setup,"Load from controller",false);
        ui.hint(setup,"Import over home Wi-Fi.");
        LinearLayout manual=ui.flatSection("Remote endpoint",null);
        EditText address=field(ui,manual,"HTTPS address","https://ac.example.com",saved.base,false);
        LinearLayout auth=ui.group(client.esp32 ? "Relay credentials" : "Cloudflare Access",
            client.esp32 ? "Load these from the controller on home Wi-Fi." :
                "Only required if your endpoint uses Cloudflare Access service tokens. Credentials are stored on this phone.",false);
        EditText id=field(ui,auth,"Client ID","Client ID",saved.clientId,true);
        EditText secret=field(ui,auth,"Client secret","Client secret",saved.clientSecret,true);
        Button disable=action(ui,ui.body,"Disable remote access",true);
        disable.setVisibility(saved.configured()?View.VISIBLE:View.GONE);
        AlertDialog dialog=new AlertDialog.Builder(activity).setCustomTitle(ui.titleView).setView(ui.scroll)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        disable.setOnClickListener(v->new AlertDialog.Builder(activity).setTitle("Disable remote access?")
            .setMessage("Remove the remote address and credentials from this phone? Local Wi-Fi pairing stays available.")
            .setNegativeButton("Cancel",null).setPositiveButton("Disable",(ignored,which)->{
                client.saveRemote("","",""); dialog.dismiss();
            }).show());
        load.setOnClickListener(v->{dialog.dismiss(); client.loadRemoteFromPi();});
        dialog.setOnShowListener(ignored->{
            ui.prepare(dialog); dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                try{
                    client.saveRemote(address.getText().toString(),id.getText().toString(),secret.getText().toString());
                    dialog.dismiss();
                }catch(IllegalArgumentException error){address.setError(error.getMessage()); address.requestFocus();}
            });
        });
        dialog.show(); return dialog;
    }
    private static Button action(SettingsForm ui,LinearLayout parent,String title,boolean destructive){
        Button b=new Button(ui.host); b.setAllCaps(false); b.setText(title); b.setTextSize(15);
        b.setMinHeight(ui.dp(48)); b.setTextColor(destructive?0xff993f35:SettingsForm.ACCENT);
        b.setBackgroundTintList(null); b.setBackground(ui.ripple(destructive?Color.TRANSPARENT:SettingsForm.PALE,12,0));
        parent.addView(b,new LinearLayout.LayoutParams(-1,-2)); return b;
    }
    private static EditText field(SettingsForm ui,LinearLayout parent,String title,String hint,String value,boolean password){
        TextView label=ui.text(title,14,SettingsForm.INK,true); label.setPadding(ui.dp(2),ui.dp(6),0,ui.dp(5)); parent.addView(label);
        EditText input=new EditText(ui.host); input.setSingleLine(true); input.setHint(hint);
        input.setTextColor(SettingsForm.INK); input.setTextSize(16);
        input.setHintTextColor(SettingsForm.MUTED); input.setMinimumHeight(ui.dp(48));
        input.setPadding(ui.dp(12),ui.dp(6),ui.dp(12),ui.dp(6));
        input.setBackground(ui.shape(SettingsForm.PAPER,10,SettingsForm.LINE));
        input.setOnFocusChangeListener((v,on)->input.setBackground(ui.shape(SettingsForm.PAPER,10,on?SettingsForm.ACCENT:SettingsForm.LINE)));
        input.setInputType(InputType.TYPE_CLASS_TEXT|(password?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_VARIATION_URI));
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setContentDescription(title); input.setSaveEnabled(false); input.setText(value); parent.addView(input);
        return input;
    }
}
