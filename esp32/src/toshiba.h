#pragma once
#include <stdint.h>
#include <string.h>

namespace ac {
constexpr const char *modes[] = {"auto", "cool", "dry", "heat", "fan"};
constexpr const char *fans[] = {"auto", "quiet", "1", "2", "3", "4", "5"};
constexpr const char *features[] = {"normal", "hi-power", "eco"};
enum Swing : uint8_t { Step = 0, Open = 1, Closed = 2, Unknown = 3, Toggle = 4 };
struct Settings {
    uint8_t mode = 3, fan = 0, temp = 23, boost = 0, model = 0;
    bool power = false;
    Swing swing = Unknown;
    // Keep model, filter and reserved bits from the handset's last full packet.
    uint8_t flags = 1, low = 0, reserved = 0, options = 0;
};
struct Packet {
    uint8_t data[10] = {};
    uint8_t size = 0;
    void finish(uint8_t n, uint8_t model) {
        size = n;
        data[0] = 0xf2;
        data[1] = 0x0d;
        data[2] = model << 4 | (n - 6);
        data[3] = ~data[2];
        data[n-1] = 0;
        for (int i = 0; i < n-1; ++i) data[n-1] ^= data[i];
    }
    int repeats() const { return size == 7 && (data[5]&7) == 0 ? 1 : 2; }
};

inline Packet encode(const Settings &s, Swing swing = Unknown) {
    Packet p;
    if (swing != Unknown) {
        p.data[4] = 0x21;
        p.data[5] = swing;
        p.finish(7, s.model);
    } else {
        const bool extra = s.power && s.boost;
        p.data[4] = (s.flags & ~0x28) | (extra ? 8 : 0);
        p.data[5] = ((s.temp - 17) << 4) | s.low;
        p.data[6] = (s.fan << 5) | s.reserved | (s.power ? s.mode : 7);
        p.data[7] = s.options;
        if (extra) p.data[8] = s.boost == 2 ? 3 : 1;
        p.finish(extra ? 10 : 9, s.model);
    }
    return p;
}

inline void airflow(Settings &s, Swing action) {
    if (action == Toggle && s.swing != Unknown)
        s.swing = s.swing == Open ? Closed : Open;
    else s.swing = (action == Open || action == Closed) ? action : Unknown;
}

inline bool decode(Settings &s, const Packet &p) {
    auto d = p.data;
    const int n = p.size;
    if ((n != 7 && n != 9 && n != 10) || d[0] != 0xf2 || d[1] != 13 ||
        (d[2]^d[3]) != 255 || (d[2]&15) != n-6 || d[2]>>4 > 1 ||
        bool(d[4]&32) != (n == 7) || bool(d[4]&8) != (n == 10)) return false;
    uint8_t check = 0;
    for (int i = 0; i < n; ++i) check ^= d[i];
    if (check) return false;
    if (n == 7) {
        int action = d[5]&7;
        if (action != 0 && action != 1 && action != 2 && action != 4) return false;
        airflow(s, Swing(action));
    } else {
        int mode = d[6]&7, extra = n == 10 ? d[8] : 0;
        if ((mode > 4 && mode != 7) || (d[6]>>5) > 6 || (d[5]>>4) > 13 ||
            (extra != 0 && extra != 1 && extra != 3)) return false;
        s.power = mode != 7;
        if (s.power) s.mode = mode;
        s.fan = d[6]>>5;
        s.temp = 17 + (d[5]>>4);
        s.boost = extra == 3 ? 2 : extra;
        s.flags = d[4]&~0x28;
        s.low = d[5]&15;
        s.reserved = d[6]&24;
        s.options = d[7];
    }
    s.model = d[2]>>4;
    return true;
}

// The same mark/space pairs are exercised by the desktop and RMT tests.
template<class Emit>
void emit(const Packet *frames, int count, Emit pair) {
    for (int f=0; f<count; ++f) {
        auto &p = frames[f];
        for (int r=0; r<p.repeats(); ++r) {
            pair(4400,4300);
            for (int i=0; i<p.size; ++i)
                for (int b=7; b>=0; --b) pair(580,(p.data[i] & (1<<b)) ? 1600 : 490);
            pair(580, (r+1==p.repeats() && f+1==count) ? 0 : 7400);
        }
    }
}

struct Capture {
    Settings next;
    Packet current, last;
    int bits = -1, count = 0;
    bool full = false;
    explicit Capture(Settings previous): next(previous) {}
    bool pair(int mark, int space, bool end) {
        if (bits < 0) {
            current = Packet();
            bits = 0;
            return !end && mark >= 3300 && mark <= 5500 && space >= 3200 && space <= 5500;
        }
        if (mark < 300 || mark > 1000) return false;
        if (space >= 4000 || (end && !space)) {
            if ((bits != 56 && bits != 72 && bits != 80) || ++count > 4) return false;
            current.size = bits/8;
            if (current.size != last.size || memcmp(current.data,last.data,current.size)) {
                if (!decode(next,current)) return false;
                last = current;
                full |= current.size != 7;
            }
            bits = -1;
            return true;
        }
        if (end || bits >= 80) return false;
        if (space >= 1100 && space <= 2300) current.data[bits/8] |= 128 >> (bits%8);
        else if (space < 200 || space > 900) return false;
        ++bits;
        return true;
    }
    bool complete() const { return count && bits == -1; }
};
} // namespace ac
