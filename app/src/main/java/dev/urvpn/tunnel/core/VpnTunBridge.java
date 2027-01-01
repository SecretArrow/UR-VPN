package dev.urvpn.tunnel.core;

import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import com.bringyour.sdk.IoLoop;
import com.bringyour.sdk.Sdk;

import java.io.IOException;
import java.util.List;

/**
 * The platform-VPN leg of the tunnel: establishes the TUN interface from a {@link VpnTunConfig}
 * and hands it to the SDK's own packet flow, {@link Sdk#newIoLoop}, which reads the packets the
 * phone's apps send, NATs them through the connected exit providers inside the SDK, and writes
 * the returned packets back. That native loop is the path URnetwork's own app runs; the bridge
 * only owns the interface and the loop's lifetime.
 *
 * This app's own traffic stays outside the TUN (the builder excludes this package), so the SDK's
 * own connections to the network can never loop back into the interface. The local network also
 * stays outside, on the SDK's own exclusion list — the router, printers and casting keep
 * working while the VPN is up.
 *
 * The bridge is fail-closed by construction: while it is up, every app's public traffic either
 * goes through the tunnel or nowhere at all. The interface stays up while no flow reads it (a
 * held descriptor keeps it), so a session that ends never lets traffic escape to the carrier.
 * All methods are safe to call from any thread.
 */
final class VpnTunBridge {
    private final VpnService service;
    private final List<String> selfPackages;

    /** The descriptor that keeps the interface up; the flow runs on a dup of it. */
    private ParcelFileDescriptor pfd;
    /** The SDK's packet flow on the current interface; it owns and closes its own descriptor. */
    private volatile IoLoop loop;
    /** Counts flows, so a loop that ends during its own creation is recognised as ended. */
    private int flowToken;
    private volatile boolean stopped;

    private TunnelSession session;
    private VpnTunConfig installed;

    VpnTunBridge(VpnService service, List<String> selfPackages) {
        this.service = service;
        this.selfPackages = selfPackages;
    }

    /** Whether the TUN interface is up. */
    boolean isUp() {
        synchronized (this) {
            return pfd != null && !stopped;
        }
    }

    /** Whether the SDK's packet flow is running on the interface. */
    boolean isFlowing() {
        synchronized (this) {
            return loop != null && !stopped;
        }
    }

    /** Establishes the TUN interface; the packet flow starts once a session is attached. */
    void start(VpnTunConfig config) throws IOException {
        synchronized (this) {
            if (stopped) throw new IOException("vpn_bridge_closed");
        }
        establish(config);
        synchronized (this) {
            if (session != null) startFlow(session);
        }
    }

    /**
     * The controller's session changed (opened, closed or replaced), or the service re-applied
     * it: attaches the flow to the new session, restarts a flow that ended, and re-establishes
     * the interface when the device's own configuration differs from the one installed.
     */
    void applySession(TunnelSession newSession) {
        boolean restart;
        synchronized (this) {
            if (stopped) return;
            TunnelSession old = session;
            session = newSession;
            restart = old != newSession || loop == null;
        }
        if (newSession != null) {
            // the device's own values (its local subnets, its DNS) can differ from the defaults
            // the interface started with: re-establish on a real change only
            VpnTunConfig want = VpnTunConfig.fromSession(newSession, null);
            boolean differs;
            synchronized (this) {
                differs = installed == null || !want.equals(installed);
            }
            if (differs) {
                try {
                    establish(want);
                    restart = true; // a new interface needs its own flow
                } catch (IOException e) {
                    // keep the current interface: the SDK tolerates a mismatch far better than
                    // a gap without any interface at all
                }
            }
        }
        if (!restart) return;
        if (newSession == null) {
            endFlow(); // the held interface keeps capturing; nothing leaves the phone
            return;
        }
        startFlow(newSession);
    }

    /** Tears the interface down; idempotent. */
    void stop() {
        IoLoop old;
        ParcelFileDescriptor hold;
        synchronized (this) {
            if (stopped) return;
            stopped = true;
            session = null;
            old = loop;
            loop = null;
            flowToken++;
            hold = pfd;
            pfd = null;
        }
        closeQuietly(old);
        closeQuietly(hold);
    }

