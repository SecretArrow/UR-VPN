package dev.urvpn.tunnel;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import java.net.NetworkInterface;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.util.Enumeration;

import dev.urvpn.tunnel.core.ApiKeyManager;
import dev.urvpn.tunnel.core.SecretStore;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelHttp;
import dev.urvpn.tunnel.core.TunnelService;
import dev.urvpn.tunnel.core.TunnelState;

/**
 * A real session against the live network, through the paths the user's traffic takes.
 *
 * The device VPN: the VpnService's TUN is up and a request made from the shell user's own
 * process — not this app's, which the tunnel excludes — must come out of the tunnel, so its
 * address differs from the phone's. The hotspot proxy: a request through the SDK's proxy with
 * its credentials must come out of the tunnel too. Plus the in-app fetch window for the
 * tunnel's steadiness.
 *
 * The API key arrives in the instrumentation argument {@code UR_LIVE_KEY} (never logged); the
 * client the run provisions is removed at the end, so runs never spend the plan's client slots.
 */
@RunWith(AndroidJUnit4.class)
public class LiveTunnelInstrumentedTest {
    private static final String TAG = "LiveTunnel";
    private static final String TRACE = "https://www.cloudflare.com/cdn-cgi/trace";
    private static final long CONNECT_BUDGET_MS = 120_000L;
    private static final int FETCHES = 6;
    private static final long FETCH_GAP_MS = 10_000L;

    @Test public void tunnelCarriesTheDevicesTrafficAndTheHotspotProxies() throws Exception {
        String key = InstrumentationRegistry.getArguments().getString("UR_LIVE_KEY");
        Assume.assumeTrue("no live key supplied", key != null && key.startsWith("urn_"));
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();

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
        c.prefs().hotspotProxy(true);
        c.prefs().avoidUsedIp(false); // one exit for the whole run: the measurements compare addresses
        c.setDestination(destination("best_available", "", "", "", "", "", ""), "");
        final StringBuilder timeline = new StringBuilder();

        // the emulator runner reinstalls the packages right before the test, which resets the
        // platform's VPN consent: grant it again here, as the shell user
        Log.i(TAG, "consent before: " + (android.net.VpnService.prepare(ctx) == null));
        shell("cmd appops set " + ctx.getPackageName() + " android:activate_vpn allow");
        Log.i(TAG, "consent after: " + (android.net.VpnService.prepare(ctx) == null));

        String realIp = shellTrace(ctx, null, 0, "", "");
        Log.i(TAG, "phone's own address: " + realIp);
        String tunneledIp = "";
        String proxiedIp = "";
        int ok = 0;
        int drops = 0;
        try {
            Log.i(TAG, "step: starting the VPN service");
            TunnelService.start(ctx);
            long t0 = System.currentTimeMillis();
            Log.i(TAG, "step: starting the session");
            c.start();
            TunnelState s = waitFor(c, CONNECT_BUDGET_MS, timeline, t0);
            assertNotNull("not connected within " + CONNECT_BUDGET_MS / 1000 + "s. timeline: " + timeline
                    + " | end state " + describe(c.state()), s);
            Log.i(TAG, "connected in " + (System.currentTimeMillis() - t0) / 1000 + "s, providers="
                    + s.providersConnected + " dns=" + c.dnsSettingsJson());

            // 1. the device VPN: a request from the shell user's process must leave through the
            //    tunnel; a provider still warming up can time the first probe out, so it retries
            Log.i(TAG, "step: probing through the device VPN");
            for (int i = 0; i < 3 && tunneledIp.isEmpty(); i++) {
                if (i > 0) Thread.sleep(3_000);
                tunneledIp = shellTrace(ctx, null, 0, "", "");
            }
            Log.i(TAG, "shell through the device VPN: " + tunneledIp + " (exit " + s.exitIp + ")");

            // 2. the in-app window: the tunnel's steadiness
            boolean wasConnected = true;
            for (int i = 0; i < FETCHES; i++) {
                TunnelState now = c.state();
                boolean connected = now.isConnected() && now.providersConnected > 0;
                if (wasConnected && !connected) drops++;
                wasConnected = connected;
                try {
                    TunnelHttp.Request r = new TunnelHttp.Request();
                    r.url = TRACE;
                    TunnelHttp.Response resp = c.fetchSync(r);
                    if (resp.code == 200) {
                        ok++;
                        Log.i(TAG, "fetch " + (i + 1) + "/" + FETCHES + " ok " + resp.elapsedMillis + "ms ip="
                                + field(resp.bodyText(), "ip=") + " providers=" + now.providersConnected + " vpn="
                                + now.deviceVpnActive);
                    } else {
                        Log.i(TAG, "fetch " + (i + 1) + " HTTP " + resp.code);
                    }
                } catch (IOException e) {
                    Log.i(TAG, "fetch " + (i + 1) + " failed: " + e.getMessage());
                }
                if (i + 1 < FETCHES) Thread.sleep(FETCH_GAP_MS);
            }

            // 3. the hotspot proxy: report the emulator's own interface as a tethered downstream,
            //    then a request through the proxy with its credentials must use the tunnel
            Log.i(TAG, "step: probing through the hotspot proxy");
            proxiedIp = throughHotspotProxy(ctx, c);
            Log.i(TAG, "shell through the hotspot proxy: " + proxiedIp);
        } finally {
            Log.i(TAG, "step: stopping");
            try {
                c.stop();
            } catch (Throwable ignored) {
                // nothing to recover in a test
            }
            Log.i(TAG, "step: session stopped; stopping the service");
            try {
                TunnelService.stop(ctx);
            } catch (Throwable ignored) {
                // nothing to recover in a test
            }
            Log.i(TAG, "step: service stop sent");
            // the plan allows few clients: the one this run provisioned must not outlive it
            try {
                String id = keys.prefsFor(keys.list().get(0).id).clientId();
                if (!id.isEmpty()) new dev.urvpn.tunnel.core.Provisioner(false).removeClient(cleanupKey, id);
            } catch (Throwable ignored) {
                // the app's own housekeeping removes it later
            }
        }

        String summary = "{\"realIp\":\"" + realIp + "\",\"tunneledIp\":\"" + tunneledIp + "\",\"proxiedIp\":\""
                + proxiedIp + "\",\"fetches\":" + FETCHES + ",\"ok\":" + ok + ",\"drops\":" + drops + "}";
        Log.i(TAG, "LIVE-SUMMARY " + summary);
        System.out.println("LIVE-SUMMARY " + summary);

        assertFalse("the shell probe could not read the phone's own address before the tunnel", realIp.isEmpty());
        assertFalse("the device VPN did not carry the shell's traffic: still " + tunneledIp + " (timeline: "
                + timeline + ")", tunneledIp.isEmpty() || tunneledIp.equals(realIp));
        assertTrue("only " + ok + "/" + FETCHES + " fetches went through", ok >= (FETCHES * 4) / 5);
        assertTrue("the tunnel dropped " + drops + " times in the window", drops <= 1);
        assertFalse("the hotspot proxy did not carry the shell's traffic: " + proxiedIp,
                proxiedIp.isEmpty() || proxiedIp.equals(realIp));
    }

