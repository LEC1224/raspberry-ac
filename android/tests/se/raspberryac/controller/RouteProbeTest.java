package se.raspberryac.controller;

import java.io.IOException;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class RouteProbeTest {
    private static int checks;
    private static void expect(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] arguments) throws Exception {
        List<Boolean> attempts = new ArrayList<>();
        RouteProbe.Result<String> result = RouteProbe.discover(false, system -> {
            attempts.add(system);
            if (!system) throw new SocketException("Operation not permitted");
            return "paired-pi";
        }, value -> value.equals("paired-pi"));
        expect(result != null && result.systemRoute && attempts.equals(Arrays.asList(false, true)),
               "A blocked bound socket did not use the normal route");

        attempts.clear();
        result = RouteProbe.discover(true, system -> { attempts.add(system); return "paired-pi"; },
                                     value -> value.equals("paired-pi"));
        expect(result != null && result.systemRoute && attempts.equals(Arrays.asList(true)),
               "An active VPN did not use the normal route first");

        attempts.clear();
        result = RouteProbe.discover(true, system -> {
            attempts.add(system);
            if (system) throw new IOException("No route");
            return "paired-pi";
        }, value -> value.equals("paired-pi"));
        expect(result != null && !result.systemRoute && attempts.equals(Arrays.asList(true, false)),
               "A permitted direct LAN route was not usable");

        attempts.clear();
        result = RouteProbe.discover(false, system -> { attempts.add(system); return "other-pi"; },
                                     value -> value.equals("paired-pi"));
        expect(result == null && attempts.size() == 1, "Unexpected identity led to another route");

        attempts.clear();
        try {
            RouteProbe.discover(false, system -> { attempts.add(system); throw new Exception("HTTP rejection"); },
                                value -> true);
            throw new AssertionError("HTTP rejection accepted");
        } catch (Exception expected) {
            expect(expected.getMessage().equals("HTTP rejection") && attempts.size() == 1,
                   "A server rejection was retried as a network failure");
        }

        attempts.clear();
        try {
            RouteProbe.discover(false, system -> { attempts.add(system); throw new SocketException("Blocked"); },
                                value -> true);
            throw new AssertionError("Both failed routes accepted");
        } catch (SocketException expected) {
            expect(attempts.size() == 2 && expected.getSuppressed().length == 1,
                   "Route attempts were unbounded or lost the original failure");
        }

        attempts.clear();
        result = RouteProbe.discover(false, system -> {
            attempts.add(system);
            if (!system) throw new SecurityException("VPN restriction");
            return "paired-pi";
        }, value -> value.equals("paired-pi"));
        expect(result != null && result.systemRoute, "A bind permission failure did not allow a normal probe");
        System.out.println(checks + " Android HTTP routing regression checks passed");
    }
}
