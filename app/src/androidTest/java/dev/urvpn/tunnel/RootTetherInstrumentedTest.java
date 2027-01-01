package dev.urvpn.tunnel;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.ParcelFileDescriptor;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.FileInputStream;
import java.util.Collections;
import java.util.List;

import dev.urvpn.tunnel.core.ApiKeyManager;
import dev.urvpn.tunnel.core.SecretStore;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelService;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.core.RootTetherPlan;

/**
 * The root tethering rules against the live network: the exact commands the app's root leg
 * runs on a rooted phone are applied here by the test, as the root shell the workflow provides
 * (the emulator has no Magisk, and a su stand-in cannot become root), for a tethered downstream
 * that stands in for a PC on USB tethering. A request that leaves from the downstream's own
 * address — exactly the packets a tethered client's arrive as — must come out of the tunnel,
 * and the rule that carries it must count the packets.
 *
 * The API key arrives in the instrumentation argument {@code UR_LIVE_KEY} (never logged); the
 * client the run provisions is removed at the end, so runs never spend the plan's client slots.
 */
@RunWith(AndroidJUnit4.class)
public class RootTetherInstrumentedTest {
    private static final String TAG = "RootTether";
    private static final String TRACE = "https://www.cloudflare.com/cdn-cgi/trace";
    private static final long CONNECT_BUDGET_MS = 120_000L;
    /** The downstream this test stands in for: usb0 with the classic USB tether subnet. */
    private static final String IFACE = "usb0";
    private static final String IFACE_ADDR = "192.168.42.1";
    private static final String SUBNET = "192.168.42.0/24";

    @Test public void tetheredClientsRideTheTunnelWithoutAProxy() throws Exception {
        String key = InstrumentationRegistry.getArguments().getString("UR_LIVE_KEY");
        Assume.assumeTrue("no live key supplied", key != null && key.startsWith("urn_"));
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();

        // the rules need root: the workflow restarts adbd as root before the test
        Assume.assumeTrue("the shell is not root", "0".equals(shell("id -u").trim()));
        shell("ip link del " + IFACE); // a leftover from a previous run would double the rules

        SecretStore secrets = SecretStore.get(ctx);
        ApiKeyManager keys = new ApiKeyManager(secrets);
        for (ApiKeyManager.Entry e : keys.list()) keys.remove(e.id);
        assertTrue(keys.add("live", key.trim()));
        final String cleanupKey = key.trim();
        key = null;
        final TunnelController c = TunnelController.get(ctx);
        c.prefs().credentialMode("api_key");
        c.prefs().sdkLogEnabled(true);
        c.prefs().deviceVpn(true);
        c.prefs().hotspotProxy(false);
        c.setDestination(new JSONObject().put("type", "best_available"), "");

        shell("cmd appops set " + ctx.getPackageName() + " android:activate_vpn allow");

        // the downstream: up, addressed, and nothing else — no real tethering on an emulator
        shell("ip link add " + IFACE + " type dummy");
        shell("ip addr add " + IFACE_ADDR + "/24 dev " + IFACE);
        shell("ip link set " + IFACE + " up");

        String realIp = shellTrace(null);
        android.util.Log.i(TAG, "phone's own address: " + realIp);
        String tunneledIp = "";
        RootTetherPlan.Iface downstream = new RootTetherPlan.Iface(IFACE, IFACE_ADDR, SUBNET);
        List<RootTetherPlan.Iface> ifaces = Collections.singletonList(downstream);
        String appliedTun = null;
        String appliedAddress = "";
        String appliedDns = "";
        int appliedMtu = 1280;
        try {
            TunnelService.start(ctx);
            long t0 = System.currentTimeMillis();
            c.start();
            assertTrue("not connected within " + CONNECT_BUDGET_MS / 1000 + "s",
                    waitFor(c, CONNECT_BUDGET_MS) != null);
            android.util.Log.i(TAG, "connected in " + (System.currentTimeMillis() - t0) / 1000 + "s");

            // the plan the app's root leg would run for this downstream, on this TUN
            JSONObject tun = new JSONObject(c.tunConfigJson());
            String tunName = tunInterface(tun.getString("address"));
            android.util.Log.i(TAG, "tun " + tunName + " config " + tun);
            assertTrue("the TUN's interface was not found", tunName != null);
            appliedTun = tunName;
            appliedAddress = tun.getString("address");
            appliedDns = tun.getJSONArray("dns").getString(0);
            appliedMtu = tun.getInt("mtu");
            for (RootTetherPlan.Cmd cmd : RootTetherPlan.setup(ifaces,
                    appliedTun, appliedAddress, appliedDns, appliedMtu)) {
                String out = shell(cmd.command);
                android.util.Log.i(TAG, "rule: " + cmd.command + " -> " + out.replace('\n', ' '));
            }
            String rules = shell("iptables -t nat -S POSTROUTING") + "\n" + shell("ip rule show");
            android.util.Log.i(TAG, "rules in place: " + rules.replace('\n', ' '));
            assertTrue("the rules are not in place: " + rules.replace('\n', ' '),
                    rules.contains(SUBNET) && rules.contains("--to-source " + appliedAddress)
                            && rules.contains("from " + SUBNET + " lookup " + RootTetherPlan.TABLE));

            // the tethered client's request: leaving from the downstream's own address
            tunneledIp = shellTrace(IFACE_ADDR);
            android.util.Log.i(TAG, "tethered through the tunnel: " + tunneledIp);
            assertFalse("the tethered probe read no address", tunneledIp.isEmpty());
            assertFalse("the tethered traffic kept the phone's address: " + tunneledIp,
                    tunneledIp.equals(realIp));

            // and the SNAT rule really carried it, not some other path
            String counters = shell("iptables -t nat -nvL POSTROUTING");
            android.util.Log.i(TAG, "nat counters: " + counters.replace('\n', ' '));
            assertTrue("the SNAT rule carried no packets", carriedPackets(counters, SUBNET));
        } finally {
            try {
                c.stop();
            } catch (Throwable ignored) {}
            try {
                TunnelService.stop(ctx);
            } catch (Throwable ignored) {}
            // the plan's own cleanup — the rules must not outlive the run, whatever happened
            if (appliedTun != null) {
                for (RootTetherPlan.Cmd cmd : RootTetherPlan.cleanup(ifaces,
                        appliedTun, appliedAddress, appliedDns, appliedMtu)) {
                    shell(cmd.command);
                }
            }
            shell("ip route flush table " + RootTetherPlan.TABLE);
            String after = shell("ip rule show") + shell("iptables -t nat -S POSTROUTING");
            android.util.Log.i(TAG, "rules after the cleanup: " + after.replace('\n', ' '));
            assertFalse("the rules outlived the run: " + after.replace('\n', ' '), after.contains(SUBNET));
            shell("ip link del " + IFACE);
            try {
                String id = keys.prefsFor(keys.list().get(0).id).clientId();
                if (!id.isEmpty()) new dev.urvpn.tunnel.core.Provisioner(false).removeClient(cleanupKey, id);
            } catch (Throwable ignored) {
                // the app's own housekeeping removes it later
            }
        }
        android.util.Log.i(TAG, "ROOT-SUMMARY {\"realIp\":\"" + realIp + "\",\"tunneledIp\":\""
                + tunneledIp + "\"}");
        assertFalse("the phone's own address never read", realIp.isEmpty());
    }

