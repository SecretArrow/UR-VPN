package dev.urvpn.tunnel.util;

/**
 * Decimal byte amounts (1 kB = 1000 B), exactly as URnetwork's embed contract formats them:
 * below 1000 bytes "N B", otherwise one decimal in kB, MB, GB, TB, PB or EB, computed with
 * integer arithmetic and ties rounded to even, so every platform prints the same text.
 */
public final class BytesFormat {
    private BytesFormat() {}

    private static final String[] UNITS = {"B", "kB", "MB", "GB", "TB", "PB", "EB"};

    public static String format(long bytes) {
        if (bytes < 0) bytes = 0;
        if (bytes < 1000) return bytes + " B";
        long tenth = 100; // a tenth of kB
        int unit = 1;
        long q, r;
        while (true) {
            q = bytes / tenth;
            r = bytes % tenth;
            long twice = r > Long.MAX_VALUE / 2 ? Long.MAX_VALUE : 2 * r;
            if (twice > tenth || (twice == tenth && (q & 1L) == 1L)) q += 1;
            if (q >= 10000 && unit + 1 < UNITS.length) {
                unit += 1;
                tenth = times(tenth, 1000);
                continue;
            }
            break;
        }
        return (q / 10) + "." + (q % 10) + " " + UNITS[unit];
    }

    private static long times(long a, long b) {
        long r = a * b;
        if (a != 0 && r / a != b) return Long.MAX_VALUE;
        return r;
    }
}
