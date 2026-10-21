package se.raspberryac.controller;

import java.io.IOException;

/** Choose a working route using only an unauthenticated, read-only identity probe. */
final class RouteProbe {
    interface Fetch<T> { T info(boolean systemRoute) throws Exception; }
    interface Verify<T> { boolean matches(T value); }
    static final class Result<T> {
        final T value;
        final boolean systemRoute;
        Result(T value, boolean systemRoute) { this.value = value; this.systemRoute = systemRoute; }
    }

    static <T> Result<T> discover(boolean preferSystem, Fetch<T> fetch, Verify<T> verify) throws Exception {
        T value;
        try {
            value = fetch.info(preferSystem);
        } catch (IOException | SecurityException first) {
            // Only transport failures permit another read-only attempt. A received
            // response with the wrong Pi identity must never lead to token use.
            try { value = fetch.info(!preferSystem); }
            catch (Exception second) { second.addSuppressed(first); throw second; }
            return verify.matches(value) ? new Result<>(value, !preferSystem) : null;
        }
        return verify.matches(value) ? new Result<>(value, preferSystem) : null;
    }
}
