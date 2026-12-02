package se.raspberryac.controller;

import java.net.URI;
import java.util.Locale;

/** Explicit remote origin. Credentials are never attached to a discovered LAN address. */
final class RemoteEndpoint {
    final String base, clientId, clientSecret;
    final boolean needsVpn;

    RemoteEndpoint(String address, String id, String secret) {
        address = address.trim(); id = id.trim(); secret = secret.trim();
        if (address.isEmpty()) {
            base = clientId = clientSecret = ""; needsVpn = false; return;
        }
        try {
            URI uri = new URI(address);
            String scheme = uri.getScheme(), host = uri.getHost();
            if (host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))
                    || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getPort() < -1)
                throw new IllegalArgumentException();
            host = host.toLowerCase(Locale.ROOT);
            boolean https = "https".equalsIgnoreCase(scheme);
            needsVpn = "http".equalsIgnoreCase(scheme) && tailscaleHost(host);
            if (!https && !needsVpn) throw new IllegalArgumentException();
            if (id.isEmpty() != secret.isEmpty() || (!id.isEmpty() && !https)
                    || !headerSafe(id) || !headerSafe(secret)) throw new IllegalArgumentException();
            base = (https ? "https" : "http") + "://" + host
                + (uri.getPort() == -1 || (https && uri.getPort() == 443) ? "" : ":" + uri.getPort());
            clientId = id; clientSecret = secret;
        } catch (Exception error) {
            throw new IllegalArgumentException("Use an HTTPS address without a path, or a private Tailscale HTTP address. Supply both Cloudflare fields or leave both empty.");
        }
    }

    private static boolean headerSafe(String value) {
        return value.length() <= 1024 && value.matches("[\\x21-\\x7e]*");
    }

    static boolean tailscaleHost(String host) {
        if (host.endsWith(".ts.net") && host.length() > 7) return true;
        if (!host.matches("100\\.[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}")) return false;
        String[] parts = host.split("\\.");
        for (String part : parts) if (part.length() > 1 && part.startsWith("0")) return false;
        return Integer.parseInt(parts[1]) >= 64 && Integer.parseInt(parts[1]) <= 127
            && Integer.parseInt(parts[2]) <= 255 && Integer.parseInt(parts[3]) <= 255;
    }

    boolean configured() { return !base.isEmpty(); }
    boolean matches(String origin) { return configured() && base.equals(origin); }
    boolean available(boolean network, boolean vpn, boolean paired) {
        return configured() && network && paired && (!needsVpn || vpn);
    }
}
