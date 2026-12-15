package se.raspberryac.controller;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.location.*;
import android.os.*;
import android.provider.Settings;
import org.json.JSONObject;

/** Foreground GPS and Android's background boundary alerts share one visit and undo action. */
final class ArrivalMonitor {
    static final String WATCH = "presence_watch", EVENTS = "presence_events", GENERATION = "arrival_generation";
    static final int WATCH_ID = 24, EVENT_ID = 25, SERVICE_ID = 26;
    static final String FIX = "arrival.fix", OUTER = "arrival.outer", INNER = "arrival.inner", UNDO = "arrival.undo";
    static final String INSIDE = "arrival_inside";
    private final Context context;
    final PresenceProfiles profiles;
    private final NotificationManager notices;

    ArrivalMonitor(Context context) {
        this.context = context.getApplicationContext();
        profiles = new PresenceProfiles(context);
        notices = context.getSystemService(NotificationManager.class);
        notices.createNotificationChannel(new NotificationChannel(WATCH,"Platsautomatik",NotificationManager.IMPORTANCE_LOW));
        notices.createNotificationChannel(new NotificationChannel(EVENTS,"Profilbyten",NotificationManager.IMPORTANCE_DEFAULT));
    }

    static boolean background(Context c) {
        return Build.VERSION.SDK_INT < 29 || c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
    }

    static boolean allowed(Context c) {
        NotificationManager n = c.getSystemService(NotificationManager.class);
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            && n.areNotificationsEnabled() && channelEnabled(n, WATCH) && channelEnabled(n, EVENTS);
    }

