package dev.urvpn.tunnel.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.HashSet;
import java.util.Set;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;


import dev.urvpn.tunnel.BuildConfig;
import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.ui.MainActivity;

/**
 * The foreground service that keeps the tunnel alive in the background, shows a persistent
 * notification with the live status, and — while the device-wide VPN is switched on — carries
 * every app's traffic through the tunnel as a real Android VPN (VpnService + TUN).
 *
 * The tunnel's device itself lives in {@link TunnelController}, which outlives screens; this
 * service reports it, offers Disconnect / New IP actions, and bridges the platform TUN:
 * packets from the phone's apps go into the SDK (which NATs them through the exit providers)
 * and the packets the network returns go back into the TUN. The app's own traffic stays
 * outside the TUN, so the SDK's connections can never loop through the interface.
 */
public final class TunnelService extends VpnService {
    public static final String CHANNEL_ID = "tunnel_status";
    public static final int NOTIFICATION_ID = 41;
    public static final String ACTION_STOP = "dev.urvpn.tunnel.action.STOP";
    /** The forced stop: no graceful path may stand in its way, not even the app's own process. */
    public static final String ACTION_STOP_FORCE = "dev.urvpn.tunnel.action.STOP_FORCE";
    public static final String ACTION_ROTATE = "dev.urvpn.tunnel.action.ROTATE";
    public static final String ACTION_APPLY_VPN = "dev.urvpn.tunnel.action.APPLY_VPN";

    private final TunnelController.Listener listener = state -> {
        // TunnelController posts state on the main thread
        try {
            updateNotification(state);
        } catch (Throwable ignored) {
            // a notification failure must never take the tunnel down
        }
    };

    /** The controller tells this service whenever its session changes; see startVpn/stopVpn. */
    private final TunnelController.VpnHost vpnHost = session -> {
        // called on the controller's worker thread
        try {
            applySession(session);
        } catch (Throwable ignored) {
            // the VPN leg is best effort on top of the session, never the other way round
        }
    };

    // the platform's tether constants, hidden from the public SDK since they moved to TetheringManager
    private static final String ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED";
    private static final String EXTRA_ACTIVE_TETHER = "tetherArray";
    private static final String EXTRA_ACTIVE_LOCAL_ONLY = "android.net.extra.ACTIVE_LOCAL_ONLY";

    private final Handler main = new Handler(Looper.getMainLooper());
    private TunnelController controller;
    private volatile VpnTunBridge vpn;
    private boolean watching;
    private int lastSpeedSampleAt;
    private final StringBuilder lastLine = new StringBuilder();

    /** The interfaces the platform's tether broadcast named; merged into the SDK report. */
    private final Set<String> platformTethered = new HashSet<>();
    private BroadcastReceiver tetherReceiver;
    private android.net.ConnectivityManager.NetworkCallback networkCallback;
    private boolean reportingTether;

