package dev.urvpn.tunnel;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.core.app.ActivityScenario;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelService;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.ui.MainActivity;

/**
 * The platform VPN: the service registers as an Android VPN, establishes the TUN interface
 * and reports it in the state. The workflow grants the VPN consent appop to the app before
 * the suite runs; when it could not, these checks skip rather than fail.
 */
@RunWith(AndroidJUnit4.class)
public class VpnInstrumentedTest {

    private static void await(TunnelController c, boolean wantActive, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (c.state().deviceVpnActive != wantActive && System.currentTimeMillis() < deadline) {
            Thread.sleep(150);
        }
    }

    @Test public void serviceDeclaresTheVpnIntent() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Intent vpnIntent = new Intent(VpnService.SERVICE_INTERFACE).setPackage(ctx.getPackageName());
        assertNotNull("the app must resolve android.net.VpnService (Settings > VPN lists it)",
                ctx.getPackageManager().resolveService(vpnIntent, 0));
    }

    @Test public void vpnServiceEstablishesTunInterface() throws InterruptedException {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        if (VpnService.prepare(ctx) != null) {
            // the emulator runner reinstalls the packages right before the test, which resets
            // the platform's VPN consent: grant it again here, as the shell user
            try (android.os.ParcelFileDescriptor pfd = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation().executeShellCommand(
                            "cmd appops set " + ctx.getPackageName() + " android:activate_vpn allow")) {
                // the command has no output; closing waits for it to finish
            } catch (Exception ignored) {
                // the assertion below says what happened
            }
        }
        assertTrue("VPN consent could not be granted on this emulator", VpnService.prepare(ctx) == null);
        ActivityScenario.launch(MainActivity.class); // foreground, as a user connecting would be
        TunnelController c = TunnelController.get(ctx);
        boolean previous = c.prefs().deviceVpn();
        c.prefs().deviceVpn(true);
        try {
            assertTrue("TunnelService.start returned false", TunnelService.start(ctx));
            await(c, true, 20_000);
            assertTrue("the TUN interface must be established (state=" + c.state().statusText()
                    + " err=" + c.state().deviceVpnError + ")", c.state().deviceVpnActive);
            assertTrue(c.state().deviceVpnEnabled);
        } finally {
            TunnelService.stop(ctx);
            await(c, false, 10_000);
            assertFalse("the VPN must come down with the stop action (state="
                    + c.state().statusText() + ")", c.state().deviceVpnActive);
            c.prefs().deviceVpn(previous);
        }
    }
}
