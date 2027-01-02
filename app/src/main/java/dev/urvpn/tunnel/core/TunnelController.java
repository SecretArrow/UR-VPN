package dev.urvpn.tunnel.core;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.util.BytesFormat;
import dev.urvpn.tunnel.util.Json;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The app-scoped owner of the tunnel: one place that starts and stops the device, keeps the
 * state current, runs the "avoid used IP" walk, and serves fetches over the tunnel. The UI only
 * talks to this class; all SDK and network work happens on one worker thread so operations
 * never race each other.
 */
public final class TunnelController {
    private static final String[] IP_ECHO_URLS = {
            "https://api.ipify.org?format=json",
            "https://checkip.amazonaws.com",
            "https://api64.ipify.org?format=json",
    };
    private static final long CONNECT_WAIT_MS = 35_000;
    private static final long WALK_CONNECT_WAIT_MS = 30_000;

    public interface Listener {
        void onState(TunnelState state);
    }

    /** The service that owns the platform VPN interface; told whenever the session changes. */
    public interface VpnHost {
        void onSessionChanged(TunnelSession session);
    }

    private static TunnelController instance;

    public static synchronized TunnelController get(Context c) {
        if (instance == null) instance = new TunnelController(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final AppPrefs prefs;
    private final SecretStore secrets;
    private final Provisioner provisioner;
    private final ExitIpHistory history;
    private final ApiKeyManager keys;
    private final SpeedMeter speed = new SpeedMeter();
    private final HandlerThread workerThread;
    private final Handler worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final AtomicReference<TunnelState> state = new AtomicReference<>(new TunnelState.Builder().build());
    private final AtomicInteger generation = new AtomicInteger();
    private final Object walkLock = new Object();

    private volatile TunnelSession session;
    private volatile VpnHost vpnHost;
    private volatile String exitFilterStatus = "";
    private volatile boolean sdkAvailable = true;
    private boolean deviceVpnActive;
    private String deviceVpnError = "";
    private long connectingSince;
    private final UsageLog usage;
    private long lastUsageRx = -1;
    private long lastUsageTx = -1;
    private boolean lastConnectedForEvents;
    private boolean lastHadProviders;
    private int lastHotspotDeviceCount = -1;
    private long lostProvidersSince;
    /** The avoid-used-IP policy applies to the first exit of a run, never to a reconnect:
     *  a reconnect lands on the very IP the run just recorded, and switching exits on every
     *  blip is what made the tunnel look unstable. */
    private volatile boolean exitPolicySpent;
    private volatile long lastClientPruneAt;
    private long lastAutoSwitchAt;
    private volatile boolean walkRunning;
    private String lastPublished = "";
    private long lastCapRead;
    private long lastExitIpAttempt;
    private int rotateAttempts;
    private volatile boolean exitIpCheckRunning;
    private volatile String activeKeyId = "";
    private volatile long sessionStartedAt;
    private String instanceIdCache;

    private TunnelController(Context app) {
        this.app = app;
        this.prefs = AppPrefs.get(app);
        this.secrets = SecretStore.get(app);
        this.provisioner = new Provisioner(isDebugBuild(app));
        this.history = ExitIpHistory.get(app);
        this.usage = UsageLog.get(app);
        this.keys = new ApiKeyManager(SecretStore.get(app));
        workerThread = new HandlerThread("ur-tunnel-worker");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
        publish(base().build());
    }

    private static boolean isDebugBuild(Context c) {
        return (c.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    // ------------------------------------------------------------------ public API

    public void addListener(Listener l) {
        if (l == null) return;
        synchronized (listeners) {
            listeners.add(l);
        }
        TunnelState s = state.get();
        main.post(() -> l.onState(s));
    }

    public void removeListener(Listener l) {
        synchronized (listeners) {
            listeners.remove(l);
        }
    }

    public TunnelState state() {
        return state.get();
    }

    public boolean isSdkAvailable() {
        return sdkAvailable;
    }

    /** The running session, for the VPN service's packet paths (same package). */
    TunnelSession currentSession() {
        return session;
    }

    /**
     * Registers the service that owns the platform VPN (TUN) interface. It is told about every
     * session change with the new session, or null when none runs. Pass null to unregister.
     */
    public void setVpnHost(VpnHost host) {
        final VpnHost h = host;
        vpnHost = h;
        if (h != null) {
            worker.post(() -> {
                if (vpnHost == h) h.onSessionChanged(session);
            });
        }
    }

    /** The platform VPN interface came up or down (the service reports it). */
    public void setDeviceVpnActive(boolean up) {
        worker.post(() -> {
            deviceVpnActive = up;
            if (up) deviceVpnError = "";
            publish(base().build());
        });
    }

    /** A best-effort note from the VPN leg; the tunnel itself keeps running regardless. */
    public void vpnError(String note) {
        if (note == null || note.isEmpty()) return;
        worker.post(() -> {
            deviceVpnError = note;
            publish(base().build());
        });
    }

    /** Connects: obtains the client JWT, opens the device and connects to the destination. */
    public void start() {
        TunnelState s = state.get();
        if (s.isBusy()) return;
        worker.post(this::startOnWorker);
    }

    public void stop() {
        worker.post(this::stopOnWorker);
    }

    /**
     * The third unproductive tap on connect: whatever the tunnel is stuck in — a walk that will
     * not finish, a busy state that answers nothing — is dropped at once and the connect starts
     * over, fresh session and all. The normal guard ({@code start()} answers nothing while busy)
     * is the point being bypassed here.
     */
    public void forceStart() {
        worker.post(() -> {
            generation.incrementAndGet();
            abandonForRestart();
            startOnWorker();
        });
    }

    /** Changes the destination (and the optional provider pin) while running or at rest. */
    public void setDestination(JSONObject destination, String providerId) {
        if (destination == null) return;
        prefs.destinationJson(destination.toString());
        prefs.pinnedProviderId(providerId == null ? "" : providerId);
        worker.post(() -> {
            if (session == null) {
                publish(base().build());
                return;
            }
            TunnelState.Builder b = base();
            b.status = TunnelState.Status.CONNECTING;
            b.message = "";
            b.exitIp = "";
            b.exitIpCheckedAt = 0;
            lostProvidersSince = 0;
            lastAutoSwitchAt = 0;
            exitPolicySpent = false; // a new place is a new decision
            publish(b.build());
            applyDestination(b.destinationJson, providerId, generation.get());
        });
    }

    /** A new exit: UR Pro rotates the unique exit; otherwise the fresh-IP walk skips the current provider. */
    public void rotate() {
        worker.post(() -> {
            if (session == null) return;
            TunnelState s = state.get();
            if (s.uniqueIpPro && session.rotateUniqueIp()) {
                return; // the rotation listener re-checks the exit
            }
            Set<String> tried = new HashSet<>();
            if (!s.pinnedProviderId.isEmpty()) tried.add(s.pinnedProviderId);
            exitPolicySpent = false; // the user asked for a new exit: the policy may run again
            TunnelState.Builder b = base();
            b.status = TunnelState.Status.CONNECTING;
            b.message = "Mencari IP exit baru…";
            publish(b.build());
            startWalk(generation.get(), tried, true);
        });
    }

    /**
     * Runs the fresh-IP walk on its own thread: the walk waits for connections, and the worker
     * must stay free to serve fetches and status reads meanwhile. SDK calls are safe from any
     * thread; the walk re-checks that its session is still the current one before every step.
     */
    private void startWalk(final int gen, final Set<String> tried, final boolean userAsked) {
        Thread t = new Thread(() -> {
            try {
                freshIpWalk(gen, tried, userAsked);
            } catch (Throwable ignored) {
                // the walk is best effort; the connection stays as it is
            }
        }, "ur-fresh-ip-walk");
        t.setDaemon(true);
        t.start();
    }

    public void checkExitIp() {
        worker.post(() -> {
            final TunnelSession ses = session;
            if (ses == null) return;
            final int gen = generation.get();
            Thread t = new Thread(() -> {
                String ip = exitIpSync();
                if (session != ses || gen != generation.get()) return;
                TunnelState.Builder b = base();
                if (!ip.isEmpty()) {
                    b.exitIp = ip;
                    b.exitIpCheckedAt = System.currentTimeMillis();
                    b.exitIpFresh = !history.isUsed(ip, prefs.historyDays()) || ip.equals(state.get().exitIp);
                }
                publish(b.build());
            }, "ur-exit-ip-check");
            t.setDaemon(true);
            t.start();
        });
    }

    public void setBlocker(boolean on) {
        prefs.blockerEnabled(on);
        worker.post(() -> {
            if (session != null) session.setBlockerEnabled(on);
        });
    }

    public void onAppBackgrounded(boolean backgrounded) {
        worker.post(() -> {
            if (session != null) session.setAppBackgrounded(backgrounded);
        });
    }

    /** Options changed in Settings: some apply to a running device at once. */
    public void optionsChanged() {
        worker.post(() -> publish(base().build()));
    }

    // ------------------------------------------------------------------ hotspot proxy

    /**
     * Turns the hotspot proxy on or off: the gadgets on this phone's hotspot / usb tethering then
     * ride this device's tunnel through an HTTP/SOCKS5 proxy with credentials. Applies to a
     * running session at once; the next session reads it from the preferences.
     */
    public void setHotspotProxy(boolean on) {
        prefs.hotspotProxy(on);
        worker.post(() -> {
            TunnelSession ses = session;
            if (ses != null) ses.setHotspotProxyEnabled(on);
            publish(base().build());
        });
    }

    /**
     * The phone's own network changed (wi-fi to mobile, a new access point, a link back up):
     * the SDK re-evaluates its routes at once instead of waiting for a timeout, and the
     * dead-exit dwell starts over — the same exit deserves a fair chance on the new link.
     */
    public void networkChanged() {
        worker.post(() -> {
            lostProvidersSince = 0;
            TunnelSession ses = session;
            if (ses != null) ses.networkChanged();
        });
    }

    /**
     * Removes this app's leftover clients from the key's network (see {@link ClientHousekeeping}),
     * off the worker: a couple of network calls that must never hold up a connect.
     */
    private void pruneClients(ApiKeyManager.Entry entry, String keepClientId, boolean atLimit) {
        final String key = entry.key;
        final String keep = keepClientId == null ? "" : keepClientId;
        Thread t = new Thread(() -> {
            try {
                List<Provisioner.ClientRecord> clients = provisioner.listClients(key);
                for (String id : ClientHousekeeping.plan(clients, keep, atLimit, System.currentTimeMillis())) {
                    try {
                        provisioner.removeClient(key, id);
                    } catch (Throwable ignored) {
                        // the next pass, or the user, gets it
                    }
                }
            } catch (Throwable ignored) {
                // housekeeping is best effort; the network's own retry still runs
            }
        }, "ur-client-prune");
        t.setDaemon(true);
        t.start();
    }

    /** The DNS resolver in force, for diagnostics; empty without a session. */
    public String dnsSettingsJson() {
        TunnelSession ses = session;
        return ses == null ? "" : ses.dnsSettingsJson();
    }

    /** The running TUN's own values — its v4 address, its DNS, its MTU — for the tests. */
    public String tunConfigJson() {
        TunnelSession ses = session;
        if (ses == null) return "";
        try {
            VpnTunConfig cfg = VpnTunConfig.fromSession(ses, null);
            JSONObject out = new JSONObject();
            out.put("address", cfg.addressV4);
            org.json.JSONArray dns = new org.json.JSONArray();
            for (String d : cfg.dnsV4) dns.put(d);
            out.put("dns", dns);
            out.put("mtu", cfg.mtu);
            return out.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** The service re-reports the tether interfaces as the hotspot or usb tethering changes. */
    public void pushHotspotInterfaces(com.bringyour.hotspot.HotspotInterfaceList interfaces) {
        worker.post(() -> {
            TunnelSession ses = session;
            if (ses != null) ses.updateHotspotInterfaces(interfaces);
        });
    }

    /** Cuts a hotspot gadget off the proxy (it stays blocked until allowed again). */
    public void hotspotProxyDisconnect(String deviceId) {
        worker.post(() -> {
            TunnelSession ses = session;
            if (ses != null) ses.hotspotProxyDisconnect(deviceId);
        });
    }

    /** Lifts a gadget's block. */
    public void hotspotProxyAllow(String deviceId) {
        worker.post(() -> {
            TunnelSession ses = session;
            if (ses != null) ses.hotspotProxyAllow(deviceId);
        });
    }

    /** New proxy credentials; every gadget re-signs in with them. */
    public void hotspotProxyRegenerate() {
        worker.post(() -> {
            TunnelSession ses = session;
            if (ses != null) ses.hotspotProxyRegenerate();
        });
    }

    /**
     * Fetches a URL through the tunnel. Fail-closed: with no connected tunnel this throws,
     * it never falls back to the device's own connection.
     */
    public void fetch(TunnelHttp.Request request, final FetchCallback callback) {
        worker.post(() -> {
            TunnelState s = state.get();
            TunnelSession ses = session;
            if (ses == null || !s.isConnected()) {
                callback.done(null, new IOException("tunnel_not_connected"));
                return;
            }
            try {
                TunnelHttp.Response r = TunnelHttp.fetch(request, ses::openSocket);
                callback.done(r, null);
            } catch (IOException e) {
                callback.done(null, e);
            } catch (Throwable t) {
                callback.done(null, new IOException("fetch_gagal: " + t.getClass().getSimpleName()));
            }
        });
    }

    /** Synchronous fetch for callers on their own background thread (never the UI thread). */
    public TunnelHttp.Response fetchSync(TunnelHttp.Request request) throws IOException {
        TunnelState s = state.get();
        TunnelSession ses = session;
        if (ses == null || !s.isConnected()) throw new IOException("tunnel_not_connected");
        try {
            return TunnelHttp.fetch(request, ses::openSocket);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("fetch_gagal: " + t.getClass().getSimpleName());
        }
    }

    public interface LocationsCallback {
        void done(List<LocationEntry> locations, String error);
    }

    public interface ProvidersCallback {
        void done(List<ProviderEntry> providers, String error);
    }

    public void locations(String query, LocationsCallback cb) {
        worker.post(() -> {
            String jwt = currentClientJwt();
            if (!Jwt.isUsableClientJwt(jwt)) {
                jwt = ensureCredentialOnWorker(false);
            }
            if (jwt == null) {
                main.post(() -> cb.done(Collections.emptyList(), "not_signed_in"));
                return;
            }
            try {
                List<LocationEntry> out = provisioner.findLocations(jwt, query);
                main.post(() -> cb.done(out, null));
            } catch (Provisioner.ProvisionException e) {
                main.post(() -> cb.done(Collections.emptyList(), e.code));
            }
        });
    }

    /**
     * The session's client JWT in any mode: the active key's own state first (API-key mode keeps
     * one JWT per key), then the token-server slot, then any other selected key's usable one.
     * Null when nothing usable is stored.
     */
    private String currentClientJwt() {
        String id = activeKeyId;
        if (id != null && !id.isEmpty()) {
            String jwt = keys.prefsFor(id).jwt();
            if (Jwt.isUsableClientJwt(jwt)) return jwt;
        }
        String jwt = secrets.get(SecretStore.CLIENT_JWT);
        if (Jwt.isUsableClientJwt(jwt)) return jwt;
        for (ApiKeyManager.Entry e : keys.enabled()) {
            String j = keys.prefsFor(e.id).jwt();
            if (Jwt.isUsableClientJwt(j)) return j;
        }
        return null;
    }

    public void providers(String locationId, boolean bestAvailable, ProvidersCallback cb) {
        worker.post(() -> {
            // API-key mode keeps one JWT per key; any usable one lists the providers
            String jwt = currentClientJwt();
            if (!Jwt.isUsableClientJwt(jwt)) {
                jwt = ensureCredentialOnWorker(false);
            }
            if (jwt == null) {
                main.post(() -> cb.done(Collections.emptyList(), "not_signed_in"));
                return;
            }
            try {
                List<ProviderEntry> out = provisioner.findProviders(jwt, locationId, bestAvailable, 30, null);
                main.post(() -> cb.done(out, null));
            } catch (Provisioner.ProvisionException e) {
                main.post(() -> cb.done(Collections.emptyList(), e.code));
            }
        });
    }

    public interface FetchCallback {
        void done(TunnelHttp.Response response, IOException error);
    }

    public interface SimpleCallback {
        void done(boolean ok, String error);
    }

    /** Test the credential path (provision/reissue) without connecting. */
    public void testCredential(SimpleCallback cb) {
        worker.post(() -> {
            try {
                String jwt = ensureCredentialOnWorker(true);
                main.post(() -> cb.done(jwt != null, null));
            } catch (Exception e) {
                main.post(() -> cb.done(false, e.getMessage()));
            }
        });
    }

    /** API-key mode: removes this installation's client from the network and forgets the key. */
    public void deleteClient(SimpleCallback cb) {
        worker.post(() -> {
            stopOnWorker();
            String id = activeKeyId;
            String key = null;
            String clientId = "";
            if (!id.isEmpty()) {
                ApiKeyManager.Entry entry = keys.get(id);
                key = entry == null ? null : entry.key;
                clientId = keys.prefsFor(id).clientId();
                if (key != null) keys.prefsFor(id).clearClientState();
            } else {
                key = secrets.get(SecretStore.API_KEY);
                clientId = prefs.clientId();
                secrets.remove(SecretStore.CLIENT_JWT);
                prefs.clientId("");
            }
            String error = null;
            try {
                provisioner.removeClient(key, clientId);
            } catch (Exception e) {
                error = e.getMessage();
            }
            TunnelState.Builder b = base();
            b.status = TunnelState.Status.SIGNED_OUT;
            b.message = "Client dihapus";
            publish(b.build());
            final String err = error;
            main.post(() -> cb.done(err == null, err));
        });
    }

    /** Forgets the client JWT only (the next Start reissues it). */
    public void resetCredential() {
        worker.post(() -> {
            stopOnWorker();
            secrets.remove(SecretStore.CLIENT_JWT);
            publish(base().build());
        });
    }

    public void clearHistory() {
        history.clear();
        optionsChanged();
    }

    public ExitIpHistory history() {
        return history;
    }

    public AppPrefs prefs() {
        return prefs;
    }

    public ApiKeyManager keys() {
        return keys;
    }

    public SecretStore secrets() {
        return secrets;
    }

    public String installationId() {
        if (instanceIdCache != null) return instanceIdCache;
        try {
            instanceIdCache = InstallationState.get(app).instanceId();
        } catch (IOException e) {
            instanceIdCache = "";
        }
        return instanceIdCache;
    }

    // ------------------------------------------------------------------ worker: lifecycle

    private void startOnWorker() {
        if (session != null) return;
        int gen = generation.incrementAndGet();
        TunnelState.Builder b = base();
        b.status = TunnelState.Status.PROVISIONING;
        b.message = "Menyiapkan kredensial…";
        publish(b.build());
        try {
            String jwt = ensureCredentialOnWorker(false);
            if (jwt == null || gen != generation.get()) {
                if (state.get().status != TunnelState.Status.SIGNED_OUT) {
                    TunnelState.Builder e = base();
                    e.status = TunnelState.Status.SIGNED_OUT;
                    e.message = "Kredensial belum diisi (lihat Pengaturan)";
                    publish(e.build());
                }
                return;
            }
            b = base();
            b.message = "Membuka SDK…";
            publish(b.build());
            File logDir = prefs.sdkLogEnabled() ? InstallationState.get(app).logDir() : null;
            TunnelSession ses = TunnelSession.open(jwt, installationId(), appVersion(), logDir,
                    prefs.blockerEnabled(), prefs.singleExit(), prefs.hotspotProxy(), new SessionCallbacks());
            session = ses;
            notifyVpnHost();
            lastUsageRx = -1;
            lastUsageTx = -1;
            lastHadProviders = false;
            // With "avoid used IP" on, ask the SDK for a platform-assigned unique exit. On a free
            // network the platform refuses it (upgrade_required) and the SDK connects as before;
            // on UR Pro the exit is unique within the network and RotateUniqueIp applies.
            if (prefs.avoidUsedIp()) {
                try {
                    ses.setUniqueIp(true);
                } catch (SdkException ignored) {}
            }
            rotateAttempts = 0;
            exitPolicySpent = false;
            connectingSince = System.currentTimeMillis();
            b = base();
            b.status = TunnelState.Status.CONNECTING;
            b.message = "Menghubungkan…";
            publish(b.build());
            applyDestination(b.destinationJson, b.pinnedProviderId, gen);
            scheduleTick();
        } catch (SecurityException e) {
            closeSession();
            TunnelState.Builder err = base();
            err.status = TunnelState.Status.ERROR;
            err.message = "Pemeriksaan keamanan gagal: " + e.getMessage();
            publish(err.build());
        } catch (SdkException e) {
            closeSession();
            sdkAvailable = !String.valueOf(e.getMessage()).contains("tidak tersedia");
            TunnelState.Builder err = base();
            err.status = TunnelState.Status.ERROR;
            err.message = e.getMessage();
            publish(err.build());
        } catch (Exception e) {
            closeSession();
            TunnelState.Builder err = base();
            err.status = TunnelState.Status.ERROR;
            err.message = e.getMessage() == null ? "Gagal memulai" : e.getMessage();
            publish(err.build());
        }
    }

    private void stopOnWorker() {
        generation.incrementAndGet();
        closeSession();
        sessionStartedAt = 0;
        connectingSince = 0;
        speed.reset();
        prefs.wasRunning(false);
        lastUsageRx = -1;
        lastUsageTx = -1;
        lastHadProviders = false;
        lastHotspotDeviceCount = -1;
        lostProvidersSince = 0;
        lastAutoSwitchAt = 0;
        if (lastConnectedForEvents) {
            lastConnectedForEvents = false;
            NotificationCenter.disconnected(app, "");
        }
        publish(base().build());
    }

    private void closeSession() {
        TunnelSession s = session;
        session = null;
        if (s != null) {
            // the SDK's graceful close can wait on the network for seconds, and no stop and no
            // start may stand behind it: the session is gone the moment this returns, and its
            // close finishes on its own thread
            CLOSE_EXECUTOR.execute(() -> {
                try {
                    s.close();
                } catch (Throwable ignored) {}
            });
        }
        notifyVpnHost();
    }

    /** Closes finished sessions off the worker, one at a time. */
    private static final java.util.concurrent.ExecutorService CLOSE_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ur-session-close");
                t.setDaemon(true);
                return t;
            });

    /** What a forced restart leaves behind: the session is dropped, the counters start over. */
    private void abandonForRestart() {
        closeSession();
        sessionStartedAt = 0;
        connectingSince = 0;
        speed.reset();
        lastUsageRx = -1;
        lastUsageTx = -1;
        lastHadProviders = false;
        lastHotspotDeviceCount = -1;
        lostProvidersSince = 0;
        lastAutoSwitchAt = 0;
    }

    private void notifyVpnHost() {
        VpnHost h = vpnHost;
        if (h == null) return;
        try {
            h.onSessionChanged(session);
        } catch (Throwable ignored) {
            // a VPN-leg failure never takes the session down
        }
    }

    private final class SessionCallbacks implements TunnelSession.Callbacks {
        @Override
        public void jwtRefreshed(String jwt) {
            worker.post(() -> {
                if (session == null || !Jwt.isUsableClientJwt(jwt)) return;
                String id = activeKeyId;
                if (id.isEmpty()) secrets.put(SecretStore.CLIENT_JWT, jwt);
                else keys.prefsFor(id).jwt(jwt);
            });
        }

        @Override
        public void authLogout(String cause) {
            worker.post(() -> {
                closeSession();
                String id = activeKeyId;
                if (id.isEmpty()) secrets.remove(SecretStore.CLIENT_JWT);
                else keys.prefsFor(id).clearClientState();
                TunnelState.Builder b = base();
                b.status = TunnelState.Status.SIGNED_OUT;
                b.message = "Kredensial ditolak server" + (cause == null || cause.isEmpty() ? "" : " (" + cause + ")");
                publish(b.build());
            });
        }

        @Override
        public void windowChanged() {
            worker.post(TunnelController.this::tick);
        }

        @Override
        public void providersChanged() {
            worker.post(TunnelController.this::tick);
        }

        @Override
        public void contractChanged() {
            worker.post(() -> {
                tick();
                readCapNow();
            });
        }

        @Override
        public void clientLimitChanged() {
            worker.post(TunnelController.this::tick);
        }

        @Override
        public void exitFilterChanged(String status) {
            worker.post(() -> {
                exitFilterStatus = status == null ? "" : status;
                tick();
            });
        }

        @Override
        public void shareModeViolated() {
            worker.post(() -> {
                closeSession();
                TunnelState.Builder b = base();
                b.status = TunnelState.Status.ERROR;
                b.message = "Mode berbagi koneksi terdeteksi aktif: koneksi dimatikan";
                publish(b.build());
            });
        }

        @Override
        public void hotspotProxyChanged() {
            worker.post(TunnelController.this::tick);
        }
    }

    private void applyDestination(String destinationJson, String providerId, int gen) {
        TunnelSession ses = session;
        if (ses == null || gen != generation.get()) return;
        try {
            JSONObject d = destinationJson.isEmpty() ? null : new JSONObject(destinationJson);
            com.bringyour.sdk.ConnectLocation loc = TunnelSession.toSdkLocation(d);
            if (providerId != null && !providerId.isEmpty()) {
                ses.setDestination(loc, providerId);
            } else {
                ses.setDestination(loc);
            }
        } catch (Exception e) {
            TunnelState.Builder b = base();
            b.status = TunnelState.Status.ERROR;
            b.message = e.getMessage();
            publish(b.build());
        }
    }

    // ------------------------------------------------------------------ worker: credentials

    /**
     * Returns a usable client JWT, provisioning or reissuing one when needed, or null when the
     * app is not signed in (no API key / no token-server session).
     */
    private String ensureCredentialOnWorker(boolean forceReissue) {
        String mode = prefs.credentialMode();
        if ("token_server".equals(mode)) {
            String jwt = secrets.get(SecretStore.CLIENT_JWT);
            if (!forceReissue && Jwt.isUsableClientJwt(jwt)) {
                activeKeyId = "";
                return jwt;
            }
            try {
                String instanceId = installationId();
                if (instanceId.isEmpty()) {
                    throw new Provisioner.ProvisionException("storage", "Penyimpanan tidak tersedia");
                }
                String session_ = secrets.get(SecretStore.SESSION);
                if (session_ == null || session_.isEmpty()) {
                    signOut("Belum ada sesi token server");
                    return null;
                }
                Provisioner.Credential cred = provisioner.provisionViaTokenServer(prefs.tokenServerUrl(), session_, instanceId);
                if (!secrets.put(SecretStore.CLIENT_JWT, cred.jwt)) {
                    throw new Provisioner.ProvisionException("keystore", "Keystore tidak dapat menyimpan kredensial");
                }
                prefs.clientId(cred.clientId);
                activeKeyId = "";
                publishActiveCredential(cred.clientId);
                return cred.jwt;
            } catch (Provisioner.ProvisionException e) {
                if ("unauthorized".equals(e.code) || "client_limit".equals(e.code) || "installation_limit".equals(e.code)) {
                    signOut(e.getMessage());
                } else {
                    TunnelState.Builder b = base();
                    b.status = TunnelState.Status.ERROR;
                    b.message = e.getMessage();
                    publish(b.build());
                }
                return null;
            }
        }
        // API-key mode: the next key in the round-robin over the selected (checkbox) keys
        ApiKeyManager.Entry entry = keys.pickNext();
        if (entry == null) {
            signOut("Belum ada API key yang dipilih (Pengaturan)");
            return null;
        }
        ApiKeyManager.PerKeyState st = keys.prefsFor(entry.id);
        String jwt = st.jwt();
        String clientId = st.clientId();
        if (!forceReissue && Jwt.isUsableClientJwt(jwt) && clientId != null && !clientId.isEmpty()
                && clientId.equals(Jwt.clientId(jwt))) {
            activeKeyId = entry.id;
            keys.advanceRotation(entry);
            publishActiveCredential(clientId);
            return jwt;
        }
        if (clientId == null || clientId.isEmpty()) {
            // a first client for this installation: clear the leftovers of earlier ones first,
            // so the plan's client limit is spent on devices that exist
            pruneClients(entry, "", false);
        }
        try {
            String instanceId = installationId();
            if (instanceId.isEmpty()) {
                throw new Provisioner.ProvisionException("storage", "Penyimpanan tidak tersedia");
            }
            Provisioner.Credential cred = provisioner.provisionViaApiKey(entry.key, clientId, instanceId);
            if (!st.jwt(cred.jwt)) {
                throw new Provisioner.ProvisionException("keystore", "Keystore tidak dapat menyimpan kredensial");
            }
            st.clientId(cred.clientId);
            activeKeyId = entry.id;
            keys.advanceRotation(entry);
            publishActiveCredential(cred.clientId);
            return cred.jwt;
        } catch (Provisioner.ProvisionException e) {
            if ("client_limit".equals(e.code)) {
                signOut(e.getMessage() + " (network: " + entry.label + ")");
            } else {
                TunnelState.Builder b = base();
                b.status = TunnelState.Status.ERROR;
                b.message = entry.label + ": " + e.getMessage();
                publish(b.build());
            }
            return null;
        }
    }

    private void publishActiveCredential(String clientId) {
        TunnelState.Builder b = base();
        b.clientId = clientId == null ? "" : clientId;
        publish(b.build());
    }

    private void signOut(String message) {
        TunnelState.Builder b = base();
        b.status = TunnelState.Status.SIGNED_OUT;
        b.message = message;
        publish(b.build());
    }

    // ------------------------------------------------------------------ worker: status

    private void scheduleTick() {
        if (session == null) return;
        worker.postDelayed(this::tick, 1000);
    }

    private void tick() {
        TunnelSession ses = session;
        if (ses == null || ses.isClosed()) return;
        try {
            ses.verifySafety();
        } catch (SecurityException e) {
            closeSession();
            TunnelState.Builder b = base();
            b.status = TunnelState.Status.ERROR;
            b.message = e.getMessage();
            publish(b.build());
            return;
        }
        TunnelState s = state.get();
        TunnelState.Builder b = base();
        b.providersConnected = ses.providersAdded();
        b.providerLabel = ses.providerLabel();
        b.rxBytes = ses.rxBytes();
        b.txBytes = ses.txBytes();
        b.sharedBytes = ses.sharedBytes();
        b.shareModeOff = true;
        b.allowDirectOff = !ses.allowDirect();
        b.postQuantum = ses.postQuantum();
        b.uniqueIpPro = prefs.avoidUsedIp() && ses.uniqueIpEngaged();
        b.providerDetailsJson = ses.providerDetails().toString();
        b.activeKeyId = activeKeyId;
        b.activeKeyLabel = activeKeyId.isEmpty() ? "" : keys.labelOf(activeKeyId);
        String jwt = currentClientJwt();
        b.networkName = Jwt.networkName(jwt);
        speed.update(b.rxBytes, b.txBytes, System.currentTimeMillis());
        b.downBitsPerSecond = speed.downBitsPerSecond();
        b.upBitsPerSecond = speed.upBitsPerSecond();
        b.sdkDownBitsPerSecond = ses.transportDelay().optLong("down_bps", 0);
        b.sdkUpBitsPerSecond = ses.transportDelay().optLong("up_bps", 0);
        b.downQueueDelayMillis = ses.transportDelay().optLong("down_queue_delay_ms", 0);
        b.upQueueDelayMillis = ses.transportDelay().optLong("up_queue_delay_ms", 0);
        b.downQuality = ses.transportDelay().optDouble("down_quality", 0);
        b.upQuality = ses.transportDelay().optDouble("up_quality", 0);
        JSONObject blocks = ses.blockStats();
        b.dnsBlockedCount = blocks.optLong("dns_blocked", 0);
        b.blockAllowedCount = blocks.optLong("allowed", 0);
        b.blockBlockedCount = blocks.optLong("blocked", 0);
        JSONObject window = ses.windowExtras();
        b.ipv6Available = window.optBoolean("ipv6_available", false);
        b.udpAvailable = window.optBoolean("udp_available", false);
        b.windowFilled = window.optBoolean("filled", false);
        b.providersTarget = (int) window.optLong("target_size", 0);
        b.providersDualstack = (int) window.optLong("dualstack", 0);
        b.providersV4Only = (int) window.optLong("v4_only", 0);
        b.providersV6Only = (int) window.optLong("v6_only", 0);
        b.stallReason = window.optString("stall_reason", "");
        String limit = ses.clientLimitStatus();
        if ("client_limit_exceeded".equals(limit)) {
            if (System.currentTimeMillis() - lastClientPruneAt > 60_000L) {
                lastClientPruneAt = System.currentTimeMillis();
                ApiKeyManager.Entry entry = null;
                for (ApiKeyManager.Entry e : keys.list()) {
                    if (e.id.equals(activeKeyId)) {
                        entry = e;
                        break;
                    }
                }
                if (entry != null) pruneClients(entry, keys.prefsFor(entry.id).clientId(), true);
            }
            b.status = TunnelState.Status.CLIENT_LIMIT;
            b.clientLimitRetryAt = ses.clientLimitRetryAt();
            b.message = "Network Anda mencapai batas client bersamaan";
        } else if (b.providersConnected > 0) {
            b.status = TunnelState.Status.CONNECTED;
            if (sessionStartedAt == 0) sessionStartedAt = System.currentTimeMillis();
            connectingSince = 0;
            prefs.wasRunning(true);
            if (lastUsageRx >= 0 && b.rxBytes >= lastUsageRx && b.txBytes >= lastUsageTx) {
                usage.addDelta(b.rxBytes - lastUsageRx, b.txBytes - lastUsageTx);
            }
            lastUsageRx = b.rxBytes;
            lastUsageTx = b.txBytes;
            lostProvidersSince = 0;
            if (!lastHadProviders) {
                lastHadProviders = true;
                usage.addSession();
                if (!lastConnectedForEvents) {
                    lastConnectedForEvents = true;
                    NotificationCenter.connected(app, b.destinationLabel, b.exitIp);
                }
            }
            b.message = s.message != null && s.message.startsWith("Tidak ada IP exit") && s.exitIpCheckedAt > 0 ? s.message : "";
            if (s.exitIpCheckedAt == 0 && !exitIpCheckRunning
                    && System.currentTimeMillis() - lastExitIpAttempt > 15_000L) {
                // first moment of a new connection: publish "connected" now, read the exit IP
                // on a helper thread (it can take a few seconds), then apply the fresh-IP policy
                lastExitIpAttempt = System.currentTimeMillis();
                exitIpCheckRunning = true;
                publish(b.build());
                scheduleTick();
                final boolean viaPro = b.uniqueIpPro;
                final TunnelSession sesRef = ses;
                final int gen = generation.get();
                Thread t = new Thread(() -> {
                    try {
                        applyExitIpCheck(sesRef, gen, viaPro);
                    } catch (Throwable ignored) {
                    } finally {
                        exitIpCheckRunning = false;
                    }
                }, "ur-exit-ip-check");
                t.setDaemon(true);
                t.start();
                return;
            }
        } else if (s.status == TunnelState.Status.CONNECTED) {
            b.status = TunnelState.Status.CONNECTING;
            b.message = "Koneksi terputus, menghubungkan ulang…";
            b.exitIp = "";
            b.exitIpCheckedAt = 0;
            sessionStartedAt = 0;
            lastUsageRx = -1;
            lastUsageTx = -1;
            if (lastHadProviders) lastHadProviders = false;
            if (connectingSince == 0) connectingSince = System.currentTimeMillis();
            speed.reset();
        } else if (ses.windowFailed()) {
            b.status = TunnelState.Status.CONNECTING;
            b.message = "Belum ada provider yang merespons, mencoba lagi…";
        } else if (b.status == TunnelState.Status.STOPPED || b.status == TunnelState.Status.ERROR) {
            b.status = TunnelState.Status.CONNECTING;
            b.message = "Menghubungkan…";
        }
        if (System.currentTimeMillis() - lastCapRead > 5 * 60_000L) readCapNow();
        b.dataCapText = s.dataCapText;
        b.historySize = history.size();
        // dead-exit watch: the chosen exit stopped answering while the phone's own network is fine
        if (ses != null && b.status == TunnelState.Status.CONNECTING
                && !prefs.destinationJson().isEmpty() && ses.providersAdded() == 0) {
            if (lostProvidersSince == 0) lostProvidersSince = System.currentTimeMillis();
            long sinceSwitch = lastAutoSwitchAt == 0 ? Long.MAX_VALUE : System.currentTimeMillis() - lastAutoSwitchAt;
            if (DeadExitPolicy.shouldSwitch(prefs.autoSwitchDeadExit(),
                    System.currentTimeMillis() - lostProvidersSince, sinceSwitch,
                    false, walkRunning, phoneNetworkFine())) {
                lastAutoSwitchAt = System.currentTimeMillis();
                Set<String> tried = new HashSet<>();
                String pin = prefs.pinnedProviderId();
                if (!pin.isEmpty()) tried.add(pin); // never dial the dead exit again
                b.message = app.getString(R.string.auto_switch_started);
                publish(b.build());
                startWalk(generation.get(), tried, false);
            }
        } else if (b.status != TunnelState.Status.CONNECTING) {
            lostProvidersSince = 0;
        }
        if (prefs.hotspotProxy() && ses != null) {
            JSONObject proxy = ses.hotspotProxySnapshot();
            b.hotspotProxyJson = proxy == null ? "" : proxy.toString();
            if (proxy != null) {
                org.json.JSONArray joined = proxy.optJSONObject("devices") == null
                        ? null : proxy.optJSONObject("devices").optJSONArray("connected");
                int count = joined == null ? 0 : joined.length();
                if (lastHotspotDeviceCount >= 0 && count > lastHotspotDeviceCount) {
                    NotificationCenter.hotspotJoin(app, count);
                }
                lastHotspotDeviceCount = count;
            }
        } else {
            b.hotspotProxyJson = "";
            lastHotspotDeviceCount = -1;
        }
        if (b.status == TunnelState.Status.ERROR && s.status != TunnelState.Status.ERROR) {
            NotificationCenter.error(app, b.message == null ? "" : b.message);
        }
        publish(b.build());
        scheduleTick();
    }

    /** Reads the exit address (helper thread) and records it; starts the fresh-IP walk when needed. */
    private void applyExitIpCheck(TunnelSession ses, int gen, boolean viaPro) {
        if (session != ses || gen != generation.get()) return;
        String ip = exitIpSync();
        if (session != ses || gen != generation.get()) return;
        TunnelState.Builder b = base();
        if (!ip.isEmpty()) {
            b.exitIp = ip;
            b.exitIpCheckedAt = System.currentTimeMillis();
            boolean used = history.isUsed(ip, prefs.historyDays());
            b.exitIpFresh = !used;
            boolean policyOpen = !exitPolicySpent;
            exitPolicySpent = true; // decided once per run: fresh, walked, or kept on a reconnect
            if (used && prefs.avoidUsedIp() && policyOpen) {
                b.message = "IP exit sudah pernah dipakai, mencari IP lain…";
                publish(b.build());
                final String currentPin = b.pinnedProviderId;
                TunnelState.Builder r = base();
                r.exitIp = "";
                r.exitIpCheckedAt = 0;
                r.exitIpFresh = false;
                r.message = "Mencari IP exit baru…";
                publish(r.build());
                if (viaPro && rotateAttempts < Math.max(1, prefs.maxAttempts())) {
                    rotateAttempts++;
                    if (ses.rotateUniqueIp()) return; // the window change re-reads the exit
                }
                Set<String> tried = new HashSet<>();
                if (!currentPin.isEmpty()) tried.add(currentPin);
                startWalk(gen, tried, false);
                return;
            }
            history.record(ip);
            b.historySize = history.size();
        } else {
            b.exitIpFresh = false;
            b.message = "IP exit belum terbaca (akan dicoba lagi)";
        }
        publish(b.build());
    }

    private void readCapNow() {
        lastCapRead = System.currentTimeMillis();
        TunnelSession ses = session;
        if (ses == null) return;
        String jwt = currentClientJwt();
        JSONObject cap = Jwt.isUsableClientJwt(jwt) ? provisioner.readDataCap(jwt) : null;
        String text = cap == null ? "" : capText(cap);
        TunnelState.Builder b = base();
        b.dataCapText = text;
        publish(b.build());
    }

    static String capText(JSONObject cap) {
        if (cap == null) return "";
        if (Json.flag(cap, "capped")) {
            String reason = Json.str(cap, "capped_reason");
            if ("monthly".equals(reason)) return "Bulanan: " + BytesFormat.format(Json.num(cap, "monthly_used_byte_count"))
                    + " dari " + BytesFormat.format(Json.num(cap, "monthly_byte_limit")) + " (batas tercapai)";
            if ("total".equals(reason)) return "Total: " + BytesFormat.format(Json.num(cap, "total_used_byte_count"))
                    + " dari " + BytesFormat.format(Json.num(cap, "total_byte_limit")) + " (batas tercapai)";
        }
        JSONObject lim = Json.obj(cap, "monthly_byte_limit");
        boolean noMonthly = lim == null && !cap.has("monthly_byte_limit");
        if (noMonthly) return "Tanpa batas";
        return "Bulanan: " + BytesFormat.format(Json.num(cap, "monthly_used_byte_count"))
                + " dari " + BytesFormat.format(Json.num(cap, "monthly_byte_limit"));
    }

    // ------------------------------------------------------------------ worker: exit IP

    /** Reads the exit address through the tunnel; "" when no echo service answered. */
    private String exitIpSync() {
        TunnelSession ses = session;
        if (ses == null) return "";
        for (String url : IP_ECHO_URLS) {
            TunnelHttp.Request r = new TunnelHttp.Request();
            r.url = url;
            r.timeoutMillis = 12_000;
            r.maxBodyBytes = 64 * 1024;
            try {
                TunnelHttp.Response resp = TunnelHttp.fetch(r, ses::openSocket);
                if (resp.code != 200) continue;
                String ip = parseIp(resp.bodyText(), url.contains("format=json"));
                if (!ip.isEmpty()) return ip;
            } catch (IOException ignored) {
                // try the next service
            }
        }
        return "";
    }

    static String parseIp(String body, boolean json) {
        if (body == null) return "";
        String candidate = "";
        if (json) {
            try {
                candidate = Json.str(new JSONObject(body.trim()), "ip");
            } catch (Exception ignored) {}
        }
        if (candidate.isEmpty()) candidate = body.trim();
        candidate = candidate.split("\\s")[0].trim();
        return isIpLiteral(candidate) ? candidate : "";
    }

    static boolean isIpLiteral(String s) {
        if (s == null || s.isEmpty() || s.length() > 45) return false;
        if (UrlPolicy.parseIpv4(s) != null) return true;
        return s.contains(":") && s.matches("[0-9a-fA-F:.]+") && UrlPolicy.parseIpv6(s) != null;
    }

    /**
     * The "avoid used IP" walk: connect to providers of the destination one at a time, read each
     * exit's address, and keep the first whose address is not in the history. Stops at
     * maxAttempts; when every exit was used, keeps the last one and marks it not fresh.
     */
    private void freshIpWalk(int gen, Set<String> tried, boolean userAsked) {
        TunnelSession ses = session;
        if (ses == null || gen != generation.get() || walkRunning) return;
        walkRunning = true;
        try {
        synchronized (walkLock) {
            if (session != ses || gen != generation.get()) return;
            String destinationJson = prefs.destinationJson();
            String locationId = "";
            boolean best = true;
            try {
                JSONObject d = destinationJson.isEmpty() ? null : new JSONObject(destinationJson);
                locationId = d == null ? "" : Json.str(d, "location_id");
                best = d == null || Json.str(d, "type").isEmpty() || "best_available".equals(Json.str(d, "type"));
            } catch (Exception ignored) {}
            String jwt = currentClientJwt();
            if (!Jwt.isUsableClientJwt(jwt)) return;
            int maxAttempts = Math.max(1, Math.min(prefs.maxAttempts(), 20));
            String lastIp = "";
            String lastProvider = "";
            int attempts = 0;
            while (attempts < maxAttempts && session == ses && gen == generation.get()) {
                List<ProviderEntry> candidates;
                try {
                    candidates = provisioner.findProviders(jwt, locationId, best, 30, new ArrayList<>(tried));
                } catch (Provisioner.ProvisionException e) {
                    break;
                }
                List<ProviderEntry> plan = FreshIpPolicy.plan(candidates, tried, maxAttempts - attempts);
                if (plan.isEmpty()) break;
                ProviderEntry p = plan.get(0);
                tried.add(p.clientId);
                attempts++;
                TunnelState.Builder progress = base();
                progress.status = TunnelState.Status.CONNECTING;
                progress.message = "Mencoba provider " + attempts + "/" + maxAttempts + " (" + p.label() + ")…";
                publish(progress.build());
                try {
                    com.bringyour.sdk.ConnectLocation loc = TunnelSession.toSdkLocation(
                            destinationJson.isEmpty() ? null : new JSONObject(destinationJson));
                    ses.setDestination(loc, p.clientId);
                } catch (Exception e) {
                    continue;
                }
                long waitUntil = System.currentTimeMillis() + WALK_CONNECT_WAIT_MS;
                while (session == ses && gen == generation.get() && System.currentTimeMillis() < waitUntil) {
                    if (ses.providersAdded() > 0) break;
                    sleepQuietly(500);
                }
                if (session != ses || gen != generation.get()) return;
                if (ses.providersAdded() == 0) continue;
                String ip = exitIpSync();
                FreshIpPolicy.Verdict v = FreshIpPolicy.verdict(ip, history.isUsed(ip, prefs.historyDays()), prefs.avoidUsedIp());
                if (v == FreshIpPolicy.Verdict.ACCEPT) {
                    history.record(ip);
                    prefs.pinnedProviderId(p.clientId);
                    TunnelState.Builder done = base();
                    done.status = TunnelState.Status.CONNECTED;
                    done.exitIp = ip;
                    done.exitIpCheckedAt = System.currentTimeMillis();
                    done.exitIpFresh = true;
                    done.providersConnected = ses.providersAdded();
                    done.providerLabel = ses.providerLabel();
                    done.message = userAsked ? "IP exit baru" : "";
                    publish(done.build());
                    if (!userAsked) NotificationCenter.exitSwitched(app, ip, p.label());
                    return;
                }
                lastIp = ip;
                lastProvider = p.clientId;
            }
            TunnelState.Builder end = base();
            if (session == ses && ses.providersAdded() > 0) {
                end.status = TunnelState.Status.CONNECTED;
                end.exitIp = lastIp;
                end.exitIpCheckedAt = lastIp.isEmpty() ? 0 : System.currentTimeMillis();
                end.exitIpFresh = false;
                if (!lastProvider.isEmpty()) prefs.pinnedProviderId(lastProvider);
                end.message = lastIp.isEmpty()
                        ? "IP exit baru belum terverifikasi"
                        : "Tidak ada IP exit yang belum dipakai di lokasi ini (" + attempts + " percobaan). IP saat ini sudah pernah dipakai.";
            } else {
                end.status = TunnelState.Status.CONNECTING;
                end.message = "Menghubungkan…";
            }
            publish(end.build());
        }
        } finally {
            walkRunning = false;
        }
    }

    /**
     * Whether the phone's own network can reach the internet — anything but the VPN transport.
     * The dead-exit switch only fires when the link is fine, so a broken Wi-Fi or a dead SIM
     * never counts as a dead exit. Unreadable state counts as fine: this is a guard, not a veto.
     */
    private boolean phoneNetworkFine() {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            for (android.net.Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null) continue;
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    return true; // a live non-VPN network with internet: the link is not the problem
                }
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ state publishing

    private TunnelState.Builder base() {
        TunnelState s = state.get();
        TunnelState.Builder b = new TunnelState.Builder();
        b.status = s.status;
        b.message = s.message;
        b.clientId = prefs.clientId();
        b.installationId = installationId();
        b.exitIp = s.exitIp;
        b.exitIpFresh = s.exitIpFresh;
        b.exitIpCheckedAt = s.exitIpCheckedAt;
        b.destinationJson = prefs.destinationJson();
        b.destinationLabel = destinationLabel(b.destinationJson);
        b.destinationBest = destinationIsBest(b.destinationJson);
        b.pinnedProviderId = prefs.pinnedProviderId();
        b.providersConnected = s.providersConnected;
        b.providerLabel = s.providerLabel;
        b.rxBytes = s.rxBytes;
        b.txBytes = s.txBytes;
        b.sharedBytes = s.sharedBytes;
        b.avoidUsedIp = prefs.avoidUsedIp();
        b.uniqueIpPro = s.uniqueIpPro;
        b.clientLimitRetryAt = s.clientLimitRetryAt;
        b.dataCapText = s.dataCapText;
        b.historySize = history.size();
        b.activeKeyId = s.activeKeyId;
        b.activeKeyLabel = s.activeKeyLabel;
        b.networkName = s.networkName;
        b.downBitsPerSecond = s.downBitsPerSecond;
        b.upBitsPerSecond = s.upBitsPerSecond;
        b.sdkDownBitsPerSecond = s.sdkDownBitsPerSecond;
        b.sdkUpBitsPerSecond = s.sdkUpBitsPerSecond;
        b.downQueueDelayMillis = s.downQueueDelayMillis;
        b.upQueueDelayMillis = s.upQueueDelayMillis;
        b.downQuality = s.downQuality;
        b.upQuality = s.upQuality;
        b.dnsBlockedCount = s.dnsBlockedCount;
        b.blockAllowedCount = s.blockAllowedCount;
        b.blockBlockedCount = s.blockBlockedCount;
        b.ipv6Available = s.ipv6Available;
        b.udpAvailable = s.udpAvailable;
        b.windowFilled = s.windowFilled;
        b.providersTarget = s.providersTarget;
        b.providersDualstack = s.providersDualstack;
        b.providersV4Only = s.providersV4Only;
        b.providersV6Only = s.providersV6Only;
        b.stallReason = s.stallReason;
        b.sessionStartedAt = sessionStartedAt;
        b.providerDetailsJson = s.providerDetailsJson;
        b.connectingSince = connectingSince;
        b.deviceVpnActive = deviceVpnActive;
        b.deviceVpnError = deviceVpnError;
        b.deviceVpnEnabled = prefs.deviceVpn();
        b.hotspotProxyJson = state.get().hotspotProxyJson;
        return b;
    }

    /** Whether the destination is the network's best-available choice (no place pinned). */
    static boolean destinationIsBest(String json) {
        if (json == null || json.isEmpty()) return true;
        try {
            JSONObject d = new JSONObject(json);
            String type = Json.str(d, "type");
            return type.isEmpty() || "best_available".equals(type);
        } catch (Exception e) {
            return true;
        }
    }

    static String destinationLabel(String json) {
        if (json == null || json.isEmpty()) return "Terbaik tersedia";
        try {
            JSONObject d = new JSONObject(json);
            String type = Json.str(d, "type");
            if (type.isEmpty() || "best_available".equals(type)) return "Terbaik tersedia";
            String name = Json.str(d, "name");
            String country = Json.str(d, "country");
            String code = Json.str(d, "country_code").toUpperCase(Locale.ROOT);
            if ("country".equals(type)) return name + (code.isEmpty() ? "" : " (" + code + ")");
            return name + (country.isEmpty() ? "" : ", " + country) + (code.isEmpty() ? "" : " (" + code + ")");
        } catch (Exception e) {
            return "Terbaik tersedia";
        }
    }

    private void publish(TunnelState next) {
        String key = next.toJson().toString();
        if (key.equals(lastPublished)) return;
        lastPublished = key;
        state.set(next);
        main.post(() -> {
            List<Listener> copy;
            synchronized (listeners) {
                copy = new ArrayList<>(listeners);
            }
            for (Listener l : copy) {
                try {
                    l.onState(next);
                } catch (Throwable ignored) {}
            }
        });
    }

    private String appVersion() {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }
}
