#pragma once
#include "device.h"
#include <esp_http_server.h>
#include <esp_websocket_client.h>

namespace ac {
// Share a single serializer between LAN HTTP and the live relay. Never build
// a multi-day JSON response in RAM or hold the controller mutex during I/O.
class Output:public Print {
    char buffer[1900];
    size_t pos=39;
    int status=200;
    bool ok=true;
    httpd_req_t *req=nullptr;
    esp_websocket_client_handle_t ws=nullptr;
    void chunk() {
        if(ok && pos>39) {
            if(req) ok=httpd_resp_send_chunk(req,buffer+39,pos-39)==ESP_OK;
            else ok=esp_websocket_client_send_text(ws,buffer,pos,pdMS_TO_TICKS(3500))==int(pos);
        }
        pos=39;
    }
public:
    explicit Output(httpd_req_t *request):req(request) {
        httpd_resp_set_type(req,"application/json");
        httpd_resp_set_hdr(req,"Cache-Control","no-store");
    }
    Output(esp_websocket_client_handle_t client,const char *id):ws(client) {
        memcpy(buffer,id,36); memcpy(buffer+36,"200",3);
    }
    bool local() const { return req!=nullptr; }
    size_t write(uint8_t b) override {
        if(pos==sizeof(buffer)) chunk();
        buffer[pos++]=b;
        return 1;
    }
    void error(int code,const char *reason) {
        status=code;
        if(req) httpd_resp_set_status(req,code==400?"400 Bad Request":code==401?"401 Unauthorized":
            code==403?"403 Forbidden":code==404?"404 Not Found":code==409?"409 Conflict":"503 Unavailable");
        else snprintf(buffer+36,4,"%03d",status);
        StaticJsonDocument<200> o;
        o["error"]=reason;
        serializeJson(o,*this);
    }
    bool finish() {
        chunk();
        if(!ok) return false;
        if(req) return httpd_resp_send_chunk(req,nullptr,0)==ESP_OK;
        memcpy(buffer+36,"000",3);
        return esp_websocket_client_send_text(ws,buffer,39,pdMS_TO_TICKS(3500))==39;
    }
};

inline void stateJson(JsonObject o,const Saved &s) {
    auto &v=s.settings;
    o["power"]=v.power; o["mode"]=modes[v.mode]; o["temp"]=v.temp;
    o["boost"]=features[v.boost]; o["fan"]=fans[v.fan];
    o["swing"]=v.swing==Open?"on":v.swing==Closed?"off":nullptr;
    o["source"]=sources[s.source]; o["updated_at"]=s.updated;
    if(s.seen) o["last_seen_at"]=s.seen;
    else o["last_seen_at"]=nullptr;
}
inline void roomJson(JsonObject o,const Snapshot &s) {
    auto &c=s.state.config;
    auto &v=s.state.settings;
    auto &r=s.room;
    o["sensor"]="DHT22"; o["gpio"]=ROOM_IO;
    o["fresh"]=r.fresh(s.now); o["stale_after_seconds"]=30;
    if(r.at) {o["age_seconds"]=std::max(0,s.now-r.at); o["sampled_at"]=r.at;}
    o["temperature_c"]=r.raw+c.offset; o["raw_temperature_c"]=r.raw;
    o["humidity_percent"]=r.rh; o["target_c"]=v.temp; o["mode"]=modes[v.mode];
    o["offset_c"]=c.offset; o["limit_c"]=r.limit(c,v); o["guard_enabled"]=c.comfort;
    o["blocked"]=r.blocked; o["holding"]=r.held;
    o["message"]=!r.fresh(s.now)?"No fresh reading. The price schedule ignores room temperature.":
                 !c.comfort?"Comfort protection disabled":r.blocked?"Room limit blocks automatic OFF":"Room within limits";
}
inline const char *statusText(const Snapshot &s) {
    auto &w=s.state.worker;
    if(s.storageError) return "Storage error. Check controller before use.";
    if(!s.ir) return "IR hardware unavailable";
    if(!w.armed) return "Bench mode. IR transmission is disabled.";
    if(w.owned()) return w.pending?"OFF result uncertain. ON restoration pending.":"Automatic OFF sent. ON restoration pending.";
    if(!s.state.config.enabled) return "Price automation disabled";
    if(w.stopped(s.now)) return w.paused?"Paused until resumed":"Paused after a clock change";
    if(!s.now) return "Waiting for clock synchronization";
    if(!s.table.day[0].n) return "No complete prices for today";
    if(w.manualOff) return "Manual OFF. ON follows the next OFF interval.";
    if(s.now<w.skipTo) return "This OFF interval is skipped";
    if(s.room.blocked) return "Room limit blocks automatic OFF";
    if(s.weather.cap(s.state.config,s.now,s.now,s.now+1)<0) return "Waiting for a fresh forecast";
    if(s.now<w.recovery) return "Recovery in progress";
    return "Following the price schedule";
}

inline void streamPlan(Output &out,const Snapshot &s,int k,DynamicJsonDocument &doc) {
    auto &p=s.table.plan[k];
    auto &d=s.table.day[k];
    auto &c=s.state.config;
    char date[32]; dateText(d.start,date,"%Y-%m-%d");
    bool effective[100]={};
    out.printf("{\"date\":\"%s\",\"interval_seconds\":900,\"policy\":\"%s\",\"windows\":[",date,policies[p.policy]);
    bool comma=false;
    int total=0;
    for(int i=0;i<d.n;) {
        if(!p.off[i]) {++i;continue;}
        int start=i;
        while(i<d.n && p.off[i]) ++i;
        int a=d.start+start*Quarter,b=d.start+i*Quarter;
        int cap=s.weather.cap(c,s.now,a,b);
        int length=std::min(i-start,std::max(0,cap)/Quarter);
        if(!length) continue;
        int64_t sum=0;
        for(int j=start;j<start+length;++j) {effective[j]=true;sum+=d.price[j];}
        doc.clear();
        doc["start"]=a; doc["end"]=a+length*Quarter; doc["price_end"]=b;
        doc["hours"]=length*.25;
        doc["average_price"]=sum/double(Scale*length);
        if(comma) out.print(',');
        serializeJson(doc,out);
        total+=length;
        comma=true;
    }
    if(!out.local()) {
        // The relay reconstructs exact timestamps and flags from the effective
        // windows. Avoid sending the same field names 200 times over TLS.
        out.printf("],\"quarter_start\":%d,\"quarter_prices\":[",d.start);
        for(int i=0;i<d.n;++i) out.printf("%s%d",i?",":"",int(d.price[i]));
    } else {
        out.print("],\"intervals\":[");
        for(int i=0;i<d.n;++i) {
            int start=d.start+i*Quarter;
            out.printf("%s{\"start\":%d,\"end\":%d,\"price\":%.5f,\"off\":%s,\"source_interval_seconds\":900}",
                       i?",":"",start,start+Quarter,double(d.price[i])/Scale,effective[i]?"true":"false");
        }
    }
    out.printf("],\"off_hours\":%.2f,\"price_off_hours\":%.2f,\"eligible_intervals\":%d,\"average_price\":%.10f,"
               "\"expensive_day\":%s,\"weekly_average\":",total*.25,p.count*.25,p.eligible,p.average,p.policy==Expensive?"true":"false");
    if(std::isfinite(p.weekly)) out.print(p.weekly,9); else out.print("null");
    out.printf(",\"minimum_price\":%.6f,\"minimum_price_difference\":%.6f,\"explanation\":\"%s\"}",
               c.floor,c.spread,total<p.count?"Outdoor forecast limits applied.":!p.eligible?"No quarters meet both price limits.":
               p.policy==Split?"Two separated peaks.":p.policy==Expensive?"Expensive-day limits apply.":"Normal limits apply.");
}

inline void energyJson(Output &out,const Snapshot &s,DynamicJsonDocument &doc) {
    doc.clear();
    configJSON(doc.to<JsonObject>(),s.state.config);
    out.print("{\"config\":"); serializeJson(doc,out);
    out.print(",\"plans\":[");
    bool comma=false;
    for(int i=0;i<2;++i) if(s.table.day[i].n) {
        if(comma) out.print(',');
        streamPlan(out,s,i,doc);
        comma=true;
    }
    out.print("],\"room\":");
    roomJson(doc.to<JsonObject>(),s);
    serializeJson(doc,out);
    out.print(",\"weather\":");
    doc.clear();
    auto &config=s.state.config;
    bool configured=std::isfinite(config.latitude);
    bool ready=configured && s.weather.fetched && s.now>=s.weather.fetched &&
        s.now-s.weather.fetched<=21600 && config.latitude==s.weather.latitude &&
        config.longitude==s.weather.longitude && std::isfinite(s.weather.at(s.now));
    doc["configured"]=configured;
    doc["guard_enabled"]=config.weather;
    doc["fetched_at"]=s.weather.fetched;
    doc["ready"]=ready;
    if(ready) {
        doc["temperature_c"]=s.weather.at(s.now);
        if(config.weather) doc["guard_limit_hours"]=s.weather.cap(config,s.now,s.now,s.now+1)/3600.;
    } else if(configured) doc["message"]="Waiting for a fresh forecast";
    if(s.weatherStatus && s.weatherStatus!=200) doc["last_error"]="Forecast refresh failed";
    doc["source"]="Open-Meteo";
    serializeJson(doc,out);
    out.print(",\"status\":");
    auto &w=s.state.worker;
    doc.clear();
    doc["message"]=statusText(s); doc["automation_off"]=w.owned();
    doc["armed"]=w.armed;
    doc["paused"]=w.stopped(s.now); doc["paused_indefinitely"]=w.paused; doc["paused_until"]=w.pausedUntil;
    doc["clock_ready"]=s.now!=0; doc["recovery_until"]=w.recovery;
    doc["last_tick"]=s.now; doc["last_refresh"]=s.refreshed; doc["price_interval_seconds"]=Quarter;
    doc["used_off_hours_today"]=w.seconds(s.now)/3600.;
    doc["controller"]="ESP32";
    if(w.owned()) doc["restore_by"]=w.deadline;
    if(w.manualOff || (!w.owned() && s.now && s.now<w.skipTo)) doc["manual_override"]["power"]=!w.manualOff;
    if(w.manualOff && w.manualStart) {
        doc["manual_override"]["block"]["start"]=w.manualStart;
        doc["manual_override"]["block"]["end"]=w.manualEnd;
    }
    if(w.paused) doc["pause_reason"]="Paused until resumed";
    if(s.priceStatus && s.priceStatus!=200) doc["last_error"]="Price refresh failed";
    JsonArray events=doc.createNestedArray("events");
    for(uint32_t i=s.eventCount>16?s.eventCount-16:0;i<s.eventCount;++i) {
        const Event &e=s.events[i%16];
        auto item=events.createNestedObject();
        item["at"]=e.at; item["kind"]=e.kind; item["message"]=e.message;
    }
    serializeJson(doc,out);
    out.print(",\"source\":{\"name\":\"Elprisetjustnu / ENTSO-E\",\"url\":\"https://www.elprisetjustnu.se/elpris-api\","
              "\"currency\":\"SEK/kWh\",\"timezone\":\"Europe/Stockholm\",\"interval_seconds\":900}}");
}
} // namespace ac
