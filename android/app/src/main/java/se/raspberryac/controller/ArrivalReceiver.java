package se.raspberryac.controller;

import android.app.*;
import android.content.*;
import android.location.*;
import android.net.Uri;
import android.os.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Android delivers these explicit intents even if the app process was reclaimed. */
public final class ArrivalReceiver extends BroadcastReceiver {
    private static String installedGeneration = "";
    private static final String REGISTERED = "arrival_registration";
    private static final ExecutorService io = Executors.newSingleThreadExecutor();

    private static PendingIntent signal(Context c, String action, String generation) {
        Intent intent = new Intent(c,ArrivalReceiver.class).setAction(action)
            .setData(Uri.parse("raspberry-ac:zone/"+generation));
        return PendingIntent.getBroadcast(c,0,intent,Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
    }

    static void unregister(Context c) {
        SharedPreferences p = new PresenceProfiles(c).prefs;
        String old = p.getString(REGISTERED,"");
        installedGeneration = "";
        if (old.isEmpty()) return;
        LocationManager gps = c.getSystemService(LocationManager.class);
        for (String action : new String[]{ArrivalMonitor.FIX,ArrivalMonitor.OUTER,ArrivalMonitor.INNER}) {
            PendingIntent intent = signal(c,action,old);
            try {
                if (ArrivalMonitor.FIX.equals(action)) gps.removeUpdates(intent);
                else gps.removeProximityAlert(intent);
            } catch (SecurityException | IllegalArgumentException ignored) { }
            intent.cancel();
        }
        p.edit().remove(REGISTERED).apply();
    }

    static void register(Context c, ArrivalMonitor monitor) {
        String generation = monitor.generation();
        SharedPreferences p = monitor.profiles.prefs;
        if (generation.equals(installedGeneration)) return;
        if (!generation.equals(p.getString(REGISTERED,""))) unregister(c);
        p.edit().putString(REGISTERED,generation).apply();
        HomeZone zone = HomeZone.read(p);
        LocationManager gps = c.getSystemService(LocationManager.class);
        int radius = zone.radiusKm * 1000;
        gps.requestLocationUpdates(LocationManager.GPS_PROVIDER,5000,50,signal(c,ArrivalMonitor.FIX,generation));
        gps.addProximityAlert(zone.latitude,zone.longitude,radius,-1,signal(c,ArrivalMonitor.OUTER,generation));
        gps.addProximityAlert(zone.latitude,zone.longitude,radius-ArrivalRule.APPROACH,-1,signal(c,ArrivalMonitor.INNER,generation));
        installedGeneration = generation;
        NotificationManager notices = c.getSystemService(NotificationManager.class);
        if (!p.contains(ArrivalMonitor.INSIDE) || p.getBoolean(ArrivalMonitor.INSIDE,false)) notices.cancel(ArrivalMonitor.WATCH_ID);
        else notices.notify(ArrivalMonitor.WATCH_ID,monitor.watch(false));
    }

    @Override public void onReceive(Context context, Intent intent) {
        ArrivalMonitor monitor = new ArrivalMonitor(context);
        String generation = monitor.generation(), expected = monitor.profiles.revision();
        if (!monitor.active(generation)) return;
        String action = intent.getAction(), name = PresenceProfiles.HOME;
        if (ArrivalMonitor.UNDO.equals(action)) {
            if (!expected.equals(intent.getStringExtra("revision"))) return;
            name = PresenceProfiles.AWAY;
        } else {
            if (!ArrivalMonitor.background(context) || intent.getData() == null
                    || !("zone/"+generation).equals(intent.getData().getSchemeSpecificPart())) return;
            boolean innerEntry = false;
            Location fix = intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED);
            if (ArrivalMonitor.OUTER.equals(action) || ArrivalMonitor.INNER.equals(action)) {
                if (!intent.hasExtra(LocationManager.KEY_PROXIMITY_ENTERING)) return;
                boolean entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING,false);
                if (ArrivalMonitor.OUTER.equals(action)) monitor.crossing(entering);
                else innerEntry = entering;
                LocationManager gps = context.getSystemService(LocationManager.class);
                try {
                    fix = gps.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                    if (Build.VERSION.SDK_INT >= 31 && gps.hasProvider(LocationManager.FUSED_PROVIDER)) {
                        Location fused = gps.getLastKnownLocation(LocationManager.FUSED_PROVIDER);
                        if (fused != null && fused.hasAccuracy() && fused.getAccuracy() <= 100
                                && (fix == null || fused.getElapsedRealtimeNanos() > fix.getElapsedRealtimeNanos())) fix = fused;
                    }
                } catch (SecurityException ignored) { return; }
            }
            boolean qualified = fix != null && monitor.observe(fix,true);
            if (!qualified && !(innerEntry && monitor.innerEntry())) return;
        }
        PendingResult result = goAsync();
        String profile = name;
        io.execute(()->{
            try { monitor.change(profile,expected,generation); }
            finally { result.finish(); }
        });
    }
}
