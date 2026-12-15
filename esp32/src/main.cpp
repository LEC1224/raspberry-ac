#include "response.h"
#include <ESPmDNS.h>

namespace ac {
Device device;
volatile bool synced=false;
// Diagnostics only. A decoded handset command must never update the saved
// appliance settings while the controller is disarmed.
static uint32_t receivedCommands=0;
void startApi();
bool startRelay();
void stopRelay();

template<class Parse>
static int download(bool &started,const char *url,int limit,Parse parse) {
    // On low-memory boards the TLS handshake for a second connection may
    // fail. Give fresh prices priority and reconnect the outbound socket.
    for(;;) {
        {
            Download response(limit);
            int status=response.fetch(url);
            if(status==200) return parse(response.data)?200:-4;
            if(status>=0 || !started) return status;
        }
        stopRelay();
        started=false;
    }
}
static void fetchTask(void *) {
    uint32_t pricesDue=0,forecastDue=0;
    bool started=false;
    for(;;delay(500)) {
        int now=epoch();
        if(!now || WiFi.status()!=WL_CONNECTED) continue;
        Config cfg;
        {
            Lock lock(device.mutex);
            cfg=device.state.config;
            if(device.reload) { pricesDue=forecastDue=0; device.reload=false; }
        }
        if(!pricesDue || int32_t(millis()-pricesDue)>=0) {
            int today=midnight(now);
            bool complete=true;
            for(int offset:{0,1,-1,-2,-3,-4,-5,-6,-7}) {
                int start=midnight(today,offset);
                {
                    Lock lock(device.mutex);
                    if(device.reload || midnight(epoch())!=today) break;
                    if(offset<0 && device.find(start,cfg.zone)) continue;
                }
                char date[32],url[128];
                dateText(start,date,"%Y/%m-%d");
                snprintf(url,sizeof(url),"https://www.elprisetjustnu.se/api/v1/prices/%s_SE%d.json",date,cfg.zone);
                Day day;
                int status=download(started,url,17408,[&](char *data) {
                    return parseDay(data,start,cfg.zone,day);
                });
                {
                    Lock lock(device.mutex);
                    if(device.reload || cfg.zone!=device.state.config.zone) break;
                    if(offset==0) device.priceStatus=status;
                    if(status==200) {
                        if(device.cacheDay(day,today)) device.plan(epoch());
                        if(offset==0) device.refreshed=epoch();
                    } else if(offset!=1) complete=false;
                }
                if(status<0 && offset==0) break;
                delay(300);
            }
            pricesDue=millis()+(complete?1800000:180000);
        }
        if(std::isfinite(cfg.latitude) && (!forecastDue || int32_t(millis()-forecastDue)>=0)) {
            char url[230];
            snprintf(url,sizeof(url),"https://api.open-meteo.com/v1/forecast?latitude=%.6f&longitude=%.6f"
                     "&hourly=temperature_2m&temperature_unit=celsius&timeformat=unixtime&timezone=GMT&forecast_days=3",
                     cfg.latitude,cfg.longitude);
            Forecast result;
            int status=download(started,url,5120,[&](char *data) {
                return parseWeather(data,epoch(),cfg,result);
            });
            Lock lock(device.mutex);
            device.weatherStatus=status;
            if(status==200 && !device.reload) {
                device.weather=result;
                device.save("forecast",result);
            }
            forecastDue=millis()+(status==200?3600000:300000);
        }
        if(started && device.relayClosed) {
            stopRelay();
            started=false;
        }
        if(!started && device.net.host[0]) started=startRelay();
    }
}

template<size_t N>
static bool copyText(char (&dest)[N],JsonVariantConst v,size_t minimum) {
    const char *text=v.as<const char*>();
    if(!text || strlen(text)<minimum || strlen(text)>=N) return false;
    strcpy(dest,text);
    return true;
}
static bool provision(JsonObjectConst o) {
    Network net;
    if(!copyText(net.ssid,o["ssid"],1) || !copyText(net.password,o["password"],8)) return false;
    if(o.containsKey("host")) {
        if(!copyText(net.host,o["host"],4) || !copyText(net.board,o["board"],64) ||
           !copyText(net.client,o["client"],32) || !copyText(net.secret,o["secret"],64) ||
           strspn(net.host,"abcdefghijklmnopqrstuvwxyz0123456789.-")!=strlen(net.host) ||
           strspn(net.board,"abcdef0123456789")!=64) return false;
    }
    // A repeat provisioning updates connectivity only. Never replay a stale state.
    if(!device.net.ssid[0] && o.containsKey("config")) {
        Saved next=device.state;
        if(!patchConfig(o["config"],next.config)) return false;
        next.worker.paused=true;
        if(o.containsKey("model") && !next.model.patch(o["model"])) return false;
        const char *raw=o["template"];
        if(raw) {
            size_t n=strlen(raw);
            if((n!=18 && n!=20) || strspn(raw,"abcdefABCDEF0123456789")!=n) return false;
            Packet p;
            p.size=n/2;
            for(int i=0;i<p.size;++i) {
                char byte[]={raw[i*2],raw[i*2+1],0};
                p.data[i]=strtol(byte,nullptr,16);
            }
            if(!decode(next.settings,p)) return false;
        }
        Control control;
        if(!control.parse(o["initial"],next.settings)) return false;
        next.settings=control.next;
        next.settings.power=o["power"].as<bool>();
        next.source=Imported;
        if(!device.install(next)) return false;
    }
    return device.save("network",net);
}

static bool operate(JsonObjectConst o) {
    const char *op=o["op"]|"";
    if(equal(op,"status")) return true;
    if(equal(op,"refresh")) { device.reload=true; return true; }
    if(equal(op,"network")) return provision(o);
    if(equal(op,"unpair-all")) {
        if(device.state.worker.armed || device.state.worker.owned() || device.storageError ||
           !equal(o["id"]|"",device.auth.id)) return false;
        Identity next;
        strcpy(next.id,device.auth.id);
        if(!device.save("identity",next)) return false;
        device.auth=next;
        device.attempts=0;
        return true;
    }
    if(equal(op,"pair")) {
        const char *code=o["code"];
        if(!code || strlen(code)!=8 || device.auth.used>=8) return false;
        device.openPairing(code);
        return true;
    }
    if(equal(op,"arm") || equal(op,"disarm")) {
        Saved next=device.state;
        if(next.worker.owned() || next.worker.pending || !device.infrared.ready || device.storageError)
            return false;
        next.worker.armed=equal(op,"arm");
        next.worker.paused=true;
        return device.install(next);
    }
    return false;
}

// USB-only management. Never echo the input, Wi-Fi credentials or long-lived tokens.
static void serialRequest(char *line) {
    DynamicJsonDocument doc(4096);
    if(deserializeJson(doc,line)) return;
    Lock lock(device.mutex);
    bool ok=operate(doc.as<JsonObjectConst>());
    bool restart=ok && doc["op"]=="network";
    doc.clear();
    doc["ok"]=ok;
    doc["product"]="esp-ac";
    doc["id"]=device.auth.id;
    doc["ip"]=WiFi.localIP().toString();
    doc["connected"]=WiFi.isConnected();
    doc["clock"]=epoch();
    doc["uptime"]=millis()/1000;
    doc["paired"]=device.auth.used;
    doc["rssi"]=WiFi.RSSI();
    doc["reset"]=int(esp_reset_reason());
    doc["wall"]=time(nullptr);
    doc["armed"]=device.state.worker.armed;
    doc["paused"]=device.state.worker.paused;
    doc["owned"]=device.state.worker.owned();
    doc["ir"]=device.infrared.ready;
    doc["ir_rx_high"]=digitalRead(IR_RX)==HIGH;
    doc["ir_commands_received"]=receivedCommands;
    stateJson(doc.createNestedObject("state"),device.state);
    roomJson(doc.createNestedObject("room"),device);
    doc["storage"]=!device.storageError;
    doc["relay"]=device.relayOnline;
    doc["wsDrops"]=device.disconnects;
    doc["sendErrors"]=device.sendErrors;
    doc["wsRead"]=device.received;
    doc["wsWrite"]=device.delivered;
    doc["price"]=device.priceStatus;
    doc["weather"]=device.weatherStatus;
    doc["quarters"]=device.table.day[0].n;
    doc["next"]=device.table.day[1].n;
    doc["weekly"]=device.table.plan[0].weekly;
    doc["free"]=ESP.getFreeHeap();
    doc["min"]=ESP.getMinFreeHeap();
    doc["largest"]=ESP.getMaxAllocHeap();
    doc["largest8"]=heap_caps_get_largest_free_block(MALLOC_CAP_8BIT);
    doc["stack"]=uxTaskGetStackHighWaterMark(nullptr);
    Serial.print("AC32 ");
    serializeJson(doc,Serial);
    Serial.println();
    if(restart) {Serial.flush(); ESP.restart();}
}
static void usb() {
    static char line[4096];
    static size_t n=0;
    while(Serial.available()) {
        char c=Serial.read();
        if(c=='\n') {
            if(n && n<sizeof(line)) {line[n]=0; serialRequest(line);}
            memset(line,0,sizeof(line)); n=0;
        } else if(n<sizeof(line)) line[n++]=c;
    }
}
static void pollRoom() {
    static uint32_t next=3000;
    static int failures=0;
    if(int32_t(millis()-next)<0) return;
    float t,rh;
    if(dht::sample(t,rh)) {
        Lock lock(device.mutex);
        device.room.raw=t; device.room.rh=rh; device.room.at=epoch();
        failures=0;
    } else ++failures;
    next=millis()+(failures>=9?60000:failures==8?30000:failures%2?3000:5000);
}
} // namespace ac

