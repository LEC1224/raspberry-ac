package se.raspberryac.controller;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import org.json.JSONArray;
import org.json.JSONObject;

/** Run with java -ea and an org.json jar on the classpath. */
public class HistoryCheck {
    static final long START=1797350400L;
    static JSONObject record(int id,boolean off,double tariff) throws Exception {
        long t=START+(id-1)*900;
        return new JSONObject().put("id",id).put("kind","runtime").put("data",
            new JSONObject().put("start",t).put("end",t+900).put("session",off?START:0)
            .put("target",24).put("outdoor",7).put("mode","heat")
            .put("power",!off).put("price",tariff).put("tariff",tariff));
    }
    static void close(double got,double expected) {
        if(Math.abs(got-expected)>1e-8 || !Double.isFinite(got)) throw new AssertionError(got+" vs "+expected);
    }
    public static void main(String[] args) throws Exception {
        JSONObject cfg=new JSONObject().put("recovery_hours",.25).put("pi_watts",.5)
            .put("simple_reheat_percent",100).put("simple_power_watts",600)
            .put("standby_watts",1).put("simple_fallback_sek_per_kwh",1.5)
            .put("cop_at_7c",3.5).put("cop_change_per_c",.06).put("rebound_cop_factor",.9)
            .put("thermal_time_constant_hours",24).put("heat_loss_w_per_k",100)
            .put("variable_tariff_sek_per_kwh",0).put("vat_percent",0);
        JSONObject meta=new JSONObject().put("dataset_id","one").put("phone_model",1)
            .put("last_source_id",2).put("config",cfg);
        File tmp=Files.createTempDirectory("esp-history").toFile();
        StatsBackup history=new StatsBackup(tmp,"device");
        history.refresh(meta);
        JSONObject page=new JSONObject().put("dataset_id","one").put("next_after_id",2)
            .put("rows",new JSONArray().put(record(1,true,2)).put(record(2,false,1)));
        history.append(page);
        JSONObject summary=history.reduced(EspEstimates::calculate);
        JSONObject simple=summary.getJSONObject("simple").getJSONObject("summary");
        close(simple.getDouble("net_sek"),.15-.0005-.000375);
        close(simple.getDouble("net_kwh"),-.0005);
        close(summary.getJSONObject("summary").getDouble("avoided_kwh"),.25*1.7/3.5);
        close(summary.getJSONObject("summary").getDouble("rebound_kwh"),
            17*(1-Math.exp(-.25/24))*2.4/(3.5*.9));
        for(String key:new String[]{"daily","weekly","monthly","yearly","sessions"})
            assert summary.getJSONArray(key).length()==1;
        history=new StatsBackup(tmp,"device");
        assert history.cursor()==2 && history.summary().has("simple");
        history.refresh(meta);
        try {history.append(page); throw new AssertionError("Repeated source page");}
        catch(java.io.IOException expected) {}
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        history.export(output);
        assert output.size()>100;
        JSONObject plan=new JSONObject().put("start",START).put("end",START+900);
        JSONObject response=new JSONObject().put("plans",new JSONArray().put(new JSONObject()
            .put("intervals",new JSONArray().put(record(1,true,2).get("data")).put(record(2,false,1).get("data")))
            .put("windows",new JSONArray().put(plan))));
        EspEstimates.forecast(response,cfg,true);
        close(plan.getJSONObject("savings_estimate").getDouble("net_sek"),simple.getDouble("net_sek"));
        EspEstimates missing=new EspEstimates(cfg,false);
        JSONObject first=record(1,true,2);
        first.getJSONObject("data").remove("outdoor");
        missing.accept(first);
        assert missing.finish().getJSONObject("summary").isNull("net_sek");
        EspEstimates gap=new EspEstimates(cfg,true);
        gap.accept(record(1,true,2)); gap.accept(record(3,false,0));
        close(gap.finish().getJSONObject("summary").getDouble("assumed_rebound_kwh"),.15);
        System.out.println("Passed both models, five groupings, gap handling, forecast, backup, reopen and export");
    }
}
