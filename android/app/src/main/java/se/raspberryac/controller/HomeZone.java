package se.raspberryac.controller;

import android.content.SharedPreferences;

final class HomeZone {
    static final String LAT = "home_latitude", LON = "home_longitude", RADIUS = "home_radius_km";
    static final int DEFAULT_RADIUS = 20;
    final double latitude, longitude;
    final int radiusKm;

    HomeZone(double latitude, double longitude, int radiusKm) {
        this.latitude = latitude;
        this.longitude = longitude;
        this.radiusKm = radiusKm;
    }

    static HomeZone read(SharedPreferences prefs) {
        return new HomeZone(Double.longBitsToDouble(prefs.getLong(LAT, Double.doubleToLongBits(Double.NaN))),
            Double.longBitsToDouble(prefs.getLong(LON, Double.doubleToLongBits(Double.NaN))),
            prefs.getInt(RADIUS, DEFAULT_RADIUS));
    }

    boolean configured() {
        return Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180 && radiusKm >= 6 && radiusKm <= 100;
    }

    boolean same(HomeZone other) {
        return Double.compare(latitude, other.latitude) == 0 && Double.compare(longitude, other.longitude) == 0
            && radiusKm == other.radiusKm;
    }

    void save(SharedPreferences.Editor edit) {
        edit.putLong(LAT, Double.doubleToLongBits(latitude)).putLong(LON, Double.doubleToLongBits(longitude))
            .putInt(RADIUS, radiusKm);
    }
}
