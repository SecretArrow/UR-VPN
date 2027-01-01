package dev.urvpn.tunnel.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.net.Uri;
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

import dev.urvpn.tunnel.BuildConfig;
import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.util.BytesFormat;

/** The hotspot proxy category: the on/off, the endpoints, the credentials, the devices. */
public final class HotspotSettingsFragment extends Fragment {
    /** How long the copy button keeps its confirmation before settling back. */
    private static final long COPY_SETTLE_MS = 2000;
    private TunnelController controller;
    private View hotspotProxyBody;
    private TextView hotspotProxyStatus;
    private TextView rootTetherStatus;
    private LinearLayout hotspotProxyEndpoints;
    private TextView hotspotProxyDetails;
    private TextView hotspotProxyDevicesTitle;
    private LinearLayout hotspotProxyDevices;
    private String lastProxyJson = "";
    private boolean lastProxyPref;
    private final TunnelController.Listener proxyListener = s -> {
        View root = getView();
        if (root != null) {
            renderProxy(s);
            renderRootTether(); // the root leg's rules land on their own schedule
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings_hotspot, container, false);
        controller = TunnelController.get(requireContext());
        MaterialSwitch rootTether = v.findViewById(R.id.opt_root_tether);
        rootTetherStatus = v.findViewById(R.id.root_tether_status);
        rootTether.setChecked(controller.prefs().isRootTethering(BuildConfig.ROOT_TETHERING_DEFAULT));
        rootTether.setOnCheckedChangeListener((b, checked) -> {
            controller.prefs().rootTethering(checked);
            // the service takes the rules up or down at once; the next report keeps them in step
            TunnelState st = controller.state();
            if (st.isConnected() || st.isBusy()) {
                try {
                    requireContext().startService(new android.content.Intent(
                            requireContext(), dev.urvpn.tunnel.core.TunnelService.class)
                            .setAction(dev.urvpn.tunnel.core.TunnelService.ACTION_APPLY_VPN)
                            .setPackage(requireContext().getPackageName()));
                } catch (Throwable ignored) {
                    // the next tether report applies it too
                }
            }
            renderRootTether();
        });
        MaterialSwitch hotspotProxy = v.findViewById(R.id.opt_hotspot_proxy);
        hotspotProxyBody = v.findViewById(R.id.hotspot_proxy_body);
        hotspotProxyStatus = v.findViewById(R.id.hotspot_proxy_status);
        hotspotProxyEndpoints = v.findViewById(R.id.hotspot_proxy_endpoints);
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
        renderRootTether();
        return v;
    }

    /** The root leg's own status line: what its rules last came to. */
    private void renderRootTether() {
        if (rootTetherStatus == null) return;
        int s = controller.prefs().rootTetherStatus();
        if (!controller.prefs().isRootTethering(BuildConfig.ROOT_TETHERING_DEFAULT)) {
            rootTetherStatus.setText("");
            return;
        }
        int text = s == dev.urvpn.tunnel.core.RootTetherStatus.ACTIVE ? R.string.root_tether_status_active
                : s == dev.urvpn.tunnel.core.RootTetherStatus.WAITING ? R.string.root_tether_status_waiting
                : s == dev.urvpn.tunnel.core.RootTetherStatus.NO_ROOT ? R.string.root_tether_status_no_root
                : s == dev.urvpn.tunnel.core.RootTetherStatus.DENIED ? R.string.root_tether_status_denied
                : s == dev.urvpn.tunnel.core.RootTetherStatus.ERROR ? R.string.root_tether_status_error
                : 0;
        rootTetherStatus.setText(text == 0 ? "" : getString(text));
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
        hotspotProxyEndpoints.removeAllViews();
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
        String user = p.optString("username", "");
        String pass = p.optString("password", "");
        if (listening) {
            hotspotProxyStatus.setText(R.string.hotspot_proxy_status_active);
            JSONArray eps = p.optJSONArray("endpoints");
            for (int i = 0; eps != null && i < eps.length(); i++) {
                JSONObject e = eps.optJSONObject(i);
                if (e == null) continue;
                hotspotProxyEndpoints.addView(endpointRow(e, user, pass));
            }
        } else if ("hotspot_proxy_error_no_hotspot".equals(error)) {
            hotspotProxyStatus.setText(R.string.hotspot_proxy_error_no_hotspot);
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

    /** One proxy endpoint: its interface, address and ports, and the one-tap copy of its proxy URL. */
    private View endpointRow(JSONObject e, String user, String pass) {
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView info = new TextView(requireContext());
        info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        info.setText(e.optString("interface") + "  " + e.optString("host")
                + "  ·  HTTP " + e.optLong("http_port")
                + "  ·  SOCKS5 " + e.optLong("socks_port"));
        info.setTextAppearance(R.style.Widget_UrVpn_Label);
        android.widget.Button copy = new android.widget.Button(requireContext(),
                null, 0, com.google.android.material.R.style.Widget_Material3_Button_TextButton);
        copy.setText(R.string.hotspot_proxy_copy);
        copy.setAllCaps(false);
        String url = proxyUrlWithCredentials(e, user, pass);
        copy.setOnClickListener(v -> copyProxyUrl(copy, url));
        row.addView(info);
        row.addView(copy);
        return row;
    }

    /** The endpoint's proxy URL with the credentials embedded, e.g. "socks5h://user:pass@192.168.43.1:8219".
     *  The SDK's own URLs already carry them; this keeps them in even when it does not. */
    private static String proxyUrlWithCredentials(JSONObject e, String user, String pass) {
        String socks = e.optString("socks_url", "");
        String http = e.optString("http_url", "");
        String url = socks.isEmpty() ? http : socks;
        String scheme = socks.isEmpty() ? "http" : "socks5h";
        if (url.isEmpty()) {
            // no SDK URL: build one from the row's own host and port
            url = scheme + "://" + e.optString("host") + ":"
                    + e.optLong(socks.isEmpty() ? "http_port" : "socks_port");
        }
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0 || url.indexOf('@', schemeEnd) > schemeEnd) {
            return url; // an unknown shape, or the credentials are already in
        }
        if (user.isEmpty() && pass.isEmpty()) return url;
        String credentials = Uri.encode(user) + ":" + Uri.encode(pass) + "@";
        return url.substring(0, schemeEnd + 3) + credentials + url.substring(schemeEnd + 3);
    }

    /** Puts the proxy URL on the clipboard; the button itself confirms the copy, then settles back. */
    private void copyProxyUrl(android.widget.Button button, String url) {
        ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
        if (clipboard != null && !url.isEmpty()) {
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.card_hotspot_title), url));
        }
        button.setEnabled(false);
        button.setText(R.string.hotspot_proxy_copied);
        button.postDelayed(() -> {
            button.setText(R.string.hotspot_proxy_copy);
            button.setEnabled(true);
        }, COPY_SETTLE_MS);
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
