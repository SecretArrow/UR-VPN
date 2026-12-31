package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.materialswitch.MaterialSwitch;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.TunnelController;

/** The tunnel category: the device-wide VPN and the tunnel options. */
public final class TunnelSettingsFragment extends Fragment {
    private TunnelController controller;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings_tunnel, container, false);
        controller = TunnelController.get(requireContext());
        MaterialSwitch deviceVpn = v.findViewById(R.id.opt_device_vpn);
        MaterialSwitch avoid = v.findViewById(R.id.opt_avoid_used_ip);
        MaterialSwitch autoSwitch = v.findViewById(R.id.opt_auto_switch);
        MaterialSwitch single = v.findViewById(R.id.opt_single_exit);
        MaterialSwitch blocker = v.findViewById(R.id.opt_blocker);
        MaterialSwitch sdkLog = v.findViewById(R.id.opt_sdk_log);
        EditText historyDays = v.findViewById(R.id.opt_history_days_input);
        EditText maxAttempts = v.findViewById(R.id.opt_max_attempts_input);
        deviceVpn.setChecked(controller.prefs().deviceVpn());
        avoid.setChecked(controller.prefs().avoidUsedIp());
        autoSwitch.setChecked(controller.prefs().autoSwitchDeadExit());
        single.setChecked(controller.prefs().singleExit());
        blocker.setChecked(controller.prefs().blockerEnabled());
        sdkLog.setChecked(controller.prefs().sdkLogEnabled());
        historyDays.setText(String.valueOf(controller.prefs().historyDays()));
        maxAttempts.setText(String.valueOf(controller.prefs().maxAttempts()));
        v.findViewById(R.id.save_options_button).setOnClickListener(view -> {
            controller.prefs().deviceVpn(deviceVpn.isChecked());
            controller.prefs().avoidUsedIp(avoid.isChecked());
            controller.prefs().autoSwitchDeadExit(autoSwitch.isChecked());
            controller.prefs().singleExit(single.isChecked());
            controller.prefs().blockerEnabled(blocker.isChecked());
            controller.prefs().sdkLogEnabled(sdkLog.isChecked());
            controller.prefs().historyDays(clamp(historyDays.getText().toString(), 1, 3650, 30));
            controller.prefs().maxAttempts(clamp(maxAttempts.getText().toString(), 1, 20, 6));
            controller.setBlocker(blocker.isChecked());
            controller.optionsChanged();
            // apply the device-wide VPN leg at once while the tunnel runs, in both directions
            dev.urvpn.tunnel.core.TunnelState st = controller.state();
            if (st.isConnected() || st.isBusy()) {
                try {
                    requireContext().startService(new android.content.Intent(
                            requireContext(), dev.urvpn.tunnel.core.TunnelService.class)
                            .setAction(dev.urvpn.tunnel.core.TunnelService.ACTION_APPLY_VPN)
                            .setPackage(requireContext().getPackageName()));
                } catch (Throwable ignored) {
                    // the next connect applies it too
                }
            }
            ((TextView) v.findViewById(R.id.credential_result)).setText(R.string.options_saved);
        });
        return v;
    }

    private static int clamp(String s, int min, int max, int dflt) {
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return dflt;
        }
    }
}
