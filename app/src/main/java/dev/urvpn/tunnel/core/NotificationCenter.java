package dev.urvpn.tunnel.core;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import dev.urvpn.tunnel.R;

/**
 * The app's one notification system: the live tunnel status (posted by the service) and the
 * event notifications every part of the app flows through here. Each event kind has its own
 * switch in Settings, and nothing is posted without the notification permission.
 */
public final class NotificationCenter {
    public static final String STATUS_CHANNEL = "tunnel_status";
    public static final String EVENTS_CHANNEL = "tunnel_events";

    private static final int EVENT_CONNECTED = 100;
    private static final int EVENT_DISCONNECTED = 101;
    private static final int EVENT_ERROR = 102;
    private static final int EVENT_HOTSPOT_JOIN = 103;
    private static final int EVENT_EXIT_SWITCHED = 104;

    private NotificationCenter() {}

    /** Both channels; safe to call from any place that shows anything. */
    public static void createChannels(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (nm.getNotificationChannel(STATUS_CHANNEL) == null) {
            NotificationChannel status = new NotificationChannel(STATUS_CHANNEL,
                    context.getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW);
            status.setDescription(context.getString(R.string.notif_channel_desc));
            status.setShowBadge(false);
            status.enableLights(false);
            status.enableVibration(false);
            status.setSound(null, null);
            nm.createNotificationChannel(status);
        }
        if (nm.getNotificationChannel(EVENTS_CHANNEL) == null) {
            NotificationChannel events = new NotificationChannel(EVENTS_CHANNEL,
                    context.getString(R.string.notif_events_channel_name), NotificationManager.IMPORTANCE_DEFAULT);
            events.setDescription(context.getString(R.string.notif_events_channel_desc));
            events.setShowBadge(true);
            nm.createNotificationChannel(events);
        }
    }

    public static void connected(Context context, String destination, String exitIp) {
        event(context, EVENT_CONNECTED, context.getString(R.string.notif_event_connected_title, destination),
                exitIp == null || exitIp.isEmpty()
                        ? context.getString(R.string.notif_event_exit_pending)
                        : context.getString(R.string.notif_event_exit_ip, exitIp),
                new AppPrefs(context).notifConnected());
    }

    public static void disconnected(Context context, String reason) {
        event(context, EVENT_DISCONNECTED, context.getString(R.string.notif_event_disconnected_title),
                reason == null || reason.isEmpty() ? "" : reason,
                new AppPrefs(context).notifDisconnected());
    }

    public static void error(Context context, String message) {
        event(context, EVENT_ERROR, context.getString(R.string.notif_event_error_title),
                message == null ? "" : message,
                new AppPrefs(context).notifErrors());
    }

    /** The tunnel moved to another exit on its own: a dead IP was replaced in the same country. */
    public static void exitSwitched(Context context, String exitIp, String providerLabel) {
        event(context, EVENT_EXIT_SWITCHED, context.getString(R.string.notif_event_exit_switched_title),
                (exitIp == null || exitIp.isEmpty() ? "" : exitIp)
                        + (providerLabel == null || providerLabel.isEmpty() ? "" : "  ·  " + providerLabel),
                new AppPrefs(context).notifConnected());
    }

    /** A gadget joined the hotspot proxy (the user asked to hear about joins). */
    public static void hotspotJoin(Context context, int deviceCount) {
        event(context, EVENT_HOTSPOT_JOIN, context.getString(R.string.notif_event_hotspot_join_title),
                context.getString(R.string.notif_event_hotspot_join_text, deviceCount),
                new AppPrefs(context).notifHotspotJoin());
    }

    private static void event(Context context, int id, String title, String text, boolean enabled) {
        if (!enabled) return;
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            Notification n = new NotificationCompat.Builder(context, EVENTS_CHANNEL)
                    .setSmallIcon(R.drawable.ic_shield)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .build();
            NotificationManagerCompat.from(context).notify(id, n);
        } catch (Throwable ignored) {
            // a notification that cannot be posted must never take the tunnel down
        }
    }
}
