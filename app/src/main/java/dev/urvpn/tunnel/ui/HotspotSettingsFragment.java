package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.json.JSONArray;
import org.json.JSONObject;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.util.BytesFormat;

/** The hotspot proxy category: the on/off, the endpoints, the credentials, the devices. */
public final class HotspotSettingsFragment extends Fragment {
    private TunnelController controller;
    private View hotspotProxyBody;
    private TextView hotspotProxyStatus;
    private TextView hotspotProxyDetails;
    private TextView hotspotProxyDevicesTitle;
    private LinearLayout hotspotProxyDevices;
    private String lastProxyJson = "";
    private boolean lastProxyPref;
    private final TunnelController.Listener proxyListener = s -> {
        View root = getView();
        if (root != null) renderProxy(s);
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings_hotspot, container, false);
        controller = TunnelController.get(requireContext());
        MaterialSwitch hotspotProxy = v.findViewById(R.id.opt_hotspot_proxy);
        hotspotProxyBody = v.findViewById(R.id.hotspot_proxy_body);
        hotspotProxyStatus = v.findViewById(R.id.hotspot_proxy_status);
        hotspotProxyDetails = v.findViewById(R.id.hotspot_proxy_details);
        hotspotProxyDevicesTitle = v.findViewById(R.id.hotspot_proxy_devices_title);
        hotspotProxyDevices = v.findViewById(R.id.hotspot_proxy_devices);
        hotspotProxy.setChecked(controller.prefs().hotspotProxy());
        hotspotProxy.setOnCheckedChangeListener((b, checked) -> {
            controller.setHotspotProxy(checked);
            renderProxy(controller.state());
        });
        v.findViewById(R.id.hotspot_proxy_help_button).setOnClickListener(view ->
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.hotspot_proxy_help)
                        .setMessage(R.string.hotspot_proxy_instructions)
                        .setPositiveButton(android.R.string.ok, null)
                        .show());
        v.findViewById(R.id.hotspot_proxy_new_credentials).setOnClickListener(view ->
                new MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.hotspot_proxy_new_credentials_confirm)
                        .setNegativeButton(R.string.action_cancel, null)
                        .setPositiveButton(R.string.action_confirm, (d, w) -> controller.hotspotProxyRegenerate())
                        .show());
        renderProxy(controller.state());
        return v;
    }

    @Override
    public void onStart() {
        super.onStart();
        controller.addListener(proxyListener);
    }

    @Override
    public void onStop() {
        controller.removeListener(proxyListener);
        super.onStop();
    }

    private void renderProxy(TunnelState s) {
        boolean pref = controller.prefs().hotspotProxy();
        String json = s == null ? "" : s.hotspotProxyJson;
        boolean connected = s != null && s.isConnected();
        if (json.equals(lastProxyJson) && pref == lastProxyPref) return;
        lastProxyJson = json;
        lastProxyPref = pref;
        hotspotProxyBody.setVisibility(pref ? View.VISIBLE : View.GONE);
        if (!pref) return;

        JSONObject p = null;
        try {
            p = json.isEmpty() ? null : new JSONObject(json);
        } catch (Exception ignored) {}
        if (p == null) {
            hotspotProxyStatus.setText(connected
                    ? getString(R.string.hotspot_proxy_status_waiting)
                    : getString(R.string.hotspot_proxy_off_hint));
            hotspotProxyDetails.setText("");
            hotspotProxyDevicesTitle.setVisibility(View.GONE);
            hotspotProxyDevices.removeAllViews();
            return;
        }
        String error = p.optString("error", "");
        boolean listening = p.optBoolean("listening", false);
        if (listening) {
            JSONArray eps = p.optJSONArray("endpoints");
            StringBuilder sb = new StringBuilder(getString(R.string.hotspot_proxy_status_active));
            for (int i = 0; eps != null && i < eps.length(); i++) {
                JSONObject e = eps.optJSONObject(i);
                if (e == null) continue;
                sb.append('\n').append(e.optString("interface")).append("  ")
                        .append(e.optString("host")).append("  ·  HTTP ")
                        .append(e.optLong("http_port")).append("  ·  SOCKS5 ")
                        .append(e.optLong("socks_port"));
            }
            hotspotProxyStatus.setText(sb.toString());
        } else if ("hotspot_proxy_error_listen_failed".equals(error)) {
            hotspotProxyStatus.setText(R.string.hotspot_proxy_error_listen);
        } else if ("hotspot_proxy_error_closed".equals(error)) {
            hotspotProxyStatus.setText(R.string.hotspot_proxy_error_closed);
        } else if ("hotspot_proxy_error_not_running".equals(error)) {
            hotspotProxyStatus.setText(R.string.hotspot_proxy_error_running);
        } else {
            hotspotProxyStatus.setText(connected
                    ? getString(R.string.hotspot_proxy_status_waiting)
                    : getString(R.string.hotspot_proxy_off_hint));
        }
        StringBuilder d = new StringBuilder();
        String user = p.optString("username", "");
        String pass = p.optString("password", "");
        if (!user.isEmpty()) {
            d.append(getString(R.string.hotspot_proxy_credentials)).append('\n')
                    .append("user: ").append(user).append('\n')
                    .append("pass: ").append(pass);
        }
        JSONArray eps = p.optJSONArray("endpoints");
        for (int i = 0; eps != null && i < eps.length(); i++) {
            JSONObject e = eps.optJSONObject(i);
            if (e == null) continue;
            if (d.length() != 0) d.append('\n');
            d.append(e.optString("socks_url").isEmpty()
                    ? e.optString("http_url") : e.optString("socks_url"));
        }
        hotspotProxyDetails.setText(d.toString());

        JSONObject devices = p.optJSONObject("devices");
        JSONArray connectedDevices = devices == null ? null : devices.optJSONArray("connected");
        JSONArray blocked = devices == null ? null : devices.optJSONArray("blocked");
        int n = (connectedDevices == null ? 0 : connectedDevices.length())
                + (blocked == null ? 0 : blocked.length());
        hotspotProxyDevicesTitle.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        hotspotProxyDevices.removeAllViews();
        if (n == 0) {
            TextView t = new TextView(requireContext());
            t.setText(R.string.hotspot_proxy_no_devices);
            t.setTextAppearance(R.style.Widget_UrVpn_Label);
            hotspotProxyDevices.addView(t);
            return;
        }
        for (int i = 0; connectedDevices != null && i < connectedDevices.length(); i++) {
            JSONObject dv = connectedDevices.optJSONObject(i);
            if (dv != null) hotspotProxyDevices.addView(deviceRow(dv, false));
        }
        for (int i = 0; blocked != null && i < blocked.length(); i++) {
            JSONObject dv = blocked.optJSONObject(i);
            if (dv != null) hotspotProxyDevices.addView(deviceRow(dv, true));
        }
    }

    /** One joined gadget: its address, its transfer, and the cut-off / allow action. */
    private View deviceRow(JSONObject d, boolean isBlocked) {
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        String label = d.optString("label");
        if (label.isEmpty()) label = d.optString("name");
        if (label.isEmpty()) label = d.optString("address");
        TextView info = new TextView(requireContext());
        info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        String line = (isBlocked ? getString(R.string.hotspot_proxy_blocked) + " · " : "")
                + label + "  (" + d.optString("address") + ")";
        if (!isBlocked) {
            line += "\n▲ " + BytesFormat.format(d.optLong("bytes_up"))
                    + "  ·  ▼ " + BytesFormat.format(d.optLong("bytes_down"))
                    + "  ·  " + d.optLong("connections") + " koneksi";
        }
        info.setText(line);
        info.setTextAppearance(R.style.Widget_UrVpn_Label);
        android.widget.Button action = new android.widget.Button(requireContext(),
                null, 0, com.google.android.material.R.style.Widget_Material3_Button_TextButton);
        action.setText(isBlocked ? R.string.hotspot_proxy_allow : R.string.hotspot_proxy_disconnect);
        action.setAllCaps(false);
        action.setOnClickListener(v -> {
            String id = d.optString("id");
            if (isBlocked) controller.hotspotProxyAllow(id);
            else controller.hotspotProxyDisconnect(id);
        });
        row.addView(info);
        row.addView(action);
        return row;
    }
}
