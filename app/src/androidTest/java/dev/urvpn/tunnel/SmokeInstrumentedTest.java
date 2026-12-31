package dev.urvpn.tunnel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import dev.urvpn.tunnel.core.ApiKeyManager;
import dev.urvpn.tunnel.core.SecretStore;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.ui.MainActivity;

/** On-device checks: the controller and the multi-key rotation. */
@RunWith(AndroidJUnit4.class)
public class SmokeInstrumentedTest {
    @Test public void controllerStartsStoppedAndStaysSafe() {
        TunnelController c = TunnelController.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        TunnelState s = c.state();
        assertEquals(TunnelState.Status.STOPPED, s.status);
        assertTrue(s.shareModeOff);
        assertTrue(s.allowDirectOff);
        assertTrue(s.postQuantum);
        assertEquals(0, s.sharedBytes);
        c.stop(); // must be safe to call at any time
        assertEquals(TunnelState.Status.STOPPED, c.state().status);
    }

    @Test public void apiKeyRotationWalksSelectedKeys() {
        android.content.Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SecretStore secrets = SecretStore.get(ctx);
        ApiKeyManager keys = new ApiKeyManager(secrets);
        for (ApiKeyManager.Entry e : keys.list()) keys.remove(e.id); // clean slate
        assertTrue(keys.add("A", "urn_" + new String(new char[24]).replace('\0', 'A')));
        assertTrue(keys.add("B", "urn_" + new String(new char[24]).replace('\0', 'B')));
        assertTrue(keys.add("C", "urn_" + new String(new char[24]).replace('\0', 'C')));
        keys.setEnabled(keys.list().get(2).id, false); // C unchecked
        assertEquals(2, keys.enabled().size());
        ApiKeyManager.Entry first = keys.pickNext();
        assertNotNull(first);
        keys.advanceRotation(first);
        ApiKeyManager.Entry second = keys.pickNext();
        assertNotNull(second);
        assertFalse(second.id.equals(first.id)); // rotation moved to the other selected key
        keys.advanceRotation(second);
        assertEquals(first.id, keys.pickNext().id); // and back
        keys.setEnabled(keys.list().get(1).id, false);
        assertEquals(1, keys.enabled().size());
        assertEquals(keys.enabled().get(0).id, keys.pickNext().id);
        ApiKeyManager.PerKeyState st = keys.prefsFor(first.id);
        st.clientId("client-1");
        assertEquals("client-1", st.clientId());
        assertFalse("client-1".equals(keys.prefsFor(second.id).clientId())); // the other key stays empty
        keys.remove(first.id);
        assertEquals("", keys.prefsFor(first.id).clientId());
        assertFalse(keys.add("dup", keys.list().isEmpty() ? "urn_x" : keys.list().get(0).key));
        assertFalse(keys.add("bad", "not-a-key"));
        for (ApiKeyManager.Entry e : keys.list()) keys.remove(e.id);
    }

    @Test public void mainActivityLaunches() {
        androidx.test.core.app.ActivityScenario.launch(MainActivity.class);
    }

    /** Every screen the user can reach opens without crashing. */
    @Test public void allScreensLaunch() {
        androidx.test.core.app.ActivityScenario.launch(MainActivity.class);
        Class<? extends android.app.Activity>[] screens = new Class[]{
                dev.urvpn.tunnel.ui.DailyStatsActivity.class,
                dev.urvpn.tunnel.ui.WeeklyStatsActivity.class,
                dev.urvpn.tunnel.ui.MonthlyStatsActivity.class,
                dev.urvpn.tunnel.ui.CredentialSettingsActivity.class,
                dev.urvpn.tunnel.ui.TunnelSettingsActivity.class,
                dev.urvpn.tunnel.ui.HotspotSettingsActivity.class,
                dev.urvpn.tunnel.ui.NotificationSettingsActivity.class,
                dev.urvpn.tunnel.ui.HistorySettingsActivity.class,
                dev.urvpn.tunnel.ui.AboutSettingsActivity.class,
        };
        for (Class<? extends android.app.Activity> screen : screens) {
            androidx.test.core.app.ActivityScenario.launch(screen);
        }
    }
}
