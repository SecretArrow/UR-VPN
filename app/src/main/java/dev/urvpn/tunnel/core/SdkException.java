package dev.urvpn.tunnel.core;

/** An SDK call failed (including a native library that could not be loaded). */
public final class SdkException extends Exception {
    public SdkException(String message, Throwable cause) {
        super(message, cause);
    }

    public SdkException(String message) {
        super(message);
    }
}
