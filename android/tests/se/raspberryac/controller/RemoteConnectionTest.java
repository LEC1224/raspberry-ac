package se.raspberryac.controller;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Bundle;
import org.json.JSONObject;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Exercise real Android session/HTTP logic with an isolated fake connector. No IR. */
public final class RemoteConnectionTest extends Instrumentation {
    private AcClient client;
    private int checks;
    private final List<FakeConnection> requests = new CopyOnWriteArrayList<>();
    private volatile String identity = "remote-test-pi";
    private volatile String bootstrapIdentity = "remote-test-pi";
    private volatile int status = 200;
    private volatile boolean connected;
    private Network active;

    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private void check(boolean value, String label) {
        if (!value) throw new AssertionError(label); checks++;
    }
    private Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(target);
    }
    private void set(String name, Object value) {
        try { Field f = AcClient.class.getDeclaredField(name); f.setAccessible(true); f.set(client, value); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = AcClient.class.getDeclaredMethod(name, types); m.setAccessible(true);
        try { return m.invoke(client, args); }
        catch (InvocationTargetException e) { throw (Exception)e.getCause(); }
    }
    private void mainCall(String name) {
        runOnMainSync(() -> { try { call(name, new Class<?>[0]); } catch (Exception e) { throw new RuntimeException(e); } });
    }
    private void ready() {
        runOnMainSync(() -> {
            client.stop();
            set("running", true); set("deviceNetwork", active); set("wifi", null);
            set("nextStats", Long.MAX_VALUE); connected = false;
        });
    }
    private void await(Callable<Boolean> condition, String label) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 6000;
        while (!condition.call() && android.os.SystemClock.elapsedRealtime() < until) {
            android.os.SystemClock.sleep(25); waitForIdleSync();
        }
        check(condition.call(), label);
    }
    private void probe() throws Exception {
        int session = (Integer)field(client, "generation");
        runOnMainSync(() -> {
            try { call("probe", new Class<?>[]{String.class, int.class}, "https://ac.example.com", session); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }
    private FakeConnection last(String path) {
        FakeConnection result = null;
        for (FakeConnection request : requests) if (request.getURL().getPath().equals(path)) result = request;
        return result;
    }
    private final class FakeConnection extends HttpURLConnection {
        final Network network;
        final Map<String,String> headers = new HashMap<>();
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        final String answer;
        final int code;
        FakeConnection(Network network, URL url) {
            super(url); this.network = network; code = status;
            if (url.getPath().equals("/v1/info")) answer = "{\"product\":\"raspberry-ac\",\"api_version\":1,\"instance_id\":\"" + identity + "\"}";
            else if (url.getPath().equals("/v1/remote")) answer = "{\"url\":\"https://loaded.example.com\",\"client_id\":\"loaded-client\",\"client_secret\":\"loaded-secret\",\"instance_id\":\"" + bootstrapIdentity + "\"}";
            else if (url.getPath().startsWith("/v1/energy")) answer = "{\"config\":{},\"status\":{}}";
            else answer = "{\"sent\":true,\"state\":{\"mode\":\"heat\",\"temp\":24},\"energy\":{\"config\":{}}}";
        }
        public void connect() { }
        public void disconnect() { }
        public boolean usingProxy() { return false; }
        public void setRequestProperty(String key, String value) { headers.put(key, value); }
        public int getResponseCode() { return code; }
        public int getContentLength() { return answer.length(); }
        public InputStream getInputStream() { return new ByteArrayInputStream(answer.getBytes(StandardCharsets.UTF_8)); }
        public InputStream getErrorStream() { return getInputStream(); }
        public OutputStream getOutputStream() { return sent; }
    }
    @Override public void onStart() {
        Bundle result = new Bundle(); int outcome = Activity.RESULT_CANCELED;
        SharedPreferences prefs = getTargetContext().getSharedPreferences("controller", 0);
        Map<String,?> previous = prefs.getAll();
        try {
            Activity activity = startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(() -> {
                try { ((AcClient)field(activity, "client")).stop(); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            active = ((ConnectivityManager)getTargetContext().getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetwork();
            check(active != null, "Emulator has a default route");
            prefs.edit().clear().putString("token", "fixture-pairing-token").putString("instance", "remote-test-pi").commit();
            AcClient.Listener listener = new AcClient.Listener() {
                public void connection(String message, boolean value, boolean pair, boolean busy) { connected = value; }
                public void state(JSONObject value) { }
                public void energy(JSONObject value) { }
                public void stats(JSONObject value) { }
                public void statsSync(boolean live, String message) { }
                public void statsSaved() { }
                public void backup(JSONObject value) { }
                public void error(String value) { }
            };
            runOnMainSync(() -> client = new AcClient(getTargetContext(), listener, (network, url) -> {
                FakeConnection request = new FakeConnection(network, url); requests.add(request); return request;
            }));
            runOnMainSync(() -> client.saveRemote("https://ac.example.com", "fixture-client", "fixture-secret"));
            ready(); probe(); await(() -> connected, "Remote probe and state poll work without Wi-Fi");
            FakeConnection info = last("/v1/info"), state = last("/v1/state");
            check(info != null && state != null, "Identity is probed before authenticated state");
            check(info.network == null && state.network == null, "Remote requests use system routing");
            check(!info.headers.containsKey("Authorization"), "Pi token excluded from identity probe");
            check("fixture-pairing-token".equals(state.headers.get("Authorization").substring(7)), "Verified state uses existing pairing");
            check("fixture-client".equals(info.headers.get("CF-Access-Client-Id")), "Access credentials protect the identity read");
            check("fixture-secret".equals(state.headers.get("CF-Access-Client-Secret")), "Access credentials accompany paired request");
            check(!info.getInstanceFollowRedirects() && !state.getInstanceFollowRedirects(), "Redirect following is disabled");
            check(!client.connectionDetails().contains("fixture-secret"), "Diagnostics exclude credentials");

            // These writes only reach the fake connector, never the Pi.
            runOnMainSync(() -> client.pauseEnergy(true));
            await(() -> last("/v1/energy/pause") != null && !(Boolean)field(client, "busy"), "Configuration works on cellular route");
            runOnMainSync(() -> client.send("fix", null));
            await(() -> last("/v1/commands") != null && !(Boolean)field(client, "busy"), "Control works on cellular route");
            check(new JSONObject(last("/v1/commands").sent.toString("UTF-8")).has("request_id"), "Remote controls retain UUIDs");

            PresenceProfiles profiles = new PresenceProfiles(getTargetContext());
            prefs.edit().putBoolean(PresenceProfiles.TRACK,true).commit();
            JSONObject home = client.travelProfile(PresenceProfiles.HOME,"",identity,()->true);
            JSONObject settings = new JSONObject(last("/v1/commands").sent.toString("UTF-8")).getJSONObject("settings");
            check(settings.getInt("temp")==24 && settings.getString("eco").equals("off")
                && settings.getString("fan").equals("4"), "One normal home packet");
            String undo = home.getString("profile_revision");
            client.travelProfile(PresenceProfiles.AWAY,undo,identity,()->true);
            settings = new JSONObject(last("/v1/commands").sent.toString("UTF-8")).getJSONObject("settings");
            check(settings.getInt("temp")==19 && settings.getString("eco").equals("on")
                && settings.getString("fan").equals("2"), "Notification undo sends away settings");
            int afterUndo = requests.size();
            try { client.travelProfile(PresenceProfiles.AWAY,undo,identity,()->true); throw new AssertionError("Replayed undo"); }
            catch (IllegalStateException expectedError) { check(afterUndo==requests.size(),"Stale undo sends nothing"); }
            identity = "different-pi";
            try { client.travelProfile(PresenceProfiles.HOME,profiles.revision(),"remote-test-pi",()->true); throw new AssertionError("Wrong identity"); }
            catch (IllegalStateException expectedError) { check(afterUndo+1==requests.size(),"Wrong Pi receives only identity probe"); }
            identity = "remote-test-pi";
            check(PresenceProfiles.AWAY.equals(prefs.getString(PresenceProfiles.SELECTED,"")),"Failure retains previous profile");
            ArrivalRule rule = new ArrivalRule();
            check(!rule.observe(20000,21000,5,25,1000), "Outside arms the next visit");
            check(!rule.observe(20000,20000,5,25,41000), "Crossed the outer border");
            check(!rule.observe(20000,19000,5,25,81000), "First kilometre inside");
            for (int i=1;i<=3;i++)
                check(!rule.observe(20000,19000-i*1000,5,25,81000+i*40000), "Approach still short of 5 km");
            check(rule.observe(20000,15000,5,25,241000), "Five kilometres inward qualifies");
            check(!rule.observe(20000,14000,5,25,281000), "Same visit cannot fire twice");

            ArrivalRule insideOnly = new ArrivalRule();
            insideOnly.observe(10000,9500,5,30,1000);
            check(!insideOnly.observe(10000,4000,5,30,185000), "Starting inside never arms arrival");
            ArrivalRule turn = new ArrivalRule();
            turn.observe(10000,10100,5,30,1000);
            turn.observe(10000,7000,5,30,110000);
            turn.observe(10000,8500,5,30,165000);
            check(!turn.observe(10000,5001,5,30,285000), "Inward kilometres cannot be counted twice");
            check(turn.observe(10000,5000,5,30,286000), "Exactly five net kilometres qualifies");
            turn.observe(10000,10200,5,30,490000);
            check(!turn.observe(10000,4800,5,60/3.6,690000), "At the speed threshold earns no credit");
            check(!turn.observe(10000,4600,5,30,695000), "A short fast leg cannot count earlier slow travel");
            ArrivalRule jump = new ArrivalRule();
            jump.observe(20000,21000,5,28,1000);
            check(!jump.observe(20000,14000,5,28,2000), "Impossible location jump discarded");
            check(!jump.observe(20000,12000,5,28,1000), "Out of order GPS discarded");
            jump.observe(20000,20500,5,28,201000);
            check(!jump.observe(20000,14500,5,28,2201000), "An old outside observation cannot arm a late drive");
            check(!ArrivalRule.drivingBetweenRings(0) && !ArrivalRule.drivingBetweenRings(300000)
                && ArrivalRule.drivingBetweenRings(200000), "Only plausible highway transit between the two rings qualifies");

            final int count = requests.size(); status = 302;
            mainCall("poll"); await(() -> requests.size() > count && !(Boolean)field(client, "polling"), "Redirect rejected");
            check("fixture-pairing-token".equals(prefs.getString("token", "")), "Redirect preserves pairing");
            check(requests.size() == count + 1, "Redirect triggers no second request");
            status = 200; ready(); probe(); await(() -> connected, "Reconnect re-verifies identity");
            status = 401; final int rejectedAt = requests.size();
            mainCall("poll"); await(() -> requests.size() > rejectedAt && !(Boolean)field(client, "polling"), "Access denial processed");
            check("fixture-pairing-token".equals(prefs.getString("token", "")), "Access 401 preserves Pi pairing");
            check(!(Boolean)field(client, "connected"), "Access denial disables controls");

            status = 200; identity = "another-pi"; requests.clear(); ready(); probe();
            await(() -> !requests.isEmpty() && !(Boolean)field(client, "probing"), "Wrong Pi response processed");
            check(requests.size() == 1 && last("/v1/state") == null, "Wrong identity never receives a Pi token");
            check(!(Boolean)field(client, "connected"), "Wrong Pi cannot connect");

            // A local request must never inherit Cloudflare credentials.
            call("request", new Class<?>[]{Network.class,String.class,String.class,JSONObject.class,String.class},
                 null, "http://192.168.1.2:8765", "/v1/info", null, "");
            check(!requests.get(requests.size()-1).headers.containsKey("CF-Access-Client-Secret"), "LAN never receives Access secret");

            // Loading credentials requires a connected LAN session and matching Pi.
            ready(); bootstrapIdentity = "another-pi";
            runOnMainSync(() -> {
                set("connected", true); set("endpoint", "http://192.168.1.2:8765");
                client.loadRemoteFromPi();
            });
            await(() -> last("/v1/remote") != null && !(Boolean)field(client, "busy"), "Bootstrap identity checked");
            check(client.remoteSettings().base.equals("https://ac.example.com"), "Wrong bootstrap identity cannot replace settings");
            bootstrapIdentity = "remote-test-pi";
            runOnMainSync(() -> client.loadRemoteFromPi());
            await(() -> client.remoteSettings().base.equals("https://loaded.example.com"), "Paired LAN bootstrap saves remote settings");
            FakeConnection bootstrap = last("/v1/remote");
            check(bootstrap.headers.containsKey("Authorization") && !bootstrap.headers.containsKey("CF-Access-Client-Secret"), "Bootstrap authenticates locally without sending Access credentials");
            check(client.remoteSettings().clientSecret.equals("loaded-secret"), "Bootstrap credentials stored privately");
            ready(); runOnMainSync(() -> { set("connected", true); set("endpoint", "https://loaded.example.com"); });
            int beforeRemoteBootstrap = requests.size();
            runOnMainSync(() -> client.loadRemoteFromPi());
            check(requests.size() == beforeRemoteBootstrap, "Bootstrap refused on remote session");
            runOnMainSync(() -> client.saveRemote("https://ac.example.com", "fixture-client", "fixture-secret"));

            identity = "remote-test-pi"; ready(); probe(); await(() -> connected, "Ready to test queued cancellation");
            ExecutorService io = (ExecutorService)field(client, "io");
            CountDownLatch holding = new CountDownLatch(1), release = new CountDownLatch(1);
            io.execute(() -> { holding.countDown(); try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
            holding.await(2, TimeUnit.SECONDS);
            int beforeQueue = requests.size();
            runOnMainSync(() -> { client.send("off", null); client.stop(); }); release.countDown();
            io.submit(() -> {}).get(5, TimeUnit.SECONDS);
            check(requests.size() == beforeQueue, "Queued control is cancelled on network session end");

            // Display the actual form for visual QA, with only fixture credentials.
            runOnMainSync(() -> {
                try { ((AcClient)field(activity, "client")).stop(); }
                catch (Exception e) { throw new RuntimeException(e); }
                RemoteDialog.show(activity, client);
            });
            waitForIdleSync();
            android.os.SystemClock.sleep(500);
            android.graphics.Bitmap screen = getUiAutomation().takeScreenshot();
            try (FileOutputStream out = new FileOutputStream(new File(getTargetContext().getExternalFilesDir(null), "remote-dialog-qa.png"))) {
                screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            }
            screen.recycle();
            check(prefs.getString("remote_url", "").equals("https://ac.example.com"), "Opening settings preserves configuration");
            result.putString("stream", checks + " remote connection regression checks passed\n"); outcome = Activity.RESULT_OK;
        } catch (Throwable error) { result.putString("stream", "FAILED: " + error.toString() + "\n"); }
        finally {
            if (client != null) runOnMainSync(() -> client.close());
            SharedPreferences.Editor edit = prefs.edit().clear();
            for (Map.Entry<String,?> entry : previous.entrySet()) {
                Object v = entry.getValue();
                if (v instanceof String) edit.putString(entry.getKey(), (String)v);
                else if (v instanceof Boolean) edit.putBoolean(entry.getKey(), (Boolean)v);
                else if (v instanceof Integer) edit.putInt(entry.getKey(), (Integer)v);
                else if (v instanceof Long) edit.putLong(entry.getKey(), (Long)v);
            }
            edit.commit();
        }
        finish(outcome, result);
    }
}