    private void establish(VpnTunConfig config) throws IOException {
        // Builder is an inner class of the service: it must be created on this service instance
        VpnService.Builder b = service.new Builder();
        b.setSession("UR VPN");
        b.setMtu(config.mtu);
        b.setBlocking(false); // the SDK's native flow polls the descriptor
        b.setUnderlyingNetworks(null);
        b.allowFamily(android.system.OsConstants.AF_INET);
        b.allowFamily(android.system.OsConstants.AF_INET6);
        b.setMetered(false);
        b.addAddress(config.addressV4, config.prefixV4);
        b.addAddress(config.addressV6, config.prefixV6);
        for (String dns : config.dnsV4) b.addDnsServer(dns);
        for (String dns : config.dnsV6) b.addDnsServer(dns);
        for (String route : config.routesV4) addRoute(b, route);
        for (String route : config.routesV6) addRoute(b, route);
        // the app itself must stay outside the TUN, or the SDK's own connections to the
        // network would loop back into the interface
        for (String pkg : selfPackages) {
            try {
                b.addDisallowedApplication(pkg);
            } catch (Exception ignored) {
                // the package is this app's own; nothing else is expected here
            }
        }
        // Establish first and keep the old interface until the new one is up: the platform
        // deactivates the old interface only after this succeeds, and "if the new interface
        // cannot be created, the existing interface and its file descriptor remain
        // untouched" (Builder.establish).
        ParcelFileDescriptor newPfd = b.establish(); // null when the VPN was revoked
        if (newPfd == null) throw new IOException("vpn_establish_rejected");
        IoLoop oldLoop;
        ParcelFileDescriptor oldPfd;
        synchronized (this) {
            oldPfd = pfd;
            pfd = newPfd;
            installed = config;
            oldLoop = loop;
            loop = null;
            flowToken++;
        }
        // the old flow ran on the old interface: it ends now that the new one is in place
        closeQuietly(oldLoop);
        closeQuietly(oldPfd);
    }

    /**
     * Starts the SDK's packet flow on the current interface: a dup of the held descriptor
     * becomes the flow's own descriptor, which the loop closes when it ends, while the held
     * one keeps the interface up. The SDK calls run outside the lock, so however long the
     * SDK takes, the service's own thread is never held behind it.
     */
    private void startFlow(TunnelSession s) {
        endFlow();
        int fd;
        int token;
        synchronized (this) {
            if (pfd == null || stopped) return;
            try {
                ParcelFileDescriptor hold = pfd.dup();
                fd = pfd.detachFd(); // the loop's from the call on; it closes it when it ends
                pfd = hold;
            } catch (Throwable t) {
                return; // the held interface keeps capturing; the next apply tries again
            }
            token = ++flowToken;
        }
        final int started = token;
        final IoLoop[] created = new IoLoop[1];
        try {
            IoLoop l = Sdk.newIoLoop(s.device(), fd, () -> flowEnded(started));
            created[0] = l;
            boolean live;
            synchronized (this) {
                live = started == flowToken && !stopped;
                if (live) loop = l;
            }
            if (!live) closeQuietly(l); // it ended during its own creation, or a stop raced it
        } catch (Throwable t) {
            loop = null; // the held interface keeps capturing; the next apply starts a flow
        }
    }

    /** Ends the current flow; the held interface stays up and keeps capturing. */
    private void endFlow() {
        IoLoop old;
        synchronized (this) {
            old = loop;
            loop = null;
            flowToken++;
        }
        closeQuietly(old);
    }

    /** The SDK ended its loop; the held interface stays, the next apply starts a new flow. */
    private void flowEnded(int token) {
        synchronized (this) {
            if (token == flowToken) {
                flowToken++;
                loop = null;
            }
        }
    }

    private static void closeQuietly(IoLoop l) {
        if (l == null) return;
        try {
            l.close();
        } catch (Throwable ignored) {
            // the loop was already gone
        }
    }

    private static void closeQuietly(ParcelFileDescriptor p) {
        if (p == null) return;
        try {
            p.close();
        } catch (Throwable ignored) {
            // the platform already deactivated it
        }
    }

    private static void addRoute(VpnService.Builder b, String route) throws IOException {
        String[] p = VpnTunConfig.splitPrefix(route);
        if (p != null) b.addRoute(p[0], Integer.parseInt(p[1]));
    }
}
