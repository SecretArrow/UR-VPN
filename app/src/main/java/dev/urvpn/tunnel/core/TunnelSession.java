package dev.urvpn.tunnel.core;

import com.bringyour.sdk.ClientLimitStatus;
import com.bringyour.sdk.ClientLimitStatusChangeListener;
import com.bringyour.sdk.ConnectLocation;
import com.bringyour.sdk.ConnectLocationId;
import com.bringyour.sdk.ConnectedProviderLocation;
import com.bringyour.sdk.ConnectedProviderLocationChangeListener;
import com.bringyour.sdk.ConnectedProviderLocationList;
import com.bringyour.sdk.ContractStatus;
import com.bringyour.sdk.ContractStatusChangeListener;
import com.bringyour.sdk.DeviceLocal;
import com.bringyour.sdk.ExitFilterStatusChangeListener;
import com.bringyour.sdk.Id;
import com.bringyour.sdk.JwtRefreshListener;
import com.bringyour.sdk.NetworkSpace;
import com.bringyour.sdk.NetworkSpaceManager;
import com.bringyour.sdk.NetworkSpaceValues;
import com.bringyour.sdk.PerformanceProfile;
import com.bringyour.sdk.ProviderSpec;
import com.bringyour.sdk.ProviderSpecList;
import com.bringyour.sdk.ProvideModeChangeListener;
import com.bringyour.sdk.Sdk;
import com.bringyour.sdk.Socket;
import com.bringyour.sdk.SocketTLSOptions;
import com.bringyour.sdk.Sub;
import com.bringyour.sdk.WindowStatus;
import com.bringyour.sdk.WindowStatusChangeListener;
import com.bringyour.sdk.WindowSizeSettings;
import com.bringyour.hotspot.Hotspot;
import com.bringyour.hotspot.HotspotInterfaceList;
import com.bringyour.hotspot.HotspotProxy;
import com.bringyour.sdk.HotspotProxyDevices;
import com.bringyour.sdk.HotspotProxyStatus;
import com.bringyour.sdk.HotspotProxyDeviceList;
import com.bringyour.sdk.HotspotProxyBlockedDeviceList;
import com.bringyour.sdk.HotspotProxyEndpointList;

