package se.raspberryac.controller;

public final class RemoteEndpointTest {
    private static int checks;
    private static void check(boolean ok) { if (!ok) throw new AssertionError("Check " + (checks + 1)); checks++; }
    private static void reject(String url, String id, String secret) {
        try { new RemoteEndpoint(url, id, secret); throw new AssertionError("Accepted unsafe settings"); }
        catch (IllegalArgumentException expected) { checks++; }
    }
    public static void main(String[] args) {
        RemoteEndpoint https = new RemoteEndpoint(" https://AC.example.com:443/ ", "client", "secret");
        check(https.base.equals("https://ac.example.com"));
        check(https.matches("https://ac.example.com"));
        check(!https.matches("https://ac.example.com.evil.test"));
        check(!https.matches("http://ac.example.com"));
        check(!https.matches("http://192.168.1.84:8765"));
        check(https.available(true, false, true));
        check(!https.available(false, false, true));
        check(!https.available(true, true, false));
        RemoteEndpoint tail = new RemoteEndpoint("http://100.64.0.1:8765", "", "");
        check(tail.needsVpn && tail.available(true, true, true));
        check(!tail.available(true, false, true));
        check(new RemoteEndpoint("http://pi.example.ts.net:8765", "", "").needsVpn);
        check(!new RemoteEndpoint("https://pi.example.ts.net", "", "").needsVpn);
        check(!new RemoteEndpoint("", "", "").configured());
        for (String url : new String[]{"http://example.com", "http://192.168.1.1:8765", "ftp://ac.example.com",
                "https://user:password@ac.example.com", "https://ac.example.com/path", "https://ac.example.com?token=a",
                "https://ac.example.com#x", "https://ac.example.com:0", "https://ac.example.com:65536",
                "http://100.63.0.1", "http://100.128.0.1", "http://100.64.256.1", "http://100.064.0.1",
                "http://example.ts.net.evil.test", "javascript:alert(1)", "https://ac.example.com\\evil"}) reject(url, "", "");
        reject("https://ac.example.com", "client", "");
        reject("https://ac.example.com", "", "secret");
        reject("https://ac.example.com", "client\r\nInjected:yes", "secret");
        reject("https://ac.example.com", "client", "secret\nInjected:yes");
        reject("http://100.64.0.1:8765", "client", "secret");
        System.out.println(checks + " remote endpoint checks passed");
    }
}
