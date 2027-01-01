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
    private Thread sender;
    private Thread writer;
    private volatile boolean stopped;
    /** Packets waiting for the SDK and for the TUN: bounded, newest dropped when full, so a
     *  slow side can never block the other one's thread. */
    private static final int QUEUE_PACKETS = 2048;
    private final java.util.concurrent.ArrayBlockingQueue<byte[]> toSdk =
            new java.util.concurrent.ArrayBlockingQueue<>(QUEUE_PACKETS);
    private final java.util.concurrent.ArrayBlockingQueue<byte[]> toTun =
            new java.util.concurrent.ArrayBlockingQueue<>(QUEUE_PACKETS);
    private volatile long droppedToSdk;
    private volatile long droppedToTun;

    private volatile TunnelSession session;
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
        sender = new Thread(this::sendLoop, "ur-vpn-tun-send");
        writer = new Thread(this::writeLoop, "ur-vpn-tun-write");
        for (Thread t : new Thread[]{reader, sender, writer}) {
            t.setDaemon(true);
            t.start();
        }
    }

    /** Packets dropped because a queue was full (a sign of a side falling behind, never a stall). */
    long droppedPackets() {
        return droppedToSdk + droppedToTun;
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
        toSdk.clear();
        toTun.clear();
        closeStreams();
        for (Thread t : new Thread[]{reader, sender, writer}) {
            if (t != null) t.interrupt();
        }
    }

    /** The tether subnets of the moment; reported by the service as the tethering changes. */
    private volatile List<String> extraRoutes = java.util.Collections.emptyList();

    /** The tether subnets to route into the TUN for the transparent tether mode. */
    void setExtraRoutes(List<String> routes) {
        extraRoutes = routes == null ? java.util.Collections.emptyList() : routes;
    }

    private void switchSession(TunnelSession newSession) {
        TunnelSession old = session;
        if (newSession != null) {
            // the device's own values (its local subnets, its DNS) can differ from the defaults
            // the interface started with, and the tether routes change as the hotspot or usb
            // tethering turns on and off: re-establish on a real change only
            VpnTunConfig want = VpnTunConfig.fromSession(newSession, extraRoutes);
            if (installed == null || !want.equals(installed)) {
                try {
                    establish(want);
                } catch (IOException e) {
                    // keep the current interface: the SDK tolerates a mismatch far better than
                    // a gap without any interface at all
                }
            }
        }
        if (old == newSession) return; // the same session: only the config could have changed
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
        // The packet loop uses plain blocking streams: with the default non-blocking fd
        // every EAGAIN write throws and the catch silently drops a return packet (a full
        // TUN queue bursts under load), and every empty read returns 0, turning the loop
        // into a 50 ms poll.
        b.setBlocking(true);
        b.setMetered(false);
        b.addAddress(config.addressV4, config.prefixV4);
        b.addAddress(config.addressV6, config.prefixV6);
        for (String dns : config.dnsV4) b.addDnsServer(dns);
        for (String dns : config.dnsV6) b.addDnsServer(dns);
        for (String route : config.routesV4) addRoute(b, route);
        for (String route : config.routesV6) addRoute(b, route);
        // the tether subnets, so packets the kernel forwards into the TUN reach the SDK's
        // route-local NAT (the transparent tether mode); they sit inside the private ranges
        // the capture routes deliberately exclude, and are harmless when the proxy is off
        for (String route : config.extraRoutes) addRoute(b, route);
        // the app itself must stay outside the TUN, or the SDK's own connections to the
        // network would loop back into the interface (both build variants, only one exists)
        for (String pkg : selfPackages) {
            try {
                b.addDisallowedApplication(pkg);
            } catch (Exception ignored) {
                // the other build variant is simply not installed here
            }
        }
        // Establish first and keep the old interface until the new one is up: the platform
        // deactivates the old interface only after this succeeds, and "if the new interface
        // cannot be created, the existing interface and its file descriptor remain
        // untouched" (Builder.establish).
        android.os.ParcelFileDescriptor newPfd = b.establish(); // null when the VPN was revoked
        if (newPfd == null) throw new IOException("vpn_establish_rejected");
        FileInputStream oldIn = tunIn;
        FileOutputStream oldOut = tunOut;
        android.os.ParcelFileDescriptor oldPfd = pfd;
        tunIn = new FileInputStream(newPfd.getFileDescriptor());
        tunOut = new FileOutputStream(newPfd.getFileDescriptor());
        pfd = newPfd;
        installed = config;
        try {
            if (oldIn != null) oldIn.close();
        } catch (Throwable ignored) {}
        try {
            if (oldOut != null) oldOut.close();
        } catch (Throwable ignored) {}
        try {
            if (oldPfd != null) oldPfd.close();
        } catch (Throwable ignored) {}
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

    /** One TUN packet in from the phone's apps, handed to the sender's queue. */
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
                byte[] packet = new byte[n];
                System.arraycopy(buf, 0, packet, 0, n);
                if (!toSdk.offer(packet)) droppedToSdk++;
            } catch (IOException e) {
                if (!stopped) sleepQuietly(100);
            }
        }
    }

    /** The sender: the phone's packets, into the SDK, off the reader's thread. */
    private void sendLoop() {
        while (!stopped) {
            byte[] packet;
            try {
                packet = toSdk.take();
            } catch (InterruptedException e) {
                continue;
            }
            if (stopped) return;
            TunnelSession s = session;
            if (s != null) s.sendPacket(packet, packet.length);
        }
    }

    /** One packet back from the SDK, into the TUN's queue. Called inline on an SDK thread. */
    private final ReceivePacket receiveListener = new ReceivePacket() {
        @Override
        public void receivePacket(long ipVersion, long ipProtocol, byte[] packet) {
            if (stopped || packet == null || packet.length == 0) return;
            if (!toTun.offer(packet)) droppedToTun++;
        }
    };

    /** The writer: the SDK's packets, into the TUN, off the SDK's thread. */
    private void writeLoop() {
        while (!stopped) {
            byte[] packet;
            try {
                packet = toTun.take();
            } catch (InterruptedException e) {
                continue;
            }
            if (stopped) return;
            FileOutputStream out = tunOut;
            if (out == null) continue;
            try {
                out.write(packet); // one write = one packet on the TUN fd
            } catch (Throwable ignored) {
                // the interface is changing or gone; the next establish brings a new stream
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
