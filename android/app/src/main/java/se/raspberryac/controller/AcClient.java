package se.raspberryac.controller;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Foreground-only discovery and state polling; control requests are never replayed. */
final class AcClient {
    interface Listener {
        void connection(String message, boolean connected, boolean canPair, boolean busy);
        void state(JSONObject state);
        void energy(JSONObject energy);
        void error(String message);
    }

    private static final String TYPE = "_raspberry-ac._tcp.";
    private final ConnectivityManager connectivity;
    private final NsdManager nsd;
    private final WifiManager wifiManager;
    private final SharedPreferences preferences;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    // DNS never occupies the executor used for connecting, pairing or controls.
    private final ExecutorService dnsIo = Executors.newSingleThreadExecutor();
    private final Queue<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private final Set<String> probeQueue = new LinkedHashSet<>();
    private ConnectivityManager.NetworkCallback networkCallback;
    private ConnectivityManager.NetworkCallback defaultCallback;
    private NsdManager.DiscoveryListener discovery;
    private NsdManager.ResolveListener resolver;
    private WifiManager.MulticastLock multicast;
    private Network wifi;
    private Network deviceNetwork;
    private String endpoint = "", instance = "";
    private volatile boolean running;
    private boolean resolving, lookingUp, probing, polling, busy, connected;
    private boolean systemRoute;
    private volatile int generation, pairingGeneration;
    private long nextFallback, nextDiscovery, findingSince;
    private String nsdStatus = "Not started", dnsStatus = "Not started", apiStatus = "Not checked";

    AcClient(Context context, Listener listener) {
        connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        wifiManager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        preferences = context.getSharedPreferences("controller", Context.MODE_PRIVATE);
        this.listener = listener;
    }

    JSONObject cachedState() {
        try { return new JSONObject(preferences.getString("last_state", "{}")); }
        catch (Exception ignored) { return new JSONObject(); }
    }

    private JSONObject cachedEnergy() {
        try { return new JSONObject(preferences.getString("last_energy", "{}")); }
        catch (Exception ignored) { return new JSONObject(); }
    }

    private String token() { return preferences.getString("token", ""); }
    private String pairedInstance() { return preferences.getString("instance", ""); }
    private boolean current(int session) { return running && session == generation; }

