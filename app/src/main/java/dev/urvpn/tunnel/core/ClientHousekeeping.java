package dev.urvpn.tunnel.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Which of the key's clients the app may remove. Every fresh installation provisions a new
 * client, and the plan allows only a few: once the limit is reached the network refuses to
 * connect ("Your plan's concurrent client limit is reached"), which looks like a tunnel that
 * will not hold. Leftover installations of this app are safe to remove — idle, not the one in
 * use, and recognisable by the description and device spec this app registers. Calm mode
 * removes only those idle for a day (reinstall leftovers); at the limit it removes the
 * longest-idle ones first, a couple per pass, until the network lets the client in again.
 * Another app's client, and any client holding a connection, is never touched.
 */
public final class ClientHousekeeping {

    /** How long an installation must have been idle to count as a leftover in calm mode. */
    public static final long CALM_IDLE_MS = 24L * 60L * 60L * 1000L;

    /** Removals per pass at the limit: enough to free a slot, few enough to stay reversible. */
    public static final int AT_LIMIT_PER_PASS = 2;

    private ClientHousekeeping() {}

    /**
     * @param clients the key's clients as the network lists them
     * @param currentClientId the client this installation uses (kept; "" when it has none yet)
     * @param atLimit whether the network just refused the client for the plan's limit
     * @param nowMillis now, for the idle test
     * @return the client ids to remove, longest-idle first
     */
    public static List<String> plan(List<Provisioner.ClientRecord> clients, String currentClientId,
                                    boolean atLimit, long nowMillis) {
        List<Provisioner.ClientRecord> stale = new ArrayList<>();
        for (Provisioner.ClientRecord c : clients) {
            if (c.clientId.isEmpty() || c.clientId.equals(currentClientId)) continue;
            if (!Provisioner.DESCRIPTION.equals(c.description)
                    || !c.deviceSpec.startsWith(Provisioner.DEVICE_SPEC)) continue;
            if (c.connections > 0) continue;
            if (!atLimit && nowMillis - c.authTimeMillis < CALM_IDLE_MS) continue;
            stale.add(c);
        }
        Collections.sort(stale, (a, b) -> Long.compare(a.authTimeMillis, b.authTimeMillis));
        List<String> out = new ArrayList<>();
        for (Provisioner.ClientRecord c : stale) {
            if (atLimit && out.size() >= AT_LIMIT_PER_PASS) break;
            out.add(c.clientId);
        }
        return out;
    }
}