    /** Reports the emulator's own interface as a tethered downstream and fetches the trace through the proxy. */
    private static String throughHotspotProxy(Context ctx, TunnelController c) throws Exception {
        NetworkInterface tethered = null;
        String address = null;
        Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
        while (ifaces.hasMoreElements() && tethered == null) {
            NetworkInterface n = ifaces.nextElement();
            if (n.isLoopback() || !n.isUp()) continue;
            Enumeration<java.net.InetAddress> addrs = n.getInetAddresses();
            while (addrs.hasMoreElements()) {
                java.net.InetAddress a = addrs.nextElement();
                if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                    tethered = n;
                    address = a.getHostAddress() + "/24";
                    break;
                }
            }
        }
        if (tethered == null) return "";
        com.bringyour.hotspot.HotspotInterface iface = com.bringyour.hotspot.Hotspot.newHotspotInterface();
        iface.setName(tethered.getName());
        com.bringyour.sdk.StringList list = new com.bringyour.sdk.StringList();
        list.add(address);
        iface.setAddresses(list);
        iface.setTethered(true);
        iface.setUpstream(false);
        com.bringyour.hotspot.HotspotInterfaceList interfaces = com.bringyour.hotspot.Hotspot.newHotspotInterfaceList();
        interfaces.add(iface);
        c.pushHotspotInterfaces(interfaces);

