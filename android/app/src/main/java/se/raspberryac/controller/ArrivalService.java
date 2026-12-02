package se.raspberryac.controller;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.location.*;
import android.os.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** User-enabled foreground GPS monitoring. Only a profile command leaves the phone. */
public final class ArrivalService extends Service implements LocationListener {
    static final String WATCH = "presence_watch", EVENTS = "presence_events";
    private static final String UNDO = "se.raspberryac.controller.UNDO";
    private static final int WATCH_ID = 24, EVENT_ID = 25;
    private final ArrivalRule rule = new ArrivalRule();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private PresenceProfiles profiles;
    private LocationManager gps;
    private boolean listening, sending;
    private volatile boolean closed;

    static boolean allowed(Context c) {
        NotificationManager n = c.getSystemService(NotificationManager.class);
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            && n.areNotificationsEnabled() && channelEnabled(n, WATCH) && channelEnabled(n, EVENTS);
    }

    private static boolean channelEnabled(NotificationManager n, String id) {
        NotificationChannel channel = n.getNotificationChannel(id);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    @Override public void onCreate() {
        super.onCreate();
        profiles = new PresenceProfiles(this); gps = getSystemService(LocationManager.class);
        NotificationManager n = getSystemService(NotificationManager.class);
        n.createNotificationChannel(new NotificationChannel(WATCH,"Platsautomatik",NotificationManager.IMPORTANCE_LOW));
        n.createNotificationChannel(new NotificationChannel(EVENTS,"Profilbyten",NotificationManager.IMPORTANCE_DEFAULT));
    }

    private Notification.Builder note(String channel, String title, String message) {
        PendingIntent open = PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,channel).setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title).setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
            .setGroup(channel).setContentIntent(open);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!profiles.prefs.getBoolean(PresenceProfiles.TRACK,false) || !allowed(this)) {
            stopSelf(); return START_NOT_STICKY;
        }
        startForeground(WATCH_ID,note(WATCH,"Platsautomatik på","Bevakar norrgående färd genom Kungälv.").setOngoing(true).build());
        if (!listening) {
            try {
                gps.requestLocationUpdates(LocationManager.GPS_PROVIDER,5000,50,this);
                listening = true;
            } catch (SecurityException | IllegalArgumentException error) {
                profiles.prefs.edit().putBoolean(PresenceProfiles.TRACK,false).apply();
                event("Platsautomatik av","GPS är inte tillgänglig.",null);
                stopSelf(); return START_NOT_STICKY;
            }
        }
        if (intent != null && UNDO.equals(intent.getAction())) {
            String id = intent.getStringExtra("revision");
            if (id != null && id.equals(profiles.revision()) && !sending) change(PresenceProfiles.AWAY,id);
        }
        return START_STICKY;
    }

    @Override public void onLocationChanged(Location location) {
        long now = SystemClock.elapsedRealtime();
        long fix = location.getElapsedRealtimeNanos()/1000000;
        if (now < fix || now-fix > 20000 || !location.hasAccuracy() || !(location.getAccuracy() <= 100)) return;
        float[] meters = new float[1];
        Location.distanceBetween(location.getLatitude(),location.getLongitude(),ArrivalRule.LAT,ArrivalRule.LON,meters);
        if (meters[0] > 5000 && profiles.prefs.getBoolean(PresenceProfiles.VISITED,false))
            profiles.prefs.edit().remove(PresenceProfiles.VISITED).apply();
        boolean qualifies = rule.qualifies(meters[0], location.hasSpeed() ? location.getSpeed() : 0,
            location.hasBearing() ? location.getBearing() : -1, fix);
        if (!qualifies || sending || profiles.prefs.getBoolean(PresenceProfiles.VISITED,false)
                || !allowed(this) || !profiles.prefs.getBoolean(PresenceProfiles.TRACK,false)) return;
        profiles.prefs.edit().putBoolean(PresenceProfiles.VISITED,true).commit();
        if (!PresenceProfiles.HOME.equals(profiles.prefs.getString(PresenceProfiles.SELECTED,"")))
            change(PresenceProfiles.HOME,profiles.revision());
    }

    private void change(String name, String expected) {
        sending = true;
        String instance = profiles.prefs.getString("instance","");
        io.execute(() -> {
            String revision = null;
            AcClient client = new AcClient(this,null);
            try {
                revision = client.travelProfile(name,expected,instance,() -> !closed && allowed(this)).optString("profile_revision");
            } catch (Exception ignored) {
                // A failed or uncertain send must never be replayed automatically.
            } finally { client.close(); }
            final String result = revision;
            main.post(() -> {
                sending = false;
                if (closed || !profiles.prefs.getBoolean(PresenceProfiles.TRACK,false)) return;
                if (result == null && expected.equals(profiles.revision())) {
                    event("Profilbytet kunde inte bekräftas","Kontrollera fjärranslutningen och inställningarna i appen.",
                        PresenceProfiles.AWAY.equals(name) ? expected : null);
                } else if (result != null && result.equals(profiles.revision())) {
                    boolean home = PresenceProfiles.HOME.equals(name);
                    event(home ? "Växlat till Hemma" : "Återställt till Borta",
                        home ? "Norrgående färd genom Kungälv. Tryck för att återställa till Borta." : "Pi:n har skickat Borta-inställningarna.",
                        home ? result : null);
                }
            });
        });
    }

    private void event(String title, String message, String revision) {
        Notification.Builder builder = note(EVENTS,title,message).setAutoCancel(true);
        if (revision != null) {
            Intent undo = new Intent(this,ArrivalService.class).setAction(UNDO)
                .setData(android.net.Uri.parse("raspberry-ac:undo/"+revision)).putExtra("revision",revision);
            PendingIntent restore=PendingIntent.getService(this,0,undo,PendingIntent.FLAG_IMMUTABLE);
            builder.setContentIntent(restore).addAction(new Notification.Action.Builder(null,"Återställ till Borta",restore).build());
        }
        getSystemService(NotificationManager.class).notify(EVENT_ID,builder.build());
    }

    @Override public void onProviderDisabled(String provider) {
        getSystemService(NotificationManager.class).notify(WATCH_ID,note(WATCH,"Väntar på GPS","Slå på plats i telefonen för att använda Kungälvsregeln.").setOngoing(true).build());
    }
    @Override public void onProviderEnabled(String provider) {
        getSystemService(NotificationManager.class).notify(WATCH_ID,note(WATCH,"Platsautomatik på","Bevakar norrgående färd genom Kungälv.").setOngoing(true).build());
    }
    @Override public void onStatusChanged(String provider,int status,Bundle extras) { }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        closed = true;
        if (listening) gps.removeUpdates(this);
        io.shutdownNow();
        super.onDestroy();
    }
}