import dev.urvpn.tunnel.util.Json;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One running URnetwork device: the network space, the local device for this installation's
 * client, and the listeners that report what it does. The device carries only this app's own
 * traffic; it never provides (see {@link #applySafety}) and needs no VpnService.
 *
 * Every method is called from the controller's worker thread. SDK listeners run on SDK threads,
 * so they only hand work back through {@link Callbacks}.
 */
final class TunnelSession {
    interface Callbacks {
        void jwtRefreshed(String jwt);

        void authLogout(String cause);

        void windowChanged();

        void providersChanged();

        void contractChanged();

        void clientLimitChanged();

        void exitFilterChanged(String status);

        /** Fired if the device ever reports a provide mode other than "none". */
        void shareModeViolated();

        /** Fired when the hotspot proxy's status or its devices change. */
        void hotspotProxyChanged();
    }

    static final String PROVIDE_MODE_NONE = "none";

    private final NetworkSpaceManager manager;
    private final DeviceLocal device;
    private final List<Sub> subs = new ArrayList<>();
    private HotspotProxy hotspotProxy;
    /** The last tether-interface report the proxy received ({@link #describeInterfaces}); null until one. */
    private volatile String interfacesReported;
    private volatile boolean closed;

    private TunnelSession(NetworkSpaceManager manager, DeviceLocal device) {
        this.manager = manager;
        this.device = device;
    }

    /**
     * Opens the device for a client JWT. Throws {@link SdkException} when the SDK is unavailable
     * and {@link SecurityException} when the no-share guarantees cannot be established; in both
     * cases everything opened so far is closed again.
     */
    static TunnelSession open(String clientJwt, String instanceId, String appVersion, File logDir,
                              boolean blockerEnabled, boolean singleExit, boolean hotspotProxyEnabled,
                              Callbacks cb) throws SdkException, SecurityException {
        NetworkSpaceManager manager = null;
        DeviceLocal device = null;
        try {
            if (logDir != null) {
                try {
                    Sdk.setLogDir(logDir.getAbsolutePath());
                } catch (Throwable ignored) {
                    // logging is optional
                }
            }
            manager = Sdk.newNetworkSpaceManagerNoStorage();
            if (manager == null) throw new SdkException("SDK: tidak ada network space manager");
            NetworkSpaceValues values = new NetworkSpaceValues();
            values.setMigrationHostName("bringyour.com");
            NetworkSpace space = manager.updateNetworkSpaceValues(Sdk.newNetworkSpaceKey("ur.network", "main"), values);
            if (space == null || space.getApi() == null) throw new SdkException("SDK: network space tidak tersedia");
            space.getApi().setByJwt(clientJwt);
            Id instance = Sdk.parseId(instanceId);
            if (instance == null) throw new SdkException("SDK: instance id tidak valid");
            device = Sdk.newDeviceLocalWithDefaults(space, clientJwt,
                    "UR VPN Tunnel", "urvpn-android/tunnel", appVersion, instance, false);
            if (device == null) throw new SdkException("SDK: device tidak dibuat");

            TunnelSession s = new TunnelSession(manager, device);
            s.applySafety(blockerEnabled, singleExit, false);
            s.addListeners(cb);
            s.openHotspotProxy(hotspotProxyEnabled, cb);
            return s;
        } catch (SecurityException e) {
            closeQuietly(device, manager);
            throw e;
        } catch (SdkException e) {
            closeQuietly(device, manager);
            throw e;
        } catch (Throwable t) {
            closeQuietly(device, manager);
            throw new SdkException("SDK tidak tersedia: " + t.getClass().getSimpleName(), t);
        }
    }

    /**
     * The no-share and privacy guarantees, applied before the device connects anywhere:
     * provide mode none, provide paused, no extender, no direct (real-IP-exposing) paths,
     * post-quantum sessions only, and optionally a window of exactly one exit so the exit IP
     * is deterministic. Verified after applying; a mismatch is a security failure.
     */
    private void applySafety(boolean blockerEnabled, boolean singleExit, boolean routeLocal) {
        call(() -> device.setProvideMode(0));                 // ProvideModeNone
        call(() -> device.setProvidePaused(true));
        call(() -> device.setProvideExtender(false));
        call(() -> device.setProvideExtenderPortMapping(false));
        // routeLocal is "allow local traffic when disconnected": on, a packet the tunnel has no
        // destination for leaves the phone on the carrier's own route, in the clear, with the
        // real address. Off is the kill switch: the SDK drops such packets itself. It is off,
        // whatever the hotspot switch says.
        call(() -> device.setRouteLocal(false));

        PerformanceProfile loaded = Sdk.defaultPerformanceProfile();
        final PerformanceProfile profile = loaded == null ? new PerformanceProfile() : loaded;
        profile.setAllowDirect(false);
        profile.setPostQuantumEncryption(true);
        profile.setResidentialOnly(false);
        profile.setUniqueIp(false);
        if (singleExit) {
            WindowSizeSettings ws = new WindowSizeSettings();
            ws.setWindowSizeMin(1);
            ws.setWindowSizeMax(1);
            profile.setWindowSize(ws);
        } else if (profile.getWindowSize() != null) {
            profile.setWindowSize(null);
        }
        call(() -> device.setPerformanceProfile(profile));
        call(() -> device.setBlockerEnabled(blockerEnabled));
        call(() -> device.setAutoSave(false));
        applyDnsResilience();

        verifySafety();
    }

    /**
     * DNS that answers at once. The live sessions showed the stock resolver stalling: under
     * post-quantum it refuses Quad9 and DNS.SB (only Cloudflare offers a hybrid key exchange)
     * and then waits some thirty seconds on Cloudflare's handshake inside the tunnel, so the
     * first lookups after a connect timed out. Lookups now go out as plain DNS carried inside
     * the tunnel — encrypted by the tunnel itself, invisible to the carrier and the local
     * network, and the exit sees them like any other traffic — which is also the shape of the
     * SDK's own regional presets for networks where DoH fails. The phone's own resolver stays
     * as the last resort for the moments before the tunnel carries anything.
     */
    private void applyDnsResilience() {
        try {
            com.bringyour.sdk.DnsResolverSettings dns = device.getDnsResolverSettings();
            if (dns == null) dns = new com.bringyour.sdk.DnsResolverSettings();
            dns.setEnableRemoteDoh(false);
            dns.setEnableLocalDoh(false);
            dns.setEnableRemoteDns(true);
            dns.setEnableLocalDns(true);
            device.setDnsResolverSettings(dns);
        } catch (Throwable t) {
            // the SDK's defaults still resolve
        }
    }

    /** The resolver in force, for diagnostics; empty when the device has none. */
    String dnsSettingsJson() {
        try {
            com.bringyour.sdk.DnsResolverSettings d = device.getDnsResolverSettings();
            if (d == null) return "";
            return new org.json.JSONObject()
                    .put("preset", d.getPresetId() == null ? "" : d.getPresetId())
                    .put("remote_doh", d.getEnableRemoteDoh())
                    .put("local_doh", d.getEnableLocalDoh())
                    .put("remote_dns", d.getEnableRemoteDns())
                    .put("local_dns", d.getEnableLocalDns())
                    .put("fallback", d.getEnableFallback())
                    .toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Throws when the device is not in the safe state. */
    void verifySafety() throws SecurityException {
        final int mode;
        final boolean providing;
        final boolean direct;
        final boolean pq;
        try {
            mode = (int) device.getProvideMode();
            providing = device.getProvideEnabled();
            PerformanceProfile p = device.getPerformanceProfile();
            direct = p != null && p.getAllowDirect();
            pq = p == null || p.getPostQuantumEncryption();
        } catch (Throwable t) {
            throw new SecurityException("pemeriksaan mode aman gagal: " + t.getClass().getSimpleName());
        }
        if (mode != 0 || providing) {
            throw new SecurityException("mode berbagi koneksi tidak padam");
        }
        if (direct || !pq) {
            throw new SecurityException("profil privasi tidak diterapkan");
        }
    }

    private void addListeners(Callbacks cb) {
        subs.add(device.addJwtRefreshListener(new JwtRefreshListener() {
            @Override
            public void jwtRefreshed(String jwt) {
                if (!closed && jwt != null && !jwt.isEmpty()) cb.jwtRefreshed(jwt);
            }
        }));
        subs.add(device.addAuthLogoutListener(() -> {
            if (!closed) cb.authLogout(safeLogoutCause());
        }));
        subs.add(device.addWindowStatusChangeListener(new WindowStatusChangeListener() {
            @Override
            public void windowStatusChanged(WindowStatus windowStatus) {
                if (!closed) cb.windowChanged();
            }
        }));
        subs.add(device.addConnectedProviderLocationChangeListener(new ConnectedProviderLocationChangeListener() {
            @Override
            public void connectedProviderLocationsChanged() {
                if (!closed) cb.providersChanged();
            }
        }));
        subs.add(device.addContractStatusChangeListener(new ContractStatusChangeListener() {
            @Override
            public void contractStatusChanged(ContractStatus contractStatus) {
                if (!closed) cb.contractChanged();
            }
        }));
        subs.add(device.addClientLimitStatusChangeListener(new ClientLimitStatusChangeListener() {
            @Override
            public void clientLimitStatusChanged(ClientLimitStatus status) {
                if (!closed) cb.clientLimitChanged();
            }
        }));
        subs.add(device.addExitFilterStatusChangeListener(new ExitFilterStatusChangeListener() {
            @Override
            public void exitFilterStatusChanged(String status) {
                if (!closed) cb.exitFilterChanged(status == null ? "" : status);
            }
        }));
        subs.add(device.addProvideModeChangeListener(new ProvideModeChangeListener() {
            @Override
            public void provideModeChanged(long provideMode) {
                if (!closed && provideMode != 0) cb.shareModeViolated();
            }
        }));
    }

    private String safeLogoutCause() {
        try {
            String c = device.getAuthLogoutCause();
            return c == null ? "" : c;
        } catch (Throwable t) {
            return "";
        }
    }

    boolean isClosed() {
        return closed;
    }

    DeviceLocal device() {
        return device;
    }

    /** Providers currently added to the window; 0 before the window exists. */
    int providersAdded() {
        try {
            WindowStatus ws = device.getWindowStatus();
            return ws == null ? 0 : (int) ws.getProviderStateAdded();
        } catch (Throwable t) {
            return 0;
        }
    }

    boolean windowFailed() {
        try {
            WindowStatus ws = device.getWindowStatus();
            return ws != null && ws.getFailed();
        } catch (Throwable t) {
            return false;
        }
    }

    /** "" or "client_limit_exceeded". */
    String clientLimitStatus() {
        try {
            ClientLimitStatus s = device.getClientLimitStatus();
            return s == null || s.getStatus() == null ? "" : s.getStatus();
        } catch (Throwable t) {
            return "";
        }
    }

    long clientLimitRetryAt() {
        try {
            ClientLimitStatus s = device.getClientLimitStatus();
            return s == null ? 0 : s.getRetryTime();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Where the connected providers are: "Jakarta, Indonesia · Bandung, Indonesia". */
    String providerLabel() {
        try {
            ConnectedProviderLocationList list = device.getConnectedProviderLocations();
            int n = list == null ? 0 : (int) list.len();
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (int i = 0; i < n && shown < 4; i++) {
                ConnectedProviderLocation l = list.get(i);
                if (l == null) continue;
                String place = !l.getCity().isEmpty() ? l.getCity() : (!l.getRegion().isEmpty() ? l.getRegion() : l.getCountry());
                if (place.isEmpty()) place = "provider";
                if (sb.length() > 0) sb.append(" · ");
                sb.append(place);
                shown++;
            }
            if (n > shown) sb.append(" +").append(n - shown);
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Human labels for each connected provider, for the UI list. */
    List<String> providerLabels() {
        List<String> out = new ArrayList<>();
        try {
            ConnectedProviderLocationList list = device.getConnectedProviderLocations();
            int n = list == null ? 0 : (int) list.len();
            for (int i = 0; i < n; i++) {
                ConnectedProviderLocation l = list.get(i);
                if (l == null) continue;
                String place = !l.getCity().isEmpty() ? l.getCity() : (!l.getRegion().isEmpty() ? l.getRegion() : l.getCountry());
                String code = l.getCountryCode();
                out.add((place.isEmpty() ? "provider" : place) + (code.isEmpty() ? "" : ", " + code.toUpperCase()));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** Bytes received through the tunnel (ingress to this device). */
    long rxBytes() {
        try {
            return device.getIngressContractStats().getContractUsedByteCount();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Bytes sent through the tunnel (egress from this device). */
    long txBytes() {
        try {
            return device.getEgressContractStats().getContractUsedByteCount();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Bytes carried for other users. Always 0: this device does not provide. */
    long sharedBytes() {
        try {
            return device.getProviderIngressContractStats().getContractUsedByteCount()
                    + device.getProviderEgressContractStats().getContractUsedByteCount();
        } catch (Throwable t) {
            return 0;
        }
    }

    boolean postQuantum() {
        try {
            PerformanceProfile p = device.getPerformanceProfile();
            return p == null || p.getPostQuantumEncryption();
        } catch (Throwable t) {
            return false;
        }
    }

    boolean allowDirect() {
        try {
            PerformanceProfile p = device.getPerformanceProfile();
            return p != null && p.getAllowDirect();
        } catch (Throwable t) {
            return false;
        }
    }

    String exitFilterStatus() {
        try {
            String s = device.getExitFilterStatus();
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Sets the destination: a place (best available / country / region / city). */
    void setDestination(ConnectLocation location) throws SdkException {
        try {
            device.setConnectLocationChecked(location);
        } catch (Throwable t) {
            throw new SdkException("lokasi ditolak: " + safe(t), t);
        }
    }

    /** Pins the connection to one provider inside the destination. */
    void setDestination(ConnectLocation location, String providerClientId) throws SdkException {
        try {
            Id id = Sdk.parseId(providerClientId);
            if (id == null) throw new SdkException("provider id tidak valid");
            ProviderSpec spec = new ProviderSpec();
            spec.setClientId(id);
            ProviderSpecList specs = Sdk.newProviderSpecList();
            specs.add(spec);
            device.setDestination(location, specs);
        } catch (SdkException e) {
            throw e;
        } catch (Throwable t) {
            throw new SdkException("provider ditolak: " + safe(t), t);
        }
    }

    /** Asks for a different set of providers for the current destination. */
    void shuffle() {
        call(() -> device.shuffle());
    }

    /** UR Pro: moves the unique exit to a new one. False when not on Pro or nothing to rotate. */
    boolean rotateUniqueIp() {
        try {
            return device.rotateUniqueIp();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Whether the platform granted the device a unique exit (UR Pro); false on a free plan. */
    boolean uniqueIpEngaged() {
        try {
            String s = device.getUniqueIpRotationState();
            return s != null && !s.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /** UR Pro: switches the SDK's own Unique IP on. The platform refuses it on a free plan. */
    void setUniqueIp(boolean on) throws SdkException {
        try {
            PerformanceProfile p = device.getPerformanceProfile();
            if (p == null) p = Sdk.defaultPerformanceProfile();
            p.setUniqueIp(on);
            p.setAllowDirect(false);
            p.setPostQuantumEncryption(true);
            device.setPerformanceProfile(p);
        } catch (Throwable t) {
            throw new SdkException("unique ip gagal: " + safe(t), t);
        }
    }

    void setBlockerEnabled(boolean on) {
        call(() -> device.setBlockerEnabled(on));
    }

    void setAppBackgrounded(boolean backgrounded) {
        call(() -> device.setAppBackgrounded(backgrounded));
    }

    /** Opens a socket through the tunnel; the only network path the app's traffic ever takes. */
    Socket openSocket(String address, boolean tls, String host, long timeoutMillis) throws SdkException {
        try {
            SocketTLSOptions options = tls ? new SocketTLSOptions() : null;
            if (options != null) options.setServerName(host);
            Socket s = device.openSocket("tcp", address, timeoutMillis, options);
            if (s == null) throw new SdkException("socket tidak dibuka");
            return s;
        } catch (SdkException e) {
            throw e;
        } catch (Throwable t) {
            throw new SdkException("tunel: " + safe(t), t);
        }
    }

    // ------------------------------------------------------------------ platform VPN (TUN)

    /** The address the TUN interface should carry (the SDK adapts it to the phone's subnets). */
    String tunnelLocalAddress() {
        try {
            String a = device.tunnelLocalAddress();
            return a == null ? "" : a;
        } catch (Throwable t) {
            return "";
        }
    }

    String tunnelLocalAddressIpv6() {
        try {
            String a = device.tunnelLocalAddressIpv6();
            return a == null ? "" : a;
        } catch (Throwable t) {
            return "";
        }
    }

    /** The plain-DNS addresses the TUN should use; the SDK's resolver sits behind them. */
    List<String> tunnelDnsAddresses(boolean ipv6) {
        try {
            com.bringyour.sdk.StringList l = ipv6
                    ? device.tunnelDnsAddressesIpv6() : device.tunnelDnsAddressesIpv4();
            int n = l == null ? 0 : (int) l.len();
            List<String> out = new ArrayList<>(Math.max(1, n));
            for (int i = 0; i < n; i++) {
                String a = l.get(i);
                if (a != null && !a.isEmpty()) out.add(a);
            }
            return out;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    /** Tells the SDK the system tunnel (the VpnService interface) is up / down. */
    void setTunnelStarted(boolean on) {
        call(() -> device.setTunnelStarted(on));
    }

    /** Sends one TUN packet into the network (the SDK NATs the flow through the exits). */
    boolean sendPacket(byte[] packet, int len) {
        if (packet == null || len <= 0 || len > packet.length) return false;
        try {
            return device.sendPacket(packet, len);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Registers the TUN return path; the packets the network sends back arrive on it. */
    Sub addReceivePacket(com.bringyour.sdk.ReceivePacket listener) throws SdkException {
        try {
            Sub sub = device.addReceivePacket(listener);
            if (sub == null) throw new SdkException("receive path tidak tersedia");
            subs.add(sub);
            return sub;
        } catch (SdkException e) {
            throw e;
        } catch (Throwable t) {
            throw new SdkException("receive path gagal: " + safe(t), t);
        }
    }

    /** One connected provider with every detail the SDK reports, for the dashboard. */
    static JSONObject providerDetail(ConnectedProviderLocation l) {
        JSONObject o = new JSONObject();
        try {
            o.put("client_id", l.getClientId() == null ? "" : l.getClientId().string());
            o.put("city", l.getCity());
            o.put("region", l.getRegion());
            o.put("country", l.getCountry());
            o.put("country_code", l.getCountryCode());
            o.put("ip_family_label", l.getIpFamilyLabel());
            o.put("connected_since", l.getConnectedSinceMillis());
            o.put("extender_ips", l.getExtenderIps());
            o.put("has_location", l.getHasLocation());
            if (l.getHasCityCoordinates()) {
                o.put("lat", l.getCityLat());
                o.put("lon", l.getCityLon());
            }
        } catch (Throwable ignored) {}
        return o;
    }

    /** The connected providers with details, newest first; empty array when nothing is connected. */
    JSONArray providerDetails() {
        JSONArray out = new JSONArray();
        try {
            ConnectedProviderLocationList list = device.getConnectedProviderLocations();
            int n = list == null ? 0 : (int) list.len();
            for (int i = 0; i < n; i++) {
                ConnectedProviderLocation l = list.get(i);
                if (l != null) out.put(providerDetail(l));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** The SDK's own transport measurements: bits per second up/down, queue delays, quality. */
    JSONObject transportDelay() {
        JSONObject o = new JSONObject();
        try {
            com.bringyour.sdk.TransportDelay d = device.getTransportDelay();
            if (d != null) {
                o.put("down_bps", d.getDownBitsPerSecond());
                o.put("up_bps", d.getUpBitsPerSecond());
                o.put("down_queue_delay_ms", d.getDownQueueDelayMillis());
                o.put("up_queue_delay_ms", d.getUpQueueDelayMillis());
                o.put("down_quality", d.getDownQuality());
                o.put("up_quality", d.getUpQuality());
                o.put("fallback", d.getFallback());
                o.put("no_network", d.getNoNetwork());
            }
        } catch (Throwable ignored) {}
        return o;
    }

    /** Packet counters of the tunnel: remote/local ingress/egress bytes and packets. */
    JSONObject packetStats() {
        JSONObject o = new JSONObject();
        try {
            com.bringyour.sdk.PacketStats p = device.getPacketStats();
            if (p != null) {
                o.put("remote_ingress_bytes", p.getRemoteIngressByteCount());
                o.put("remote_egress_bytes", p.getRemoteEgressByteCount());
                o.put("local_ingress_bytes", p.getLocalIngressByteCount());
                o.put("local_egress_bytes", p.getLocalEgressByteCount());
                o.put("remote_ingress_packets", p.getRemoteIngressPacketCount());
                o.put("remote_egress_packets", p.getRemoteEgressPacketCount());
            }
        } catch (Throwable ignored) {}
        return o;
    }

    /** Blocker counters: allowed/blocked and the blocked DNS lookups. */
    JSONObject blockStats() {
        JSONObject o = new JSONObject();
        try {
            com.bringyour.sdk.BlockStats b = device.getBlockStats();
            if (b != null) {
                o.put("allowed", b.getAllowedCount());
                o.put("blocked", b.getBlockedCount());
            }
            o.put("dns_blocked", device.getDnsBlockedCount());
        } catch (Throwable ignored) {}
        return o;
    }

    /** Window composition: IPv6/UDP availability, the target and the address families. */
    JSONObject windowExtras() {
        JSONObject o = new JSONObject();
        try {
            WindowStatus ws = device.getWindowStatus();
            if (ws != null) {
                o.put("ipv6_available", ws.getIpv6Available());
                o.put("udp_available", ws.getUdpAvailable());
                o.put("filled", ws.getFilled());
                o.put("target_size", ws.getTargetSize());
                o.put("dualstack", ws.getProviderDualstackCount());
                o.put("v4_only", ws.getProviderV4OnlyCount());
                o.put("v6_only", ws.getProviderV6OnlyCount());
                o.put("stall_reason", ws.getStallReason());
            }
        } catch (Throwable ignored) {}
        return o;
    }

    // ------------------------------------------------------------------ hotspot proxy

    /**
     * Attaches the SDK's hotspot proxy to this device and turns it on when asked. The proxy shares
     * this device's tunnel with the gadgets on the phone's hotspot or usb tethering: they set an
     * HTTP or SOCKS5 proxy with the proxy's credentials and their traffic leaves through this
     * client's exit providers. It consumes the network (every gadget rides this one client); it
     * never provides ours.
     */
    private void openHotspotProxy(boolean enabled, Callbacks cb) {
        try {
            hotspotProxy = Hotspot.newHotspotProxyWithDefaults(device);
            if (hotspotProxy != null) {
                subs.add(hotspotProxy.addStatusChangeListener(() -> {
                    if (!closed) cb.hotspotProxyChanged();
                }));
                subs.add(hotspotProxy.addDevicesChangeListener(devices -> {
                    if (!closed) cb.hotspotProxyChanged();
                }));
            }
            call(() -> device.setHotspotProxyEnabled(enabled));
        } catch (Throwable t) {
            hotspotProxy = null;
            // the proxy is an extra leg: without it everything else still runs
        }
    }

    /** Turns the hotspot proxy on or off while the session runs. */
    void setHotspotProxyEnabled(boolean on) {
        call(() -> device.setHotspotProxyEnabled(on));
    }


    /** The phone's network changed: let the SDK re-evaluate its routes right away. */
    void networkChanged() {
        call(() -> device.networkChanged());
    }

    /**
     * Reports the current tether interfaces (the service re-reports them as they change, and
     * on a slow poll for the vendors that name the hotspot without a broadcast). Only a report
     * that differs from the last one reaches the proxy, and nothing else is told: the SDK
     * answers {@code networkChanged} by closing and re-dialing every provider connection, so
     * the earlier re-report on every poll tore the tunnel down every ten seconds and cut
     * whatever was in flight. The proxy takes the downstreams from its own interface list, as
     * in URnetwork's own app.
     */
    void updateHotspotInterfaces(HotspotInterfaceList interfaces) {
        HotspotProxy p = hotspotProxy;
        if (p == null) return;
        String report = describeInterfaces(interfaces);
        if (report.equals(interfacesReported)) return; // null until the first report
        interfacesReported = report;
        call(() -> p.setInterfaces(interfaces));
    }

    /** The report as comparable text: names, roles and addresses in order. */
    private static String describeInterfaces(HotspotInterfaceList interfaces) {
        StringBuilder out = new StringBuilder();
        int n = interfaces == null ? 0 : (int) interfaces.len();
        for (int i = 0; i < n; i++) {
            com.bringyour.hotspot.HotspotInterface iface = interfaces.get(i);
            out.append(iface.getName()).append(iface.getTethered() ? "T" : "t").append(iface.getUpstream() ? "U" : "u");
            com.bringyour.sdk.StringList addresses = iface.getAddresses();
            int a = addresses == null ? 0 : (int) addresses.len();
            for (int j = 0; j < a; j++) out.append(' ').append(addresses.get(j));
            out.append(';');
        }
        return out.toString();
    }

    /** The proxy's status and devices in one object for the dashboard; null when unavailable. */
    JSONObject hotspotProxySnapshot() {
        try {
            HotspotProxyStatus s = device.getHotspotProxyStatus();
            if (s == null || !s.getAvailable()) return null;
            JSONObject out = new JSONObject();
            out.put("enabled", s.getEnabled());
            out.put("listening", s.getListening());
            out.put("error", s.getErrorId() == null ? "" : s.getErrorId());
            out.put("username", s.getUsername());
            out.put("password", s.getPassword());
            JSONArray eps = new JSONArray();
            HotspotProxyEndpointList list = s.getEndpoints();
            int n = list == null ? 0 : (int) list.len();
            for (int i = 0; i < n; i++) {
                com.bringyour.sdk.HotspotProxyEndpoint e = list.get(i);
                if (e == null) continue;
                eps.put(new JSONObject()
                        .put("interface", e.getInterfaceName())
                        .put("host", e.getHost())
                        .put("http_port", e.getHttpPort())
                        .put("socks_port", e.getSocksPort())
                        .put("http_url", e.getHttpProxyUrl())
                        .put("socks_url", e.getSocksProxyUrl()));
            }
            out.put("endpoints", eps);
            HotspotProxyDevices d = device.getHotspotProxyDevices();
            if (d != null) {
                JSONObject devices = new JSONObject();
                devices.put("bytes_up", d.getTotalBytesUp());
                devices.put("bytes_down", d.getTotalBytesDown());
                devices.put("max_devices", d.getMaxDeviceCount());
                devices.put("notify_on_join", d.getNotifyOnJoin());
                devices.put("connected", deviceList(d.getConnected(), false));
                devices.put("blocked", deviceList(d.getBlocked(), true));
                out.put("devices", devices);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONArray deviceList(Object list, boolean blocked) {
        JSONArray out = new JSONArray();
        try {
            if (blocked) {
                HotspotProxyBlockedDeviceList l = (HotspotProxyBlockedDeviceList) list;
                int n = l == null ? 0 : (int) l.len();
                for (int i = 0; i < n; i++) {
                    com.bringyour.sdk.HotspotProxyBlockedDevice d = l.get(i);
                    if (d == null) continue;
                    out.put(new JSONObject()
                            .put("id", d.getDeviceId())
                            .put("address", d.getAddress())
                            .put("label", d.getLabel())
                            .put("name", d.getDisplayName())
                            .put("blocked", true));
                }
            } else {
                HotspotProxyDeviceList l = (HotspotProxyDeviceList) list;
                int n = l == null ? 0 : (int) l.len();
                for (int i = 0; i < n; i++) {
                    com.bringyour.sdk.HotspotProxyDevice d = l.get(i);
                    if (d == null) continue;
                    out.put(new JSONObject()
                            .put("id", d.getDeviceId())
                            .put("address", d.getAddress())
                            .put("label", d.getLabel())
                            .put("name", d.getDisplayName())
                            .put("bytes_up", d.getBytesUp())
                            .put("bytes_down", d.getBytesDown())
                            .put("rate_up", d.getRateUp())
                            .put("rate_down", d.getRateDown())
                            .put("connections", d.getConnectionCount()));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** Cuts a hotspot gadget off (it stays blocked until allowed again). */
    void hotspotProxyDisconnect(String deviceId) {
        call(() -> device.disconnectHotspotProxyDevice(deviceId));
    }

    /** Lifts a gadget's block. */
    void hotspotProxyAllow(String deviceId) {
        call(() -> device.allowHotspotProxyDevice(deviceId));
    }

    /** New proxy credentials: every gadget re-signs in with them. */
    void hotspotProxyRegenerate() {
        call(() -> device.regenerateHotspotProxyCredentials());
    }

    /** Closes the subscriptions, then the device, then the manager. Idempotent. */
    void close() {
        if (closed) return;
        closed = true;
        HotspotProxy proxy = hotspotProxy;
        hotspotProxy = null;
        if (proxy != null) {
            try {
                proxy.close();
            } catch (Throwable ignored) {}
        }
        for (Sub sub : subs) {
            try {
                if (sub != null) sub.close();
            } catch (Throwable ignored) {}
        }
        subs.clear();
        closeQuietly(device, manager);
    }

    private static void closeQuietly(DeviceLocal device, NetworkSpaceManager manager) {
        try {
            if (device != null) device.close();
        } catch (Throwable ignored) {}
        try {
            if (manager != null) manager.close();
        } catch (Throwable ignored) {}
    }

    private interface Call {
        void run() throws Exception;
    }

    private static void call(Call c) {
        try {
            c.run();
        } catch (Throwable ignored) {
            // optional settings: a device that rejects one keeps the verified defaults
        }
    }

    private static String safe(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }

    /** Builds the SDK location for a destination JSON (see AppPrefs.destinationJson). */
    static ConnectLocation toSdkLocation(org.json.JSONObject d) throws SdkException {
        try {
            String type = d == null ? "" : Json.str(d, "type");
            ConnectLocation loc = new ConnectLocation();
            ConnectLocationId id = new ConnectLocationId();
            if (type.isEmpty() || "best_available".equals(type)) {
                id.setBestAvailable(true);
            } else {
                String locationId = Json.str(d, "location_id");
                if (locationId.isEmpty()) throw new SdkException("location_id kosong");
                id.setLocationId(Sdk.parseId(locationId));
            }
            loc.setConnectLocationId(id);
            if (!type.isEmpty()) loc.setLocationType(type);
            loc.setName(Json.str(d, "name"));
            loc.setCity(Json.str(d, "city"));
            loc.setRegion(Json.str(d, "region"));
            loc.setCountry(Json.str(d, "country"));
            loc.setCountryCode(Json.str(d, "country_code"));
            return loc;
        } catch (SdkException e) {
            throw e;
        } catch (Throwable t) {
            throw new SdkException("lokasi tidak valid: " + safe(t), t);
        }
    }
}
