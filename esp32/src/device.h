#pragma once
#include "contract.h"
#include "hardware.h"
#include "history.h"
#include "feeds.h"
#include <Preferences.h>
#include <WiFi.h>
#include <esp_sntp.h>
#include <mbedtls/sha256.h>

namespace ac {
extern volatile bool synced;
inline int epoch() {
    int t=time(nullptr);
    return synced && t>=1700000000 ? t : 0;
}
inline void hex(char *out,const uint8_t *in,size_t n) {
    for(size_t i=0;i<n;++i) sprintf(out+i*2,"%02x",in[i]);
}
inline void digest(const char *text, uint8_t *out) {
    mbedtls_sha256_ret((const uint8_t*)text,strlen(text),out,0);
}
inline bool same(const uint8_t *a,const uint8_t *b,int n=32) {
    volatile uint8_t diff=0;
    for(int i=0;i<n;++i) diff|=a[i]^b[i];
    return diff==0;
}
inline void randomHex(char *out,size_t bytes) {
    uint8_t raw[32];
    esp_fill_random(raw,bytes);
    hex(out,raw,bytes);
}

struct Network {
    char ssid[33]={}, password[65]={};
    char host[120]={}, board[65]={}, client[33]={}, secret[65]={};
};
struct Identity {
    char id[33]={};
    int used=0;
    uint8_t token[8][32]={};
    bool authorized(const char *header) const {
        if(strncmp(header,"Bearer ",7)!=0 || strlen(header)!=71) return false;
        uint8_t hash[32];
        digest(header+7,hash);
        for(int i=0;i<used;++i) if(same(hash,token[i])) return true;
        return false;
    }
};
enum Origin { Fallback, App, Remote, Scheduler, Imported };
constexpr const char *sources[]={"fallback","esp32","remote","scheduler","imported"};
struct Saved {
    uint32_t version=1;
    Config config;
    Settings settings;
    Worker worker;
    Model model;
    Origin source=Fallback;
    int updated=0,seen=0;
    bool held=false;
};
struct Event { int at; const char *kind,*message; };
struct Snapshot {
    Saved state;
    Schedule table;
    Forecast weather;
    Room room;
    int now=0, refreshed=0, priceStatus=0, weatherStatus=0;
    Event events[16]={};
    uint32_t eventCount=0;
    bool storageError=false, ir=false;
};
struct Lock {
    SemaphoreHandle_t mutex;
    explicit Lock(SemaphoreHandle_t m):mutex(m) { xSemaphoreTake(m,portMAX_DELAY); }
    ~Lock() { xSemaphoreGive(mutex); }
};

class Device : public Snapshot {
    Preferences prefs;
    Day cache[9];
    Planner *planner=nullptr;
    int planned=0;
    uint32_t retry=0;
public:
    SemaphoreHandle_t mutex=nullptr;
    Network net;
    Identity auth;
    History log;
    Infrared infrared;
    uint8_t pairHash[32]={};
    uint32_t pairUntil=0;
    int attempts=0;
    volatile bool relayOnline=false, relayClosed=false;
    volatile uint32_t disconnects=0, sendErrors=0, received=0, delivered=0;
    volatile bool reload=true;

