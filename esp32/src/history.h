#pragma once
#include <esp_partition.h>
#include <esp_rom_crc.h>
#include "contract.h"

namespace ac {
// Exactly 128 CRC-protected records per flash sector. A partial write consumes
// a slot but cannot turn an incomplete observation into heating credit.
struct Record {
    uint32_t id=0;
    int32_t start=0,session=0;
    float price=NAN,tariff=NAN;
    uint16_t duration=0;
    int16_t outdoor=INT16_MIN;
    uint8_t target=0,mode=0,power=0,version=1;
    uint32_t crc=0;
    uint32_t checksum() const { return esp_rom_crc32_le(0,(const uint8_t*)this,28); }
};
static_assert(sizeof(Record)==32,"Unexpected record layout");
class History {
    const esp_partition_t *part=nullptr;
    Record cursor;
    int last=0;
    uint32_t capacity=0;
    bool raw(uint32_t id,Record &out) const {
        return part && id && esp_partition_read(part,((id-1)%capacity)*32,&out,32)==ESP_OK;
    }
    void append(Record rec) {
        if(!part || !rec.duration) return;
        rec.id=latest+1;
        size_t pos=(latest%capacity)*32;
        if(pos%4096==0 && esp_partition_erase_range(part,pos,4096)!=ESP_OK) { fault=true; return; }
        rec.crc=rec.checksum();
        if(esp_partition_write(part,pos,&rec,32)!=ESP_OK) fault=true;
        ++latest;
    }
public:
    bool fault=false;
    uint32_t latest=0;
    uint32_t first() const {
        return latest<=capacity ? 1 : ((latest-1)/128+1)*128-capacity+1;
    }
    bool read(uint32_t id,Record &out) const {
        return raw(id,out) && out.id==id && out.version==1 && out.crc==out.checksum();
    }
    void begin() {
        part=esp_partition_find_first(ESP_PARTITION_TYPE_DATA,ESP_PARTITION_SUBTYPE_ANY,"history");
        if(!part) { fault=true; return; }
        capacity=part->size/32;
        // Sample one record per sector, then scan the newest sector and any partial writes.
        Record firstRow;
        for(uint32_t i=1;i<=capacity;i+=128) {
            if(raw(i,firstRow) && firstRow.id!=UINT32_MAX && read(firstRow.id,firstRow))
                latest=std::max(latest,firstRow.id);
        }
        for(int i=0;i<256;++i) {
            Record row;
            if(!raw(latest+1,row) || row.id==UINT32_MAX) break;
            if(row.id!=latest+1 && row.crc==row.checksum()) break; // an older lap
            ++latest;
        }
    }
    void checkpoint(int now) {
        if(cursor.start && now>=last && now-last<=30) {
            cursor.duration=std::min(now,(cursor.start/900+1)*900)-cursor.start;
            append(cursor);
        }
        cursor=Record();
        last=now;
    }
    void sample(int now,const Settings &s,const Worker &w,const Schedule &table,const Forecast &f,const Model &model) {
        if(!w.armed || !now) { cursor=Record(); return; }
        if(cursor.start && (now<last || now-last>30 || now/900!=cursor.start/900)) checkpoint(now);
        if(!cursor.start) {
            cursor.start=now;
            cursor.session=w.owned() && !w.pending ? w.started : 0;
            cursor.target=s.temp; cursor.mode=s.mode;
            auto &d=table.day[0];
            cursor.power=s.power;
            if(d.start<=now && now<d.end()) cursor.price=d.price[(now-d.start)/Quarter]/float(Scale);
            cursor.tariff=(cursor.price+model.values[8])*(1+model.values[9]/100);
            if(f.fetched<=now && now-f.fetched<=21600 && std::isfinite(f.at(now)))
                cursor.outdoor=lround(f.at(now)*100);
        }
        last=now;
    }
};
} // namespace ac
