package dev.urvpn.tunnel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.urvpn.tunnel.core.ApiKeyManager;
import dev.urvpn.tunnel.core.LocationEntry;
import dev.urvpn.tunnel.core.SecretStore;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelHttp;
import dev.urvpn.tunnel.core.TunnelState;

/**
 * A real session against the live network: provisions with the API key handed in through the
 * instrumentation argument {@code UR_LIVE_KEY} (never logged), connects, then measures the tunnel
 * for a few minutes — every fetch goes through the SDK, so a dead or flapping tunnel shows up as
 * failed or slow fetches, disconnects and a changing exit. The key is only in the runner's secret.
 */
@RunWith(AndroidJUnit4.class)
public class LiveTunnelInstrumentedTest {
    private static final String TAG = "LiveTunnel";
    private static final String TRACE = "https://www.cloudflare.com/cdn-cgi/trace";
    private static final long CONNECT_BUDGET_MS = 120_000L;
    private static final int FETCHES = 10;
    private static final long FETCH_GAP_MS = 12_000L;

    @Test public void tunnelCarriesTrafficHoldsAndHonoursTheCountry() throws Exception {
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
        c.prefs().sdkLogEnabled(true); // the SDK's own log comes off the device with the diagnostics
        c.setDestination(destination("best_available", "", "", "", "", "", ""), "");
        final StringBuilder timeline = new StringBuilder();

        int ok = 0;
        int drops = 0;
        Set<String> exits = new HashSet<>();
        String bestLoc = "";
        String pinnedLoc = "";
        String wantCountry = "";
        try {
            long t0 = System.currentTimeMillis();
            c.start();
            TunnelState s = waitFor(c, CONNECT_BUDGET_MS, true, 0, timeline, t0);
            assertNotNull("not connected within " + CONNECT_BUDGET_MS / 1000 + "s. timeline: " + timeline
                    + " | end state " + describe(c.state()), s);
            long connectSec = (System.currentTimeMillis() - t0) / 1000;
            Log.i(TAG, "connected in " + connectSec + "s, providers=" + s.providersConnected
                    + " dns=" + c.dnsSettingsJson());

            // the stability window: one fetch through the tunnel every FETCH_GAP_MS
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
                        String ip = field(resp.bodyText(), "ip=");
                        String loc = field(resp.bodyText(), "loc=");
                        if (!ip.isEmpty()) exits.add(ip);
                        if (bestLoc.isEmpty()) bestLoc = loc;
                        Log.i(TAG, "fetch " + (i + 1) + "/" + FETCHES + " ok " + resp.elapsedMillis + "ms ip=" + ip
                                + " loc=" + loc + " providers=" + now.providersConnected + " drop=" + drops);
                    } else {
                        Log.i(TAG, "fetch " + (i + 1) + " HTTP " + resp.code);
                    }
                } catch (IOException e) {
                    Log.i(TAG, "fetch " + (i + 1) + " failed: " + e.getMessage());
                }
                if (i + 1 < FETCHES) Thread.sleep(FETCH_GAP_MS);
            }

            // the country pin: a country location with providers, then the exit must sit in it
            LocationEntry country = pickCountry(c);
            if (country != null) {
                wantCountry = country.countryCode;
                c.setDestination(destination(country.type, country.locationId, country.name, country.city,
                        country.region, country.country, country.countryCode), "");
                Thread.sleep(5_000); // the window re-dials for the new place
                TunnelState p = waitFor(c, CONNECT_BUDGET_MS, true, 0, timeline, System.currentTimeMillis());
                assertNotNull("not reconnected to " + wantCountry + ". timeline: " + timeline
                        + " | end state " + describe(c.state()), p);
                Thread.sleep(3_000);
                TunnelHttp.Request r = new TunnelHttp.Request();
                r.url = TRACE;
                try {
                    TunnelHttp.Response resp = c.fetchSync(r);
                    pinnedLoc = resp.code == 200 ? field(resp.bodyText(), "loc=") : "";
                    Log.i(TAG, "pinned " + wantCountry + " -> exit loc=" + pinnedLoc + " HTTP " + resp.code
                            + " providers=" + c.state().providersConnected);
                } catch (IOException e) {
                    Log.i(TAG, "pinned fetch failed: " + e.getMessage());
                }
            }
        } finally {
            try {
                c.stop();
            } catch (Throwable ignored) {
                // nothing to recover in a test
            }
            // the plan allows few clients: the one this run provisioned must not outlive it
            try {
                String id = keys.prefsFor(keys.list().get(0).id).clientId();
                if (!id.isEmpty()) new dev.urvpn.tunnel.core.Provisioner(false).removeClient(cleanupKey, id);
            } catch (Throwable ignored) {
                // the app's own housekeeping removes it later
            }
        }

        String summary = "{\"fetches\":" + FETCHES + ",\"ok\":" + ok + ",\"drops\":" + drops
                + ",\"exits\":" + exits.size() + ",\"bestLoc\":\"" + bestLoc + "\",\"want\":\"" + wantCountry
                + "\",\"pinnedLoc\":\"" + pinnedLoc + "\"}";
        Log.i(TAG, "LIVE-SUMMARY " + summary);
        System.out.println("LIVE-SUMMARY " + summary);
        assertTrue("only " + ok + "/" + FETCHES + " fetches went through", ok >= (FETCHES * 4) / 5);
        assertTrue("the tunnel dropped " + drops + " times in the window", drops <= 1);
        if (!wantCountry.isEmpty()) {
            assertTrue("exit not in the chosen country: want " + wantCountry + " got " + pinnedLoc,
                    wantCountry.equalsIgnoreCase(pinnedLoc));
        }
    }

    private static String describe(TunnelState s) {
        return s.status + " providers=" + s.providersConnected + " exit=" + (s.exitIp.isEmpty() ? "-" : s.exitIp)
                + " msg=[" + s.message + "] network=[" + s.networkName + "] key=[" + s.activeKeyLabel + "]";
    }

    /** Polls the state once a second, logging and recording every change; null when the budget runs out. */
    private static TunnelState waitFor(TunnelController c, long budgetMs, boolean wantProviders, long exitCheckedAfter,
                                       StringBuilder timeline, long t0) throws InterruptedException {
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
            if (s.isConnected() && (!wantProviders || s.providersConnected > 0)
                    && (exitCheckedAfter <= 0 || s.exitIpCheckedAt > exitCheckedAfter)) {
                return s;
            }
            Thread.sleep(1_000);
        }
        return null;
    }

    private static LocationEntry pickCountry(TunnelController c) throws InterruptedException {
        final CountDownLatch latch = new CountDownLatch(1);
        final List<LocationEntry>[] out = new List[]{null};
        c.locations("", (locations, error) -> {
            out[0] = locations;
            latch.countDown();
        });
        if (!latch.await(45, TimeUnit.SECONDS)) return null;
        List<LocationEntry> locations = out[0];
        if (locations == null) return null;
        LocationEntry fallback = null;
        for (LocationEntry l : locations) {
            if (!"country".equals(l.type) || l.providerCount <= 0) continue;
            if (fallback == null) fallback = l;
            if ("us".equalsIgnoreCase(l.countryCode)) return l;
        }
        return fallback;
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
