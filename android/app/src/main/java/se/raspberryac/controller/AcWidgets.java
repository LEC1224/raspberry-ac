package se.raspberryac.controller;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Bundle;
import android.widget.RemoteViews;
import android.widget.Toast;
import org.json.JSONObject;
import se.raspberryac.controller.WidgetModel.Key;

/** Four home-screen sizes, backed by the same pairing and last-known settings. */
public abstract class AcWidgets extends AppWidgetProvider {
    public static final class Action extends AcWidgets { }
    public static final class Room extends AcWidgets { }
    public static final class Remote extends AcWidgets { }
    public static final class Panel extends AcWidgets { }

    private static final Class<?>[] TYPES = {Action.class, Room.class, Remote.class, Panel.class};
    private static final String TAP = "se.raspberryac.controller.esp32.WIDGET_TAP";
    static final String ID = AppWidgetManager.EXTRA_APPWIDGET_ID;
    static final String KEY = "control";
    static final String VALUE = "choice";
    private static long lastAttempt;

    static SharedPreferences settings(Context c) {
        return c.getSharedPreferences("widget_actions", Context.MODE_PRIVATE);
    }
    static SharedPreferences controller(Context c) {
        return c.getSharedPreferences("controller", Context.MODE_PRIVATE);
    }
    static boolean paired(Context c) {
        SharedPreferences p = controller(c);
        return !p.getString("instance", "").isEmpty() && !p.getString("token", "").isEmpty();
    }
    static boolean owns(Context c, int id, Class<?> type) {
        AppWidgetProviderInfo info = AppWidgetManager.getInstance(c).getAppWidgetInfo(id);
        return info != null && new ComponentName(c, type).equals(info.provider);
    }
    static Key chosen(Context c, int id) {
        return Key.parse(settings(c).getString("key_" + id, ""));
    }