    @Override
    public IBinder onBind(Intent intent) {
        // VpnService.onBind answers the system's bind for the VPN interface; anything else is
        // not supported (the app uses startService for its own control actions).
        return super.onBind(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        controller = TunnelController.get(this);
        createChannel();
        startInForeground(buildNotification(controller.state()), true);
        controller.addListener(listener);
        controller.setVpnHost(vpnHost);
        watching = true;
        startTetherReporting();
        startNetworkWatching();
    }

    /**
     * The phone's default network came, went or changed its links: tell the SDK at once, so a
     * wi-fi-to-mobile handover re-routes immediately instead of timing out, and the dead-exit
     * dwell restarts on the new link.
     */
    private void startNetworkWatching() {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm == null || networkCallback != null) return;
            networkCallback = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network network) {
                    if (controller != null) controller.networkChanged();
                }
                @Override public void onLost(android.net.Network network) {
                    if (controller != null) controller.networkChanged();
                }
            };
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (Throwable ignored) {
            // the SDK's own network handling still runs
        }
    }

    private void stopNetworkWatching() {
        if (networkCallback == null) return;
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(networkCallback);
        } catch (Throwable ignored) {}
        networkCallback = null;
    }

    // ------------------------------------------------------------------ tether interfaces

    /**
     * Reports the tethering interfaces to the SDK's hotspot proxy, whenever the platform's tether
     * broadcast fires and on a slow poll for the vendors that name the hotspot without one. The
     * proxy only ever binds a downstream, never the phone's own uplink or the tunnel.
     */
    private void startTetherReporting() {
        if (reportingTether) return;
        reportingTether = true;
        tetherReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                try {
                    platformTethered.clear();
                    collect(intent, EXTRA_ACTIVE_TETHER);
                    collect(intent, EXTRA_ACTIVE_LOCAL_ONLY);
                } catch (Throwable ignored) {}
                // the broadcast can fire before the new interface's IPv4 address is
                // enumerable through NetworkInterface: re-report on a short burst,
                // not only at the next 10 s poll
                reportTetherInterfaces();
                main.postDelayed(() -> { if (reportingTether) reportTetherInterfaces(); }, 500);
                main.postDelayed(() -> { if (reportingTether) reportTetherInterfaces(); }, 2_000);
                main.postDelayed(() -> { if (reportingTether) reportTetherInterfaces(); }, 5_000);
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ACTION_TETHER_STATE_CHANGED);
            // the register call returns the platform's last sticky tether state: the
            // interfaces may already be tethered when the tunnel starts, and an OEM
            // that does not redeliver the hidden broadcast to third-party receivers
            // never fires onReceive at all. The broadcast is protected (only the
            // system may send it), so an exported receiver is safe — and unlike
            // RECEIVER_NOT_EXPORTED it also receives that sticky state, whose
            // sender is unknown at delivery
            Intent sticky = androidx.core.content.ContextCompat.registerReceiver(this,
                    tetherReceiver, filter,
                    androidx.core.content.ContextCompat.RECEIVER_EXPORTED);
            if (sticky != null) {
                platformTethered.clear();
                collect(sticky, EXTRA_ACTIVE_TETHER);
                collect(sticky, EXTRA_ACTIVE_LOCAL_ONLY);
            }
        } catch (Throwable ignored) {
            // the poll below still reports on vendors without the broadcast
        }
        reportTetherInterfaces();
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!reportingTether) return;
                reportTetherInterfaces();
                main.postDelayed(this, 10_000);
            }
        }, 10_000);
    }

    private void reportTetherInterfaces() {
        try {
            com.bringyour.hotspot.HotspotInterfaceList report = TetherIfaces.current(platformTethered);
            android.util.Log.i("TetherIfaces", "reporting " + report.len() + " tether interface(s)"
                    + (platformTethered.isEmpty() ? "" : " from " + platformTethered));
            controller.pushHotspotInterfaces(report);
            reapplyVpn();
            syncRootTether(report);
        } catch (Throwable t) {
            android.util.Log.w("TetherIfaces", "tether report failed", t);
        }
    }

    /**
     * Carries the same report to the root tethering leg, on the VPN's executor: a su call can
     * block for as long as the root manager waits for the user, so never on the main thread.
     */
    private void syncRootTether(com.bringyour.hotspot.HotspotInterfaceList report) {
        final TunnelService self = this;
        final com.bringyour.hotspot.HotspotInterfaceList r = report;
        VPN_EXECUTOR.execute(() -> {
            try {
                RootTether.get().sync(self, self.controller.prefs(),
                        self.controller.prefs().isRootTethering(BuildConfig.ROOT_TETHERING_DEFAULT),
                        RootTetherPlan.ifaces(r),
                        VpnTunConfig.fromSession(self.controller.currentSession(), null),
                        self.getPackageName());
            } catch (Throwable ignored) {
                // the proxy leg and the tunnel itself never depend on this one
            }
        });
    }

    /**
     * Re-applies the session to the TUN bridge on the executor (never the main thread). The
     * SDK's packet flow can end on its own; a bridge without a flow keeps the interface up and
     * captures into a black hole, so this periodic touch is what starts a new flow.
     */
    private void reapplyVpn() {
        final VpnTunBridge b = vpn;
        if (b == null) return;
        VPN_EXECUTOR.execute(() -> {
            TunnelSession ses = controller.currentSession();
            if (ses != null) b.applySession(ses);
        });
    }

    private void collect(Intent intent, String extra) {
        try {
            java.util.ArrayList<String> names = intent.getStringArrayListExtra(extra);
            if (names != null) platformTethered.addAll(names);
        } catch (Throwable ignored) {}
    }

    private void stopTetherReporting() {
        reportingTether = false;
        if (tetherReceiver != null) {
            try {
                unregisterReceiver(tetherReceiver);
            } catch (Throwable ignored) {}
            tetherReceiver = null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (intent == null) {
            // START_STICKY restart after the process was killed: the TUN went down with the
            // process. Restore like the boot receiver does.
            if (controller.prefs().wasRunning() && VpnService.prepare(this) == null) {
                controller.start();
                if (controller.prefs().deviceVpn()) startVpn();
            }
            return START_STICKY;
        }
        if (ACTION_STOP_FORCE.equals(action)) {
            // the third unproductive tap on disconnect: the tunnel's state was already asked to
            // stop; whatever still holds it — a wedged worker, a stuck SDK call — goes with the
            // process. The write lands first, so the phone never brings the tunnel back by
            // itself after this.
            try {
                controller.prefs().wasRunningNow(false);
            } catch (Throwable ignored) {}
            controller.stop();
            stopVpn();
            stopForeground(true);
            stopSelf();
            main.postDelayed(() -> {
                try {
                    android.os.Process.killProcess(android.os.Process.myPid());
                } catch (Throwable ignored) {
                    // already gone
                }
            }, 800);
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            controller.stop();
            stopVpn();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_ROTATE.equals(action)) {
            controller.rotate();
        }
        if (ACTION_APPLY_VPN.equals(action)) {
            // the device-vpn or root-tethering setting changed while the service runs: apply
            // the TUN leg and the root rules at once, in both directions
            if (controller.prefs().deviceVpn()) startVpn();
            else stopVpn();
            syncRootTether(TetherIfaces.current(platformTethered));
            return START_STICKY;
        }
        boolean systemVpnStart = VpnService.SERVICE_INTERFACE.equals(action);
        if (systemVpnStart) {
            // Always-on / the system (re)started the VPN itself: bring the tunnel back too
            TunnelState s = controller.state();
            if (!s.isBusy() && !s.isConnected()) controller.start();
        }
        if (intent != null && (controller.prefs().deviceVpn() || systemVpnStart)) {
            startVpn();
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // keep running with the notification when the user swipes the app away
        super.onTaskRemoved(rootIntent);
    }

    /** The user revoked the VPN in the system settings (or another VPN took the slot). */
    @Override
    public void onRevoke() {
        stopVpn();
        controller.stop();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopNetworkWatching();
        stopTetherReporting();
        if (watching && controller != null) {
            controller.removeListener(listener);
            controller.setVpnHost(null);
        }
        watching = false;
        stopVpn();
        super.onDestroy();
    }

    /** Android 14+ demands the service stops shortly after the platform raises a timeout. */
    @Override
    public void onTimeout(int startId) {
        stopVpn();
        stopSelf();
    }

    // ------------------------------------------------------------------ platform VPN (TUN)

    /** establish() is a binder call that can wait seconds on a busy system server (Play
     *  vitals: ANRs in establishVpn) — never run it on the main thread. */
    private static final java.util.concurrent.ExecutorService VPN_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ur-vpn-establish");
                t.setDaemon(true);
                return t;
            });
    private volatile boolean vpnWanted;

    /** Establishes the TUN interface when the user wants the device-wide VPN. */
    private void startVpn() {
        if (vpn != null && vpn.isUp()) return;
        vpnWanted = true;
        final TunnelService self = this;
        VPN_EXECUTOR.execute(() -> {
            if (!vpnWanted || (vpn != null && vpn.isUp())) return;
            VpnTunBridge bridge = new VpnTunBridge(self, java.util.Collections.singletonList(self.getPackageName()));
            try {
                bridge.start(VpnTunConfig.defaults());
                if (!vpnWanted) { // a stop raced the establish
                    bridge.stop();
                    return;
                }
                vpn = bridge;
                // a session may already run (the connect path starts the service and controller
                // together): attach its packet paths right away
                TunnelSession session = controller.currentSession();
                if (session != null) bridge.applySession(session);
                controller.setDeviceVpnActive(true);
            } catch (Throwable t) {
                bridge.stop();
                vpn = null;
                controller.setDeviceVpnActive(false);
                TunnelState s = controller.state();
                if (s.isBusy() || s.isConnected()) {
                    // the tunnel itself still runs (in-app mode); the message says what is missing
                    controller.vpnError("VPN perangkat gagal dimulai: " + safeVpnError(t)
                            + " — tunnel berjalan dalam aplikasi saja");
                }
            }
        });
    }

    private void stopVpn() {
        vpnWanted = false;
        VpnTunBridge b = vpn;
        vpn = null;
        if (b != null) {
            try {
                b.stop();
            } catch (Throwable ignored) {}
        }
        if (controller != null) {
            controller.setDeviceVpnActive(false);
            // the root tethering rules point at this TUN: take them down with it
            final TunnelService self = this;
            VPN_EXECUTOR.execute(() -> {
                try {
                    RootTether.get().sync(self, self.controller.prefs(), false,
                            java.util.Collections.emptyList(), null, self.getPackageName());
                } catch (Throwable ignored) {
                    // the rules answer to the next run's cleanup as well
                }
            });
        }
    }

    private void applySession(TunnelSession session) {
        VpnTunBridge b = vpn;
        if (b != null) b.applySession(session);
    }

    private static String safeVpnError(Throwable t) {
        if (t == null) return "tidak diketahui";
        String m = t.getMessage();
        if (m == null || m.isEmpty()) m = t.getClass().getSimpleName();
        return m;
    }

    // ------------------------------------------------------------------ notification

    private void startInForeground(Notification notification, boolean first) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                // specialUse: the tunnel must keep running as long as the user leaves it on;
                // dataSync alone would be stopped by the platform after six hours.
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                                | ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            // without a notification the platform refuses the foreground state: stop cleanly
            if (!first) stopSelf();
        }
    }

    private void createChannel() {
        // both channels live in the one notification system
        NotificationCenter.createChannels(this);
    }

    private void updateNotification(TunnelState s) {
        // throttle the ticker to about once per second
        int now = (int) (System.currentTimeMillis() / 1000);
        String line = s.statusText() + "|" + s.exitIp + "|" + s.downBitsPerSecond + "/" + s.upBitsPerSecond;
        if (now == lastSpeedSampleAt && line.equals(lastLine.toString())) return;
        lastSpeedSampleAt = now;
        lastLine.setLength(0);
        lastLine.append(line);
        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(s));
    }

    private Notification buildNotification(TunnelState s) {
        String title;
        String text;
        if (s.isConnected()) {
            title = getString(R.string.notif_connected_title, s.destinationLabel);
            StringBuilder b = new StringBuilder();
            b.append(getString(R.string.notif_exit_ip, s.exitIp.isEmpty() ? "…" : s.exitIp));
            if (s.deviceVpnActive) b.append(" · ").append(getString(R.string.notif_device_vpn));
            if (s.exitIpCheckedAt > 0 && !s.exitIpFresh) b.append(" · ").append(getString(R.string.used_ip));
            b.append('\n').append(getString(R.string.notif_speed,
                    Format.bitsPerSecond(s.downBitsPerSecond), Format.bitsPerSecond(s.upBitsPerSecond)));
            if (s.sessionStartedAt > 0) {
                b.append(" · ").append(getString(R.string.notif_duration,
                        Format.duration(System.currentTimeMillis() - s.sessionStartedAt)));
            }
            text = b.toString();
        } else if (s.isBusy()) {
            title = getString(R.string.notif_connecting_title);
            text = s.message == null || s.message.isEmpty() ? getString(R.string.status_connecting) : s.message;
        } else {
            title = getString(R.string.notif_stopped_title);
            text = s.message == null || s.message.isEmpty() ? getString(R.string.hint_tap_connect) : s.message;
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setPackage(getPackageName());
        PendingIntent pOpen = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, TunnelService.class);
        stop.setAction(ACTION_STOP);
        stop.setPackage(getPackageName());
        PendingIntent pStop = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent rotate = new Intent(this, TunnelService.class);
        rotate.setAction(ACTION_ROTATE);
        rotate.setPackage(getPackageName());
        PendingIntent pRotate = PendingIntent.getService(this, 3, rotate,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(pOpen);
        if (s.isConnected()) {
            b.addAction(R.drawable.ic_shield, getString(R.string.notif_action_new_ip), pRotate);
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.notif_action_disconnect), pStop);
        }
        return b.build();
    }

    /**
     * Starts the service. It starts even without the notification permission: the platform then
     * only hides the status notification, but the service — and with it the tunnel and the TUN —
     * stays alive. Denying notifications must not turn the VPN into a background process that
     * Android freezes while the TUN still captures every app's traffic.
     */
    public static boolean start(Context context) {
        try {
            ContextCompat.startForegroundService(context,
                    new Intent(context, TunnelService.class).setPackage(context.getPackageName()));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Stops the tunnel. The stop action goes first: while the TUN is up, the system holds a
     * binding to this service, so stopService alone would leave it (and its notification)
     * alive until the interface is torn down. ACTION_STOP closes the interface, takes the
     * notification away and lets the system's binding go; stopService is the backstop.
     */
    /** The forced stop, for the screens: the third tap that changed nothing. */
    public static void forceStop(Context context) {
        try {
            context.startService(new Intent(context, TunnelService.class)
                    .setAction(ACTION_STOP_FORCE).setPackage(context.getPackageName()));
        } catch (Throwable ignored) {
            // not running as the foreground app: the tunnel is not connected either
        }
    }

    public static void stop(Context context) {
        try {
            context.startService(new Intent(context, TunnelService.class)
                    .setAction(ACTION_STOP).setPackage(context.getPackageName()));
        } catch (Throwable ignored) {
            // not running as the foreground app: the stopService below still handles it
        }
        try {
            context.stopService(new Intent(context, TunnelService.class).setPackage(context.getPackageName()));
        } catch (Throwable ignored) {}
    }
}
