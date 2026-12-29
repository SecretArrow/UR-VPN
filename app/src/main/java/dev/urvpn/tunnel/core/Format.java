package dev.urvpn.tunnel.core;

/** Display helpers for the dashboard: bit rates and session durations. Pure and unit-tested. */
public final class Format {
    private Format() {}

    /** Bits per second as "12.3 Mbps"; 0 as "0 bps". */
    public static String bitsPerSecond(long bitsPerSecond) {
        if (bitsPerSecond < 0) bitsPerSecond = 0;
        if (bitsPerSecond < 1000) return bitsPerSecond + " bps";
        double v = bitsPerSecond;
        String[] units = {"kbps", "Mbps", "Gbps", "Tbps"};
        int unit = -1;
        while (v >= 1000 && unit + 1 < units.length) {
            v /= 1000;
            unit++;
        }
        if (v >= 100) return Math.round(v) + " " + units[unit];
        if (v >= 10) return String.format(java.util.Locale.US, "%.1f", v) + " " + units[unit];
        return String.format(java.util.Locale.US, "%.2f", v) + " " + units[unit];
    }

    /** "2:05:09" (h:mm:ss) or "05:09" (mm:ss) for the session clock. */
    public static String duration(long millis) {
        if (millis < 0) millis = 0;
        long totalSeconds = millis / 1000;
        long h = totalSeconds / 3600;
        long m = (totalSeconds % 3600) / 60;
        long s = totalSeconds % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(java.util.Locale.US, "%02d:%02d", m, s);
    }
}
