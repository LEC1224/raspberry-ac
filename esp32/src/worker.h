#pragma once
#include "toshiba.h"
#include "plan.h"

namespace ac {
struct Window {
    int start=0, end=0;
    bool contains(int at) const { return start<=at && at<end; }
};
struct Schedule {
    Day day[2];
    Plan plan[2];
    Window next(int now, bool merge) const {
        Window result;
        for(int i=0;i<2;++i) {
            for(int j=0;j<day[i].n;) {
                if(!plan[i].off[j]) {++j;continue;}
                int first=j;
                while(j<day[i].n && plan[i].off[j]) ++j;
                int a=day[i].start+first*Quarter, b=day[i].start+j*Quarter;
                if(b<=now) continue;
                if(result.end && result.end!=a) return result;
                if(!result.end) result.start=a;
                result.end=b;
                if(!merge) return result;
            }
        }
        return result;
    }
};
struct Room {
    float raw=NAN, rh=NAN;
    int at=0;
    bool held=false, blocked=false;
    bool fresh(int now) const { return at && now>=at && now-at<=30 && std::isfinite(raw); }
    double limit(const Config &c, const Settings &s) const {
        return s.mode==3 ? s.temp-c.heatDrop : s.mode==1 ? s.temp+c.coolRise : NAN;
    }
    void check(int now,const Config &c,const Settings &s) {
        double delta=(raw+c.offset-limit(c,s))*(s.mode==3 ? 1 : -1);
        if(!c.comfort || !std::isfinite(limit(c,s))) held=false;
        else if(fresh(now)) held=delta<=0 || (held && delta<.5);
        blocked=c.comfort && fresh(now) && (held || !std::isfinite(delta));
    }
};

enum Action { None, ShutOff, Restore, ResumeManual };
struct Worker {
    bool armed=false, paused=false, pending=false, rebase=false, manualOff=false;
    int pausedUntil=0, recovery=0, skipTo=0, manualStart=0, manualEnd=0;
    int started=0, deadline=0, usedDay=0, used=0, lastTrusted=0;
    uint8_t zone=0;
    bool owned() const { return deadline!=0; }
    bool stopped(int now) const { return paused || (pausedUntil && now<pausedUntil); }
    int seconds(int now) const { return used+(owned()?std::max(0,now-started):0); }

    void release(int now,int delay) {
        // With no trusted clock charge the reserved interval and rebase recovery at sync.
        used+=std::max(0,(now ? now : deadline)-started);
        if(!now) rebase=true;
        else recovery=std::max(recovery,now+delay);
        deadline=started=0;
        pending=false;
    }
    void manual(bool power,int now,const Config &c,const Schedule &schedule) {
        if(owned()) release(now,power?c.gap*Quarter:0);
        Window w=now ? schedule.next(now,true) : Window();
        manualOff=!power && c.enabled;
        manualStart=manualOff ? w.start : 0;
        manualEnd=manualOff ? w.end : 0;
        if(power && w.contains(now)) skipTo=std::max(skipTo,w.end);
    }
    void restored(int now,const Config &c) {
        if(owned()) release(now,c.gap*Quarter);
        else recovery=now+c.gap*Quarter;
        manualOff=false;
        manualStart=manualEnd=0;
    }

    // Only the controller task calls this. Before ShutOff, commit the entire
    // pending intent atomically. On an uncertain send only Restore may retry.
    Action tick(int now,const Config &c,const Schedule &schedule,const Forecast &weather,
                bool power,bool blocked) {
        if(!armed) return None;
        if(!now) return owned()?Restore:None;
        if(lastTrusted && now<lastTrusted-2) pausedUntil=now+86400;
        lastTrusted=now;
        if(rebase) { recovery=now+c.gap*Quarter; rebase=false; }
        const Day &d=schedule.day[0];
        const Plan &p=schedule.plan[0];
        bool valid=d.start<=now && now<d.end() && d.zone==c.zone;
        bool enabled=c.enabled && valid && !stopped(now);
        Window w=schedule.next(now,false);
        bool in=w.contains(now);
        int run=(p.policy==Expensive?c.highRun:c.run)*Quarter;
        int daily=p.count*Quarter;
        if(owned()) {
            if(!enabled || !in || blocked || zone!=c.zone || usedDay!=d.start || seconds(now)>=daily)
                return Restore;
            deadline=std::min({deadline,w.end,started+run,started+daily-used});
            if(now>=deadline) return Restore;
            int cap=weather.cap(c,now,now,deadline);
            if(cap<=0 || now-started>=cap) return Restore;
            if(cap<deadline-started) deadline=started+cap;
            return None;
        }
        if(!valid) return None;
        if(usedDay!=d.start) { usedDay=d.start; used=0; }
        if(manualOff && !power) {
            Window block=schedule.next(now,true);
            if(!manualStart || manualStart>now || block.contains(now)) {
                manualStart=block.start;
                manualEnd=block.end;
            }
            return enabled && manualStart && manualStart<=now && !in ? ResumeManual : None;
        }
        if(!enabled || !in || !power || blocked || now<recovery || now-w.start>90 ||
           now<skipTo || used>=daily) return None;
        int cap=weather.cap(c,now,now,w.end);
        if(cap<=0) return None;
        started=now;
        deadline=now+std::min({run,daily-used,cap,w.end-now});
        skipTo=w.end;
        zone=c.zone;
        pending=true;
        return ShutOff;
    }
};
} // namespace ac
