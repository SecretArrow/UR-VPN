package dev.urvpn.tunnel.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

/**
 * Brings the tunnel back after the phone reboots when the user left it on. The start uses the
 * platform's own VPN action, the same path Always-on takes: the service then starts the tunnel
 * and its VPN leg with all the consent the system already granted.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        try {
            if (!new AppPrefs(context).wasRunning()) return;
            if (VpnService.prepare(context) != null) return; // no consent on this boot: let the user connect
            java.util.concurrent.Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    TunnelController.get(context).start();
                } catch (Throwable ignored) {
                }
                TunnelService.start(context);
                Intent service = new Intent(context, TunnelService.class)
                        .setAction(VpnService.SERVICE_INTERFACE)
                        .setPackage(context.getPackageName());
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        context.startForegroundService(service);
                    } else {
                        context.startService(service);
                    }
                } catch (Throwable ignored) {
                    // the user opens the app and connects; nothing to recover here
                }
            });
        } catch (Throwable ignored) {
            // never crash the boot
        }
    }
}
