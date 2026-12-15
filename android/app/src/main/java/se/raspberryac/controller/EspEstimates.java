package se.raspberryac.controller;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Reduce the ESP32's immutable quarter/transition records on the phone.
 * Calendar groups include idle controller power. Sessions charge only their
 * own OFF and following recovery. A gap never creates heating credit. */
final class EspEstimates {
    private static final String[] GROUPS = {"sessions","daily","weekly","monthly","yearly"};
    private static final int[] LIMITS = {60,90,52,120,100};
    private static final ZoneId STOCKHOLM = ZoneId.of("Europe/Stockholm");

    private static final class Totals {
        double hours, off, avoided, rebound, standby, controller;
        double avoidedCost, recoveryCost, standbyCost, controllerCost;
        double missing, unknown, unknownRecovery, assumed, pending, fallback;

        JSONObject json(String key) throws JSONException {
            double cost = avoidedCost - recoveryCost - standbyCost - controllerCost;
            boolean known = unknown + unknownRecovery + pending == 0;
            boolean priced = known && missing == 0;
            return new JSONObject().put("period",key).put("label",key)
                .put("runtime_hours",hours).put("off_hours",off)
                .put("avoided_kwh",avoided).put("rebound_kwh",rebound)
                .put("pi_kwh",controller).put("standby_kwh",standby)
                .put("avoided_sek",avoidedCost).put("rebound_sek",recoveryCost)
                .put("pi_sek",controllerCost).put("standby_sek",standbyCost)
                .put("assumed_rebound_kwh",assumed).put("fallback_priced_kwh",fallback)
                .put("pending_rebound_kwh",pending).put("unmodelled_off_hours",unknown)
                .put("unmodelled_recovery_hours",unknownRecovery).put("unpriced_hours",missing)
                .put("known_net_sek",cost).put("cost_complete",priced)
                .put("net_kwh",known ? avoided-rebound-controller-standby : JSONObject.NULL)
                .put("net_sek",priced ? cost : JSONObject.NULL);
        }
    }

    private final JSONObject cfg;
    private final boolean simple;
    private final Totals all = new Totals();
    private final List<Map<String,Totals>> groups = new ArrayList<>();
    private long start, through, session, lastId;
    private double remaining, debt, indoor, lastOutdoor;
    private int target;
    private boolean incomplete, gap;

    EspEstimates(JSONObject config, boolean rough) {
        cfg=config;
        simple=rough;
        for (String ignored:GROUPS) groups.add(new LinkedHashMap<>());
    }

