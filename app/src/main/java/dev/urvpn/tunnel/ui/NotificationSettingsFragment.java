package dev.urvpn.tunnel.ui;

import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.materialswitch.MaterialSwitch;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.NotificationCenter;
import dev.urvpn.tunnel.core.TunnelController;

/** The notifications category: the realtime event switches and the system's channel settings. */
public final class NotificationSettingsFragment extends Fragment {
    private TunnelController controller;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings_notifications, container, false);
        controller = TunnelController.get(requireContext());
        MaterialSwitch connected = v.findViewById(R.id.notif_connected);
        MaterialSwitch disconnected = v.findViewById(R.id.notif_disconnected);
        MaterialSwitch errors = v.findViewById(R.id.notif_errors);
        MaterialSwitch hotspotJoin = v.findViewById(R.id.notif_hotspot_join);
        connected.setChecked(controller.prefs().notifConnected());
        disconnected.setChecked(controller.prefs().notifDisconnected());
        errors.setChecked(controller.prefs().notifErrors());
        hotspotJoin.setChecked(controller.prefs().notifHotspotJoin());
        connected.setOnCheckedChangeListener((b, c) -> controller.prefs().notifConnected(c));
        disconnected.setOnCheckedChangeListener((b, c) -> controller.prefs().notifDisconnected(c));
        errors.setOnCheckedChangeListener((b, c) -> controller.prefs().notifErrors(c));
        hotspotJoin.setOnCheckedChangeListener((b, c) -> controller.prefs().notifHotspotJoin(c));
        v.findViewById(R.id.notif_channels_button).setOnClickListener(view -> {
            try {
                Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, requireContext().getPackageName());
                startActivity(intent);
            } catch (Throwable ignored) {
                // the device without the settings screen keeps the in-app switches
            }
        });
        NotificationCenter.createChannels(requireContext());
        return v;
    }
}
