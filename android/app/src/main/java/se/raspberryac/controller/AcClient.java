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
    interface Connector {
        HttpURLConnection open(Network network, URL target) throws Exception;
    }
    interface Exchange {
        JSONObject call(String path, JSONObject body) throws Exception;
    }
    interface Listener {
        void connection(String message, boolean connected, boolean canPair, boolean busy);
        void state(JSONObject state);
        void energy(JSONObject energy);
        void stats(JSONObject stats);
        void statsSync(boolean live, String message);
        void statsSaved();
        void backup(JSONObject backup);
        void error(String message);
    }

    private final String serviceType, hostnameBase;
    final boolean esp32;
    private final Context context;
    private final Connector connector;
    private StatsBackup statsBackup;
    private JSONObject estimateConfig;
    private boolean refreshingStats, backingUp;
    private long nextStats;
    private final ExecutorService exports = Executors.newSingleThreadExecutor();
    private final ConnectivityManager connectivity;
    private final NsdManager nsd;
    private final WifiManager wifiManager;
    private final SharedPreferences preferences;
    private final Listener listener;
    private Runnable singleUse;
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
    private volatile RemoteEndpoint remote;
    private long nextRemote;
    private String remoteStatus = "Not configured";
    private volatile boolean running;
    private boolean resolving, lookingUp, probing, polling, busy, connected;
    private boolean systemRoute;
    private volatile int generation, pairingGeneration;
    private long nextFallback, nextDiscovery, findingSince;
    private String nsdStatus = "Not started", dnsStatus = "Not started", apiStatus = "Not checked";

    AcClient(Context context, Listener listener) {
        this(context, listener, (network, target) -> (HttpURLConnection) (network == null
            ? target.openConnection(Proxy.NO_PROXY) : network.openConnection(target, Proxy.NO_PROXY)));
    }

    AcClient(Context context, Listener listener, Connector connector) {
        this.context = context.getApplicationContext();
        this.connector = connector;
        esp32 = "se.raspberryac.controller.esp32".equals(context.getPackageName());
        hostnameBase = esp32 ? "esp-ac" : "raspberry-ac";
        serviceType = "_" + hostnameBase + "._tcp.";
        connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        wifiManager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        preferences = context.getSharedPreferences("controller", Context.MODE_PRIVATE);
        try { remote = new RemoteEndpoint(preferences.getString("remote_url", ""),
            preferences.getString("remote_client_id", ""), preferences.getString("remote_client_secret", "")); }
        catch (IllegalArgumentException ignored) { remote = new RemoteEndpoint("", "", ""); }
        this.listener = listener;
    }

    boolean connectedRemotely() { return connected && remote.matches(endpoint); }

    RemoteEndpoint remoteSettings() { return remote; }

    void saveRemote(String address, String id, String secret) {
        RemoteEndpoint value = new RemoteEndpoint(address, id, secret);
        preferences.edit().putString("remote_url", value.base).putString("remote_client_id", value.clientId)
            .putString("remote_client_secret", value.clientSecret).apply();
        remote = value;
        reconnect();
    }

    private boolean remoteAvailable() {
        return remote.available(deviceNetwork != null, vpnActive(), !pairedInstance().isEmpty() && !token().isEmpty());
    }

    void loadRemoteFromPi() {
        if (!running || busy || !connected || endpoint.isEmpty() || remote.matches(endpoint) || token().isEmpty()) {
            listener.error("Connect on home Wi-Fi before loading remote settings."); return;
        }
        busy = true;
        final int session = generation;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, credential = token(), expected = pairedInstance();
        listener.connection("Loading remote settings from your controller…", true, false, true);
        io.execute(() -> {
            if (!current(session)) return;
            try {
                JSONObject value = request(network, base, "/v1/remote", null, credential);
                if (!expected.equals(value.optString("instance_id"))) throw new Exception("Unexpected controller");
                RemoteEndpoint settings = new RemoteEndpoint(value.getString("url"), value.getString("client_id"), value.getString("client_secret"));
                main.post(() -> {
                    if (!current(session)) return;
                    busy = false; saveRemote(settings.base, settings.clientId, settings.clientSecret);
                    listener.error("Remote access loaded. You can now connect using mobile data.");
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (!current(session)) return;
                    busy = false;
                    listener.connection("Connected to your controller", true, false, false);
                    listener.error(error instanceof ApiFailure ? error.getMessage() : "Couldn’t load remote settings from your controller.");
                });
            }
        });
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

    /** Bounded widget discovery. No polling, network wait, stats sync or retry of a write.
     * The owner closes this client on completion or deadline. */
    void discoverOnce(java.util.function.Consumer<Exchange> ready) {
        if (running || !esp32 || pairedInstance().isEmpty() || token().isEmpty())
            throw new IllegalStateException("Pair the ESP32 first");
        final String expected = pairedInstance(), credential = token();
        final Network initialRoute = connectivity.getActiveNetwork();
        deviceNetwork = initialRoute;
        singleUse = () -> {
            final Network local = wifi, network = systemRoute ? null : wifi;
            final String base = endpoint;
            final int session = generation;
            io.execute(() -> ready.accept((path, body) -> {
                if (!current(session) || !expected.equals(instance) || !expected.equals(pairedInstance())
                        || !credential.equals(token()) || !java.util.Objects.equals(initialRoute, connectivity.getActiveNetwork())
                        || (remote.matches(base) ? !base.equals(preferences.getString("remote_url", ""))
                            : local == null || connectivity.getNetworkCapabilities(local) == null))
                    throw new java.util.concurrent.CancellationException();
                return request(network, base, path, body, credential);
            }));
        };
        running = true;
        findWifi();
        if (wifi != null) fallback(generation);
        final int session = generation;
        if (remoteAvailable()) main.postDelayed(() -> {
            if (current(session) && endpoint.isEmpty()) probe(remote.base, session);
        }, wifi == null ? 0 : 1250);
        if (wifi == null && !remoteAvailable()) throw new IllegalStateException("Offline");
    }

    void start() {
        if (running) return;
        running = true;
        listener.state(cachedState());
        listener.energy(cachedEnergy());
        loadStatsBackup();
        listener.statsSync(false, "Connecting to refresh estimates…");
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
                    reconnect();
                });
            }
            @Override public void onLost(Network network) {
                main.post(() -> {
                    if (!running || defaultCallback != this || !network.equals(deviceNetwork)) return;
                    deviceNetwork = null;
                    reconnect();
                });
            }
        };
        try {
            connectivity.registerDefaultNetworkCallback(defaultCallback);
        } catch (SecurityException error) {
            listener.connection("Allow network access in Settings", false, false, false);
        }
        try {
            connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), networkCallback);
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
        connected = busy = lookingUp = probing = polling = refreshingStats = backingUp = false;
        nextStats = 0;
        systemRoute = false;
    }

    void close() { stop(); io.shutdownNow(); dnsIo.shutdownNow(); exports.shutdown(); }

    void reconnect() {
        if (!running) return;
        Network previous = wifi;
        selectNetwork(null);
        if (previous != null) selectNetwork(previous); else findWifi();
    }

    void forget() {
        ArrivalReceiver.unregister(context);
        context.getSystemService(android.app.NotificationManager.class).cancel(ArrivalMonitor.WATCH_ID);
        context.stopService(new android.content.Intent(context,ArrivalService.class));
        context.getSystemService(android.app.NotificationManager.class).cancel(25);
        pairingGeneration++;
        preferences.edit().clear().apply();
        if (esp32) AcWidgets.redraw(context);
        remote = new RemoteEndpoint("", "", "");
        instance = "";
        listener.state(new JSONObject());
        listener.energy(new JSONObject());
        estimateConfig = null; statsBackup = null; listener.stats(new JSONObject()); listener.backup(new JSONObject());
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
        connected = busy = polling = lookingUp = probing = refreshingStats = backingUp = false;
        nextStats = 0;
        systemRoute = false;
        nextFallback = nextDiscovery = nextRemote = 0;
        findingSince = SystemClock.elapsedRealtime();
        remoteStatus = remote.configured() ? "Waiting to connect" : "Not configured";
        nsdStatus = dnsStatus = "Not started";
        apiStatus = "Not checked";
        if (singleUse == null) listener.connection(network == null ? (remoteAvailable() ? "Connecting remotely…" : "Connect to your home Wi-Fi") : "Finding your controller…",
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
                    if (type == null || !type.replaceAll("\\.$", "").equals(serviceType.substring(0, serviceType.length()-1))) return;
                    nsdStatus = "Controller advertised; resolving";
                    if (resolveQueue.size() < 8) resolveQueue.add(info);
                    resolveNext(session);
                });
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, wifi,
                                    command -> main.post(command), discovery);
            } else nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discovery);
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
                        nsdStatus = "Controller resolved";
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
            if ((wifi != null || remoteAvailable()) && !busy) {
                if (!endpoint.isEmpty() && !token().isEmpty()) poll();
                else if (endpoint.isEmpty()) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - findingSince >= 15000) {
                        String message = remote.configured() ? "Searching · " + remoteStatus
                            : vpnActive() && !apiStatus.equals("Not checked")
                            ? "Controller found · Check VPN local-network access"
                            : "Controller not found yet · Check the same home Wi-Fi";
                        listener.connection(message, false, false, false);
                    }
                    if (wifi != null && now >= nextDiscovery) { stopDiscovery(); startDiscovery(); }
                    if (wifi != null && !lookingUp && now >= nextFallback) {
                        nextFallback = now + 8000;
                        fallback(generation);
                    }
                    // Give home discovery a short head start. Off Wi-Fi, use the
                    // configured origin immediately through Android's system route.
                    if (remoteAvailable() && now >= nextRemote && (wifi == null || now - findingSince >= 2500)) {
                        nextRemote = now + 10000;
                        probe(remote.base, generation);
                    }
                }
            } else if (!busy && wifi == null && remote.configured()) {
                listener.connection(pairedInstance().isEmpty() ? "Pair on home Wi-Fi before using remote access"
                    : remote.needsVpn && !vpnActive() ? "Turn on Tailscale to connect remotely"
                    : "Waiting for an Internet connection", false, false, false);
            }
            main.postDelayed(this, 2000);
        }
    };

    private void fallback(int session) {
        lookingUp = true;
        dnsStatus = "Looking up your controller";
        final Network network = wifi;
        final List<InetAddress> servers = routerDns(network);
        dnsIo.execute(() -> {
            Set<InetAddress> found = new LinkedHashSet<>();
            // Ask DHCP's local resolver directly. Private DNS cannot send this local
            // hostname to an external resolver or hold up an NSD connection attempt.
            for (InetAddress server : servers) {
                if (!current(session) || Thread.currentThread().isInterrupted()) break;
                try {
                    List<InetAddress> addresses = LanDns.lookup(server, hostnameBase + ".lan", 800, network::bindSocket);
                    found.addAll(addresses);
                    publishAddresses(addresses, session);
                    if (!found.isEmpty()) break;
                } catch (Exception ignored) { }
            }
            if (found.isEmpty() && Build.VERSION.SDK_INT >= 29) {
                for (String hostname : new String[]{hostnameBase + ".lan", hostnameBase + ".local"}) {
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

    private boolean matches(JSONObject info, String expected) {
        if (esp32 != "esp32".equals(info.optString("platform"))) return false;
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
        apiStatus = "Checking discovered controller";
        final Network network = wifi;
        final String expected = pairedInstance();
        final boolean preferSystem = vpnActive();
        final boolean isRemote = remote.matches(candidate);
        io.execute(() -> {
            if (!current(session)) return;
            RouteProbe.Result<JSONObject> selected = null;
            String status = "Different controller or unexpected response";
            try {
                if (isRemote) {
                    if (!remoteAvailable() || expected.isEmpty()) throw new java.util.concurrent.CancellationException();
                    JSONObject info = request(null, candidate, "/v1/info", null, "");
                    if (matches(info, expected)) selected = new RouteProbe.Result<>(info, true);
                } else selected = RouteProbe.discover(preferSystem,
                    normal -> {
                        if (!current(session)) throw new java.util.concurrent.CancellationException();
                        return request(normal ? null : network, candidate, "/v1/info", null, "");
                    },
                    value -> matches(value, expected));
                if (selected != null) status = "Controller verified";
            } catch (Exception error) { status = probeFailure(error); }
            final RouteProbe.Result<JSONObject> result = selected;
            final String resultStatus = status;
            main.post(() -> {
                if (!current(session)) return;
                probing = false;
                apiStatus = resultStatus;
                if (isRemote) remoteStatus = result != null ? "Controller verified" : resultStatus;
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
        if (singleUse != null) { singleUse.run(); return; }
        if (token().isEmpty()) listener.connection("Controller found · Pair this phone", false, true, false);
        else poll();
    }

    private boolean vpnActive() {
        Network active = connectivity.getActiveNetwork();
        NetworkCapabilities caps = active == null ? null : connectivity.getNetworkCapabilities(active);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private static String probeFailure(Exception error) {
        if (error instanceof RemoteFailure) return error.getMessage();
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
            .append("\nRemote address: ").append(remote.configured() ? remote.base : "Not configured")
            .append("\nRemote connection: ").append(remoteStatus)
            .append("\nVPN active for this app: ").append(vpnActive() ? "Yes" : "No")
            .append("\nConnection route: ").append(endpoint.isEmpty() ? "Not selected"
                : remote.matches(endpoint) ? "Remote · Android system routing"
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
        if (esp32 && estimateConfig != null) {
            try { EspEstimates.forecast(energy, estimateConfig, "heat".equals(cachedState().optString("mode"))); }
            catch (Exception ignored) { /* Price control remains available without estimates. */ }
        }
        String value = energy.toString();
        SharedPreferences.Editor edit = preferences.edit();
        if (!value.equals(preferences.getString("last_energy", ""))) edit.putString("last_energy", value);
        if (esp32) edit.putLong("last_sync", System.currentTimeMillis()).remove("widget_error");
        edit.apply();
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
                    listener.connection(remote.matches(base) ? "Connected remotely to your controller" : "Connected to your controller", true, false, false);
                    if (SystemClock.elapsedRealtime() >= nextStats) refreshStats();
                }
            });
        });
    }

    private void disconnect() {
        // Expire all queued work, including commands, before selecting a new route.
        Network previous = wifi;
        selectNetwork(null);
        if (previous != null) selectNetwork(previous);
        listener.connection("Reconnecting to your controller…", false, false, false);
    }

    void pair(String code) {
        if (busy || endpoint.isEmpty() || wifi == null) return;
        busy = true;
        final int session = generation, pairingSession = pairingGeneration;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, expected = instance;
        listener.connection("Pairing with your controller…", false, true, true);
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
                    listener.connection("Controller found · Pair this phone", false, true, false);
                    listener.error(error instanceof ApiFailure ? error.getMessage() : "Couldn't pair. Check your Wi-Fi and try again.");
                } else { loadStatsBackup(); poll(); }
            });
        });
    }

    /** A single off-LAN attempt, with a fresh identity probe and no foreground polling. */
    JSONObject travelProfile(String name, String expectedRevision, String instance,
                             java.util.function.BooleanSupplier permitted) throws Exception {
        PresenceProfiles profiles = new PresenceProfiles(context);
        return profiles.apply(name, expectedRevision, instance, body -> {
            deviceNetwork = connectivity.getActiveNetwork();
            String credential = token();
            if (!permitted.getAsBoolean() || !remoteAvailable()
                    || !matches(request(null, remote.base, "/v1/info", null, ""), instance))
                throw new IllegalStateException("Remote controller unavailable");
            if (!deviceNetwork.equals(connectivity.getActiveNetwork()) || !credential.equals(token())
                    || !instance.equals(pairedInstance()) || !expectedRevision.equals(profiles.revision())
                    || !profiles.prefs.getBoolean(PresenceProfiles.TRACK,false) || !permitted.getAsBoolean()
                    || !remote.base.equals(preferences.getString("remote_url","")))
                throw new IllegalStateException("Remote session changed");
            return request(null, remote.base, "/v1/commands", body, credential);
        });
    }

    void profile(String name) { send("set", null, name); }

    void send(String command, Object value) { send(command, value, null); }

    private void send(String command, Object value, String profile) {
        if (busy || !connected || token().isEmpty()) return;
        busy = true;
        final int session = generation;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, credential = token();
        final String expected = pairedInstance();
        listener.connection("Sending command…", true, false, true);
        io.execute(() -> {
            // A queued request must not transmit after leaving this Wi-Fi session.
            if (!current(session)) return;
            JSONObject result = null;
            Exception failure = null;
            try {
                if (profile != null) {
                    result = new PresenceProfiles(context).apply(profile, null, expected, body -> {
                        if (!current(session)) throw new IllegalStateException("Connection changed");
                        return request(network, base, "/v1/commands", body, credential);
                    });
                } else {
                    JSONObject body = new JSONObject().put("command", command).put("request_id", UUID.randomUUID().toString());
                    if (value != null) body.put("value", value);
                    result = request(network, base, "/v1/commands", body, credential);
                }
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
                    } else listener.connection("Connected to your controller", true, false, false);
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

    void pauseEnergy(boolean paused) {
        try {
            energyRequest("/v1/energy/pause", new JSONObject().put("paused", paused),
                          paused ? "Pausing until you resume…" : "Resuming price automation…");
        } catch (Exception error) { listener.error("Couldn't prepare the request."); }
    }

    private void energyRequest(String path, JSONObject body, String message) {
        if (busy || !running || !connected || endpoint.isEmpty() || token().isEmpty()) return;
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
                    listener.connection("Connected to your controller", true, false, false);
                } else if (error instanceof ApiFailure) {
                    ApiFailure apiError = (ApiFailure) error;
                    if (apiError.status == 401) {
                        preferences.edit().remove("token").apply();
                        connected = false;
                        listener.connection("Pair this phone again", false, true, false);
                    } else listener.connection("Connected to your controller", true, false, false);
                    listener.error(apiError.getMessage());
                } else {
                    disconnect();
                    listener.error("Connection lost. Check the price automation settings before trying again.");
                }
            });
        });
    }

    private void loadStatsBackup() {
        try {
            String id = pairedInstance();
            statsBackup = id.isEmpty() ? null : new StatsBackup(context.getFilesDir(), id);
            listener.stats(statsBackup == null ? new JSONObject() : statsBackup.summary());
            if (statsBackup != null) listener.backup(statsBackup.status(false, "Saved phone copy · checking for new source data"));
        } catch (Exception error) { listener.backup(new JSONObject()); }
    }

    void refreshStats() {
        if (refreshingStats || busy || !running || !connected || token().isEmpty()) return;
        refreshingStats = true; nextStats = SystemClock.elapsedRealtime() + 30000;
        final int session = generation;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, credential = token(), expected = pairedInstance();
        io.execute(() -> {
            if (!current(session)) return;
            try {
                JSONObject response = request(network, base, "/v1/stats", null, credential);
                if (!current(session)) return;
                JSONObject display = response;
                StatsBackup saved = null;
                try {
                    if (statsBackup == null) statsBackup = new StatsBackup(context.getFilesDir(), expected);
                    display = statsBackup.refresh(response); saved = statsBackup;
                } catch (Exception ignored) { /* Phone storage must not hide a fresh controller response. */ }
                final JSONObject value = display;
                final StatsBackup backup = saved;
                main.post(() -> {
                    if (!current(session)) return;
                    refreshingStats = false;
                    nextStats = SystemClock.elapsedRealtime() + (value.optBoolean("preparing") ? 2000 : 30000);
                    if (esp32) estimateConfig = response.optJSONObject("config");
                    listener.stats(value);
                    listener.statsSync(true, "");
                    if (backup == null) {
                        listener.backup(new JSONObject());
                    } else if (!backingUp) {
                        backingUp = true;
                        listener.backup(backup.status(false, "Backing up original source data…"));
                        fetchBackupPage(session, network, base, credential, backup);
                    }
                });
            } catch (Exception error) {
                main.post(() -> { if (current(session)) {
                    refreshingStats = false;
                    nextStats = SystemClock.elapsedRealtime() + 5000;
                    listener.statsSync(false, "Couldn’t refresh estimates · retrying automatically");
                    listener.backup(statsBackup == null ? new JSONObject() : statsBackup.status(false,
                        "Backup paused · " + (error instanceof ApiFailure ? error.getMessage() : "will retry while connected")));
                }});
            }
        });
    }

    private void fetchBackupPage(int session, Network network, String base, String credential, StatsBackup backup) {
        if (!current(session)) return;
        // Release the executor after each bounded page so controls can proceed.
        if (busy) { main.postDelayed(() -> fetchBackupPage(session, network, base, credential, backup), 500); return; }
        io.execute(() -> {
            if (!current(session)) return;
            try {
                JSONObject page = request(network, base, "/v1/stats/export?after_id=" + backup.cursor() + "&limit=50", null, credential);
                if (!current(session)) return;
                backup.append(page);
                boolean more = page.optBoolean("has_more");
                main.post(() -> {
                    if (!current(session)) return;
                    listener.backup(backup.status(!more, more ? "Backing up original source data…" : "Source data backed up on this phone"));
                    if (more) main.postDelayed(() -> fetchBackupPage(session, network, base, credential, backup), 100);
                    else if (!esp32) backingUp = false;
                    else exports.execute(() -> {
                        try {
                            JSONObject summary = backup.reduced(EspEstimates::calculate);
                            main.post(() -> {
                                if (!current(session)) return;
                                backingUp = false;
                                if (summary != null) listener.stats(summary);
                            });
                        } catch (Exception error) {
                            main.post(() -> {
                                if (!current(session)) return;
                                backingUp = false;
                                listener.statsSync(false, "Couldn’t calculate savings from the phone backup");
                            });
                        }
                    });
                });
            } catch (Exception error) {
                main.post(() -> { if (current(session)) {
                    backingUp = false;
                    listener.backup(backup.status(false, "Source backup paused · retries while connected"));
                }});
            }
        });
    }

    void saveStats(JSONObject config) {
        if (busy || !running || !connected || token().isEmpty()) return;
        busy = true;
        final int session = generation;
        final Network network = systemRoute ? null : wifi;
        final String base = endpoint, credential = token();
        listener.connection("Saving estimate model…", true, false, true);
        io.execute(() -> {
            if (!current(session)) return;
            JSONObject result = null; Exception failure = null;
            try { result = request(network, base, "/v1/stats/config", config, credential); }
            catch (Exception error) { failure = error; }
            final JSONObject value = result; final Exception error = failure;
            main.post(() -> {
                if (!current(session)) return;
                busy = false;
                if (error == null && value != null && value.optJSONObject("config") != null) {
                    listener.stats(value); listener.statsSaved();
                    listener.connection("Connected to your controller", true, false, false);
                    nextStats = 0; refreshStats();
                } else if (error instanceof ApiFailure) {
                    if (((ApiFailure)error).status == 401) {
                        preferences.edit().remove("token").apply(); connected = false;
                        listener.connection("Pair this phone again", false, true, false);
                    } else listener.connection("Connected to your controller", true, false, false);
                    listener.error(error.getMessage());
                } else {
                    disconnect();
                    listener.error("Connection lost while saving. Check the model before trying again.");
                }
            });
        });
    }

    void exportStats(android.net.Uri destination) {
        // Android may recreate the activity while its document picker is open.
        if (statsBackup == null) loadStatsBackup();
        final StatsBackup backup = statsBackup;
        if (backup == null) { listener.error("Connect once to back up stats first."); return; }
        exports.execute(() -> {
            try {
                OutputStream output = context.getContentResolver().openOutputStream(destination, "w");
                if (output == null) throw new java.io.IOException("Cannot open destination");
                backup.export(output);
                main.post(() -> listener.error("Stats backup exported."));
            } catch (Exception error) { main.post(() -> listener.error("Couldn't export the backup. Choose another file and try again.")); }
        });
    }

    private static final class ApiFailure extends Exception {
        final int status;
        ApiFailure(int status, String message) { super(message); this.status = status; }
    }

    private static final class RemoteFailure extends Exception {
        RemoteFailure(String message) { super(message); }
    }

    private JSONObject request(Network network, String base, String path,
                                      JSONObject body, String token) throws Exception {
        RemoteEndpoint settings = remote;
        boolean isRemote = settings.matches(base);
        if (isRemote && (!remoteAvailable() || network != null))
            throw new RemoteFailure("Remote route unavailable");
        URL target = new URL(base + path);
        HttpURLConnection connection = connector.open(network, target);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(isRemote ? 5000 : 2500);
        connection.setReadTimeout(body == null ? (isRemote ? 7000 : 3500) : 15000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        if (isRemote && !settings.clientId.isEmpty()) {
            connection.setRequestProperty("CF-Access-Client-Id", settings.clientId);
            connection.setRequestProperty("CF-Access-Client-Secret", settings.clientSecret);
        }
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
            if (isRemote && (status == 401 || status == 403 || status >= 300 && status < 400))
                throw new RemoteFailure("Remote access denied · Check access credentials; pairing kept");
            if (status >= 300 && status < 400) throw new Exception("Unexpected redirect");
            responseStatus = status;
            expectedBytes = connection.getContentLength();
            phase = "read";
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (stream == null) throw new Exception("No response from controller");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = stream) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    int limit = path.startsWith("/v1/stats") ? 1048576
                        : path.equals("/v1/state") || path.startsWith("/v1/energy") || path.equals("/v1/commands") ? 262144 : 65536;
                    if (bytes.size() + count > limit) throw new Exception("Response too large");
                    bytes.write(buffer, 0, count);
                    receivedBytes += count;
                }
            }
            JSONObject response = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            if (status != 200) throw new ApiFailure(status, response.optString("error", "Controller rejected the request"));
            return response;
        } catch (java.net.ProtocolException error) {
            android.util.Log.w("RaspberryAC", "HTTP failure at " + phase + "; status=" + responseStatus
                + "; expected=" + expectedBytes + "; read=" + receivedBytes);
            throw error;
        } finally { connection.disconnect(); }
    }
}
