#include "response.h"
#include <memory>

namespace ac {
// Exact replay protection inside a boot. Do not retain 256 copies of the schedule.
struct Receipt {
    uint8_t id[16],hash[16];
    uint32_t at;
    bool ok;
};
static Receipt receipts[64];
static unsigned receiptIndex=0;
static int control(JsonObjectConst o,const char *auth,const uint8_t *hash,DynamicJsonDocument &answer) {
    Control cmd;
    if(!cmd.parse(o,device.state.settings)) return 400;
    answer["sent"]=!cmd.dry;
    if(cmd.dry) {
        auto packets=answer.createNestedArray("packets");
        for(int i=0;i<cmd.count;++i) {
            char bytes[21];
            hex(bytes,cmd.frame[i].data,cmd.frame[i].size);
            packets.add(bytes);
        }
        answer["carrier_hz"]=38000;
        stateJson(answer.createNestedObject("state"),device.state);
        return 200;
    }
    if(!device.state.worker.armed || device.storageError || !device.infrared.ready) return 403;
    char key[112];
    snprintf(key,sizeof(key),"%s/%s",auth,o["request_id"].as<const char*>());
    uint8_t id[32];
    digest(key,id);
    for(auto &r:receipts) if(r.at && millis()-r.at<600000 && same(r.id,id,16)) {
        if(!same(r.hash,hash,16)) return 409;
        answer["duplicate"]=true;
        return r.ok?200:503;
    }
    // When the cache is full fail closed instead of evicting an unexpired toggle.
    Receipt &oldest=receipts[receiptIndex%64];
    if(oldest.at && millis()-oldest.at<600000) return 503;
    Receipt &r=receipts[receiptIndex++%64];
    memcpy(r.id,id,16); memcpy(r.hash,hash,16); r.at=millis(); r.ok=false;
    if(!device.infrared.send(cmd.frame,cmd.count)) return 503;
    device.settings(cmd.next,App,cmd.power,epoch());
    r.ok=!device.storageError;
    return r.ok?200:503;
}

static void exportPage(Output &out,const char *uri,DynamicJsonDocument &doc) {
    unsigned long after=0;
    int end=0;
    if(sscanf(uri,"/v1/stats/export?after_id=%10lu&limit=50%n",&after,&end)!=1 || !end || uri[end])
        return out.error(400,"Invalid page");
    uint32_t first,last;
    {
        Lock lock(device.mutex);
        first=device.log.first(); last=device.log.latest;
    }
    if(after>last) return out.error(409,"Unknown history cursor");
    out.printf("{\"dataset_id\":\"%s\",\"first_available_id\":%u,\"rows\":[",device.auth.id,first);
    uint32_t next=after;
    int count=0;
    for(uint32_t i=std::max(first,next+1);i<=last && count<50;++i) {
        Record row;
        if(!device.log.read(i,row)) continue;
        if(count++) out.print(',');
        doc.clear();
        doc["kind"]="runtime"; doc["id"]=row.id;
        JsonObject data=doc.createNestedObject("data");
        data["start"]=row.start; data["end"]=row.start+row.duration; data["session"]=row.session;
        data["price"]=row.price; data["tariff"]=row.tariff;
        data["power"]=bool(row.power);
        if(row.outdoor!=INT16_MIN) data["outdoor"]=row.outdoor/100.;
        data["target"]=row.target; data["mode"]=modes[row.mode];
        serializeJson(doc,out);
        next=i;
    }
    out.printf("],\"next_after_id\":%u,\"has_more\":%s}",next,next<last && count?"true":"false");
}

static void api(Output &out,const char *path,const char *auth,char *body,bool post,int expires=0) {
    DynamicJsonDocument input(2400),answer(3072);
    if(!input.capacity() || !answer.capacity()) return out.error(503,"Controller busy");
    uint8_t hash[32];
    if(post) {
        digest(body,hash);
        if(deserializeJson(input,body) || !input.is<JsonObject>())
            return out.error(400,"Invalid request");
    }
    auto o=input.as<JsonObjectConst>();
    bool exporting=!post && !strncmp(path,"/v1/stats/export?",17);
    bool sendEnergy=false,wrap=false;
    int status=200;
    std::unique_ptr<Snapshot> snap;
    {
        Lock lock(device.mutex);
        if(!out.local() && (!epoch() || expires<epoch() || expires-epoch()>5)) status=409;
        else if(!post && equal(path,"/v1/info")) {
            answer["product"]="raspberry-ac"; answer["api_version"]=1; answer["name"]="ESP32 AC";
            answer["instance_id"]=device.auth.id; answer["pairing_available"]=device.pairing();
            answer["platform"]="esp32";
        } else if(post && out.local() && equal(path,"/v1/pair")) {
            char token[65];
            if(o.size()!=2 || !o["name"].is<const char*>() || !o["code"].is<const char*>() ||
               !device.pair(o["code"],token)) status=403;
            else {answer["token"]=token; answer["instance_id"]=device.auth.id;}
        } else if(!device.auth.authorized(auth)) status=401;
        else if(!post && out.local() && equal(path,"/v1/remote") && device.net.host[0]) {
            answer["instance_id"]=device.auth.id;
            answer["url"]=String("https://")+device.net.host;
            answer["client_id"]=device.net.client; answer["client_secret"]=device.net.secret;
        } else if(exporting) {
            if(device.log.fault) status=503;
        } else if((!post && equal(path,"/v1/stats")) || (post && equal(path,"/v1/stats/config"))) {
            if(post) {
                Saved next=device.state;
                if(!next.model.patch(o)) status=400;
                else if(!device.install(next)) status=503;
            }
            device.state.model.json(answer.createNestedObject("config"));
            answer["dataset_id"]=device.auth.id;
            answer["phone_model"]=1;
            answer["last_source_id"]=device.log.latest;
            answer["journal_fault"]=device.log.fault;
        } else {
            snap.reset(new(std::nothrow) Snapshot);
            if(!snap) status=503;
            else if(post && equal(path,"/v1/commands")) {
                status=control(o,auth,hash,answer);
                wrap=true;
            } else if(post && equal(path,"/v1/energy/config")) {
                Saved next=device.state;
                auto &c=next.config;
                auto &old=device.state.config;
                if(!patchConfig(o,c)) status=400;
                else {
                    if(c.zone!=old.zone || !c.enabled) {
                        next.worker.manualOff=false;
                        next.worker.manualStart=next.worker.manualEnd=0;
                    }
                    bool changed=c.latitude!=old.latitude || c.longitude!=old.longitude;
                    if(!device.install(next)) status=503;
                    else {
                        if(changed) device.weather=Forecast();
                        device.plan(epoch());
                        device.reload=true;
                    }
                }
            } else if(post && equal(path,"/v1/energy/pause")) {
                Saved next=device.state;
                if(o.size()!=1 || !o["paused"].is<bool>()) status=400;
                else if(!o["paused"].as<bool>() && !next.worker.armed) status=403;
                else {
                    next.worker.paused=o["paused"];
                    if(!next.worker.paused) next.worker.pausedUntil=0;
                    if(!device.install(next)) status=503;
                }
            } else if(!post && equal(path,"/v1/state")) wrap=true;
            else if(post || !equal(path,"/v1/energy")) status=404;
            if(status==200) {
                *snap=device;
                sendEnergy=true;
            }
        }
    }
    if(status!=200) return out.error(status,status==400?"Invalid settings or command":status==401?"Pair this phone":
        status==403?(equal(path,"/v1/pair")?"Invalid or expired code":"IR locked. Arm the controller over USB first."):
        status==404?"Not available":status==409?"Expired or conflicting request":"Unavailable. Check state before retrying.");
    if(exporting) return exportPage(out,path,answer);
    if(!sendEnergy) { serializeJson(answer,out); return; }
    if(wrap) {
        out.print("{\"state\":");
        stateJson(answer.createNestedObject("state"),snap->state);
        serializeJson(answer["state"],out);
        if(post) {
            out.printf(",\"sent\":%s",answer["sent"].as<bool>()?"true":"false");
            if(answer["duplicate"]==true) out.print(",\"duplicate\":true");
            if(answer.containsKey("packets")) {
                out.print(",\"carrier_hz\":38000,\"packets\":");
                serializeJson(answer["packets"],out);
            }
        }
        out.print(",\"energy\":");
    }
    energyJson(out,*snap,answer);
    if(wrap) out.print('}');
}

static esp_err_t local(httpd_req_t *req) {
    Output out(req);
    bool post=req->method==HTTP_POST;
    char auth[128]={},type[64]={},host[100]={};
    httpd_req_get_hdr_value_str(req,"Authorization",auth,sizeof(auth));
    httpd_req_get_hdr_value_str(req,"Content-Type",type,sizeof(type));
    httpd_req_get_hdr_value_str(req,"Host",host,sizeof(host));
    String localIP=WiFi.localIP().toString()+":8765";
    if((!equal(host,localIP.c_str()) && !equal(host,"esp-ac.lan:8765") && !equal(host,"esp-ac.local:8765")) ||
       httpd_req_get_hdr_value_len(req,"Origin") || req->content_len>2048 ||
       (post && strncmp(type,"application/json",16)) || (!post && req->content_len)) {
        out.error(403,"Invalid LAN request"); out.finish(); return ESP_FAIL;
    }
    std::unique_ptr<char[]> data(new(std::nothrow) char[req->content_len+1]);
    if(!data) return ESP_FAIL;
    size_t read=0;
    while(read<req->content_len) {
        int n=httpd_req_recv(req,data.get()+read,req->content_len-read);
        if(n<=0) return ESP_FAIL;
        read+=n;
    }
    data[read]=0;
    if(strlen(data.get())!=read) return ESP_FAIL;
    api(out,req->uri,auth,data.get(),post);
    return out.finish()?ESP_OK:ESP_FAIL;
}
// This partition contains only a signed public APK and a four-byte length.
// Local phones can install directly, without hosting anything on the Pi.
static esp_err_t apk(httpd_req_t *req) {
    auto part=esp_partition_find_first(ESP_PARTITION_TYPE_DATA,ESP_PARTITION_SUBTYPE_ANY,"android");
    uint32_t size=0;
    uint8_t bytes[2048];
    if(!part || esp_partition_read(part,0,&size,4)!=ESP_OK || size<4 || size>part->size-4 ||
       esp_partition_read(part,4,bytes,4)!=ESP_OK || memcmp(bytes,"PK\003\004",4))
        return httpd_resp_send_err(req,HTTPD_404_NOT_FOUND,"APK not installed");
    httpd_resp_set_type(req,"application/vnd.android.package-archive");
    httpd_resp_set_hdr(req,"Content-Disposition","attachment; filename=esp32-ac.apk");
    httpd_resp_set_hdr(req,"Cache-Control","no-store");
    for(size_t offset=0;offset<size;) {
        size_t n=std::min(size-offset,sizeof(bytes));
        if(esp_partition_read(part,offset+4,bytes,n)!=ESP_OK ||
            httpd_resp_send_chunk(req,(const char*)bytes,n)!=ESP_OK) return ESP_FAIL;
        offset+=n;
    }
    return httpd_resp_send_chunk(req,nullptr,0);
}

void startApi() {
    httpd_handle_t server=nullptr;
    httpd_config_t config=HTTPD_DEFAULT_CONFIG();
    config.server_port=8765;
    config.stack_size=12288;
    config.lru_purge_enable=true;
    config.max_open_sockets=3;
    config.recv_wait_timeout=3;
    config.send_wait_timeout=3;
    config.uri_match_fn=httpd_uri_match_wildcard;
    if(httpd_start(&server,&config)!=ESP_OK) return;
    httpd_uri_t app={};
    app.method=HTTP_GET; app.uri="/app.apk"; app.handler=apk;
    httpd_register_uri_handler(server,&app);
    for(auto method:{HTTP_GET,HTTP_POST}) {
        httpd_uri_t route={};
        route.uri="/v1/*"; route.method=method; route.handler=local;
        httpd_register_uri_handler(server,&route);
    }
}

static void wsEvent(void *,esp_event_base_t,int32_t event,void *arg) {
    auto message=(esp_websocket_event_data_t*)arg;
    if(event==WEBSOCKET_EVENT_CONNECTED) device.relayOnline=true;
    if(event==WEBSOCKET_EVENT_DISCONNECTED || event==WEBSOCKET_EVENT_CLOSED) {
        device.relayOnline=false;
        ++device.disconnects;
        if(event==WEBSOCKET_EVENT_CLOSED) device.relayClosed=true;
    }
    if(event!=WEBSOCKET_EVENT_DATA || message->op_code!=1 || message->data_len<=0 ||
       message->data_len!=message->payload_len || message->payload_offset || message->data_len>3072) return;
    DynamicJsonDocument doc(3840);
    if(deserializeJson(doc,(const char*)message->data_ptr,message->data_len) ||
       !uuid(doc["id"]) || !doc["body"].is<const char*>() || !doc["route"].is<const char*>()) return;
    ++device.received;
    Output out(message->client,doc["id"]);
    api(out,doc["route"],doc["auth"]|"",const_cast<char*>(doc["body"].as<const char*>()),
        doc["post"].as<bool>(),doc["expires"].as<int>());
    if(out.finish()) ++device.delivered;
    else ++device.sendErrors;
}

static esp_websocket_client_handle_t relay=nullptr;
void stopRelay() {
    if(!relay) return;
    esp_websocket_client_stop(relay);
    esp_websocket_client_destroy(relay);
    relay=nullptr;
    device.relayClosed=false;
    device.relayOnline=false;
    delay(50); // Let the idle task release the previous TLS task stack.
}
bool startRelay() {
    static char url[160],headers[128];
    snprintf(url,sizeof(url),"wss://%s/device",device.net.host);
    snprintf(headers,sizeof(headers),"Authorization: Bearer %s\r\n",device.net.board);
    esp_websocket_client_config_t config={};
    config.uri=url;
    config.headers=headers;
    config.cert_pem=tlsRoots;
    config.buffer_size=3120;
    config.task_stack=12288;
    config.ping_interval_sec=10;
    config.pingpong_timeout_sec=25;
    relay=esp_websocket_client_init(&config);
    if(!relay) return false;
    esp_websocket_register_events(relay,WEBSOCKET_EVENT_ANY,wsEvent,nullptr);
    if(esp_websocket_client_start(relay)==ESP_OK) return true;
    esp_websocket_client_destroy(relay);
    relay=nullptr;
    return false;
}
} // namespace ac