    /** The interface the TUN's own address lives on ("tun0"), or null while it is down. */
    private static String tunInterface(String tunnelAddress) {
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
            // the caller reports the TUN as missing
        }
        return null;
    }

    /** Whether the SNAT rule for the subnet counted packets. */
    private static boolean carriedPackets(String natTable, String subnet) {
        for (String line : natTable.split("\n")) {
            if (line.contains(subnet) && line.contains("SNAT")) {
                String[] fields = line.trim().split("\\s+");
                try {
                    return Long.parseLong(fields[0]) > 0;
                } catch (Throwable ignored) {
                    // a header line says Chain / pkts
                }
            }
        }
        return false;
    }

    /** Waits for a connected session on the device VPN; null when the budget runs out. */
    private static TunnelState waitFor(TunnelController c, long budgetMs) throws InterruptedException {
        long until = System.currentTimeMillis() + budgetMs;
        while (System.currentTimeMillis() < until) {
            TunnelState s = c.state();
            if (s.isConnected() && s.providersConnected > 0 && s.deviceVpnActive) return s;
            Thread.sleep(1_000);
        }
        return null;
    }

    /** Runs the probe as the shell user, bound to the downstream's address when given. */
    private static String shellTrace(String bindAddress) {
        String apk = InstrumentationRegistry.getInstrumentation().getContext().getApplicationInfo().sourceDir;
        String cmd = "env CLASSPATH=" + apk + " app_process /system/bin dev.urvpn.tunnel.ShellProbe "
                + (bindAddress == null ? TRACE : "--bind " + bindAddress + " " + TRACE);
        String out = shell(cmd);
        String ip = LiveTunnelInstrumentedTest.field(out, "ip=");
        if (ip.isEmpty()) android.util.Log.i(TAG, "probe output: " + out.replace('\n', ' '));
        return ip;
    }

    /** Runs a command as the shell user and returns its output; "" when it fails or takes too long. */
    private static String shell(final String command) {
        java.util.concurrent.FutureTask<String> task = new java.util.concurrent.FutureTask<>(() -> shellRaw(command));
        Thread runner = new Thread(task, "ur-root-shell");
        runner.setDaemon(true);
        runner.start();
        try {
            return task.get(75, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable t) {
            android.util.Log.i(TAG, "shell command gave up: " + t);
            return "";
        }
    }

    private static String shellRaw(String command) {
        ParcelFileDescriptor pfd = null;
        try {
            pfd = InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command);
            FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0 && buffer.size() < 64 * 1024) buffer.write(chunk, 0, n);
            in.close();
            return buffer.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                    // nothing to recover in a test
                }
            }
        }
    }
}