using namespace ac;
void setup() {
    Serial.begin(115200);
    pinMode(IR_TX,OUTPUT);
    digitalWrite(IR_TX,LOW);
    WiFi.persistent(false);
    WiFi.setHostname("esp-ac");
    WiFi.mode(WIFI_STA);
    device.begin();
    device.tick(); // Restore a journalled OFF even without a trusted clock.
    if(!device.net.ssid[0]) return;
    setenv("TZ","CET-1CEST,M3.5.0/2,M10.5.0/3",1);
    tzset();
    WiFi.setAutoReconnect(true);
    WiFi.setSleep(false);
    WiFi.begin(device.net.ssid,device.net.password);
    startApi();
    xTaskCreate(fetchTask,"feeds",10240,nullptr,1,nullptr);
}
void loop() {
    static bool mdns=false;
    static uint32_t previous=0,reconnect=0;
    usb();
    if(!device.net.ssid[0]) {delay(10); return;}
    {
        Lock lock(device.mutex);
        Settings s=device.state.settings;
        bool power=false;
        if(device.infrared.receive(s,power)) {
            ++receivedCommands;
            if(device.state.worker.armed) device.settings(s,Remote,power,epoch());
        }
        if(millis()-previous>=100) {
            device.tick();
            previous=millis();
        }
    }
    pollRoom();
    static uint32_t syncAttempt=0;
    if(WiFi.isConnected() && !synced && (!syncAttempt || millis()-syncAttempt>=45000)) {
        sntp_set_time_sync_notification_cb([](timeval*) { synced=true; });
        configTzTime("CET-1CEST,M3.5.0/2,M10.5.0/3","pool.ntp.org","time.cloudflare.com","time.google.com");
        syncAttempt=millis();
    }
    if(WiFi.status()==WL_CONNECTED && !mdns) {
        mdns=MDNS.begin("esp-ac");
        if(mdns) MDNS.addService("esp-ac","tcp",8765);
    } else if(WiFi.status()!=WL_CONNECTED && millis()-reconnect>=30000) {
        WiFi.reconnect();
        reconnect=millis();
    }
    delay(5);
}
