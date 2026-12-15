#pragma once
#include "plan.h"
#include <time.h>
#include <cstdio>
#include <cstdlib>
#include <ArduinoJson.h>
#include <esp_http_client.h>
#include "roots.h"

namespace ac {
inline int midnight(int epoch,int shift=0) {
    time_t ts=epoch;
    tm local={};
    localtime_r(&ts,&local);
    local.tm_hour=local.tm_min=local.tm_sec=0;
    local.tm_mday+=shift;
    local.tm_isdst=-1;
    return mktime(&local);
}
inline void dateText(int epoch, char *out, const char *format) {
    time_t stamp=epoch;
    tm local={};
    localtime_r(&stamp,&local);
    strftime(out,32,format,&local);
}
inline bool matchesTime(const char *text, int epoch) {
    if(!text) return false;
    char expected[32];
    dateText(epoch,expected,"%Y-%m-%dT%H:%M:%S%z");
    size_t n=strlen(expected);
    if(n!=24) return false;
    memmove(expected+23,expected+22,3);
    expected[22]=':';
    return strcmp(expected,text)==0;
}

// Parse one price row at a time. Never materialize the full feed as a JSON tree.
inline bool parseDay(char *text, int start, int zone, Day &day) {
    day=Day();
    day.start=start;
    day.zone=zone;
    auto skip=[&]() { while(*text==' ' || *text=='\t' || *text=='\n' || *text=='\r') ++text; };
    skip();
    if(*text++!='[') return false;
    int stop=midnight(start,1);
    for(int t=start;t<stop;t+=Quarter) {
        skip();
        if(day.n==100 || *text!='{') return false;
        char *end=strchr(text,'}');
        if(!end) return false;
        StaticJsonDocument<512> row;
        if(deserializeJson(row,text,size_t(end-text+1)) || !row["SEK_per_kWh"].is<double>() ||
           !matchesTime(row["time_start"],t) || !matchesTime(row["time_end"],t+Quarter)) return false;
        double price=row["SEK_per_kWh"];
        if(!std::isfinite(price) || fabs(price)>200 ||
           fabs(round(price*Scale)-price*Scale)>.00001) return false;
        day.price[day.n++]=lround(price*Scale);
        text=end+1;
        skip();
        if(*text++!=(t+Quarter==stop ? ']' : ',')) return false;
    }
    skip();
    return *text==0 && (day.n==92 || day.n==96 || day.n==100);
}
inline bool parseWeather(char *text,int now,const Config &cfg,Forecast &out) {
    DynamicJsonDocument doc(5500);
    if(deserializeJson(doc,text) || doc["utc_offset_seconds"]!=0 ||
       doc["hourly_units"]["time"]!="unixtime" || doc["hourly_units"]["temperature_2m"]!="°C") return false;
    JsonArray ts=doc["hourly"]["time"], values=doc["hourly"]["temperature_2m"];
    if(!ts || !values || ts.size()!=values.size() || ts.size()<24 || ts.size()>96) return false;
    out.start=ts[0];
    out.n=ts.size();
    if(out.start<=0 || out.start%3600 || out.start>now || now-out.start>86400 ||
       out.start+out.n*3600<=now+86400) return false;
    for(int i=0;i<out.n;++i) {
        if(!ts[i].is<int>() || ts[i]!=out.start+i*3600 || !values[i].is<float>()) return false;
        float v=values[i];
        if(!std::isfinite(v) || v < -90 || v>60) return false;
        out.hours[i]=v;
    }
    out.fetched=now;
    out.latitude=cfg.latitude;
    out.longitude=cfg.longitude;
    return true;
}

struct Download {
    char *data=nullptr;
    int len=0, limit;
    bool valid=true;
    explicit Download(int cap):data((char*)malloc(cap+1)),limit(cap) {}
    ~Download() { free(data); }
    static esp_err_t onEvent(esp_http_client_event_t *ev) {
        if(ev->event_id==HTTP_EVENT_ON_DATA) {
            Download *out=(Download*)ev->user_data;
            if(ev->data_len<0 || ev->data_len>out->limit-out->len || memchr(ev->data,0,ev->data_len)) {
                out->valid=false;
                return ESP_FAIL;
            }
            memcpy(out->data+out->len,ev->data,ev->data_len);
            out->len+=ev->data_len;
        }
        return ESP_OK;
    }
    int fetch(const char *url) {
        if(!data) return -1;
        esp_http_client_config_t config={};
        config.url=url;
        config.cert_pem=tlsRoots;
        config.user_agent="raspberry-ac/1.0 (private home electricity scheduler)";
        config.event_handler=onEvent;
        config.user_data=this;
        config.timeout_ms=8000;
        config.disable_auto_redirect=true;
        auto client=esp_http_client_init(&config);
        if(!client) return -2;
        esp_http_client_set_header(client,"Accept","application/json");
        int err=esp_http_client_perform(client);
        int status=esp_http_client_get_status_code(client);
        if(err!=ESP_OK) status=-100-err;
        else if(!valid) status=-5;
        else if(!esp_http_client_is_complete_data_received(client)) status=-6;
        esp_http_client_cleanup(client);
        data[len]=0;
        return status;
    }
};
} // namespace ac
