package se.raspberryac.controller;

import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/** The display is a dated snapshot. A command always uses a newly read snapshot. */
final class WidgetModel {
    static final String[] MODES = {"heat", "cool", "auto", "dry", "fan"};
    static final String[] FANS = {"auto", "1", "2", "3", "4", "5", "quiet"};
    enum Key {
        HOME("Hemma", "home"), AWAY("Borta", "away"), ON("On", "power"), OFF("Off", "power"),
        UP("+1°C", "plus"), DOWN("−1°C", "minus"),
        ECO("ECO on", "energy"), NORMAL("ECO off", "energy"),
        SWING("Swing on", "auto"), STILL("Swing off", "auto"),
        PAUSE("Pause", "pause"), RESUME("Resume", "play"), REFRESH("Refresh", "auto"),
        MODE("Mode", "heat"), FAN("Fan", "fan");
        final String label, icon;
        Key(String label, String icon) { this.label = label; this.icon = icon; }
        String description() {
            switch (this) {
                case HOME: case AWAY: return "Apply " + label + " and turn on";
                case ON: case OFF: return "Turn " + label.toLowerCase(Locale.ROOT);
                case UP: return "Increase setpoint by 1°C";
                case DOWN: return "Decrease setpoint by 1°C";
                case PAUSE: case RESUME: return label + " price schedule";
                case SWING: return "Start swing";
                case STILL: return "Stop swing";
                case REFRESH: return "Refresh readings";
                default: return label;
            }
        }
        boolean picker() { return this == MODE || this == FAN; }
        boolean schedule() { return this == PAUSE || this == RESUME; }
        boolean profile() { return this == HOME || this == AWAY; }
        static Key parse(String name) {
            for (Key k : values()) if (k.name().equals(name)) return k;
            return null;
        }
    }

    final JSONObject state, energy, status;
    final boolean known, armed, enabled, paused, eco, power;
    final int temp;
    final String mode, fan, room, humidity, price, schedule;
    final long time;
    private static JSONObject child(JSONObject obj, String name) {
        JSONObject value = obj.optJSONObject(name);
        return value == null ? new JSONObject() : value;
    }
    static String title(String text) {
        if (text.isEmpty()) return "—";
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
    private static boolean contains(String[] list, String value) {
        for (String item : list) if (item.equals(value)) return true;
        return false;
    }
    static String clock(long millis, long now) {
        if (millis <= 0) return "—";
        SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.getDefault());
        boolean today = day.format(new Date(millis)).equals(day.format(new Date(now)));
        return new SimpleDateFormat(today ? "HH:mm" : "d MMM HH:mm", Locale.getDefault()).format(new Date(millis));
    }
    WidgetModel(JSONObject state, JSONObject energy, long time) {
        this.state = state; this.energy = energy; this.time = time;
        status = child(energy, "status");
        long now = time / 1000;
        temp = state.optInt("temp", 0);
        mode = state.optString("mode", ""); fan = state.optString("fan", "");
        known = temp >= 17 && temp <= 30 && contains(MODES, mode) && contains(FANS, fan)
            && state.opt("power") instanceof Boolean;
        power = state.optBoolean("power");
        eco = "eco".equals(state.optString("boost"));
        armed = Boolean.TRUE.equals(status.opt("armed"));
        enabled = child(energy, "config").optBoolean("enabled") && status.has("paused");
        paused = status.optBoolean("paused") || status.optLong("paused_until") > now;
        JSONObject sensor = child(energy, "room");
        double t = sensor.optDouble("temperature_c"), rh = sensor.optDouble("humidity_percent");
        room = sensor.optBoolean("fresh") && Double.isFinite(t) ? String.format(Locale.getDefault(), "%.1f°", t) : "—";
        humidity = sensor.optBoolean("fresh") && Double.isFinite(rh) ? Math.round(rh) + "%" : "—";

        double spot = Double.NaN;
        long next = Long.MAX_VALUE;
        JSONArray plans = energy.optJSONArray("plans");
        for (int i = 0; plans != null && i < plans.length(); i++) {
            JSONObject plan = plans.optJSONObject(i);
            if (plan == null) continue;
            JSONArray rows = plan.optJSONArray("intervals");
            for (int j = 0; rows != null && j < rows.length(); j++) {
                JSONObject row = rows.optJSONObject(j);
                if (row == null) continue;
                long start = row.optLong("start");
                if (start <= now && now < row.optLong("end")) spot = row.optDouble("price");
            }
            // Consecutive off quarters are one window. Only its start is a transition.
            JSONArray windows = plan.optJSONArray("windows");
            for (int j = 0; windows != null && j < windows.length(); j++) {
                JSONObject window = windows.optJSONObject(j);
                if (window != null && window.optLong("start") > now)
                    next = Math.min(next, window.optLong("start"));
            }
        }
        price = Double.isFinite(spot) ? String.format(Locale.getDefault(), "%.2f", spot) : "—";
        schedule = !known ? "Schedule —" : !armed ? "IR disabled" : !enabled ? "Schedule off"
            : paused ? "Schedule paused" : !status.optBoolean("clock_ready", true) ? "Waiting for clock"
            : status.optBoolean("automation_off") ? (status.optLong("restore_by") > now
                ? "Restore by " + clock(status.optLong("restore_by") * 1000L, time) : "Scheduled off")
            : next < Long.MAX_VALUE ? "Planned off " + clock(next * 1000L, time) : "Schedule on";
    }

    static final class Blocked extends Exception {
        WidgetModel reading;
        Blocked(String reason) { super(reason); }
    }

    /** Only explicit choices and relative temperature steps are accepted. */
    JSONObject command(Key key, String choice) throws Exception {
        if (!known || !status.has("armed")) throw new Blocked("Check the controller in ESP32 AC");
        if (!armed) throw new Blocked("IR is disabled");
        if (key.schedule()) {
            if (!enabled) throw new Blocked("Enable price automation in ESP32 AC first");
            if (paused == (key == Key.PAUSE)) throw new Blocked(paused ? "Already paused" : "Already running");
            return new JSONObject().put("paused", key == Key.PAUSE);
        }
        if (key.profile()) return null;  // PresenceProfiles owns its request and revision.
        String name;
        Object value = null;
        switch (key) {
            case ON: name = "on"; break;
            case OFF: name = "off"; break;
            case UP: case DOWN:
                int target = temp + (key == Key.UP ? 1 : -1);
                if (target < 17 || target > 30) throw new Blocked("Setpoint limit reached");
                name = "temperature"; value = target; break;
            case ECO: case NORMAL:
                if ("dry".equals(mode) || "fan".equals(mode)) throw new Blocked("ECO unavailable in this mode");
                if (eco == (key == Key.ECO)) throw new Blocked(eco ? "ECO already on" : "ECO already off");
                name = "eco"; value = key == Key.ECO ? "on" : "off"; break;
            case SWING: case STILL:
                name = "swing"; value = key == Key.SWING ? "on" : "off"; break;
            case FAN:
                if ("dry".equals(mode)) throw new Blocked("Dry mode uses automatic fan speed");
                if (!contains(FANS, choice)) throw new Blocked("Choose a fan speed");
                name = "fan"; value = choice; break;
            case MODE:
                if (!contains(MODES, choice)) throw new Blocked("Choose a mode");
                name = "mode"; value = choice; break;
            default: throw new Blocked("Choose a control");
        }
        return new JSONObject().put("command", name).put("request_id", UUID.randomUUID().toString()).put("value", value);
    }
}
