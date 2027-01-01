package dev.urvpn.tunnel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** The client housekeeping: only this app's idle leftovers go, the current client and anyone
 *  else's stay, and at the limit the longest-idle ones go first, a couple per pass. */
public class ClientHousekeepingTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long HOUR = 3_600_000L;

    private static Provisioner.ClientRecord client(String id, String description, String spec, long auth, int conns) {
        return new Provisioner.ClientRecord(id, description, spec, auth, conns);
    }

    @Test public void calmModeRemovesOnlyDayOldLeftovers() {
        List<Provisioner.ClientRecord> clients = Arrays.asList(
                client("current", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 3 * HOUR, 0),
                client("old", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 30 * HOUR, 0),
                client("recent", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 2 * HOUR, 0),
                client("other-app", "temp-muse-vpn", "go", NOW - 100 * HOUR, 0));
        assertEquals(Arrays.asList("old"), ClientHousekeeping.plan(clients, "current", false, NOW));
    }

    @Test public void atTheLimitTheLongestIdleGoFirstTwoPerPass() {
        List<Provisioner.ClientRecord> clients = Arrays.asList(
                client("current", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW, 0),
                client("newest", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - HOUR, 0),
                client("middle", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 5 * HOUR, 0),
                client("oldest", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 50 * HOUR, 0),
                client("busy", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 90 * HOUR, 1),
                client("other-app", "something-else", "go", NOW - 90 * HOUR, 0));
        assertEquals(Arrays.asList("oldest", "middle"), ClientHousekeeping.plan(clients, "current", true, NOW));
    }

    @Test public void neverTheCurrentTheBusyOrAnotherApps() {
        List<Provisioner.ClientRecord> clients = Arrays.asList(
                client("current", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 100 * HOUR, 0),
                client("busy", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 100 * HOUR, 1),
                client("other-app", Provisioner.DESCRIPTION, "go", NOW - 100 * HOUR, 0),
                client("other-desc", "another app", Provisioner.DEVICE_SPEC, NOW - 100 * HOUR, 0),
                client("", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 100 * HOUR, 0));
        assertTrue(ClientHousekeeping.plan(clients, "current", true, NOW).isEmpty());
    }

    @Test public void unknownAuthTimeCountsAsOldest() {
        List<Provisioner.ClientRecord> clients = Arrays.asList(
                client("known", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, NOW - 100 * HOUR, 0),
                client("unknown", Provisioner.DESCRIPTION, Provisioner.DEVICE_SPEC, 0, 0));
        assertEquals(Arrays.asList("unknown", "known"), ClientHousekeeping.plan(clients, "", true, NOW));
    }
}
