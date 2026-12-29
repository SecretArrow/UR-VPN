package dev.urvpn.tunnel.core;

/**
 * Turns byte counters into a bits-per-second rate between two readings. Pure and unit-tested:
 * the controller feeds it on every status tick (about once a second).
 */
public final class SpeedMeter {
    private long lastRx;
    private long lastTx;
    private long lastAtMillis;
    private long downBitsPerSecond;
    private long upBitsPerSecond;

    public void update(long rxBytes, long txBytes, long atMillis) {
        if (lastAtMillis == 0) {
            lastRx = rxBytes;
            lastTx = txBytes;
            lastAtMillis = atMillis;
            downBitsPerSecond = 0;
            upBitsPerSecond = 0;
            return;
        }
        long elapsed = atMillis - lastAtMillis;
        if (elapsed < 200) return; // too short for a stable rate
        if (rxBytes < lastRx || txBytes < lastTx) {
            // counters restarted (a new connection): reset without reporting a spike
            lastRx = rxBytes;
            lastTx = txBytes;
            lastAtMillis = atMillis;
            downBitsPerSecond = 0;
            upBitsPerSecond = 0;
            return;
        }
        double seconds = elapsed / 1000.0;
        downBitsPerSecond = Math.round((rxBytes - lastRx) * 8 / seconds);
        upBitsPerSecond = Math.round((txBytes - lastTx) * 8 / seconds);
        lastRx = rxBytes;
        lastTx = txBytes;
        lastAtMillis = atMillis;
    }

    public void reset() {
        lastAtMillis = 0;
        downBitsPerSecond = 0;
        upBitsPerSecond = 0;
    }

    public long downBitsPerSecond() {
        return downBitsPerSecond;
    }

    public long upBitsPerSecond() {
        return upBitsPerSecond;
    }
}
