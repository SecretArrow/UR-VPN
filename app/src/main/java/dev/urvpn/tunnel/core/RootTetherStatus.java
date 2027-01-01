package dev.urvpn.tunnel.core;

/**
 * The states the root tethering leg reports; stored in the preferences so the settings screen
 * can show what the rules last came to, even right after the process came back.
 */
public final class RootTetherStatus {
    public static final int OFF = 0;
    public static final int ACTIVE = 1;
    public static final int NO_ROOT = 2;
    public static final int DENIED = 3;
    public static final int ERROR = 4;
    public static final int WAITING = 5;

    private RootTetherStatus() {}
}
