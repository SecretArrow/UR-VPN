package dev.urvpn.tunnel.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.ui.MainActivity;

/**
 * The foreground service that keeps the tunnel alive in the background and shows a persistent
 * notification with the live status: connection state, exit IP, and the measured down/up rate.
 * It owns no tunnel of its own: the device lives in {@link TunnelController}, which outlives
 * screens; this service only reports it and offers Disconnect / New IP actions.
 */
public final class TunnelService extends Service {
    public static final String CHANNEL_ID = "tunnel_status";
    public static final int NOTIFICATION_ID = 41;
    public static final String ACTION_STOP = "dev.urvpn.tunnel.action.STOP";
    public static final String ACTION_ROTATE = "dev.urvpn.tunnel.action.ROTATE";

    private final TunnelController.Listener listener = state -> {
        // TunnelController posts state on the main thread
        try {
            updateNotification(state);
        } catch (Throwable ignored) {
            // a notification failure must never take the tunnel down
        }
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private TunnelController controller;
    private boolean watching;
    private int lastSpeedSampleAt;
    private final StringBuilder lastLine = new StringBuilder();

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        controller = TunnelController.get(this);
        createChannel();
        startInForeground(buildNotification(controller.state()), true);
        controller.addListener(listener);
        watching = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            controller.stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_ROTATE.equals(action)) {
            controller.rotate();
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // keep running with the notification when the user swipes the app away
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (watching && controller != null) controller.removeListener(listener);
        watching = false;
        super.onDestroy();
    }

    /** Android 14+ demands the service stops shortly after the platform raises a timeout. */
    @Override
    public void onTimeout(int startId) {
        stopSelf();
    }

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
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notif_channel_desc));
        channel.setShowBadge(false);
        channel.setLightsEnabled(false);
        channel.setVibrationEnabled(false);
        channel.setSound(null, null);
        nm.createNotificationChannel(channel);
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

    /** Starts the service when notifications are allowed; returns false when they are not. */
    public static boolean start(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
            ContextCompat.startForegroundService(context,
                    new Intent(context, TunnelService.class).setPackage(context.getPackageName()));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, TunnelService.class).setPackage(context.getPackageName()));
        } catch (Throwable ignored) {}
    }
}