        // The service's own poll reports the emulator's real tether state (none) and the proxy
        // unbinds that report: probe right after the listener comes up, and report the
        // downstream again for the next try when the poll got in between.
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (attempt > 1) c.pushHotspotInterfaces(interfaces);
            JSONObject[] found = listeningProxy(c, attempt == 1 ? 30 : 10);
            if (found == null) {
                Log.i(TAG, "hotspot proxy never listened: " + c.state().hotspotProxyJson);
                return "";
            }
            JSONObject p = found[0];
            JSONObject endpoint = found[1];
            Log.i(TAG, "hotspot proxy endpoint on " + endpoint.optString("interface") + " " + endpoint.optString("host")
                    + " http=" + endpoint.optLong("http_port") + " socks=" + endpoint.optLong("socks_port")
                    + " (try " + attempt + ")");
            String ip = shellTrace(ctx, endpoint.optString("host"), (int) endpoint.optLong("http_port"),
                    p.optString("username", ""), p.optString("password", ""));
            if (!ip.isEmpty()) return ip;
        }
        return "";
    }

    /** Waits for the proxy to listen; the status object and its first endpoint, or null. */
    private static JSONObject[] listeningProxy(TunnelController c, int seconds) throws Exception {
        for (int i = 0; i < seconds; i++) {
            Thread.sleep(1_000);
            String json = c.state().hotspotProxyJson;
            if (json.isEmpty()) continue;
            JSONObject p = new JSONObject(json);
            JSONArray eps = p.optJSONArray("endpoints");
            if (!p.optBoolean("listening", false) || eps == null || eps.length() == 0) continue;
            return new JSONObject[] {p, eps.optJSONObject(0)};
        }
        return null;
    }

    /**
     * Fetches the trace as the shell user, through the HTTP proxy when one is given, by
     * running {@link ShellProbe} under app_process with this test package's apk on the class
     * path. UiAutomation's shell command is no shell (it runs the words as they come, and the
     * shell user cannot read the app's own folders), so the class path goes in through env's
     * own arguments. Returns the address the probe saw; "" when it could not fetch.
     */
    private static String shellTrace(Context ctx, String host, int port, String user, String pass) {
        String apk = InstrumentationRegistry.getInstrumentation().getContext().getApplicationInfo().sourceDir;
        String cmd = "env CLASSPATH=" + apk + " app_process /system/bin dev.urvpn.tunnel.ShellProbe " + TRACE;
        if (host != null) cmd += " " + host + " " + port + " " + user + " " + pass;
        String out = shell(cmd);
        String ip = field(out, "ip=");
        if (ip.isEmpty()) Log.i(TAG, "probe output: " + out.replace('\n', ' '));
        return ip;
    }

    /** Runs a command as the shell user and returns its output; "" when it fails or takes too long. */
    private static String shell(final String command) {
        java.util.concurrent.FutureTask<String> task = new java.util.concurrent.FutureTask<>(() -> shellRaw(command));
        Thread runner = new Thread(task, "ur-live-shell");
        runner.setDaemon(true);
        runner.start();
        try {
            return task.get(75, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable t) {
            Log.i(TAG, "shell command gave up: " + t);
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

    private static String describe(TunnelState s) {
        return s.status + " providers=" + s.providersConnected + " exit=" + (s.exitIp.isEmpty() ? "-" : s.exitIp)
                + " vpn=" + s.deviceVpnActive + " msg=[" + s.message + "] network=[" + s.networkName + "] key=["
                + s.activeKeyLabel + "]";
    }

    /** Polls the state once a second, logging and recording every change; null when the budget runs out. */
    private static TunnelState waitFor(TunnelController c, long budgetMs, StringBuilder timeline, long t0)
            throws InterruptedException {
        long until = System.currentTimeMillis() + budgetMs;
        String last = "";
        while (System.currentTimeMillis() < until) {
            TunnelState s = c.state();
            String line = describe(s);
            if (!line.equals(last)) {
                long sec = (System.currentTimeMillis() - t0) / 1000;
                Log.i(TAG, "state +" + sec + "s " + line);
                if (timeline.length() < 1800) timeline.append("[").append(sec).append("s] ").append(line).append(" ; ");
                last = line;
            }
            if (s.isConnected() && s.providersConnected > 0 && s.deviceVpnActive) return s;
            Thread.sleep(1_000);
        }
        return null;
    }

    private static JSONObject destination(String type, String locationId, String name, String city,
                                          String region, String country, String countryCode) {
        try {
            return new JSONObject()
                    .put("type", type)
                    .put("location_id", locationId)
                    .put("name", name)
                    .put("city", city)
                    .put("region", region)
                    .put("country", country)
                    .put("country_code", countryCode);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** The value of "key=" on its own line of a key=value text. */
    static String field(String text, String key) {
        if (text == null) return "";
        for (String line : text.split("\n")) {
            if (line.startsWith(key)) return line.substring(key.length()).trim();
        }
        return "";
    }
}
