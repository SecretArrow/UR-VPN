package dev.urvpn.tunnel.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class FormatAndSpeedTest {
    @Test public void bitRates() {
        assertEquals("0 bps", Format.bitsPerSecond(0));
        assertEquals("999 bps", Format.bitsPerSecond(999));
        assertEquals("1.00 kbps", Format.bitsPerSecond(1000));
        assertEquals("12.3 Mbps", Format.bitsPerSecond(12300000));
        assertEquals("125 Mbps", Format.bitsPerSecond(125000000));
        assertEquals("1.00 Gbps", Format.bitsPerSecond(1000000000));
        assertEquals("2.50 Gbps", Format.bitsPerSecond(2500000000L));
        assertEquals("0 bps", Format.bitsPerSecond(-5));
    }

    @Test public void durations() {
        assertEquals("00:00", Format.duration(0));
        assertEquals("00:59", Format.duration(59_000));
        assertEquals("05:09", Format.duration(309_000));
        assertEquals("1:00:00", Format.duration(3_600_000));
        assertEquals("2:05:09", Format.duration(7509_000));
        assertEquals("00:00", Format.duration(-1));
    }

    @Test public void meterFirstReadingIsZero() {
        SpeedMeter m = new SpeedMeter();
        m.update(1000, 500, 1000);
        assertEquals(0, m.downBitsPerSecond());
        assertEquals(0, m.upBitsPerSecond());
    }

    @Test public void meterRate() {
        SpeedMeter m = new SpeedMeter();
        m.update(0, 0, 1000);
        m.update(1250, 250, 2000); // 1250 B and 250 B over exactly 1 s
        assertEquals(10000, m.downBitsPerSecond());
        assertEquals(2000, m.upBitsPerSecond());
    }

    @Test public void meterIgnoresShortWindows() {
        SpeedMeter m = new SpeedMeter();
        m.update(0, 0, 1000);
        m.update(1250, 0, 1150); // 150 ms: ignored, the baseline is kept
        assertEquals(0, m.downBitsPerSecond());
        m.update(2500, 0, 2000); // exactly one second after the accepted baseline
        assertEquals(20000, m.downBitsPerSecond());
    }

    @Test public void meterResetsOnCounterRestart() {
        SpeedMeter m = new SpeedMeter();
        m.update(10_000, 0, 1000);
        m.update(20_000, 0, 2000);
        assertEquals(80000, m.downBitsPerSecond());
        m.update(500, 0, 3000); // counters went backwards: no spike
        assertEquals(0, m.downBitsPerSecond());
        m.update(1500, 0, 4000);
        assertEquals(8000, m.downBitsPerSecond());
    }

    @Test public void meterReset() {
        SpeedMeter m = new SpeedMeter();
        m.update(0, 0, 1000);
        m.update(1000, 0, 2000);
        assertTrue(m.downBitsPerSecond() > 0);
        m.reset();
        assertEquals(0, m.downBitsPerSecond());
    }
}
