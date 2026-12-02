package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;

/** Exercises the real views with in-memory configuration and intercepted callbacks. */
public final class SettingsEditorTest extends Instrumentation {
    private Activity host;
    private SettingsPanel hub;
    private EnergyDialog priceEditor;
    private StatsDialog modelEditor;
    private AlertDialog shown;
    private JSONObject price,model,submitted;
    private int checks,writes,opens;

    private interface Step { void run() throws Exception; }
    private void ui(Step step) throws Exception {
        AtomicReference<Throwable> failure=new AtomicReference<>();
        runOnMainSync(()->{ try {step.run();} catch(Throwable e){failure.set(e);} });
        waitForIdleSync();
        if(failure.get()!=null)throw new AssertionError(failure.get());
    }
    private void expect(boolean test,String message){
        if(!test)throw new AssertionError(message);
        checks++;
    }
    private Object field(Object object,String name) throws Exception {
        Field f=object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    private View find(View root,String label){
        CharSequence description=root.getContentDescription();
        if(description!=null && (label.contentEquals(description)||description.toString().startsWith(label+", ")))return root;
        if(root instanceof ViewGroup){ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){View child=find(group.getChildAt(i),label); if(child!=null)return child;}}
        return null;
    }
    private View node(String label){
        View v=find(shown.getWindow().getDecorView(),label);
        if(v==null)throw new AssertionError("Missing control: "+label); return v;
    }
    private void openPrice() throws Exception {
        ui(()->{
            priceEditor=new EnergyDialog(host,price,new EnergyDialog.Callback(){
                public void save(JSONObject value){submitted=value; writes++;}
                public void closed(){}
            });
            priceEditor.show(true); shown=(AlertDialog)field(priceEditor,"dialog");
        });
    }
    private void openModel() throws Exception {
        ui(()->{
            modelEditor=new StatsDialog(host,model,new StatsDialog.Callback(){
                public void save(JSONObject value){submitted=value; writes++;}
                public void closed(){}
            });
            modelEditor.show(true); shown=(AlertDialog)field(modelEditor,"dialog");
        });
    }
    @Override public void onCreate(Bundle args){super.onCreate(args); start();}
    @Override public void onStart(){
        Bundle result=new Bundle(); int outcome=Activity.RESULT_CANCELED;
        try{
            host=startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            price=new JSONObject().put("zone","SE3").put("enabled",true).put("minimum_price",.29);
            model=new JSONObject().put("cop_at_7c",4.25).put("pi_watts",3.75);
            ui(()->{
                ((AcClient)field(host,"client")).stop();
                Runnable opened=()->opens++;
                hub=new SettingsPanel(host,opened,opened,opened,opened,opened,opened);
                hub.update(false,false,price,model); hub.show(); shown=(AlertDialog)field(hub,"dialog");
            });
            ui(()->{
                expect(!node("Price automation").isEnabled() && !node("Room comfort").isEnabled()
                    && !node("Savings model").isEnabled(),"Offline blocks all controller editors despite cached config");
                expect(node("Remote access").isEnabled(),"Phone remote settings remain available offline");
                node("Remote access").performClick(); expect(opens==1,"Remote row delegates exactly once");
                hub.update(true,false,price,null);
                expect(node("Price automation").isEnabled() && node("Room comfort").isEnabled()
                    && !node("Savings model").isEnabled(),"Missing model config disables only model settings");
                hub.update(true,true,price,model);
                expect(!node("Price automation").isEnabled() && node("Remote access").isEnabled(),"Busy Pi blocks controller settings");
                hub.update(true,false,price,model); expect(node("Savings model").isEnabled(),"Model row opens once ready");
                hub.dismiss();
            });
            openPrice();
            ui(()->{
                node("Price filters").performClick();
                EditText floor=(EditText)node("Minimum spot price"); expect("29".contentEquals(floor.getText()),"SEK fixture displays in öre");
                floor.setText("47"); expect(writes==0,"Opening and editing a price filter does not submit");
                shown.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            });
            expect(writes==0,"Cancelling price edits does not submit");
            openPrice();
            ui(()->{
                View group=node("Price filters"); group.performClick();
                EditText floor=(EditText)node("Minimum spot price"); expect("29".contentEquals(floor.getText()),"Cancelled draft discarded");
                floor.setText("9999"); group.performClick(); expect(!floor.isShown(),"Advanced price field is collapsed");
                shown.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                expect(writes==0 && floor.isShown() && floor.getError()!=null,"Save reveals the invalid price and does not submit");
                floor.setText("47.5"); group.performClick(); shown.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                expect(writes==1 && Math.abs(submitted.getDouble("minimum_price")-.475)<1e-9
                    && submitted.getBoolean("enabled") && "SE3".equals(submitted.getString("zone")),"Save converts öre to SEK and retains other settings");
                expect(!shown.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled(),"In-flight Save prevents duplicate submits");
                priceEditor.saved();
            });
            openModel();
            ui(()->{
                node("House & heat pump").performClick();
                EditText cop=(EditText)node("COP at +7 °C"); expect("4.25".contentEquals(cop.getText()),"Advanced model value populated");
                cop.setText("1.75"); shown.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            });
            expect(writes==1,"Viewing, changing and cancelling model settings never submits");
            openModel();
            ui(()->{
                View group=node("House & heat pump"); group.performClick();
                EditText cop=(EditText)node("COP at +7 °C"); expect("4.25".contentEquals(cop.getText()),"Cancelled advanced value discarded");
                cop.setText("9"); group.performClick(); shown.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                expect(writes==1 && cop.isShown() && cop.getError()!=null,"Invalid collapsed model input reopens on Save");
                cop.setText("3.85"); group.performClick(); shown.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                expect(writes==2 && submitted.getDouble("cop_at_7c")==3.85 && submitted.getDouble("pi_watts")==3.75,
                    "Explicit Save emits the advanced edit and preserves other hidden values");
                modelEditor.saved();
            });
            result.putString("stream",checks+" Settings editor regression checks passed\n"); outcome=Activity.RESULT_OK;
        }catch(Throwable e){result.putString("stream","FAILED: "+e+"\n");}
        finally{if(shown!=null)runOnMainSync(()->shown.dismiss());}
        finish(outcome,result);
    }
}
