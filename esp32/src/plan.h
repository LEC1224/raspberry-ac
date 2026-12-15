#pragma once
#ifdef ARDUINO_ARCH_ESP32
#include <esp_heap_caps.h>
#endif
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <climits>
#include <cstring>

namespace ac {
constexpr int Quarter = 900;
constexpr int Scale = 100000; // native SEK/kWh precision
struct Config {
    bool enabled=false, split=true, expensive=true, weather=false, comfort=false;
    uint8_t zone=3, normal=16, run=16, peaks=32, gap=8, high=48, highRun=24;
    uint8_t warmSlots=16, coldSlots=2;
    double threshold=1.5, floor=.5, spread=.3;
    double latitude=NAN, longitude=NAN, warm=5, cold=-15;
    double heatDrop=2, coolRise=2, offset=0;
};
struct Day {
    int32_t start=0, price[100]={};
    uint8_t n=0, zone=0;
    int32_t end() const { return start+n*Quarter; }
    int64_t total() const {
        int64_t sum=0;
        for(int i=0;i<n;++i) sum+=price[i];
        return sum;
    }
};
enum Policy { Normal, Split, Expensive };
constexpr const char *policies[]={"normal","split_peak","expensive"};
struct Plan {
    bool off[100]={};
    int count=0, eligible=0;
    Policy policy=Normal;
    double average=0, weekly=NAN;
};

// Suffix DP for EXACTLY k OFF slots. Walk the chosen runs forward, preferring
// longer runs at equal cost/starts to break ties toward earlier quarters.
// Store only reachable triangle indices. At most 25,755 bytes, never on a task stack.
class Planner {
#ifdef ARDUINO_ARCH_ESP32
    // State prices are read and written as aligned 32-bit words. Use the
    // instruction RAM heap for them, leaving byte-addressable RAM for TLS.
    int32_t *value=(int32_t*)heap_caps_malloc(5151*sizeof(int32_t),MALLOC_CAP_32BIT);
#else
    int32_t value[5151];
#endif
    uint8_t runs[5151];
    static int cell(int remaining,int k) { return remaining*(remaining+1)/2+k; }
public:
    Plan solve(const Day &day, const Config &c, double weekly) {
        Plan p;
#ifdef ARDUINO_ARCH_ESP32
        if(!value) return p;
#endif
        int n=day.n;
        if (n!=92 && n!=96 && n!=100) return p;
        p.average=day.total()/double(Scale*n);
        p.weekly=weekly;
        uint8_t rank[100];
        bool ok[100]={};
        for(int i=0;i<n;++i) {
            double price=double(day.price[i])/Scale;
            if(price>c.floor && (!c.spread || price+1e-12>=p.average+c.spread)) {
                rank[p.eligible++]=i;
                ok[i]=true;
            }
        }
        if(!c.normal) return p;
        int cap=c.normal, run=c.run;
        if(c.expensive && weekly>0 && p.average>=weekly*c.threshold) {
            p.policy=Expensive;
            cap=c.high;
            run=c.highRun;
        } else if(c.split && c.peaks>cap && c.peaks<=p.eligible) {
            std::sort(rank,rank+p.eligible,[&](int a,int b) {
                return day.price[a]==day.price[b] ? a<b : day.price[a]>day.price[b];
            });
            if(c.peaks==p.eligible || day.price[rank[c.peaks-1]]>day.price[rank[c.peaks]]) {
                std::sort(rank,rank+c.peaks);
                int gapAt=0, blocks=1;
                for(int i=1;i<c.peaks;++i)
                    if(rank[i]>rank[i-1]+1) {gapAt=i; ++blocks;}
                if(blocks==2 && gapAt<=run && c.peaks-gapAt<=run &&
                   rank[gapAt]-rank[gapAt-1]>c.gap) {
                    p.count=c.peaks;
                    p.policy=Split;
                    for(int i=0;i<c.peaks;++i) p.off[rank[i]]=true;
                    return p;
                }
            }
        }
        cap=std::min(cap,p.eligible);
        // Inputs are bounded to +/-200 SEK/kWh. Even 100 slots fit in int32.
        for(int rem=0;rem<=n;++rem) {
            int at=cell(rem,0);
            value[at]=0;
            runs[at]=0;
            for(int k=1;k<=std::min(rem,cap);++k) {
                value[at+k]=k==rem ? INT_MIN : value[at+k-rem];
                runs[at+k]=k==rem ? 255 : runs[at+k-rem];
            }
            int cost=0;
            for(int len=1;len<=std::min({run,cap,rem}) && ok[n-rem+len-1];++len) {
                cost+=day.price[n-rem+len-1];
                int rest=std::max(0,rem-len-c.gap);
                for(int k=0;k<=std::min(rest,cap-len);++k) {
                    int from=cell(rest,k), to=at+k+len;
                    if(value[from]==INT_MIN) continue;
                    int sum=cost+value[from];
                    if(sum>value[to] || (sum==value[to] && runs[from]+1<runs[to])) {
                        value[to]=sum;
                        runs[to]=runs[from]+1;
                    }
                }
            }
        }
        while(cap && value[cell(n,cap)]==INT_MIN) --cap;
        p.count=cap;
        for(int i=0;i<n && cap;) {
            int at=cell(n-i,cap), best=0, cost=0;
            for(int len=1;len<=std::min({cap,run,n-i}) && ok[i+len-1];++len) {
                cost+=day.price[i+len-1];
                int rest=std::max(0,n-i-len-c.gap);
                if(cap-len>rest) continue;
                int tail=cell(rest,cap-len);
                if(value[tail]!=INT_MIN && value[tail]+cost==value[at] &&
                   runs[tail]+1==runs[at]) best=len;
            }
            if(!best) {++i; continue;}
            std::fill(p.off+i,p.off+i+best,true);
            cap-=best;
            i+=best+c.gap;
        }
        return p;
    }
};

struct Forecast {
    int32_t fetched=0, start=0;
    int n=0;
    float hours[96]={};
    double latitude=NAN,longitude=NAN;
    float at(int t) const {
        return t>=start && (t-start)/3600<n ? hours[(t-start)/3600] : NAN;
    }
    // A negative result indicates incomplete data, not a permissive cap.
    int cap(const Config &c, int now, int begin, int end) const {
        if(!c.weather) return INT_MAX;
        if(now<fetched || now-fetched>21600 || c.latitude!=latitude || c.longitude!=longitude)
            return -1;
        double lowest=100;
        for(int t=begin;t<end;t=t-t%3600+3600) {
            if(!std::isfinite(at(t))) return -1;
            lowest=std::min(lowest,double(at(t)));
        }
        double x=std::max(0.,std::min(1.,(lowest-c.cold)/(c.warm-c.cold)));
        return int(std::floor(c.coldSlots+x*(c.warmSlots-c.coldSlots)+1e-9))*Quarter;
    }
};
} // namespace ac