    private static boolean channelEnabled(NotificationManager n, String id) {
        NotificationChannel channel = n.getNotificationChannel(id);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    String generation() { return profiles.prefs.getString(GENERATION,""); }

    boolean active(String generation) {
        return !generation.isEmpty() && generation.equals(generation()) && profiles.prefs.getBoolean(PresenceProfiles.TRACK,false)
            && allowed(context);
    }

    private Notification.Builder note(String channel, String title, String message) {
        PendingIntent open = PendingIntent.getActivity(context,0,new Intent(context,MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context,channel).setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title).setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
            .setGroup(channel).setContentIntent(open);
    }

    Notification serviceNotice() {
        if (profiles.prefs.contains(INSIDE)) return watch(profiles.prefs.getBoolean(INSIDE,false));
        return note(WATCH,"Platstjänst aktiv","Väntar på telefonens position.").setOnlyAlertOnce(true).setOngoing(true).build();
    }

    Notification watch(boolean inside) {
        return note(WATCH,inside ? "Platstjänst aktiv" : "Bevakar hemgående färd",
            inside ? "Du är inom hemradien." : "Hemma aktiveras efter 5 km färd inåt i hemzonen.")
            .setOnlyAlertOnce(true).setOngoing(true).build();
    }

    void boundary(boolean inside, boolean quiet) {
        if (profiles.prefs.contains(INSIDE) && profiles.prefs.getBoolean(INSIDE,false) == inside) return;
        profiles.prefs.edit().putBoolean(INSIDE,inside).apply();
        if (inside && quiet) notices.cancel(WATCH_ID);
        else notices.notify(quiet ? WATCH_ID : SERVICE_ID,watch(inside));
    }

    void crossing(boolean entering) {
        SharedPreferences p = profiles.prefs;
        int boot = Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        boolean previouslyOutside = p.getInt("arrival_boot",-2) == boot && p.contains(INSIDE) && !p.getBoolean(INSIDE,false);
        boundary(entering,true);
        // Only a known exit arms a visit. Android can also report an initial entry
        // immediately after registration while the phone is already at home.
        if (entering && !previouslyOutside) return;
        long now = SystemClock.elapsedRealtime();
        float radius = HomeZone.read(p).radiusKm * 1000;
        p.edit().putLong("arrival_entry",entering ? now : -1).putInt("arrival_boot",boot)
            .putFloat("arrival_distance",radius).putLong("arrival_time",now)
            .putBoolean("arrival_armed",true).putBoolean(PresenceProfiles.VISITED,false)
            .putFloat("arrival_progress",0).apply();
    }

    boolean innerEntry() {
        SharedPreferences p = profiles.prefs;
        long entry = p.getLong("arrival_entry",-1);
        int boot = Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        if (entry < 0 || p.getInt("arrival_boot",-2) != boot || !p.getBoolean(INSIDE,false)
                || !p.getBoolean("arrival_armed",false) || p.getBoolean(PresenceProfiles.VISITED,false)
                || !ArrivalRule.drivingBetweenRings(SystemClock.elapsedRealtime()-entry)) return false;
        return p.edit().putBoolean(PresenceProfiles.VISITED,true).remove("arrival_entry").commit()
            && !PresenceProfiles.HOME.equals(p.getString(PresenceProfiles.SELECTED,""));
    }

    static void clearVisit(SharedPreferences.Editor edit) {
        edit.remove(INSIDE).remove("arrival_entry").remove("arrival_time").remove("arrival_armed").remove("arrival_progress")
            .remove("arrival_distance").remove(PresenceProfiles.VISITED);
    }

    /** Called on the main thread. Persist only the latest scalar distances, never a route. */
    boolean observe(Location loc, boolean quiet) {
        long fix = loc.getElapsedRealtimeNanos()/1_000_000;
        long age = SystemClock.elapsedRealtime() - fix;
        if (age < 0 || age > 60_000 || !loc.hasAccuracy() || !(loc.getAccuracy() >= 0 && loc.getAccuracy() <= 100)) return false;
        SharedPreferences p = profiles.prefs;
        HomeZone zone = HomeZone.read(p);
        if (!zone.configured() || !active(generation())) return false;
        float[] distance = new float[1];
        Location.distanceBetween(loc.getLatitude(),loc.getLongitude(),zone.latitude,zone.longitude,distance);
        int boot = Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        ArrivalRule rule = new ArrivalRule();
        if (boot == p.getInt("arrival_boot",-2)) {
            rule.time = p.getLong("arrival_time",-1);
            rule.previous = p.getFloat("arrival_distance",Float.NaN);
            rule.progress = p.getFloat("arrival_progress",0);
            rule.armed = p.getBoolean("arrival_armed",false);
            rule.consumed = p.getBoolean(PresenceProfiles.VISITED,false);
        }
        if (fix <= rule.time) return false;
        int radius = zone.radiusKm * 1000;
        long previousTime = rule.time;
        double previousDistance = rule.previous;
        boolean send = rule.observe(radius,distance[0],loc.getAccuracy(),loc.hasSpeed() ? loc.getSpeed() : 0,fix);
        boolean entered = rule.armed && p.contains(INSIDE) && !p.getBoolean(INSIDE,false) && distance[0] <= radius;
        boundary(distance[0] <= radius,quiet);
        SharedPreferences.Editor edit = p.edit().putInt("arrival_boot",boot).putLong("arrival_time",rule.time)
            .putFloat("arrival_distance",(float)rule.previous).putFloat("arrival_progress",(float)rule.progress)
            .putBoolean("arrival_armed",rule.armed).putBoolean(PresenceProfiles.VISITED,rule.consumed);
        if (distance[0] > radius + loc.getAccuracy() || !rule.armed) edit.remove("arrival_entry");
        else if (entered && previousDistance > radius && fix-previousTime <= 45_000) {
            double outsideFraction = (previousDistance-radius)/(previousDistance-distance[0]);
            edit.putLong("arrival_entry",previousTime+Math.round((fix-previousTime)*outsideFraction));
        }
        if (send) {
            return edit.commit() && !PresenceProfiles.HOME.equals(p.getString(PresenceProfiles.SELECTED,""));
        }
        edit.apply();
        return false;
    }

    void change(String name, String expected, String generation) {
        String instance = profiles.prefs.getString("instance","");
        AcClient client = new AcClient(context,null);
        try {
            JSONObject reply = client.travelProfile(name,expected,instance,()->active(generation));
            String result = reply.getString("profile_revision");
            if (active(generation) && result.equals(profiles.revision())) {
                if (client.esp32 && reply.optJSONObject("state") != null && reply.optJSONObject("energy") != null) {
                    WidgetRun.remember(profiles.prefs, new WidgetModel(reply.optJSONObject("state"),
                        reply.optJSONObject("energy"), System.currentTimeMillis()));
                    new Handler(Looper.getMainLooper()).post(() -> AcWidgets.redraw(context));
                }
                boolean home = PresenceProfiles.HOME.equals(name);
                event(home ? "Växlat till Hemma" : "Återställt till Borta",
                    home ? "5 km närmare hemmet. Tryck för att återställa till Borta." : "Styrenheten har skickat Borta-inställningarna.",
                    home ? result : null);
            }
        } catch (Exception error) {
            if (active(generation) && expected.equals(profiles.revision()))
                event("Profilbytet kunde inte bekräftas","Kontrollera fjärranslutningen i appen.",
                    PresenceProfiles.AWAY.equals(name) ? expected : null);
        } finally { client.close(); }
    }

    void event(String title, String message, String revision) {
        Notification.Builder builder = note(EVENTS,title,message).setAutoCancel(true);
        if (revision != null) {
            Intent undo = new Intent(context,ArrivalReceiver.class).setAction(UNDO)
                .setData(android.net.Uri.parse("raspberry-ac:undo/"+revision)).putExtra("revision",revision);
            PendingIntent restore = PendingIntent.getBroadcast(context,0,undo,PendingIntent.FLAG_IMMUTABLE);
            builder.setContentIntent(restore).addAction(new Notification.Action.Builder(null,"Återställ till Borta",restore).build());
        }
        notices.notify(EVENT_ID,builder.build());
    }
}
