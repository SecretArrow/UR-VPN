package dev.urvpn.tunnel.core;

/**
 * When to give up on the chosen exit and dial another one in the same country: the tunnel has
 * been stuck without a single responding provider for a while, no walk is already running, the
 * phone's own network is fine (so the provider is the problem, not the link), and the last
 * switch was long enough ago. Pure values in, decision out — the controller owns the clocks.
 */
public final class DeadExitPolicy {

    /** Stuck this long with zero providers before switching: the SDK gets its own retry window first. */
    public static final long STUCK_MS = 25_000L;

    /** At least this long between two automatic switches, so a dead location cannot spin the dial. */
    public static final long BACKOFF_MS = 90_000L;

    private DeadExitPolicy() {}

    /**
     * @param enabled the user's switch
     * @param stuckMs how long the session has had zero providers now
     * @param sinceSwitchMs how long since the last automatic switch (Long.MAX_VALUE when never)
     * @param providersConnected whether at least one provider is answering right now
     * @param walkRunning whether a fresh-IP walk is already in flight
     * @param phoneNetworkFine whether the phone's own (non-VPN) network can reach the internet
     */
    public static boolean shouldSwitch(boolean enabled, long stuckMs, long sinceSwitchMs,
                                       boolean providersConnected, boolean walkRunning, boolean phoneNetworkFine) {
        if (!enabled || providersConnected || walkRunning || !phoneNetworkFine) return false;
        return stuckMs >= STUCK_MS && sinceSwitchMs >= BACKOFF_MS;
    }
}
