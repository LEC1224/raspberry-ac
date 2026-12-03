package se.raspberryac.controller;

import android.app.Service;
import android.content.Intent;
import android.location.*;
import android.os.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** While-in-use mode keeps precise location available after the screen locks. */
public final class ArrivalService extends Service implements LocationListener {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private ArrivalMonitor monitor;
    private LocationManager gps;
    private boolean listening;

    @Override public void onCreate() {
        super.onCreate();
        monitor = new ArrivalMonitor(this);
        gps = getSystemService(LocationManager.class);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(ArrivalMonitor.SERVICE_ID,monitor.serviceNotice());
        if (!monitor.active(monitor.generation()) || ArrivalMonitor.background(this)) {
            stopSelf(); return START_NOT_STICKY;
        }
        if (!listening) {
            try {
                gps.requestLocationUpdates(LocationManager.GPS_PROVIDER,5000,50,this);
                listening = true;
            } catch (SecurityException | IllegalArgumentException error) {
                monitor.profiles.prefs.edit().putBoolean(PresenceProfiles.TRACK,false).apply();
                monitor.event("Platsautomatik av","GPS är inte tillgänglig.",null);
                stopSelf(); return START_NOT_STICKY;
            }
        }
        return START_STICKY;
    }

    @Override public void onLocationChanged(Location location) {
        if (!monitor.observe(location,false)) return;
        String expected = monitor.profiles.revision(), generation = monitor.generation();
        io.execute(()->monitor.change(PresenceProfiles.HOME,expected,generation));
    }

    @Override public void onProviderDisabled(String provider) { }
    @Override public void onProviderEnabled(String provider) { }
    @Override public void onStatusChanged(String provider,int status,Bundle extras) { }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        if (listening) gps.removeUpdates(this);
        io.shutdownNow();
        super.onDestroy();
    }
}
