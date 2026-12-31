package dev.urvpn.tunnel.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.TunnelController;

/**
 * The settings hub: one entry per category, each opening its own screen — the credentials, the
 * tunnel options, the hotspot proxy, the notifications, the exit-ip history and about.
 */
public final class SettingsFragment extends Fragment {

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings, container, false);
        // the controller is app-scoped; touching it here keeps the single instance warm
        TunnelController.get(requireContext());
        open(v, R.id.settings_credentials, CredentialSettingsActivity.class);
        open(v, R.id.settings_tunnel, TunnelSettingsActivity.class);
        open(v, R.id.settings_hotspot, HotspotSettingsActivity.class);
        open(v, R.id.settings_notifications, NotificationSettingsActivity.class);
        open(v, R.id.settings_history, HistorySettingsActivity.class);
        open(v, R.id.settings_about, AboutSettingsActivity.class);
        return v;
    }

    private void open(View root, int cardId, Class<?> activity) {
        root.findViewById(cardId).setOnClickListener(view -> {
            try {
                startActivity(new Intent(requireContext(), activity));
            } catch (Throwable ignored) {
                // a missing screen must never take the app down
            }
        });
    }
}
