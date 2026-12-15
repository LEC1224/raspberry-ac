package se.raspberryac.controller;

import android.content.BroadcastReceiver.PendingResult;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import org.json.JSONObject;
import se.raspberryac.controller.WidgetModel.Key;

/** A single short-lived broadcast. Nothing is enqueued for the next connection. */
final class WidgetRun {
    private static volatile WidgetRun active;
    private final Context context;
    private final Key key;
    private final String choice, instance, token;
    private final boolean explicit;
    private final PendingResult pending;
    private final AcClient client;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final long deadline = SystemClock.elapsedRealtime() + 8500;
    private volatile boolean attempted;
    private final Runnable timeout = () -> finish(null, failure());

    static boolean busy() { return active != null; }

    static void remember(SharedPreferences prefs, WidgetModel result) {
        prefs.edit().putString("last_state", result.state.toString())
            .putString("last_energy", result.energy.toString()).putLong("last_sync", result.time)
            .remove("widget_error").apply();
    }

    private WidgetRun(Context c, Key key, String choice, boolean explicit, PendingResult pending) {
        this.context = c.getApplicationContext();
        this.key = key; this.choice = choice; this.explicit = explicit; this.pending = pending;
        client = new AcClient(context, null);
        prefs = AcWidgets.controller(context);
        instance = prefs.getString("instance", "");
        token = prefs.getString("token", "");
    }

    static void start(Context c, Key key, String choice, boolean explicit, PendingResult pending) {
        if (busy() || !AcWidgets.paired(c)) {
            if (pending != null) pending.finish();
            return;
        }
        WidgetRun run = new WidgetRun(c, key, choice, explicit, pending);
        active = run;
        run.main.postDelayed(run.timeout, 8500);
        if (explicit) AcWidgets.redraw(c);
        try { run.client.discoverOnce(run::run); }
        catch (RuntimeException unavailable) { run.finish(null, run.failure()); }
    }

    private boolean samePair() {
        return !token.isEmpty() && !instance.isEmpty() && token.equals(prefs.getString("token", ""))
            && instance.equals(prefs.getString("instance", ""));
    }

    private String failure() {
        if (attempted) return "No confirmation. Check ESP32 AC before trying again.";
        return key == Key.REFRESH ? "Controller unavailable" : "Controller unavailable. Nothing sent.";
    }

    private void run(AcClient.Exchange connection) {
        try {
            WidgetModel result = execute(key, choice, instance, new PresenceProfiles(context), (path, body) -> {
                if (active != this || !samePair() || SystemClock.elapsedRealtime() >= deadline - (body == null ? 0 : 1000))
                    throw new java.util.concurrent.CancellationException();
                if (body != null) attempted = true;
                return connection.call(path, body);
            });
            main.post(() -> finish(result, null));
        } catch (WidgetModel.Blocked blocked) {
            main.post(() -> finish(blocked.reading, blocked.getMessage()));
        } catch (Exception unavailable) {
            main.post(() -> finish(null, failure()));
        }
    }

    static WidgetModel execute(Key key, String choice, String instance, PresenceProfiles profiles,
                               AcClient.Exchange connection) throws Exception {
        JSONObject read = connection.call("/v1/state", null);
        WidgetModel before = new WidgetModel(read.getJSONObject("state"), read.getJSONObject("energy"),
            System.currentTimeMillis());
        if (!before.known || !before.status.has("armed")) throw new IllegalStateException("Incomplete snapshot");
        if (key == Key.REFRESH) return before;
        JSONObject body;
        try { body = before.command(key, choice); }
        catch (WidgetModel.Blocked e) { e.reading = before; throw e; }
        if (key.schedule()) {
            JSONObject response = connection.call("/v1/energy/pause", body);
            WidgetModel result = new WidgetModel(before.state, response, System.currentTimeMillis());
            if (!result.enabled || result.paused != (key == Key.PAUSE)) throw new IllegalStateException("Not confirmed");
            return result;
        }
        JSONObject sent = key.profile()
            ? profiles.apply(key.label, null, instance, command -> connection.call("/v1/commands", command))
            : connection.call("/v1/commands", body);
        if (!sent.optBoolean("sent")) throw new IllegalStateException("Not confirmed");
        WidgetModel result = new WidgetModel(sent.getJSONObject("state"), sent.getJSONObject("energy"),
            System.currentTimeMillis());
        if (!result.known || !result.armed) throw new IllegalStateException("Incomplete response");
        return result;
    }

    private void finish(WidgetModel result, String problem) {
        if (active != this) return;
        active = null;
        main.removeCallbacks(timeout);
        try {
            client.close();
            if (samePair()) {
                if (result != null) remember(prefs, result);
                else prefs.edit().putBoolean("widget_error", true).apply();
                if (explicit && (problem != null || key != Key.REFRESH)) {
                    String message = problem != null ? problem : key.schedule() ? result.schedule
                        : key == Key.UP || key == Key.DOWN ? "Setpoint sent · " + result.temp + "°C"
                        : key.profile() ? key.label + " sent" : "Command sent";
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
                }
            }
            AcWidgets.redraw(context);
        } finally {
            if (pending != null) pending.finish();
        }
    }
}