    @Override public void onDeleted(Context c, int[] ids) {
        if (getClass() == Action.class) {
            SharedPreferences.Editor edit = settings(c).edit();
            for (int id : ids) edit.remove("key_" + id);
            edit.apply();
        }
    }

    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        for (int id : ids) draw(c, manager, getClass(), id);
        // Android may update several providers at once. One read feeds all of them.
        long now = android.os.SystemClock.elapsedRealtime();
        if (getClass() != Action.class && paired(c) && !WidgetRun.busy()
                && (lastAttempt == 0 || now - lastAttempt > 30000)) {
            lastAttempt = now;
            WidgetRun.start(c, Key.REFRESH, null, false, goAsync());
        }
    }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager manager, int id, Bundle options) {
        draw(c, manager, getClass(), id);
    }
    @Override public void onReceive(Context c, Intent i) {
        if (!TAP.equals(i.getAction())) { super.onReceive(c, i); return; }
        int id = i.getIntExtra(ID, -1);
        Key key = Key.parse(i.getStringExtra(KEY));
        if (key == null || !owns(c, id, getClass())) return;
        if (getClass() == Action.class && key != chosen(c, id)) return;
        if (WidgetRun.busy()) {
            Toast.makeText(c, "Still checking the controller", Toast.LENGTH_SHORT).show();
            return;
        }
        WidgetRun.start(c, key, i.getStringExtra(VALUE), true, goAsync());
    }

    static Intent intent(Context c, int id, Class<?> type, Key key) {
        return new Intent(c, type).setAction(TAP).putExtra(ID, id).putExtra(KEY, key.name())
            .setData(Uri.parse("esp32ac://widget/" + id + "/" + key.name()))
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
    }

    static void redraw(Context c) {
        AppWidgetManager manager = AppWidgetManager.getInstance(c);
        if (manager == null) return;
        for (Class<?> type : TYPES) {
            for (int id : manager.getAppWidgetIds(new ComponentName(c, type))) draw(c, manager, type, id);
        }
    }
    private static void draw(Context c, AppWidgetManager manager, Class<?> type, int id) {
        manager.updateAppWidget(id, new Display(c, type, id).views);
    }
    private static JSONObject cached(SharedPreferences prefs, String key) {
        try { return new JSONObject(prefs.getString(key, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    static final class Display {
        final Context context;
        final Class<?> type;
        final int id;
        final boolean paired, busy;
        final RemoteViews views;
        final PendingIntent app;

        Display(Context c, Class<?> type, int id) {
            this.context = c; this.type = type; this.id = id;
            paired = paired(c);
            busy = WidgetRun.busy();
            int layout = type == Action.class ? R.layout.widget_action : type == Room.class ? R.layout.widget_room
                : type == Remote.class ? R.layout.widget_remote : R.layout.widget_panel;
            views = new RemoteViews(c.getPackageName(), layout);
            app = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE);
            SharedPreferences p = controller(c);
            boolean failed = p.contains("widget_error");
            if (type == Action.class) {
                single(chosen(c, id), failed);
                return;
            }
            WidgetModel m = new WidgetModel(cached(p,"last_state"), cached(p,"last_energy"), p.getLong("last_sync",0));
            String stamp = !paired ? "Pair in app" : busy ? "Checking…" : m.time <= 0 ? (failed ? "Offline" : "Tap refresh")
                : (failed ? "Offline · " : "Last ") + WidgetModel.clock(m.time, System.currentTimeMillis());
            views.setOnClickPendingIntent(R.id.widget_root, app);
            views.setTextViewText(R.id.stamp, stamp);
            views.setTextColor(R.id.stamp, type == Room.class ? (failed ? 0xff9a3625 : Ui.MUTED)
                : (failed ? 0xffffc691 : 0xffb6d7ca));
            bind(R.id.refresh, Key.REFRESH);
            String degrees = "—".equals(m.room) ? "—" : m.room + "C";
            String mode = WidgetModel.title(m.mode);
            String target = m.known ? m.temp + "°C" : "—";
            String power = m.power ? "On" : "Off";
            if (type == Room.class) {
                views.setTextViewText(R.id.room_value, degrees);
                views.setTextViewText(R.id.humidity, "—".equals(m.humidity) ? "No reading" : m.humidity + " humidity");
                views.setTextViewText(R.id.ac_state, !m.known ? "Open app" : (m.power ? mode : "Off") + " · " + target);
                return;
            }
            views.setTextViewText(R.id.heading, type == Remote.class ? "Room " + degrees : "ESP32 AC");
            views.setTextViewText(R.id.target, target);
            views.setTextViewText(R.id.ac_state, !m.known ? "Last settings" : !m.armed ? "IR disabled"
                : power + " · " + mode + (type == Remote.class ? " · Fan " + WidgetModel.title(m.fan) : ""));
            views.setContentDescription(R.id.target, "Last setpoint " + target + ". Open ESP32 AC");
            bind(R.id.lower, Key.DOWN); bind(R.id.raise, Key.UP);
            bind(R.id.turn_on, Key.ON); bind(R.id.turn_off, Key.OFF);
            bind(R.id.home_profile, Key.HOME); bind(R.id.away_profile, Key.AWAY);
            highlight(R.id.turn_on, m.known && m.power);
            highlight(R.id.turn_off, m.known && !m.power);
            if (type == Panel.class) {
                views.setTextViewText(R.id.room_value, m.room);
                views.setTextViewText(R.id.humidity, m.humidity);
                views.setTextViewText(R.id.price, m.price);
                views.setTextViewText(R.id.schedule, m.schedule);
                views.setTextViewText(R.id.fan, "Fan " + WidgetModel.title(m.fan) + " ▾");
                views.setTextViewText(R.id.pause, !m.enabled || !m.armed ? "Open app" : m.paused ? "Resume" : "Pause");
                if (m.enabled && m.armed) bind(R.id.pause, m.paused ? Key.RESUME : Key.PAUSE);
                else views.setOnClickPendingIntent(R.id.pause, app);
                bind(R.id.mode, Key.MODE); bind(R.id.fan, Key.FAN);
                bind(R.id.eco, m.eco ? Key.NORMAL : Key.ECO);
                highlight(R.id.eco, m.eco);
            }
        }

        private void highlight(int view, boolean selected) {
            views.setInt(view, "setBackgroundResource", selected ? R.drawable.widget_selected : R.drawable.widget_key);
            views.setTextColor(view, selected ? Ui.PINE : 0xffffffff);
        }
        private void bind(int view, Key key) {
            PendingIntent tap = app;
            if (paired) {
                Intent i = intent(context, id, type, key);
                if (key.picker()) {
                    i.setClass(context, WidgetChoice.Controls.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    tap = PendingIntent.getActivity(context, id, i, PendingIntent.FLAG_IMMUTABLE);
                } else tap = PendingIntent.getBroadcast(context, id, i, PendingIntent.FLAG_IMMUTABLE);
            }
            views.setOnClickPendingIntent(view, tap);
            if (key != Key.FAN && key != Key.MODE)
                views.setContentDescription(view, paired ? key.description() : "Open ESP32 AC to pair");
        }

        private void single(Key key, boolean failed) {
            boolean dark = key == Key.OFF || key == Key.AWAY || key == Key.PAUSE || key == Key.NORMAL || key == Key.STILL;
            int color = failed || dark ? 0xffffffff : Ui.PINE;
            int background = failed ? R.drawable.widget_error : dark ? R.drawable.widget_shell : R.drawable.widget_selected;
            views.setInt(R.id.action_key, "setBackgroundResource", background);
            views.setTextColor(R.id.action_name, color);
            String label = key == null ? "Choose" : !paired ? "Pair" : busy ? "Wait…" : key.label;
            views.setTextViewText(R.id.action_name, label);
            int size = Ui.dp(context, 25);
            Bitmap icon = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Ui.icon(context, key == null ? "settings" : busy ? "auto" : key.icon, color, 25).draw(new Canvas(icon));
            views.setImageViewBitmap(R.id.action_icon, icon);
            if (key != null) bind(R.id.action_key, key);
            else views.setOnClickPendingIntent(R.id.action_key, PendingIntent.getActivity(context, id,
                new Intent(context, WidgetChoice.class).putExtra(ID, id), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        }
    }
}
