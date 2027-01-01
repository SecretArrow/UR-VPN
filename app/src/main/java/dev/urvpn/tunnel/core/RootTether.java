package dev.urvpn.tunnel.core;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The root leg of the tether mode: turns {@link RootTetherPlan}'s commands into real rules
 * through {@code su -c}, keeps them in step with the tether interfaces the service reports, and
 * takes them away again on every change and stop. Nothing here runs without the user's own root
 * manager (Magisk, KernelSU) answering for this package — without one the leg reports
 * {@link #STATUS_NO_ROOT} and the app keeps working exactly as before, hotspot proxy included.
 *
 * The commands stay in step with the reports by a key: when the interfaces and the tunnel are
 * the same as the ones already routed, nothing runs. A stop or a change first removes exactly
 * what the previous plan added, whatever happened since.
 */
final class RootTether {
    static final int STATUS_OFF = RootTetherStatus.OFF;
    static final int STATUS_ACTIVE = RootTetherStatus.ACTIVE;
    static final int STATUS_NO_ROOT = RootTetherStatus.NO_ROOT;
    static final int STATUS_DENIED = RootTetherStatus.DENIED;
    static final int STATUS_ERROR = RootTetherStatus.ERROR;
    static final int STATUS_WAITING = RootTetherStatus.WAITING;

    private static final long PROBE_TIMEOUT_MS = 8_000;
    private static final long COMMAND_TIMEOUT_MS = 10_000;
    private static final String[] SU_PATHS = {
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/sbin/su"
    };

    private static final Object LOCK = new Object();
    private static RootTether instance;

    private String appliedKey;
    private String appliedTun;
    private List<RootTetherPlan.Iface> appliedIfaces = new ArrayList<>();
    private String appliedTunAddress;
    private String appliedDns;
    private int appliedMtu;

    static RootTether get() {
        synchronized (LOCK) {
            if (instance == null) instance = new RootTether();
            return instance;
        }
    }

    private RootTether() {}

    /**
     * Brings the rules in line with what the phone looks like now: {@code ifaces} are the
     * tethered downstreams the service found and {@code config} the running TUN. Called from
     * the service's executor whenever a tether report arrives, and with an empty list when the
     * leg must come down. Idempotent: an unchanged key answers without running anything.
     */
    void sync(Context context, AppPrefs prefs, boolean wanted,
              List<RootTetherPlan.Iface> ifaces, VpnTunConfig config, String packageName) {
        synchronized (LOCK) {
            try {
                syncLocked(context, prefs, wanted, ifaces, config, packageName);
            } catch (Throwable t) {
                status(prefs, STATUS_ERROR);
                Log.w("RootTether", "sync failed", t);
            }
        }
    }

    private void syncLocked(Context context, AppPrefs prefs, boolean wanted,
                            List<RootTetherPlan.Iface> ifaces, VpnTunConfig config, String packageName) {
        if (!wanted || config == null || ifaces == null || ifaces.isEmpty()) {
            if (appliedKey != null) {
                removeApplied(prefs);
                if (!wanted) {
                    status(prefs, STATUS_OFF);
                    return;
                }
            }
            status(prefs, wanted ? STATUS_WAITING : STATUS_OFF);
            return;
        }
        String tun = tunName(config.addressV4);
        if (tun == null) { // the TUN is not up: keep what the phone has, wait for the next report
            status(prefs, STATUS_WAITING);
            return;
        }
        String dns = config.dnsV4.isEmpty() ? VpnTunConfig.DEFAULT_DNS_V4 : config.dnsV4.get(0);
        String key = key(ifaces, tun, dns);
        if (key.equals(appliedKey)) return; // already routed this way
        if (!suPresent()) {
            status(prefs, STATUS_NO_ROOT);
            return;
        }
        if (!probeRoot()) {
            status(prefs, STATUS_DENIED);
            return;
        }
        // the rooted build answers its own VPN-consent question: the user installed a build
        // whose whole point is that the phone's VPN runs without being asked twice
        run("cmd appops set " + packageName + " android:activate_vpn allow");
        if (appliedKey != null) removeApplied(prefs);
        // a previous run of the process may have left exactly these rules behind (it died
        // before cleaning up): the same plan's cleanup removes them before they double up
        for (RootTetherPlan.Cmd cmd : RootTetherPlan.cleanup(ifaces, tun, config.addressV4, dns, config.mtu)) {
            run(cmd.command);
        }
        List<RootTetherPlan.Cmd> setup = RootTetherPlan.setup(ifaces, tun, config.addressV4, dns, config.mtu);
        boolean ok = true;
        for (RootTetherPlan.Cmd cmd : setup) {
            if (!run(cmd.command) && cmd.critical) ok = false;
        }
        appliedKey = ok ? key : null;
        appliedTun = tun;
        appliedIfaces = new ArrayList<>(ifaces);
        appliedTunAddress = config.addressV4;
        appliedDns = dns;
        appliedMtu = config.mtu;
        status(prefs, ok ? STATUS_ACTIVE : STATUS_ERROR);
    }

    /** Removes the applied rules; the waiting status says what the phone looks like now. */
    private void removeApplied(AppPrefs prefs) {
        List<RootTetherPlan.Cmd> cleanup = RootTetherPlan.cleanup(appliedIfaces, appliedTun,
                appliedTunAddress, appliedDns, appliedMtu);
        for (RootTetherPlan.Cmd cmd : cleanup) run(cmd.command);
        appliedKey = null;
        appliedIfaces = new ArrayList<>();
    }

    private static String key(List<RootTetherPlan.Iface> ifaces, String tun, String dns) {
        StringBuilder out = new StringBuilder(tun).append(';').append(dns);
        for (RootTetherPlan.Iface f : ifaces) {
            out.append(';').append(f.name).append(' ').append(f.address).append(' ').append(f.subnet);
        }
        return out.toString();
    }

    /** The interface the tunnel's own address lives on ("tun0"), or null while the TUN is down. */
    private static String tunName(String tunnelAddress) {
        try {
            java.util.Enumeration<java.net.NetworkInterface> all =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (all != null && all.hasMoreElements()) {
                java.net.NetworkInterface n = all.nextElement();
                java.util.Enumeration<java.net.InetAddress> addrs = n.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    if (tunnelAddress.equals(addrs.nextElement().getHostAddress())) return n.getName();
                }
            }
        } catch (Throwable ignored) {
            // the caller waits for the next report
        }
        return null;
    }

    private static void status(AppPrefs prefs, int s) {
        try {
            prefs.rootTetherStatus(s);
        } catch (Throwable ignored) {
            // a preference write must never take the tunnel down
        }
        Log.i("RootTether", "status " + s);
    }

    /** Whether a root manager put a su where the app can call it. */
    static boolean suPresent() {
        for (String path : SU_PATHS) {
            try {
                File f = new File(path);
                if (f.exists() && f.canExecute()) return true;
            } catch (Throwable ignored) {
                // a missing file answers plainly
            }
        }
        return false;
    }

    /** Whether the root manager answers this package; false while it waits for the user. */
    private boolean probeRoot() {
        return rootOut("id") != null;
    }

    /** Runs one command as root and returns what it printed, or null when it failed. */
    private static String rootOut(String command) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            final Process proc = p;
            java.util.concurrent.FutureTask<String> reader = new java.util.concurrent.FutureTask<>(() -> {
                StringBuilder out = new StringBuilder();
                try (BufferedReader in = new BufferedReader(new InputStreamReader(proc.getInputStream()), 1024)) {
                    String line;
                    while ((line = in.readLine()) != null) out.append(line).append('\n');
                } catch (Throwable ignored) {
                    // the process ended
                }
                return out.toString();
            });
            Thread t = new Thread(reader, "ur-root-read");
            t.setDaemon(true);
            t.start();
            if (!p.waitFor(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return null;
            }
            String out = reader.isDone() ? reader.get() : "";
            return p.exitValue() == 0 ? out : null;
        } catch (Throwable t) {
            if (p != null) p.destroy();
            return null;
        }
    }

    /** Runs one root command; false when it failed or took too long. */
    private static boolean run(String command) {
        if (!RootTetherPlan.shellSafe(command)) return false;
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            final Process proc = p;
            java.util.concurrent.FutureTask<Integer> drain = new java.util.concurrent.FutureTask<>(() -> {
                try {
                    byte[] chunk = new byte[4096];
                    java.io.InputStream in = proc.getInputStream();
                    while (in.read(chunk) > 0) { /* drain: the command must not block on us */ }
                } catch (Throwable ignored) {
                    // the process ended
                }
                return 0;
            });
            Thread t = new Thread(drain, "ur-root-drain");
            t.setDaemon(true);
            t.start();
            if (!p.waitFor(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Throwable t) {
            if (p != null) p.destroy();
            return false;
        }
    }
}
