package dev.urvpn.tunnel.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The dead-exit decision: only when the phone's network is fine, nothing is answering,
 *  the switch has been off for the dwell time, and the last switch was long enough ago. */
public class DeadExitPolicyTest {

    @Test public void switchesWhenStuckLongEnough() {
        assertTrue(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS, Long.MAX_VALUE, false, false, true));
        assertTrue(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS * 10, DeadExitPolicy.BACKOFF_MS, false, false, true));
    }

    @Test public void waitsForTheDwellTime() {
        assertFalse(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS - 1, Long.MAX_VALUE, false, false, true));
        assertFalse(DeadExitPolicy.shouldSwitch(true,
                0, Long.MAX_VALUE, false, false, true));
    }

    @Test public void respectsTheBackoffBetweenSwitches() {
        assertFalse(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS, DeadExitPolicy.BACKOFF_MS - 1, false, false, true));
        assertTrue(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS, DeadExitPolicy.BACKOFF_MS, false, false, true));
    }

    @Test public void neverBlocksOnAWorkingTunnelOrBadLink() {
        // a provider is answering: nothing to fix
        assertFalse(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS * 2, Long.MAX_VALUE, true, false, true));
        // the phone's own network is down: the exit is not the problem
        assertFalse(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS * 2, Long.MAX_VALUE, false, false, false));
        // a walk is already running
        assertFalse(DeadExitPolicy.shouldSwitch(true,
                DeadExitPolicy.STUCK_MS * 2, Long.MAX_VALUE, false, true, true));
    }

    @Test public void theUsersSwitchRulesThemAll() {
        assertFalse(DeadExitPolicy.shouldSwitch(false,
                DeadExitPolicy.STUCK_MS * 2, Long.MAX_VALUE, false, false, true));
    }
}
