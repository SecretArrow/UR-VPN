package dev.urvpn.tunnel.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The "avoid used IP" walk, as pure logic so it is unit-tested without a network:
 * the order of providers to try, and what to do with each exit IP the tunnel reports.
 */
public final class FreshIpPolicy {
    private FreshIpPolicy() {}

    public enum Verdict {
        /** A fresh exit: keep it. */
        ACCEPT,
        /** The exit is in the history: move on to the next provider. */
        REJECT_USED,
        /** The exit's address could not be read: keep it only as a last resort. */
        UNVERIFIED
    }

    /**
     * Providers to try, in order: the caller's order (the API ranks by quality), without those
     * already tried in this walk, and without duplicates. At most maxAttempts entries.
     */
    public static List<ProviderEntry> plan(List<ProviderEntry> candidates, Set<String> tried, int maxAttempts) {
        List<ProviderEntry> out = new ArrayList<>();
        if (candidates == null) return out;
        LinkedHashSet<String> seen = new LinkedHashSet<>(tried == null ? Collections.emptySet() : tried);
        int limit = Math.max(1, maxAttempts);
        for (ProviderEntry p : candidates) {
            if (p == null || p.clientId.isEmpty()) continue;
            if (!seen.add(p.clientId)) continue;
            out.add(p);
            if (out.size() >= limit) break;
        }
        return out;
    }

    public static Verdict verdict(String exitIp, boolean usedInHistory, boolean avoidUsedIp) {
        if (!avoidUsedIp) return Verdict.ACCEPT;
        if (exitIp == null || exitIp.isEmpty()) return Verdict.UNVERIFIED;
        return usedInHistory ? Verdict.REJECT_USED : Verdict.ACCEPT;
    }

    /** Whether to keep an unverified exit: only once the walk has run out of candidates. */
    public static boolean keepUnverified(boolean moreCandidates) {
        return !moreCandidates;
    }
}
