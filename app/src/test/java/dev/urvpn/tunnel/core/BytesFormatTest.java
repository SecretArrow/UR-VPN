package dev.urvpn.tunnel.core;

import static org.junit.Assert.*;
import dev.urvpn.tunnel.util.BytesFormat;
import org.junit.Test;

/** The golden vectors of URnetwork's embed contract (decimal units, ties to even). */
public class BytesFormatTest {
    private void check(long bytes, String text) {
        assertEquals(text, BytesFormat.format(bytes));
    }

    @Test public void small() {
        check(0, "0 B"); check(999, "999 B"); check(1000, "1.0 kB"); check(999949, "999.9 kB");
    }

    @Test public void tiesToEven() {
        check(1050, "1.0 kB"); check(1150, "1.2 kB"); check(1250, "1.2 kB"); check(1750, "1.8 kB");
    }

    @Test public void unitBoundaries() {
        check(999950, "1.0 MB"); check(999999, "1.0 MB");
    }

    @Test public void large() {
        check(1234567890L, "1.2 GB"); check(5000000000L, "5.0 GB"); check(10000000000L, "10.0 GB");
        check(3000000000000L, "3.0 TB"); check(Long.MAX_VALUE, "9.2 EB");
    }

    @Test public void negativeIsZero() {
        check(-5, "0 B");
    }
}
