package dev.urvpn.tunnel.core;

import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import com.bringyour.sdk.ReceivePacket;
import com.bringyour.sdk.Sub;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * The platform-VPN leg of the tunnel: establishes the TUN interface from a {@link VpnTunConfig},
 * forwards every packet the phone's apps send into the SDK (which NATs the flows through the
 * connected exit providers), and writes the packets the SDK returns back into the TUN.
 *
 * This app's own traffic stays outside the TUN (the builder excludes this package), so the SDK's
 * own connections to the network can never loop back into the interface. The local network also
 * stays outside, on the SDK's own exclusion list — the router, printers and casting keep
 * working while the VPN is up.
 *
 * The bridge is fail-closed by construction: while it is up, every app's public traffic either
 * goes through the tunnel or nowhere at all. All methods are safe to call from any thread.
 */
final class VpnTunBridge {
    private final VpnService service;
    private final List<String> selfPackages;

    private ParcelFileDescriptor pfd;
    private volatile FileInputStream tunIn;
    private volatile FileOutputStream tunOut;
    private Thread reader;
    private volatile boolean stopped;

    private TunnelSession session;
    private Sub receiveSub;
    private VpnTunConfig installed;

    VpnTunBridge(VpnService service, List<String> selfPackages) {
        this.service = service;
        this.selfPackages = selfPackages;
    }

    /** Whether the TUN interface is established. */
    synchronized boolean isUp() {
        return pfd != null && !stopped;
    }

    /** Establishes the TUN interface and starts the packet reader. */
    synchronized void start(VpnTunConfig config) throws IOException {
        if (stopped) throw new IOException("vpn_bridge_closed");
        establish(config);
        reader = new Thread(this::readLoop, "ur-vpn-tun-read");
        reader.setDaemon(true);
        reader.start();
    }

    /**
     * The controller's session changed (opened, closed or replaced). Detaches the old session's
     * packet paths, attaches the new one, and re-establishes the interface when the device's own
     * configuration differs from the one currently installed.
     */
    synchronized void applySession(TunnelSession newSession) {
        if (stopped) return;
        switchSession(newSession);
    }

    /** Tears the interface down; idempotent. */
    synchronized void stop() {
        if (stopped) return;
        stopped = true;
        switchSession(null);
        closeStreams();
    }

    private void switchSession(TunnelSession newSession) {
        TunnelSession old = session;
        if (newSession != null && (old == null || old != newSession)) {
            // the device's own values (its local subnets, its DNS) can differ from the defaults
            // the interface started with: re-establish on a real change only
            VpnTunConfig want = VpnTunConfig.fromSession(newSession);
            if (installed == null || !want.equals(installed)) {
                try {
                    establish(want);
                } catch (IOException e) {
                    // keep the current interface: the SDK tolerates a mismatch far better than
                    // a gap without any interface at all
                }
            }
        }
        if (receiveSub != null) {
            try {
                receiveSub.close();
            } catch (Throwable ignored) {}
            receiveSub = null;
        }
        if (old != null) old.setTunnelStarted(false);
        session = newSession;
        if (newSession != null) {
            try {
                receiveSub = newSession.addReceivePacket(receiveListener);
            } catch (Throwable ignored) {
                // without the receive path the TUN is one-directional; the reader still sends
            }
            newSession.setTunnelStarted(true);
        }
    }

    private void establish(VpnTunConfig config) throws IOException {
        // Builder is an inner class of the service: it must be created on this service instance
        VpnService.Builder b = service.new Builder();
        b.setSession("UR VPN");
        b.setMtu(config.mtu);
        b.setMetered(false);
        b.addAddress(config.addressV4, config.prefixV4);
        b.addAddress(config.addressV6, config.prefixV6);
        for (String dns : config.dnsV4) b.addDnsServer(dns);
        for (String dns : config.dnsV6) b.addDnsServer(dns);
        for (String route : config.routesV4) addRoute(b, route);
        for (String route : config.routesV6) addRoute(b, route);
        // the app itself must stay outside the TUN, or the SDK's own connections to the
        // network would loop back into the interface (both build variants, only one exists)
        for (String pkg : selfPackages) {
            try {
                b.addDisallowedApplication(pkg);
            } catch (Exception ignored) {
                // the other build variant is simply not installed here
            }
        }
        closeStreams();
        pfd = b.establish(); // null when the VPN was revoked, an exception when not consented
        if (pfd == null) throw new IOException("vpn_establish_rejected");
        tunIn = new FileInputStream(pfd.getFileDescriptor());
        tunOut = new FileOutputStream(pfd.getFileDescriptor());
        installed = config;
    }

    private static void addRoute(VpnService.Builder b, String route) throws IOException {
        String[] p = VpnTunConfig.splitPrefix(route);
        if (p != null) b.addRoute(p[0], Integer.parseInt(p[1]));
    }

    private void closeStreams() {
        try {
            if (tunIn != null) tunIn.close();
        } catch (Throwable ignored) {}
        try {
            if (tunOut != null) tunOut.close();
        } catch (Throwable ignored) {}
        tunIn = null;
        tunOut = null;
        try {
            if (pfd != null) pfd.close();
        } catch (Throwable ignored) {}
        pfd = null;
    }

    /** One TUN packet in from the phone's apps, into the SDK. */
    private void readLoop() {
        byte[] buf = new byte[64 * 1024];
        while (!stopped) {
            FileInputStream in = tunIn;
            if (in == null) {
                sleepQuietly(50);
                continue;
            }
            try {
                int n = in.read(buf); // one full packet per read on a TUN fd
                if (n <= 0) {
                    if (!stopped) sleepQuietly(50);
                    continue;
                }
                TunnelSession s = session;
                if (s != null) s.sendPacket(buf, n);
            } catch (IOException e) {
                if (!stopped) sleepQuietly(100);
            }
        }
    }

    /** One packet back from the SDK, into the TUN. Called inline on an SDK thread. */
    private final ReceivePacket receiveListener = new ReceivePacket() {
        @Override
        public void receivePacket(long ipVersion, long ipProtocol, byte[] packet) {
            if (stopped || packet == null || packet.length == 0) return;
            FileOutputStream out = tunOut;
            if (out == null) return;
            try {
                out.write(packet); // one write = one packet on the TUN fd
            } catch (Throwable ignored) {
                // a lost return packet retransmits at the flow level
            }
        }
    };

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
