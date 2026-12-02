package se.raspberryac.controller;

/** All time values are monotonic. No location history is retained. */
final class ArrivalRule {
    static final double LAT = 57.870, LON = 11.975;
    private long firstFix = -1;

    boolean qualifies(double distance, double speed, double bearing, long elapsed) {
        boolean north = bearing >= 315 && bearing < 360 || bearing >= 0 && bearing <= 45;
        if (!(distance <= 4000 && speed > 60.0 / 3.6 && north)) {
            firstFix = -1;
            return false;
        }
        if (firstFix < 0 || elapsed < firstFix || elapsed - firstFix > 45000) firstFix = elapsed;
        return elapsed - firstFix >= 5000;
    }
}
