#include "../src/worker.h"
#include <cassert>
#include <iostream>
#include <string>
#include <vector>
using namespace ac;
using namespace std;

static void execution() {
    Config cfg;
    cfg.enabled=true;
    Forecast weather;
    Worker w;
    Schedule table;
    Day &day=table.day[0];
    day.start=1700000000;
    day.n=96; day.zone=3;
    int t=day.start+Quarter;
    table.plan[0].off[1]=table.plan[0].off[2]=true;
    table.plan[0].count=2;
    auto tick=[&](int at,bool power=true,bool block=false) {
        return w.tick(at,cfg,table,weather,power,block);
    };
    assert(tick(t)==None); // Bench mode.
    w.armed=true;
    assert(tick(0)==None && tick(t+91)==None);
    w.lastTrusted=0;
    assert(tick(t)==ShutOff && w.pending && w.deadline==t+1800);
    Worker crash=w;
    assert(tick(0)==Restore);
    w.restored(0,cfg);
    assert(tick(t)==None && w.recovery==t+7200);
    w=crash;
    assert(tick(t+30,false)==None);
    assert(tick(t+31,false,true)==Restore);
    w.restored(t+31,cfg);
    assert(w.used==31 && tick(t+32)==None);
    w=crash; w.paused=true;
    assert(tick(t+1,false)==Restore);
    w=crash; w.manual(true,t+1,cfg,table);
    assert(!w.owned() && tick(t+2)==None);
    w=Worker(); w.armed=true;
    w.manual(false,t-100,cfg,table);
    assert(tick(t,false)==None && tick(t+1800,false)==ResumeManual);
    w=crash; assert(tick(t-60)==Restore && w.stopped(t));
    w=crash; cfg.weather=true;
    assert(tick(t,false)==Restore);
    cfg.latitude=weather.latitude=58;
    cfg.longitude=weather.longitude=12;
    weather.start=t-t%3600; weather.fetched=t; weather.n=2;
    weather.hours[0]=weather.hours[1]=-15;
    cfg.coldSlots=1;
    assert(tick(t,false)==None && w.deadline==t+900);
    weather.hours[0]=weather.hours[1]=10;
    assert(tick(t+900,false)==Restore);
    Settings s; Room room; cfg.comfort=true;
    room.raw=21; room.at=t; room.check(t,cfg,s);
    assert(room.blocked);
    room.check(t+31,cfg,s); assert(!room.blocked);
    room.raw=21.4; room.at=t+32; room.check(t+32,cfg,s); assert(room.blocked);
    room.raw=21.5; room.check(t+33,cfg,s); assert(!room.blocked);

    s.swing=Open;
    Capture capture(s);
    Packet p=encode(s,Toggle);
    emit(&p,1,[&](int a,int b){ assert(capture.pair(a,b,!b)); });
    assert(capture.complete() && capture.next.swing==Closed);
    p.data[6]^=1; assert(!decode(s,p));
    p=encode(s); p.data[8]=4; p.data[4]|=8; p.finish(10,0);
    assert(!decode(s,p));
    for(int temp=17;temp<=30;++temp) for(int mode=0;mode<5;++mode)
        for(int fan=0;fan<=6;++fan) for(int option=0;option<3;++option) {
            s.power=true; s.temp=temp; s.mode=mode; s.fan=fan; s.boost=option;
            Settings out;
            assert(decode(out,encode(s)) && out.temp==temp && out.mode==mode &&
                   out.boost==option && out.fan==fan);
        }
}

int main() {
    execution();
    Planner planner;
    string tag;
    while(cin>>tag) {
        int n; cin>>n;
        if(tag=="packet") {
            Packet p;
            p.size=n;
            for(int i=0,k;i<n;++i) {cin>>k; p.data[i]=k;}
            Settings s;
            assert(decode(s,p));
            Packet generated=encode(s,n==7?Swing(p.data[5]&7):Unknown);
            assert(generated.size==n && !memcmp(generated.data,p.data,n));
            vector<int> wave;
            emit(&generated,1,[&](int a,int b){wave.push_back(a);if(b)wave.push_back(b);});
            cin>>n; assert(int(wave.size())==n);
            for(auto v:wave) {int k;cin>>k;assert(k==v);}
        } else if(tag=="plan") {
            Day d; d.n=n;
            Config cfg;
            double weekly; int cap,run,gap;
            cin>>weekly>>cap>>run>>gap>>cfg.floor>>cfg.spread;
            cfg.normal=cap; cfg.run=run; cfg.gap=gap;
            for(int i=0;i<n;++i) cin>>d.price[i];
            string policy,mask; cin>>policy>>mask;
            Plan plan=planner.solve(d,cfg,weekly);
            assert(policy==policies[plan.policy]);
            for(int i=0;i<n;++i) assert(plan.off[i]==(mask[i]=='1'));
        } else {
            Capture c{Settings()};
            bool valid=true;
            for(int i=0;i<n;i+=2) {
                int a,b=0; cin>>a; if(i+1<n) cin>>b;
                valid=valid && c.pair(a,b,i+2>=n);
            }
            assert((valid && c.complete())==(tag=="capture"));
        }
        assert(cin);
    }
}
