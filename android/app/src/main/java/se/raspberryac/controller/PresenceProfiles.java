package se.raspberryac.controller;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.util.UUID;

/** Phone-local profiles for the paired Pi. Only an acknowledged set selects a profile. */
final class PresenceProfiles {
    static final String HOME = "Hemma", AWAY = "Borta";
    static final String SELECTED = "presence_selected", REVISION = "presence_revision";
    static final String TRACK = "presence_track", VISITED = "presence_visit";
    final SharedPreferences prefs;

    PresenceProfiles(Context context) {
        prefs = context.getSharedPreferences("controller", Context.MODE_PRIVATE);
    }

    JSONObject settings(String name) {
        boolean home = HOME.equals(name);
        try {
            return new JSONObject().put("mode", prefs.getString(name + "_mode", "heat"))
                .put("temp", prefs.getInt(name + "_temp", home ? 24 : 19))
                .put("fan", prefs.getString(name + "_fan", home ? "4" : "2"))
                .put("eco", prefs.getBoolean(name + "_eco", !home) ? "on" : "off");
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    String revision() { return prefs.getString(REVISION, ""); }
    interface Send { JSONObject post(JSONObject body) throws Exception; }

    /** Serialize manual, arrival and undo commands across the activity and location service. */
    JSONObject apply(String name, String expectedRevision, String instance, Send send) throws Exception {
        synchronized (PresenceProfiles.class) {
            if (instance.isEmpty() || !instance.equals(prefs.getString("instance", "")))
                throw new IllegalStateException("Pairing changed");
            if (expectedRevision != null && (!expectedRevision.equals(revision()) || !prefs.getBoolean(TRACK, false)))
                throw new IllegalStateException("Profile or tracking changed");
            String id = UUID.randomUUID().toString();
            JSONObject result = send.post(new JSONObject().put("command", "set").put("request_id", id)
                .put("settings", settings(name)));
            if (!result.optBoolean("sent") || result.optJSONObject("state") == null)
                throw new IllegalStateException("Unconfirmed profile change");
            if (!instance.equals(prefs.getString("instance", ""))) throw new IllegalStateException("Pairing changed");
            prefs.edit().putString(SELECTED, name).putString(REVISION, id).commit();
            return result.put("profile_revision", id);
        }
    }
}
