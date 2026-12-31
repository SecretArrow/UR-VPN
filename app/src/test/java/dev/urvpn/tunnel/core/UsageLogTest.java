package dev.urvpn.tunnel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Map;
import java.util.SortedMap;

/** The usage log's day records: pure string-to-string aggregation. */
public class UsageLogTest {

    @Test public void addsDeltasAndSessionsToTheSameDay() {
        String blob = "";
        blob = UsageLog.addToBlob(blob, "2026-12-30", 100, 50, 0);
        blob = UsageLog.addToBlob(blob, "2026-12-30", 200, 10, 1);
        blob = UsageLog.addToBlob(blob, "2026-12-30", 0, 0, 1);
        SortedMap<String, UsageLog.Day> days = UsageLog.readBlob(blob);
        assertEquals(1, days.size());
        UsageLog.Day day = days.get("2026-12-30");
        assertEquals(300, day.rx);
        assertEquals(60, day.tx);
        assertEquals(2, day.sessions);
    }

    @Test public void keepsSeparateDaysSorted() {
        String blob = "";
        blob = UsageLog.addToBlob(blob, "2026-12-31", 10, 5, 1);
        blob = UsageLog.addToBlob(blob, "2026-12-30", 90, 60, 1);
        SortedMap<String, UsageLog.Day> days = UsageLog.readBlob(blob);
        assertEquals(2, days.size());
        assertEquals("2026-12-30", days.firstKey());
        assertEquals(90, days.get("2026-12-30").rx);
        assertEquals(10, days.get("2026-12-31").rx);
    }

    @Test public void keepsOnlyTheNewestDays() {
        String blob = "";
        for (int d = 1; d <= 200; d++) {
            blob = UsageLog.addToBlob(blob, String.format("2026-%03d", d), 1, 1, 0);
        }
        SortedMap<String, UsageLog.Day> days = UsageLog.readBlob(blob);
        assertEquals(UsageLog.KEEP_DAYS, days.size());
        assertTrue(days.containsKey("2026-200"));
        assertTrue(!days.containsKey("2026-001"));
        assertEquals("2026-015", days.firstKey());
    }

    @Test public void refusesMalformedInput() {
        assertEquals(0, UsageLog.readBlob(null).size());
        assertEquals(0, UsageLog.readBlob("").size());
        assertEquals(0, UsageLog.readBlob("not json").size());
        assertEquals(0, UsageLog.readBlob("[1,2]").size());
        // negative deltas and sessions never enter the log
        String blob = UsageLog.addToBlob("", "2026-12-30", -50, -5, -2);
        UsageLog.Day day = UsageLog.readBlob(blob).get("2026-12-30");
        assertEquals(0, day.rx);
        assertEquals(0, day.tx);
        assertEquals(0, day.sessions);
    }

    @Test public void dayKeyFollowsTheLocalCalendar() {
        String key = UsageLog.dayKey(1798700000000L);
        assertTrue(key.matches("\\d{4}-\\d{2}-\\d{2}"));
        // the key of the same moment always parses back as the same day
        assertEquals(key, UsageLog.dayKey(1798700000000L));
    }
}