    template<class T>
    bool save(const char *key,const T &value) {
        bool ok=prefs.putBytes(key,&value,sizeof(value))==sizeof(value);
        if(!ok) storageError=true;
        return ok;
    }
    template<class T>
    bool read(const char *key,T &value) {
        if(!prefs.isKey(key)) return false;
        if(prefs.getBytesLength(key)==sizeof(value) &&
           prefs.getBytes(key,&value,sizeof(value))==sizeof(value)) return true;
        storageError=true;
        return false;
    }
    void begin() {
        mutex=xSemaphoreCreateMutex();
        planner=new Planner;
        if(!prefs.begin("ac32",false)) storageError=true;
        read("network",net);
        if(!read("identity",auth) && !storageError) {
            randomHex(auth.id,16);
            save("identity",auth);
        }
        read("state",state);
        if(state.version!=1 || storageError) { state=Saved(); storageError=true; }
        room.held=state.held;
        for(int i=0;i<9;++i) {
            char key[]="day0"; key[3]+=i;
            read(key,cache[i]);
        }
        read("forecast",weather);
        log.begin();
        infrared.begin();
        ir=infrared.ready;
    }
    void event(const char *kind,const char *message) {
        events[eventCount++%16]={epoch(),kind,message};
    }
    bool pairing() const { return attempts>0 && int32_t(pairUntil-millis())>0; }
    void openPairing(const char *code) {
        digest(code,pairHash);
        attempts=10;
        pairUntil=millis()+900000;
    }
    bool pair(const char *code,char *token) {
        uint8_t hash[32];
        if(!pairing() || auth.used>=8 || !code) return false;
        --attempts;
        digest(code,hash);
        if(!same(hash,pairHash)) return false;
        attempts=0;
        randomHex(token,32);
        Identity updated=auth;
        digest(token,updated.token[updated.used++]);
        if(!save("identity",updated)) return false;
        auth=updated;
        return true;
    }
    bool install(Saved &next) {
        if(storageError || !save("state",next)) return false;
        state=next;
        return true;
    }
    Day *find(int start,int zone) {
        for(auto &d:cache)
            if(d.start==start && d.zone==zone && (d.n==92 || d.n==96 || d.n==100)) return &d;
        return nullptr;
    }
    bool cacheDay(const Day &day,int today) {
        if(day.zone!=state.config.zone) return false;
        Day *slot=find(day.start,day.zone);
        if(slot && !memcmp(slot,&day,sizeof(day))) return false;
        if(!slot) {
            int earliest=midnight(today,-7);
            for(auto &d:cache) if(d.zone!=day.zone || d.start<earliest || d.start>=midnight(today,2)) {
                slot=&d; break;
            }
        }
        if(!slot) return false;
        char key[]="day0"; key[3]+=slot-cache;
        if(!save(key,day)) return false;
        *slot=day;
        return true;
    }
    void plan(int t) {
        planned=t?midnight(t):0;
        for(int i=0;i<2;++i) {
            auto &c=state.config;
            Day *day=t?find(midnight(t,i),c.zone):nullptr;
            if(!day) { table.day[i]=Day(); table.plan[i]=Plan(); continue; }
            int64_t total=0;
            int n=0;
            for(int j=1;j<=7;++j) {
                Day *past=find(midnight(t,i-j),c.zone);
                if(!past) {n=0; break;}
                total+=past->total(); n+=past->n;
            }
            table.day[i]=*day;
            table.plan[i]=planner->solve(*day,c,n?total/double(n*Scale):NAN);
        }
    }
    void settings(const Settings &s,Origin source,bool power,int t) {
        log.checkpoint(t);
        if(power) state.worker.manual(s.power,t,state.config,table);
        state.settings=s;
        state.updated=t;
        if(source==Remote) state.seen=t;
        state.source=source;
        save("state",state);
        event(source==Remote?"remote":"command",source==Remote?"Handset settings received":"IR sent from app");
    }
    void tick() {
        now=epoch();
        auto &s=state.settings;
        auto &w=state.worker;
        auto &c=state.config;
        if(now && (now<planned || now>=midnight(planned,1))) { plan(now); reload=true; }
        room.check(now,c,s);
        Worker before=w;
        auto action=w.tick(now,c,table,weather,s.power,room.blocked);
        bool dirty=before.deadline!=w.deadline || before.pausedUntil!=w.pausedUntil ||
                   before.rebase!=w.rebase || before.usedDay!=w.usedDay || state.held!=room.held ||
                   before.manualStart!=w.manualStart || before.manualEnd!=w.manualEnd;
        state.held=room.held;
        if(action==ShutOff && (storageError || !infrared.ready || !save("state",state))) {
            w=before;
            return;
        }
        if(action!=ShutOff && dirty) save("state",state);
        if(action!=None && (action==ShutOff || !retry || int32_t(millis()-retry)>=0)) {
            log.checkpoint(now);
            Settings next=s;
            next.power=action!=ShutOff;
            Packet packet=encode(next);
            if(infrared.send(&packet,1)) {
                s=next; state.source=Scheduler; state.updated=epoch();
                if(next.power) w.restored(state.updated,c);
                w.pending=false;
                retry=0;
                event(next.power?"on_sent":"off_sent",next.power?"Automatic ON sent":"Automatic OFF sent");
                save("state",state);
            } else if(action!=ShutOff) {
                retry=millis()+60000;
                event("on_failed","ON failed. Retrying in a minute.");
            } else event("off_uncertain","Uncertain OFF. Retaining ON deadline.");
        }
        log.sample(now,s,w,table,weather,state.model);
    }
};
extern Device device;
} // namespace ac
