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
import java.util.HashSet;

final class HomeZoneEditor {
    private final SettingsForm form;
    private final EditText lat, lon;
    private final SeekBar slider;
    private final TextView distance, status;
    private final HomeZoneView preview;
    private final LocationManager gps;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Button current;
    private static final String USE_CURRENT = "Använd min nuvarande plats";
    private final HashSet<String> listening = new HashSet<>();
    private Lookup lookup;
    private long deadline;
    private final Runnable countdown = new Runnable() {
        public void run() {
            if (lookup == null) return;
            long left = deadline - SystemClock.elapsedRealtime();
            if (left <= 0) {
                if (!lookup.offerArea()) finished("Ingen aktuell position hittades. Välj hemplats på kartan eller försök igen.");
                return;
            }
            status.setText("Söker efter din plats… " + ((left + 999)/1000) + " s");
            handler.postDelayed(this,Math.min(left,1000));
        }
    };
    final Switch enabled;

    HomeZoneEditor(SettingsForm form, PresenceProfiles profiles) {
        this.form = form;
        gps = form.host.getSystemService(LocationManager.class);
        LinearLayout group = form.flatSection("Hemzon",null);
        HomeZone zone = HomeZone.read(profiles.prefs);
        enabled = form.toggle(group,"Växla automatiskt till Hemma",zone.configured() && profiles.prefs.getBoolean(PresenceProfiles.TRACK,false));
        preview = new HomeZoneView(form.host,(a,b) -> select(a,b,"Hemplats vald på kartan."));
        preview.setOnTouchListener((v,event) -> {
            if (lookup != null && event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) finished("Sökningen avbröts.");
            return false;
        });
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
        current = new Button(form.host); current.setText(USE_CURRENT); current.setAllCaps(false);
        group.addView(current); current.setOnClickListener(v -> {
            if (lookup == null) locate(); else finished("Sökningen avbröts.");
        });
        status = form.text("",13,Ui.MUTED,false); status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        group.addView(status);
        lat = form.number(group,"Hemmets latitud",zone.latitude,"°");
        lon = form.number(group,"Hemmets longitud",zone.longitude,"°");
        TextWatcher recenter = new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) { }
            public void onTextChanged(CharSequence s,int start,int before,int count) { finished(""); redraw(); }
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
        if (form.host.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            form.host.requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},42);
            return;
        }
        stopLookup();
        Lookup request = new Lookup();
        lookup = request;
        Location best = null;
        for (String provider : gps.getAllProviders()) {
            if (!provider.equals(LocationManager.GPS_PROVIDER) && !provider.equals(LocationManager.NETWORK_PROVIDER)
                    && !provider.equals(LocationManager.FUSED_PROVIDER)) continue;
            try {
                if (!gps.isProviderEnabled(provider)) continue;
                Location last = gps.getLastKnownLocation(provider);
                if (recent(last) && (best == null || last.getAccuracy() < best.getAccuracy())) best = last;
                gps.requestLocationUpdates(provider,1000,0,request,Looper.getMainLooper());
                listening.add(provider);
            } catch (IllegalArgumentException | SecurityException ignored) {
                // Approximate permission and device capabilities vary by provider.
            }
        }
        if (best != null) request.onLocationChanged(best);
        if (lookup != request) return;
        if (listening.isEmpty()) { finished("Platstjänsten är inte tillgänglig. Välj hemplats på kartan eller slå på plats i telefonen."); return; }
        deadline = SystemClock.elapsedRealtime()+15_000;
        current.setText("Avbryt sökning");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        countdown.run();
    }

    private boolean recent(Location fix) {
        if (fix == null || !fix.hasAccuracy() || !(fix.getAccuracy() >= 0 && fix.getAccuracy() <= 20000)
                || !(Math.abs(fix.getLatitude()) <= 90 && Math.abs(fix.getLongitude()) <= 180)) return false;
        long age = SystemClock.elapsedRealtime() - fix.getElapsedRealtimeNanos()/1_000_000;
        return age >= 0 && age <= 60_000;
    }

    private final class Lookup implements LocationListener {
        private Location area;
        boolean offerArea() {
            if (!recent(area)) return false;
            preview.browseNear(area.getLatitude(),area.getLongitude(),area.getAccuracy());
            finished("Ungefärligt område · ±"+Math.round(area.getAccuracy())+" m. Välj hemplats på kartan.");
            return true;
        }
        public void onLocationChanged(Location fix) {
            if (lookup != this || !recent(fix)) return;
            if (fix.getAccuracy() > 1000) {
                if (!recent(area) || fix.getAccuracy() < area.getAccuracy()) area=fix;
                if (form.host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) offerArea();
                return;
            }
            String label = fix.getAccuracy() > 100 ? "Ungefärlig position" : "Position hämtad";
            select(fix.getLatitude(),fix.getLongitude(),label+" · ±"+Math.round(fix.getAccuracy())+" m");
        }
        public void onProviderDisabled(String provider) {
            if (lookup != this) return;
            listening.remove(provider);
            if (listening.isEmpty()) finished("Platstjänsten är avstängd. Välj hemplats på kartan.");
        }
        public void onProviderEnabled(String provider) {
            if (lookup == this) listening.add(provider);
        }
        public void onStatusChanged(String provider,int status,Bundle extras) { }
    }

    private void select(double latitude,double longitude,String message) {
        stopLookup();
        lat.setText(String.format(Locale.ROOT,"%.6f",latitude));
        lon.setText(String.format(Locale.ROOT,"%.6f",longitude));
        preview.showSelection();
        finished(message);
    }

    void finished(String message) {
        stopLookup();
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(message);
    }
    void dismiss() { stopLookup(); preview.dispose(); }
    private void stopLookup() {
        handler.removeCallbacks(countdown);
        if (lookup != null) {
            Lookup previous = lookup;
            lookup = null;
            listening.clear();
            try { gps.removeUpdates(previous); } catch (SecurityException ignored) { }
            current.setText(USE_CURRENT);
        }
    }
}
