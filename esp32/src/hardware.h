#pragma once
#include "worker.h"
#include <Arduino.h>
#include <driver/rmt.h>
#include <driver/gpio.h>

namespace ac {
class Infrared {
    static constexpr rmt_channel_t rx=RMT_CHANNEL_0, tx=RMT_CHANNEL_5;
    RingbufHandle_t ring=nullptr;
    rmt_item32_t output[284];
public:
    bool ready=false;
    void begin() {
        // Five 64-symbol banks accommodate two full and two swing frames.
        rmt_config_t in=RMT_DEFAULT_CONFIG_RX(gpio_num_t(IR_RX),rx);
        in.mem_block_num=5;
        in.rx_config.idle_threshold=18000;
        rmt_config_t out=RMT_DEFAULT_CONFIG_TX(gpio_num_t(IR_TX),tx);
        out.mem_block_num=3;
        out.tx_config.carrier_en=true;
        gpio_set_pull_mode(gpio_num_t(IR_RX),GPIO_PULLUP_ONLY);
        ready=rmt_config(&out)==ESP_OK && rmt_driver_install(tx,0,0)==ESP_OK &&
              rmt_config(&in)==ESP_OK && rmt_driver_install(rx,4096,0)==ESP_OK &&
              rmt_get_ringbuf_handle(rx,&ring)==ESP_OK && rmt_rx_start(rx,true)==ESP_OK;
    }
    bool receive(Settings &state,bool &full,bool discard=false) {
        if(!ready) return false;
        size_t bytes=0;
        auto raw=(rmt_item32_t*)xRingbufferReceive(ring,&bytes,0);
        if(!raw) return false;
        size_t count=bytes/sizeof(*raw);
        bool valid=!discard && bytes%sizeof(*raw)==0 && count>0 && count<320;
        Capture cmd(state);
        for(size_t i=0;valid && i<count;++i) {
            auto item=raw[i];
            valid=!item.level0 && (item.level1 || !item.duration1) &&
                  cmd.pair(item.duration0,item.duration1,i+1==count);
        }
        vRingbufferReturnItem(ring,raw);
        if(discard) return true;
        if(!valid || !cmd.complete()) return false;
        state=cmd.next;
        full=cmd.full;
        return true;
    }
    bool send(const Packet *frames,int count) {
        if(!ready || count<1 || count>2 || (count==2 && frames[1].size!=7)) return false;
        int n=0;
        emit(frames,count,[&](int a,int b) {
            auto &item=output[n++];
            item.level0=1; item.duration0=a;
            item.level1=0; item.duration1=b;
        });
        if(rmt_rx_stop(rx)!=ESP_OK) return false;
        Settings tmp;
        bool full;
        while(receive(tmp,full,true)) {} // Drain earlier commands before the new send.
        esp_err_t sent=rmt_write_items(tx,output,n,false);
        if(sent==ESP_OK) sent=rmt_wait_tx_done(tx,pdMS_TO_TICKS(900));
        if(sent!=ESP_OK) rmt_tx_stop(tx);
        delay(3);
        ready=rmt_rx_start(rx,true)==ESP_OK;
        return sent==ESP_OK;
    }
};

// Read DHT22 pulse widths via GPIO edges. A failed sample is discarded as a unit.
namespace dht {
static volatile uint32_t edges[86];
static volatile uint8_t count;
static void IRAM_ATTR edge() {
    uint8_t i=count;
    if(i<86) { edges[i]=micros(); count=i+1; }
}
inline bool sample(float &temp,float &rh) {
    pinMode(ROOM_IO,OUTPUT_OPEN_DRAIN);
    digitalWrite(ROOM_IO,LOW);
    delayMicroseconds(1200);
    count=0;
    attachInterrupt(ROOM_IO,edge,CHANGE);
    digitalWrite(ROOM_IO,HIGH);
    delay(7);
    detachInterrupt(ROOM_IO);
    // Release edge may or may not arrive. The preamble starts with a falling edge.
    int first=count==85 ? 1 : 0;
    if(count-first!=84) return false;
    for(int i=1;i<=2;++i) {
        uint32_t width=edges[first+i]-edges[first+i-1];
        if(width<52 || width>115) return false;
    }
    uint8_t b[5]={};
    for(int i=0;i<40;++i) {
        int at=first+4+i*2;
        uint32_t low=edges[at-1]-edges[at-2], high=edges[at]-edges[at-1];
        if(low<25 || low>85 || high<12 || high>100 || (high>=42 && high<=52)) return false;
        b[i/8]=(b[i/8]<<1)|(high>52);
    }
    if(uint8_t(b[0]+b[1]+b[2]+b[3])!=b[4]) return false;
    rh=(b[0]*256+b[1])*.1f;
    temp=((b[2]&127)*256+b[3])*(b[2]&128 ? -.1f : .1f);
    return rh>=0 && rh<=100 && temp>=-40 && temp<=80;
}
} // namespace dht
} // namespace ac