    void start() {
        if (running) return;
        running = true;
        listener.state(cachedState());
        listener.energy(cachedEnergy());
        listener.connection("Connect to your home Wi-Fi", false, false, false);
        deviceNetwork = connectivity.getActiveNetwork();
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                main.post(() -> {
                    if (running && networkCallback == this) selectNetwork(network);
                });
            }
            @Override public void onLost(Network network) {
                main.post(() -> {
                    if (running && networkCallback == this && network.equals(wifi)) {
                        selectNetwork(null);
                        findWifi(network);
                    }
                });
            }
        };
        defaultCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                main.post(() -> {
                    if (!running || defaultCallback != this || network.equals(deviceNetwork)) return;
                    deviceNetwork = network;
                    // A VPN/default-route change invalidates the identity probe and
                    // queued writes, even if the physical Wi-Fi handle stays the same.
                    if (wifi != null) reconnect();
                });
            }
            @Override public void onLost(Network network) {
                main.post(() -> {
                    if (!running || defaultCallback != this || !network.equals(deviceNetwork)) return;
                    deviceNetwork = null;
                    if (wifi != null) reconnect();
                });
            }
        };
        try {
            connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), networkCallback);
            connectivity.registerDefaultNetworkCallback(defaultCallback);
            findWifi();
        } catch (SecurityException error) {
            listener.connection("Allow local network access in Settings", false, false, false);
        }
        main.post(tick);
    }

    void stop() {
        running = false;
        generation++;
        main.removeCallbacks(tick);
        stopDiscovery();
        if (networkCallback != null) {
            try { connectivity.unregisterNetworkCallback(networkCallback); }
            catch (Exception ignored) { }
            networkCallback = null;
        }
        if (defaultCallback != null) {
            try { connectivity.unregisterNetworkCallback(defaultCallback); }
            catch (Exception ignored) { }
            defaultCallback = null;
        }
        deviceNetwork = null;
        wifi = null;
        endpoint = "";
        probeQueue.clear();
        connected = busy = lookingUp = probing = polling = false;
        systemRoute = false;
    }

    void close() { stop(); io.shutdownNow(); dnsIo.shutdownNow(); }

    void reconnect() {
        if (!running) return;
        Network previous = wifi;
        selectNetwork(null);
        if (previous != null) selectNetwork(previous); else findWifi();
    }

    void forget() {
        pairingGeneration++;
        preferences.edit().clear().apply();
        instance = "";
        listener.state(new JSONObject());
        listener.energy(new JSONObject());
        reconnect();
    }

    private void findWifi() {
        findWifi(null);
    }

    private void findWifi(Network excluded) {
        for (Network network : connectivity.getAllNetworks()) {
            // onLost can run before getAllNetworks drops the old handle.
            if (network.equals(excluded)) continue;
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                selectNetwork(network);
                return;
            }
        }
    }

    private void selectNetwork(Network network) {
        if (network != null && network.equals(wifi)) return;
        generation++;
        stopDiscovery();
        wifi = network;
        endpoint = "";
        instance = "";
        probeQueue.clear();
        connected = busy = polling = lookingUp = probing = false;
        systemRoute = false;
        nextFallback = nextDiscovery = 0;
        findingSince = SystemClock.elapsedRealtime();
        nsdStatus = dnsStatus = "Not started";
        apiStatus = "Not checked";
        listener.connection(network == null ? "Connect to your home Wi-Fi" : "Finding your Pi…",
                            false, false, false);
        if (network != null) startDiscovery();
    }

    private void stopDiscovery() {
        if (discovery != null) {
            try { nsd.stopServiceDiscovery(discovery); }
            catch (Exception ignored) { }
        }
        discovery = null;
        if (resolver != null && Build.VERSION.SDK_INT >= 34) {
            try { nsd.stopServiceResolution(resolver); }
            catch (Exception ignored) { }
        }
        resolver = null;
        resolving = false;
        resolveQueue.clear();
        if (multicast != null) {
            try { if (multicast.isHeld()) multicast.release(); }
            catch (Exception ignored) { }
            multicast = null;
        }
    }

    private void startDiscovery() {
        if (!running || wifi == null || discovery != null) return;
        final int session = generation;
        nsdStatus = "Searching";
        try {
            multicast = wifiManager.createMulticastLock("raspberry-ac-discovery");
            multicast.setReferenceCounted(false);
            multicast.acquire();
        } catch (Exception error) { nsdStatus = "Multicast: " + error.getClass().getSimpleName(); }
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int code) {
                main.post(() -> {
                    if (current(session) && discovery == this) {
                        nsdStatus = "Could not start (" + code + ")";
                        stopDiscovery();
                    }
                });
            }
            @Override public void onStopDiscoveryFailed(String type, int code) { }
            @Override public void onServiceLost(NsdServiceInfo info) {
                // A missed multicast announcement is not proof that the API is offline.
            }
            @Override public void onServiceFound(NsdServiceInfo info) {
                main.post(() -> {
                    if (!current(session) || discovery != this || !endpoint.isEmpty()) return;
                    String type = info.getServiceType();
                    if (type == null || !type.replaceAll("\\.$", "").equals(TYPE.substring(0, TYPE.length()-1))) return;
                    nsdStatus = "Pi advertised; resolving";
                    if (resolveQueue.size() < 8) resolveQueue.add(info);
                    resolveNext(session);
                });
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, wifi,
                                    command -> main.post(command), discovery);
            } else nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception error) { nsdStatus = error.getClass().getSimpleName(); stopDiscovery(); }
        nextDiscovery = SystemClock.elapsedRealtime() + 15000;
    }

    @SuppressWarnings("deprecation")
    private void resolveNext(int session) {
        if (resolving || resolveQueue.isEmpty() || !current(session)) return;
        resolving = true;
        NsdServiceInfo info = resolveQueue.remove();
        final NsdManager.DiscoveryListener owner = discovery;
        try {
            if (Build.VERSION.SDK_INT >= 33) info.setNetwork(wifi);
            resolver = new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo service, int code) {
                    main.post(() -> {
                        if (current(session) && owner == discovery) {
                            nsdStatus = "Resolution failed (" + code + ")";
                            resolving = false; resolver = null; resolveNext(session);
                        }
                    });
                }
                @Override public void onServiceResolved(NsdServiceInfo service) {
                    main.post(() -> {
                        if (!current(session) || owner != discovery) return;
                        resolving = false; resolver = null;
                        nsdStatus = "Pi resolved";
                        InetAddress address = service.getHost();
                        if (Build.VERSION.SDK_INT >= 34) {
                            for (InetAddress candidate : service.getHostAddresses()) {
                                if (isLocal(candidate) && service.getPort() > 0)
                                    probe("http://" + candidate.getHostAddress() + ":" + service.getPort(), session);
                            }
                        }
                        if (isLocal(address) && service.getPort() > 0)
                            probe("http://" + address.getHostAddress() + ":" + service.getPort(), session);
                        resolveNext(session);
                    });
                }
            };
            if (Build.VERSION.SDK_INT >= 33) nsd.resolveService(info, command -> main.post(command), resolver);
            else nsd.resolveService(info, resolver);
        } catch (Exception error) { nsdStatus = error.getClass().getSimpleName(); resolving = false; resolver = null; }
    }

    private static boolean isLocal(InetAddress address) {
        return LanDns.local(address);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (wifi != null && !busy) {
                if (!endpoint.isEmpty() && !token().isEmpty()) poll();
                else if (endpoint.isEmpty()) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - findingSince >= 15000) {
                        String message = vpnActive() && !apiStatus.equals("Not checked")
                            ? "Pi found · Check VPN local-network access"
                            : "Pi not found yet · Check the same home Wi-Fi";
                        listener.connection(message, false, false, false);
                    }
                    if (now >= nextDiscovery) { stopDiscovery(); startDiscovery(); }
                    if (!lookingUp && now >= nextFallback) {
                        nextFallback = now + 8000;
                        fallback(generation);
                    }
                }
            }
            main.postDelayed(this, 2000);
        }
    };

    private void fallback(int session) {
        lookingUp = true;
        dnsStatus = "Looking up your Pi";
        final Network network = wifi;
        final List<InetAddress> servers = routerDns(network);
        dnsIo.execute(() -> {
            Set<InetAddress> found = new LinkedHashSet<>();
            // Ask DHCP's local resolver directly. Private DNS cannot send this local
            // hostname to an external resolver or hold up an NSD connection attempt.
            for (InetAddress server : servers) {
                if (!current(session) || Thread.currentThread().isInterrupted()) break;
                try {
                    List<InetAddress> addresses = LanDns.lookup(server, "raspberry-ac.lan", 800, network::bindSocket);
                    found.addAll(addresses);
                    publishAddresses(addresses, session);
                    if (!found.isEmpty()) break;
                } catch (Exception ignored) { }
            }
            if (found.isEmpty() && Build.VERSION.SDK_INT >= 29) {
                for (String hostname : new String[]{"raspberry-ac.lan", "raspberry-ac.local"}) {
                    if (!current(session) || Thread.currentThread().isInterrupted()) break;
                    List<InetAddress> addresses = systemDns(network, hostname);
                    found.addAll(addresses);
                    publishAddresses(addresses, session);
                    if (!found.isEmpty()) break;
                }
            }
            final int count = found.size();
            main.post(() -> {
                if (!current(session)) return;
                lookingUp = false;
                dnsStatus = count == 0 ? "No local address returned" : "Local address found";
            });
        });
    }

    private List<InetAddress> routerDns(Network network) {
        Set<InetAddress> servers = new LinkedHashSet<>();
        LinkProperties properties = connectivity.getLinkProperties(network);
        if (properties != null) {
            for (InetAddress server : properties.getDnsServers()) if (isLocal(server)) servers.add(server);
            for (RouteInfo route : properties.getRoutes())
                if (route.isDefaultRoute() && isLocal(route.getGateway())) servers.add(route.getGateway());
        }
        return new ArrayList<>(servers).subList(0, Math.min(3, servers.size()));
    }

    private static List<InetAddress> systemDns(Network network, String hostname) {
        CountDownLatch complete = new CountDownLatch(1);
        AtomicReference<List<InetAddress>> result = new AtomicReference<>(new ArrayList<>());
        CancellationSignal cancel = new CancellationSignal();
        try {
            DnsResolver.getInstance().query(network, hostname, DnsResolver.TYPE_A, DnsResolver.FLAG_NO_RETRY,
                Runnable::run, cancel, new DnsResolver.Callback<List<InetAddress>>() {
                    @Override public void onAnswer(List<InetAddress> addresses, int code) {
                        if (code == 0) result.set(addresses);
                        complete.countDown();
                    }
                    @Override public void onError(DnsResolver.DnsException error) { complete.countDown(); }
                });
            complete.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        catch (Exception ignored) { }
        finally { cancel.cancel(); }
        List<InetAddress> local = new ArrayList<>();
        for (InetAddress address : result.get()) if (isLocal(address)) local.add(address);
        return local;
    }

    private void publishAddresses(List<InetAddress> addresses, int session) {
        for (InetAddress address : addresses) {
            if (!isLocal(address)) continue;
            String candidate = "http://" + address.getHostAddress() + ":8765";
            main.post(() -> { if (current(session)) probe(candidate, session); });
        }
    }

    private static boolean matches(JSONObject info, String expected) {
        String id = info.optString("instance_id");
        return info.optString("product").equals("raspberry-ac") && info.optInt("api_version") == 1
            && !id.isEmpty() && (expected.isEmpty() || expected.equals(id));
    }

    private void probe(String candidate, int session) {
        if (!current(session) || !endpoint.isEmpty()) return;
        if (probeQueue.size() < 12) probeQueue.add(candidate);
        probeNext(session);
    }

    private void probeNext(int session) {
        if (!current(session) || probing || !endpoint.isEmpty() || probeQueue.isEmpty()) return;
        String candidate = probeQueue.iterator().next();
        probeQueue.remove(candidate);
        probing = true;
        apiStatus = "Checking discovered Pi";
        final Network network = wifi;
        final String expected = pairedInstance();
        final boolean preferSystem = vpnActive();
        io.execute(() -> {
            if (!current(session)) return;
            RouteProbe.Result<JSONObject> selected = null;
            String status = "Different Pi or unexpected response";
            try {
                selected = RouteProbe.discover(preferSystem,
                    normal -> {
                        if (!current(session)) throw new java.util.concurrent.CancellationException();
                        return request(normal ? null : network, candidate, "/v1/info", null, "");
                    },
                    value -> matches(value, expected));
                if (selected != null) status = "Pi verified";
            } catch (Exception error) { status = probeFailure(error); }
            final RouteProbe.Result<JSONObject> result = selected;
            final String resultStatus = status;
            main.post(() -> {
                if (!current(session)) return;
                probing = false;
                apiStatus = resultStatus;
                if (result != null && endpoint.isEmpty()) accept(candidate, result.value, result.systemRoute);
                else probeNext(session);
            });
        });
    }

    private void accept(String candidate, JSONObject info, boolean normalRoute) {
        endpoint = candidate;
        instance = info.optString("instance_id");
        systemRoute = normalRoute;
        probeQueue.clear();
        stopDiscovery();
        if (token().isEmpty()) listener.connection("Pi found · Pair this phone", false, true, false);
        else poll();
    }

    private boolean vpnActive() {
        Network active = connectivity.getActiveNetwork();
        NetworkCapabilities caps = active == null ? null : connectivity.getNetworkCapabilities(active);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private static String probeFailure(Exception error) {
        String result = error.getClass().getSimpleName();
        // This is solely the public /v1/info probe, with no token, body or code.
        if (error instanceof java.net.SocketException && error.getMessage() != null) {
            String message = error.getMessage().replaceAll("[\\r\\n]+", " ");
            result += ": " + message.substring(0, Math.min(180, message.length()));
        }
        return result;
    }

    String connectionDetails() {
        StringBuilder result = new StringBuilder("Wi-Fi: ").append(wifi == null ? "Disconnected" : "Connected")
            .append("\nService discovery: ").append(nsdStatus)
            .append("\nRouter lookup: ").append(dnsStatus)
            .append("\nPi connection: ").append(apiStatus)
            .append("\nVPN active for this app: ").append(vpnActive() ? "Yes" : "No")
            .append("\nConnection route: ").append(endpoint.isEmpty() ? "Not selected"
                : systemRoute ? "Android system routing" : "Direct Wi-Fi");
        LinkProperties properties = wifi == null ? null : connectivity.getLinkProperties(wifi);
        if (properties != null) {
            if (Build.VERSION.SDK_INT >= 28) result.append("\nPrivate DNS: ").append(properties.isPrivateDnsActive() ? "On" : "Off");
            result.append("\nLocal DNS/router: ");
            for (InetAddress address : routerDns(wifi)) result.append(address.getHostAddress()).append(' ');
        }
        return result.toString();
    }

    private void rememberState(JSONObject state) {
        preferences.edit().putString("last_state", state.toString()).apply();
        listener.state(state);
    }

    private void rememberEnergy(JSONObject energy) {
        if (energy == null) return;
        String value = energy.toString();
        if (!value.equals(preferences.getString("last_energy", "")))
            preferences.edit().putString("last_energy", value).apply();
        listener.energy(energy);
    }

    private void poll() {
        if (polling || probing || busy || endpoint.isEmpty()) return;
        polling = true;
        final int session = generation;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, credential = token();
        io.execute(() -> {
            if (!current(session)) return;
            JSONObject result = null;
            Exception failure = null;
            try { result = request(network, base, "/v1/state", null, credential); }
            catch (Exception error) { failure = error; }
            final JSONObject value = result;
            final Exception error = failure;
            main.post(() -> {
                if (!current(session)) return;
                polling = false;
                if (error != null) {
                    if (error instanceof ApiFailure && ((ApiFailure) error).status == 401) {
                        preferences.edit().remove("token").apply();
                        connected = false;
                        listener.connection("Pair this phone again", false, true, busy);
                    } else disconnect();
                } else if (!busy) {
                    JSONObject state = value.optJSONObject("state");
                    if (state == null) { disconnect(); return; }
                    connected = true;
                    rememberState(state);
                    rememberEnergy(value.optJSONObject("energy"));
                    listener.connection("Connected to your Pi", true, false, false);
                }
            });
        });
    }

    private void disconnect() {
        connected = false;
        endpoint = "";
        nextFallback = nextDiscovery = 0;
        findingSince = SystemClock.elapsedRealtime();
        listener.connection("Reconnecting to your Pi…", false, false, false);
    }

    void pair(String code) {
        if (busy || endpoint.isEmpty() || wifi == null) return;
        busy = true;
        final int session = generation, pairingSession = pairingGeneration;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, expected = instance;
        listener.connection("Pairing with your Pi…", false, true, true);
        io.execute(() -> {
            if (!current(session)) return;
            Exception failure = null;
            String stage = "request";
            try {
                JSONObject body = new JSONObject().put("code", code).put("name", Build.MANUFACTURER + " " + Build.MODEL);
                JSONObject result = request(network, base, "/v1/pair", body, "");
                stage = "response";
                if (!expected.equals(result.optString("instance_id")) || result.optString("token").isEmpty())
                    throw new Exception("Unexpected pairing response");
                if (pairingSession == pairingGeneration) {
                    stage = "save";
                    preferences.edit().putString("token", result.getString("token"))
                        .putString("instance", expected).commit();
                }
            } catch (Exception error) {
                android.util.Log.w("RaspberryAC", "Pairing failed at " + stage + ": " + error.getClass().getSimpleName());
                if (error instanceof java.net.ProtocolException)
                    android.util.Log.w("RaspberryAC", "HTTP protocol error: " + error.getMessage());
                failure = error;
            }
            final Exception error = failure;
            main.post(() -> {
                if (!current(session)) return;
                busy = false;
                if (error != null) {
                    listener.connection("Pi found · Pair this phone", false, true, false);
                    listener.error(error instanceof ApiFailure ? error.getMessage() : "Couldn't pair. Check your Wi-Fi and try again.");
                } else poll();
            });
        });
    }

    void send(String command, Object value) {
        if (busy || !connected || token().isEmpty()) return;
        busy = true;
        final int session = generation;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, credential = token();
        listener.connection("Sending command…", true, false, true);
        io.execute(() -> {
            // A queued request must not transmit after leaving this Wi-Fi session.
            if (!current(session)) return;
            JSONObject result = null;
            Exception failure = null;
            try {
                JSONObject body = new JSONObject().put("command", command).put("request_id", UUID.randomUUID().toString());
                if (value != null) body.put("value", value);
                result = request(network, base, "/v1/commands", body, credential);
            } catch (Exception error) { failure = error; }
            final JSONObject response = result;
            final Exception error = failure;
            main.post(() -> {
                if (!current(session)) return;
                busy = false;
                if (error == null && response.optJSONObject("state") != null) {
                    rememberState(response.optJSONObject("state"));
                    rememberEnergy(response.optJSONObject("energy"));
                    listener.connection("Connected · Command sent", true, false, false);
                } else if (error instanceof ApiFailure) {
                    ApiFailure apiError = (ApiFailure) error;
                    if (apiError.status == 401) {
                        preferences.edit().remove("token").apply();
                        connected = false;
                        listener.connection("Pair this phone again", false, true, false);
                    } else listener.connection("Connected to your Pi", true, false, false);
                    listener.error(apiError.getMessage());
                } else {
                    disconnect();
                    listener.error("Connection lost. Check the settings before trying the command again.");
                }
            });
        });
    }

    void refreshEnergy() { energyRequest("/v1/energy", null, "Refreshing price schedule…"); }

    void saveEnergy(JSONObject config) { energyRequest("/v1/energy/config", config, "Saving price automation…"); }

    void pauseEnergy(int hours) {
        try {
            energyRequest("/v1/energy/pause", new JSONObject().put("hours", hours),
                          hours == 0 ? "Resuming price automation…" : "Pausing price automation…");
        } catch (Exception error) { listener.error("Couldn't prepare the request."); }
    }

    private void energyRequest(String path, JSONObject body, String message) {
        if (busy || !running || !connected || wifi == null || endpoint.isEmpty() || token().isEmpty()) return;
        busy = true;
        final int session = generation;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, credential = token();
        listener.connection(message, true, false, true);
        io.execute(() -> {
            // Config and pause changes expire with this Wi-Fi session, just like IR controls.
            if (!current(session)) return;
            JSONObject result = null;
            Exception failure = null;
            try { result = request(network, base, path, body, credential); }
            catch (Exception error) { failure = error; }
            final JSONObject response = result;
            final Exception error = failure;
            main.post(() -> {
                if (!current(session)) return;
                busy = false;
                if (error == null && response.optJSONObject("config") != null) {
                    rememberEnergy(response);
                    listener.connection("Connected to your Pi", true, false, false);
                } else if (error instanceof ApiFailure) {
                    ApiFailure apiError = (ApiFailure) error;
                    if (apiError.status == 401) {
                        preferences.edit().remove("token").apply();
                        connected = false;
                        listener.connection("Pair this phone again", false, true, false);
                    } else listener.connection("Connected to your Pi", true, false, false);
                    listener.error(apiError.getMessage());
                } else {
                    disconnect();
                    listener.error("Connection lost. Check the price automation settings before trying again.");
                }
            });
        });
    }

    private static final class ApiFailure extends Exception {
        final int status;
        ApiFailure(int status, String message) { super(message); this.status = status; }
    }

    private static JSONObject request(Network network, String base, String path,
                                      JSONObject body, String token) throws Exception {
        URL target = new URL(base + path);
        HttpURLConnection connection = (HttpURLConnection) (network == null
            ? target.openConnection(Proxy.NO_PROXY) : network.openConnection(target, Proxy.NO_PROXY));
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(2500);
        connection.setReadTimeout(body == null ? 3500 : 15000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        String phase = "write";
        int expectedBytes = -1, receivedBytes = 0, responseStatus = -1;
        try {
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            }
            phase = "headers";
            int status = connection.getResponseCode();
            responseStatus = status;
            expectedBytes = connection.getContentLength();
            phase = "read";
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (stream == null) throw new Exception("No response from Pi");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = stream) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 65536) throw new Exception("Response too large");
                    bytes.write(buffer, 0, count);
                    receivedBytes += count;
                }
            }
            JSONObject response = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            if (status != 200) throw new ApiFailure(status, response.optString("error", "Pi rejected the request"));
            return response;
        } catch (java.net.ProtocolException error) {
            android.util.Log.w("RaspberryAC", "HTTP failure at " + phase + "; status=" + responseStatus
                + "; expected=" + expectedBytes + "; read=" + receivedBytes);
            throw error;
        } finally { connection.disconnect(); }
    }
}
