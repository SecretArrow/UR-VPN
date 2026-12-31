package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import dev.urvpn.tunnel.BuildConfig;
import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.UrVpnApp;
import dev.urvpn.tunnel.core.TunnelController;

/** The about category: the installation ids, the version, the licenses and the crash log. */
public final class AboutSettingsFragment extends Fragment {
    private TunnelController controller;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings_about, container, false);
        controller = TunnelController.get(requireContext());
        TextView ids = v.findViewById(R.id.about_ids);
        ids.setText("client: " + emptyDash(controller.prefs().clientId())
                + "\ninstallation: " + emptyDash(controller.installationId())
                + "\nversi: " + BuildConfig.VERSION_NAME);
        v.findViewById(R.id.licenses_button).setOnClickListener(view -> showLicenses());
        v.findViewById(R.id.crash_button).setOnClickListener(view -> {
            String crash = UrVpnApp.lastCrashReport();
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.action_crash_log)
                    .setMessage(crash == null ? getString(R.string.no_crash_log) : crash)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        });
        return v;
    }

    private void showLicenses() {
        String text;
        try {
            com.bringyour.sdk.LicenseInfoList list = com.bringyour.sdk.Sdk.getLicenses("android");
            StringBuilder sb = new StringBuilder();
            int n = list == null ? 0 : (int) list.len();
            for (int i = 0; i < n; i++) {
                com.bringyour.sdk.LicenseInfo info = list.get(i);
                if (info == null) continue;
                String name = info.getName();
                String url = info.getUrl();
                String spdx = info.getSpdx();
                sb.append(name == null ? "" : name).append(url == null || url.isEmpty() ? "" : "  " + url);
                if (spdx != null && !spdx.isEmpty()) sb.append("  [").append(spdx).append(']');
                sb.append('\n');
                String notice = info.getNotice();
                if (notice != null && !notice.isEmpty()) sb.append(notice).append('\n');
            }
            text = sb.length() == 0 ? getString(R.string.licenses_unavailable) : sb.toString();
        } catch (Throwable t) {
            text = getString(R.string.licenses_unavailable);
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.action_licenses)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private static String emptyDash(String s) {
        return s == null || s.isEmpty() ? "—" : s;
    }
}
