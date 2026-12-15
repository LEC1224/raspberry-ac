#pragma once
#include "worker.h"
#include <ArduinoJson.h>
#include <cstdio>

namespace ac {
struct Number {
    const char *name;
    double Config::*member;
    double min,max;
};
struct Duration {
    const char *name;
    uint8_t Config::*member;
    int min,max;
};
struct Switch {
    const char *name;
    bool Config::*member;
};
constexpr Number numbers[]={
    {"expensive_day_multiplier",&Config::threshold,1.01,10},
    {"minimum_price",&Config::floor,-10,20},{"minimum_price_difference",&Config::spread,0,20},
    {"weather_latitude",&Config::latitude,-90,90},{"weather_longitude",&Config::longitude,-180,180},
    {"weather_warm_c",&Config::warm,-60,40},{"weather_cold_c",&Config::cold,-60,40},
    {"comfort_heat_drop_c",&Config::heatDrop,.5,10},{"comfort_cool_rise_c",&Config::coolRise,.5,10},
    {"room_temperature_offset_c",&Config::offset,-5,5}
};
constexpr Duration durations[]={
    {"normal_hours",&Config::normal,0,96},{"normal_consecutive_hours",&Config::run,1,48},
    {"split_peak_hours",&Config::peaks,0,96},{"min_recovery_hours",&Config::gap,1,24},
    {"expensive_hours",&Config::high,0,96},{"expensive_consecutive_hours",&Config::highRun,1,48},
    {"weather_warm_max_hours",&Config::warmSlots,1,48},{"weather_cold_max_hours",&Config::coldSlots,0,48}
};
constexpr Switch switches[]={
    {"enabled",&Config::enabled},{"split_peak_enabled",&Config::split},
    {"expensive_day_enabled",&Config::expensive},{"weather_guard_enabled",&Config::weather},
    {"comfort_guard_enabled",&Config::comfort}
};
constexpr const char *zones[]={"SE1","SE2","SE3","SE4"};
template<size_t N>
int choice(JsonVariantConst value,const char *const (&options)[N]) {
    if(value.is<const char*>())
        for(size_t i=0;i<N;++i) if(value==options[i]) return int(i);
    return -1;
}
inline void configJSON(JsonObject o,const Config &c) {
    o["zone"]=zones[c.zone-1];
    for(auto &f:switches) o[f.name]=c.*f.member;
    for(auto &f:durations) o[f.name]=(c.*f.member)*.25;
    for(auto &f:numbers) o[f.name]=c.*f.member;
}
inline bool patchConfig(JsonObjectConst o,Config &c) {
    size_t seen=0;
    if(o.containsKey("zone")) {
        int i=choice(o["zone"],zones);
        if(i<0) return false;
        c.zone=i+1;
        ++seen;
    }
    for(auto &f:switches) if(o.containsKey(f.name)) {
        if(!o[f.name].is<bool>()) return false;
        c.*f.member=o[f.name].as<bool>();
        ++seen;
    }
    for(auto &f:durations) if(o.containsKey(f.name)) {
        double n=o[f.name].as<double>()*4;
        if(!o[f.name].is<double>() || !std::isfinite(n) || n<f.min || n>f.max || floor(n)!=n) return false;
        c.*f.member=int(n);
        ++seen;
    }
    for(auto &f:numbers) if(o.containsKey(f.name)) {
        auto v=o[f.name];
        double n=v.as<double>();
        if(v.isNull() && (f.member==&Config::latitude || f.member==&Config::longitude))
            n=NAN;
        else if(!v.is<double>() || !std::isfinite(n) || n<f.min || n>f.max) return false;
        c.*f.member=n;
        ++seen;
    }
    return seen && seen==o.size() && (!c.normal || c.normal>=c.run) &&
           (!c.high || c.high>=c.highRun) && c.highRun>=c.run &&
           c.high>=c.normal && c.peaks>=c.normal && c.cold<c.warm && c.coldSlots<=c.warmSlots &&
           std::isfinite(c.latitude)==std::isfinite(c.longitude) &&
           (!c.weather || std::isfinite(c.latitude));
}

struct Assumption { const char *name; double initial,min,max; };
constexpr Assumption fields[]={
    {"heat_loss_w_per_k",100,10,2000},{"thermal_time_constant_hours",24,1,240},
    {"cop_at_7c",3.5,1,8},{"cop_change_per_c",.06,0,.2},{"rebound_cop_factor",.9,.3,1},
    {"recovery_hours",2,.25,24},{"pi_watts",.5,0,30},{"standby_watts",1,0,100},
    {"variable_tariff_sek_per_kwh",0,0,10},{"vat_percent",25,0,100},
    {"simple_power_watts",600,50,5000},{"simple_reheat_percent",100,0,200},
    {"simple_fallback_sek_per_kwh",1.5,0,20}
};
struct Model {
    static constexpr int total=sizeof(fields)/sizeof(fields[0]);
    double values[total];
    bool calibrated=false;
    Model() { for(int i=0;i<total;++i) values[i]=fields[i].initial; }
    void json(JsonObject o) const {
        o["calibrated"]=calibrated;
        for(int i=0;i<total;++i) o[fields[i].name]=values[i];
    }
    bool patch(JsonObjectConst o) {
        size_t seen=0;
        if(o.containsKey("calibrated")) {
            if(!o["calibrated"].is<bool>()) return false;
            calibrated=o["calibrated"];
            ++seen;
        }
        for(int i=0;i<total;++i) if(o.containsKey(fields[i].name)) {
            auto v=o[fields[i].name];
            double n=v.as<double>();
            if(!v.is<double>() || !std::isfinite(n) || n<fields[i].min || n>fields[i].max) return false;
            values[i]=n; ++seen;
        }
        return seen && seen==o.size();
    }
};

inline bool uuid(const char *id) {
    if(!id || strlen(id)!=36) return false;
    for(int i=0;i<36;++i) {
        if(i==8 || i==13 || i==18 || i==23) { if(id[i]!='-') return false; }
        else if(!strchr("0123456789abcdef",id[i])) return false;
    }
    return true;
}
inline bool equal(const char *a,const char *b) { return !strcmp(a,b); }
struct Control {
    Packet frame[2];
    int count=0;
    bool power=false, dry=false;
    Settings next;
    Swing action=Unknown;
    bool parameter(const char *key,JsonVariantConst v,bool combined) {
        if(equal(key,"mode")) {
            int m=choice(v,modes);
            if(m<0) return false;
            next.mode=m; next.power=true; next.boost=0; power=true;
            if(m==2) next.fan=0;
        } else if(equal(key,"fan")) {
            int fan=choice(v,fans);
            if(fan<0) return false;
            next.fan=fan;
        } else if(equal(key,combined?"temp":"temperature")) {
            if(!v.is<int>() || v.as<int>()<17 || v.as<int>()>30) return false;
            next.temp=v.as<int>();
        } else if(equal(key,"swing")) {
            if(v=="on") action=Open;
            else if(v=="off") action=Closed;
            else if(v=="toggle") action=Toggle;
            else if(v=="step" && combined) action=Step;
            else return false;
        } else if(equal(key,"eco") || equal(key,combined?"hi_power":"hi-power")) {
            int setting=equal(key,"eco")?2:1;
            if(v=="on") next.boost=setting;
            else if(v!="off") return false;
            else if(next.boost==setting) next.boost=0;
        } else return false;
        return true;
    }
    bool parse(JsonObjectConst o,Settings current) {
        next=current;
        if(!uuid(o["request_id"]) || !o["command"].is<const char*>()) return false;
        size_t base=2;
        if(o.containsKey("dry_run")) {
            if(!o["dry_run"].is<bool>()) return false;
            dry=o["dry_run"].as<bool>(); ++base;
        }
        const char *cmd=o["command"];
        if(equal(cmd,"on") || equal(cmd,"off") || equal(cmd,"fix")) {
            if(o.size()!=base) return false;
            if(equal(cmd,"fix")) action=Step;
            else { power=true; next.power=equal(cmd,"on"); }
        } else if(equal(cmd,"set")) {
            JsonObjectConst s=o["settings"];
            if(o.size()!=base+1 || !s.size() || (s["eco"]=="on" && s["hi_power"]=="on")) return false;
            if(s.containsKey("mode") && !parameter("mode",s["mode"],true)) return false;
            for(JsonPairConst item:s)
                if(!equal(item.key().c_str(),"mode") && !parameter(item.key().c_str(),item.value(),true)) return false;
        } else if(o.size()!=base+1 || !parameter(cmd,o["value"],false)) return false;
        if(((next.mode==2 || next.mode==4) && next.boost) || (next.mode==2 && next.fan)) return false;
        if(action==Unknown || equal(cmd,"set")) frame[count++]=encode(next);
        if(action!=Unknown) {frame[count++]=encode(next,action); airflow(next,action);}
        return true;
    }
};
} // namespace ac