    private double n(String field) throws JSONException { return cfg.getDouble(field); }
    private double cop(double outside) throws JSONException {
        return Math.max(1,Math.min(8,n("cop_at_7c")+(outside-7)*n("cop_change_per_c")));
    }
    private List<Totals> buckets(long time, long episode) {
        ZonedDateTime d = Instant.ofEpochSecond(time).atZone(STOCKHOLM);
        String date=d.toLocalDate().toString();
        String week=String.format(Locale.ROOT,"%04d-W%02d",d.get(IsoFields.WEEK_BASED_YEAR),d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        String[] keys={episode==0 ? null : Instant.ofEpochSecond(episode).atZone(STOCKHOLM)
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX")),
            date,week,date.substring(0,7),date.substring(0,4)};
        List<Totals> result=new ArrayList<>(6);
        result.add(all);
        for(int i=0;i<keys.length;i++) if(keys[i]!=null)
            result.add(groups.get(i).computeIfAbsent(keys[i],unused -> new Totals()));
        return result;
    }

    private void reserve(boolean interrupted) throws JSONException {
        if(session==0) return;
        for(Totals t:buckets(session,session)) {
            if(simple) {
                t.assumed+=debt; t.fallback+=debt;
                t.rebound+=debt; t.recoveryCost+=debt*n("simple_fallback_sek_per_kwh");
            } else if(interrupted || incomplete || !Double.isFinite(lastOutdoor)) {
                t.unknownRecovery+=remaining;
            } else {
                t.pending+=debt/Math.max(1,cop(lastOutdoor)*n("rebound_cop_factor"));
            }
        }
        session=0; debt=remaining=0; incomplete=false;
    }

    void accept(JSONObject row) throws JSONException {
        long id=row.getLong("id");
        JSONObject data=row.getJSONObject("data");
        long a=data.getLong("start"), b=data.getLong("end"), owned=data.getLong("session");
        if(id<=lastId || a<=0 || b<=a || b-a>900 || (a/900)!=(b-1)/900 || owned<0 || owned>a)
            throw new JSONException("Invalid ESP32 sample");
        if(id!=lastId+1 || (through!=0 && a!=through)) { gap=true; reserve(true); }
        lastId=id;
        if(start==0) start=a;
        if(a<through) { gap=true; return; }
        through=b;
        double hours=(b-a)/3600.0;
        boolean heat="heat".equals(data.getString("mode"));
        boolean eligible=owned!=0 && heat;
        if(owned!=0 && owned!=session) reserve(true);
        if(eligible && session==0) {
            session=owned; target=data.getInt("target"); indoor=target;
            remaining=n("recovery_hours"); incomplete=a>owned+2;
        }
        double outside=data.optDouble("outdoor",Double.NaN);
        double tariff=data.optDouble("tariff",Double.NaN);
        boolean priced=Double.isFinite(tariff);
        if(!priced) tariff=simple?n("simple_fallback_sek_per_kwh"):0;
        double gross=0, extra=0, standby=0, unknown=0;
        double recoveryDuration=0;
        long group=session;
        if(eligible) {
            standby=n("standby_watts")*hours/1000;
            if(simple) {
                gross=n("simple_power_watts")*hours/1000;
                debt+=gross*n("simple_reheat_percent")/100;
            } else if(incomplete || !Double.isFinite(outside) || target!=data.getInt("target")) {
                incomplete=true; unknown=hours;
            } else {
                double tau=n("thermal_time_constant_hours"), loss=n("heat_loss_w_per_k")/1000;
                gross=loss*Math.max(0,target-outside)*hours/cop(outside);
                indoor=Math.min(target,outside+(indoor-outside)*Math.exp(-hours/tau));
                debt=(target-indoor)*loss*tau;
                lastOutdoor=outside;
            }
        } else if(session!=0) {
            if(!heat || !data.optBoolean("power") || (!simple &&
               (!Double.isFinite(outside) || target!=data.getInt("target") || incomplete))) {
                reserve(true); group=0;
            } else {
                recoveryDuration=Math.min(remaining,hours);
                double portion=debt*recoveryDuration/remaining;
                extra=simple?portion:portion/Math.max(1,cop(outside)*n("rebound_cop_factor"));
                debt-=portion; remaining-=recoveryDuration;
                if(remaining<1e-8) session=0;
            }
        }
        List<Totals> totals=buckets(a,group);
        for(int i=0;i<totals.size();++i) {
            Totals t=totals.get(i);
            double duration=(group!=0 && i==1 && !eligible) ? recoveryDuration : hours;
            double power=n("pi_watts")*duration/1000;
            t.hours+=duration; t.controller+=power; t.controllerCost+=power*tariff;
            if(owned!=0 && (heat || !simple)) t.off+=hours;
            t.avoided+=gross; t.avoidedCost+=gross*tariff;
            t.standby+=standby; t.standbyCost+=standby*tariff;
            t.rebound+=extra; t.recoveryCost+=extra*tariff;
            t.unknown+=unknown+(!simple && owned!=0 && !heat ? hours : 0);
            if(!priced) {
                if(simple) t.fallback+=power+gross+standby+extra;
                else t.missing+=duration;
            }
        }
    }

    JSONObject finish() throws JSONException {
        reserve(false);
        JSONObject result=new JSONObject(), counts=new JSONObject();
        JSONArray warnings=new JSONArray();
        if(gap) warnings.put("Gaps in the source history are excluded");
        if(start==0) warnings.put("Waiting for the first recorded quarter");
        if(!simple && !cfg.optBoolean("calibrated")) warnings.put("House model is uncalibrated");
        if(!simple && all.unknown+all.unknownRecovery>0) warnings.put("Some heating or recovery data is missing");
        result.put("quality",new JSONObject().put("warnings",warnings).put("coverage_start",start));
        result.put("summary",all.json("all")).put("history_counts",counts);
        for(int i=0;i<GROUPS.length;++i) {
            Map<String,Totals> group=groups.get(i);
            counts.put(GROUPS[i],group.size());
            JSONArray rows=new JSONArray();
            int skip=group.size()-LIMITS[i];
            for(Map.Entry<String,Totals> e:group.entrySet())
                if(--skip<0) rows.put(e.getValue().json(e.getKey()));
            result.put(GROUPS[i],rows);
        }
        return result;
    }

    static JSONObject calculate(File[] pages,JSONObject meta) throws Exception {
        JSONObject cfg=meta.getJSONObject("config");
        EspEstimates simple=new EspEstimates(cfg,true), advanced=new EspEstimates(cfg,false);
        for(File page:pages) try(BufferedReader in=new BufferedReader(new InputStreamReader(
                                        new FileInputStream(page), StandardCharsets.UTF_8))) {
            for(String line;(line=in.readLine())!=null;) {
                JSONObject row=new JSONObject(line);
                simple.accept(row); advanced.accept(row);
            }
        }
        JSONObject out=advanced.finish().put("simple",simple.finish());
        return out.put("config",cfg).put("phone_model",1).put("dataset_id",meta.getString("dataset_id"))
            .put("last_source_id",advanced.lastId).put("through_at",advanced.through)
            .put("source_through_at",advanced.through).put("computed_at",System.currentTimeMillis()/1000);
    }

    // Forecasts use the current tariff, historical rows carry their original tariff.
    static void forecast(JSONObject energy,JSONObject cfg,boolean heat) throws JSONException {
        JSONArray days=energy.optJSONArray("plans");
        if(days==null || cfg==null || !heat) return;
        List<JSONObject> windows=new ArrayList<>(), prices=new ArrayList<>();
        for(int d=0;d<days.length();++d) {
            JSONObject day=days.getJSONObject(d);
            JSONArray slots=day.getJSONArray("intervals"), ranges=day.getJSONArray("windows");
            for(int i=0;i<slots.length();++i) prices.add(slots.getJSONObject(i));
            for(int i=0;i<ranges.length();++i) windows.add(ranges.getJSONObject(i));
        }
        double recovery=cfg.getDouble("recovery_hours"), fallback=cfg.getDouble("simple_fallback_sek_per_kwh");
        for(int k=0;k<windows.size();++k) {
            JSONObject window=windows.get(k);
            double a=window.getDouble("start"), b=window.getDouble("end"), c=b+3600*recovery;
            double stop=k+1<windows.size()?Math.min(c,windows.get(k+1).getDouble("start")):c;
            double off=(b-a)/3600, back=(stop-b)/3600;
            double offCost=off*fallback, recoveryCost=back*fallback, missing=off+recovery;
            for(JSONObject slot:prices) {
                double x=slot.getDouble("start"), y=slot.getDouble("end");
                double t=(slot.getDouble("price")+cfg.getDouble("variable_tariff_sek_per_kwh"))*(1+cfg.getDouble("vat_percent")/100);
                double before=Math.max(0,Math.min(y,b)-Math.max(x,a))/3600;
                double after=Math.max(0,Math.min(y,stop)-Math.max(x,b))/3600;
                offCost+=before*(t-fallback); recoveryCost+=after*(t-fallback);
                missing-=before+after;
            }
            Totals totals=new Totals();
            double pump=cfg.getDouble("simple_power_watts")/1000;
            totals.avoided=pump*off; totals.avoidedCost=pump*offCost;
            totals.rebound=totals.avoided*cfg.getDouble("simple_reheat_percent")/100;
            totals.recoveryCost=totals.rebound*(recoveryCost+fallback*(recovery-back))/recovery;
            totals.controller=cfg.getDouble("pi_watts")/1000*(off+back);
            totals.controllerCost=cfg.getDouble("pi_watts")/1000*(offCost+recoveryCost);
            totals.standby=cfg.getDouble("standby_watts")/1000*off;
            totals.standbyCost=cfg.getDouble("standby_watts")/1000*offCost;
            totals.off=off;
            window.put("savings_estimate",totals.json("forecast").put("available",true).put("assumptions",cfg)
                .put("price_complete",missing<1e-8).put("recovery_interrupted",stop<c)
                .put("fallback_price_hours",missing).put("recovery_end",c).put("recovery_hours",recovery));
        }
    }
}
