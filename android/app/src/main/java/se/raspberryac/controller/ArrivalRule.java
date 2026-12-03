package se.raspberryac.controller;

/** Distances are radial metres. Times are elapsed realtime on the current boot. */
final class ArrivalRule {
    static final int APPROACH = 5000;
    double previous = Double.NaN, progress;
    long time = -1;
    boolean armed, consumed;

    // Two independently delivered boundary entries also establish 5 km of inward
    // driving when Android throttles background GPS. Ignore batched or stale events.
    static boolean drivingBetweenRings(long durationMs) {
        return durationMs >= 1000 * APPROACH / 65.0 && durationMs < 1000 * APPROACH / (60 / 3.6);
    }

    boolean observe(double radius, double distance, double accuracy, double speed, long elapsed) {
        if (!Double.isFinite(distance) || distance < 0 || !(accuracy >= 0 && accuracy <= 100)
                || elapsed <= time) return false;
        long interval = elapsed - time;
        double displacement = previous - distance;
        double delta = Math.min(radius, previous) - distance;
        boolean continuous = time >= 0 && interval <= 30 * 60_000
            && Math.abs(distance - previous) <= 65 * (interval / 1000.0) + accuracy + 100;
        previous = distance;
        time = elapsed;
        if (distance > radius + accuracy) {
            armed = true;
            consumed = false;
            progress = 0;
            return false;
        }
        if (!continuous) {
            armed = false;
            progress = 0;
        }
        if (!armed || consumed || distance > radius) return false;
        // Outbound travel takes back progress. Slow inward segments earn no credit.
        // Over long gaps, require measured inward displacement compatible with driving.
        if (delta < 0 || (speed > 60 / 3.6 && (interval <= 45_000 || displacement / (interval / 1000.0) > 60 / 3.6)))
            progress = Math.max(0, progress + delta);
        if (progress >= APPROACH && radius - distance >= APPROACH && speed > 60 / 3.6) {
            consumed = true;
            return true;
        }
        return false;
    }
}
