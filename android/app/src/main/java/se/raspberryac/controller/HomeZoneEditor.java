package se.raspberryac.controller;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.location.*;
import android.os.*;
import android.view.View;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.*;
import java.util.Locale;

final class HomeZoneEditor implements LocationListener {
    private final SettingsForm form;
    private final EditText lat, lon;
    private final SeekBar slider;
    private final TextView distance, status;
    private final HomeZoneView preview;
    private final LocationManager gps;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean locating;
    private final Runnable timeout = () -> finished("Ingen aktuell GPS-position. Försök igen eller ange koordinater.");
    final Switch enabled;

    HomeZoneEditor(SettingsForm form, PresenceProfiles profiles) {
        this.form = form;
        gps = form.host.getSystemService(LocationManager.class);
        LinearLayout group = form.flatSection("Hemzon",null);
        HomeZone zone = HomeZone.read(profiles.prefs);
        enabled = form.toggle(group,"Växla automatiskt till Hemma",zone.configured() && profiles.prefs.getBoolean(PresenceProfiles.TRACK,false));
        preview = new HomeZoneView(form.host);
        group.addView(preview,new LinearLayout.LayoutParams(-1,form.dp(208)));
        distance = form.text("",16,Ui.INK,true);
        distance.setPadding(0,form.dp(10),0,0); group.addView(distance);
        slider = new SeekBar(form.host); slider.setMax(94); slider.setProgress(zone.radiusKm-6);
        slider.setMinimumHeight(form.dp(48)); slider.setContentDescription("Hemzonens radie");
        group.addView(slider);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s,int progress,boolean user) { redraw(); }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        form.hint(group,"Efter att du passerat gränsen aktiveras Hemma när du kört 5 km närmare hemmet i över 60 km/h.");
        Button current = new Button(form.host); current.setText("Använd min nuvarande plats"); current.setAllCaps(false);
        group.addView(current); current.setOnClickListener(v -> locate());
        status = form.text("",13,Ui.MUTED,false); status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        group.addView(status);
        lat = form.number(group,"Hemmets latitud",zone.latitude,"°");
        lon = form.number(group,"Hemmets longitud",zone.longitude,"°");
        TextWatcher recenter = new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) { }
            public void onTextChanged(CharSequence s,int start,int before,int count) { redraw(); }
            public void afterTextChanged(Editable s) { }
        };
        lat.addTextChangedListener(recenter); lon.addTextChangedListener(recenter);
        redraw();
        if (Build.VERSION.SDK_INT >= 29) {
            form.hint(group,"Välj Tillåt alltid under Plats för att dölja bevakningsaviseringen inom hemzonen. Med Tillåt endast när appen används visar Android en tjänsteavisering även där.");
            Button permissions = new Button(form.host); permissions.setAllCaps(false); permissions.setText("Ändra platsåtkomst");
            group.addView(permissions);
            permissions.setOnClickListener(v -> ((MainActivity)form.host).backgroundSettings());
        }
    }

    private void redraw() {
        int radius = 6+slider.getProgress();
        distance.setText("Radie "+radius+" km  ·  Hemma tidigast vid "+(radius-5)+" km");
        preview.update(new HomeZone(coordinate(lat),coordinate(lon),radius));
    }

    private double coordinate(EditText field) {
        try { return Double.parseDouble(field.getText().toString().trim().replace(',','.')); }
        catch (NumberFormatException error) { return Double.NaN; }
    }

    boolean save(SharedPreferences prefs, SharedPreferences.Editor edit) {
        HomeZone zone = new HomeZone(coordinate(lat),coordinate(lon),6+slider.getProgress());
        boolean blank = lat.length() == 0 && lon.length() == 0;
        if ((enabled.isChecked() || !blank) && !zone.configured()) {
            boolean badLat = !(Math.abs(zone.latitude) <= 90);
            EditText field = badLat ? lat : lon;
            form.reveal(field); field.setError(badLat ? "Ange latitud mellan −90 och 90°." : "Ange longitud mellan −180 och 180°.");
            return false;
        }
        if (!zone.same(HomeZone.read(prefs)) || !prefs.contains(ArrivalMonitor.GENERATION)) {
            ArrivalMonitor.clearVisit(edit);
            edit.putString(ArrivalMonitor.GENERATION,java.util.UUID.randomUUID().toString());
            zone.save(edit);
        }
        return true;
    }

    void locate() {
        if (form.host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            form.host.requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},42);
            return;
        }
        try {
            Location last = gps.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (usable(last)) { onLocationChanged(last); return; }
            if (!gps.isProviderEnabled(LocationManager.GPS_PROVIDER)) { finished("Slå på plats i telefonen eller ange koordinater."); return; }
            close(); locating = true; status.setText("Hämtar GPS-position…");
            gps.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000,0,this);
            handler.postDelayed(timeout,30_000);
        } catch (IllegalArgumentException | SecurityException error) { finished("GPS är inte tillgänglig. Ange koordinater."); }
    }

    private boolean usable(Location fix) {
        if (fix == null || !fix.hasAccuracy() || fix.getAccuracy() > 100) return false;
        long age = SystemClock.elapsedRealtime() - fix.getElapsedRealtimeNanos()/1_000_000;
        return age >= 0 && age <= 60_000;
    }
    public void onLocationChanged(Location fix) {
        if (!usable(fix)) return;
        lat.setText(String.format(Locale.ROOT,"%.6f",fix.getLatitude()));
        lon.setText(String.format(Locale.ROOT,"%.6f",fix.getLongitude()));
        finished("Position hämtad · ±"+Math.round(fix.getAccuracy())+" m");
    }
    void finished(String message) { close(); status.setText(message); }
    void dismiss() { close(); preview.dispose(); }
    private void close() {
        handler.removeCallbacks(timeout);
        if (locating) { gps.removeUpdates(this); locating=false; }
    }
    public void onProviderDisabled(String provider) { finished("GPS är avstängd."); }
    public void onProviderEnabled(String provider) { }
    public void onStatusChanged(String provider,int status,Bundle extras) { }
}
