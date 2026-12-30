package dev.urvpn.tunnel.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.ExitIpHistory;
import dev.urvpn.tunnel.core.Format;
import dev.urvpn.tunnel.util.Json;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelService;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.util.BytesFormat;

/** The dashboard: status, live speed, server details, totals, safety and the recent exit IPs. */
public final class HomeFragment extends Fragment implements TunnelController.Listener {
    private TunnelController controller;
    private TextView statusPill;
    private TextView sessionDuration;
    private TextView statusMessage;
    private TextView vpnLine;
    private Button destinationButton;
    private TextView exitIp;
    private TextView exitIpFresh;
    private TextView providerLabel;
    private Button connectButton;
    private Button rotateButton;
    private Button checkIpButton;
    private SpeedGraphView speedGraph;
    private TextView speedDown;
    private TextView speedUp;
    private TextView qualityLine;
    private TextView queueDelayLine;
    private TextView windowLine;
    private LinearLayout providerList;
    private TextView rxBytes;
    private TextView txBytes;
    private TextView dataCap;
    private TextView activeKeyLine;
    private TextView activeNetworkLine;
    private TextView activeClientLine;
    private TextView safetyShare;
    private TextView safetyDirect;
    private TextView safetyPq;
    private TextView safetyShared;
    private TextView blockerLine;
    private TextView dashHistoryTitle;
    private LinearLayout dashHistoryList;
    private String lastProvidersJson = "";
    private int lastHistoryStamp;
    private boolean notificationAsked;
    private boolean stallOffered;

    /** The system's VPN consent dialog; a grant is remembered by the platform. */
    private final ActivityResultLauncher<Intent> vpnConsent =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == android.app.Activity.RESULT_OK) {
                    connectNow();
                } else {
                    new MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.vpn_declined_title)
                            .setMessage(R.string.vpn_declined_message)
                            .setPositiveButton(R.string.vpn_declined_continue, (d, w) -> connectNow())
                            .setNegativeButton(R.string.action_cancel, null)
                            .show();
                }
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_home, container, false);
        controller = TunnelController.get(requireContext());
        statusPill = v.findViewById(R.id.status_pill);
        sessionDuration = v.findViewById(R.id.session_duration);
        statusMessage = v.findViewById(R.id.status_message);
        vpnLine = v.findViewById(R.id.vpn_line);
        destinationButton = v.findViewById(R.id.destination_button);
        exitIp = v.findViewById(R.id.exit_ip);
        exitIpFresh = v.findViewById(R.id.exit_ip_fresh);
        providerLabel = v.findViewById(R.id.provider_label);
        connectButton = v.findViewById(R.id.connect_button);
        rotateButton = v.findViewById(R.id.rotate_button);
        checkIpButton = v.findViewById(R.id.check_ip_button);
        speedGraph = v.findViewById(R.id.speed_graph);
        speedDown = v.findViewById(R.id.speed_down);
        speedUp = v.findViewById(R.id.speed_up);
        qualityLine = v.findViewById(R.id.quality_line);
        queueDelayLine = v.findViewById(R.id.queue_delay_line);
        windowLine = v.findViewById(R.id.window_line);
        providerList = v.findViewById(R.id.provider_list);
        rxBytes = v.findViewById(R.id.rx_bytes);
        txBytes = v.findViewById(R.id.tx_bytes);
        dataCap = v.findViewById(R.id.data_cap);
        activeKeyLine = v.findViewById(R.id.active_key_line);
        activeNetworkLine = v.findViewById(R.id.active_network_line);
        activeClientLine = v.findViewById(R.id.active_client_line);
        safetyShare = v.findViewById(R.id.safety_share);
        safetyDirect = v.findViewById(R.id.safety_direct);
        safetyPq = v.findViewById(R.id.safety_pq);
        safetyShared = v.findViewById(R.id.safety_shared_bytes);
        blockerLine = v.findViewById(R.id.blocker_line);
        dashHistoryTitle = v.findViewById(R.id.dash_history_title);
        dashHistoryList = v.findViewById(R.id.dash_history_list);

        connectButton.setOnClickListener(view -> onConnectClicked());
        rotateButton.setOnClickListener(view -> controller.rotate());
        checkIpButton.setOnClickListener(view -> controller.checkExitIp());
        destinationButton.setOnClickListener(view -> {
            try {
                ((com.google.android.material.bottomnavigation.BottomNavigationView)
                        requireActivity().findViewById(R.id.bottom_nav)).setSelectedItemId(R.id.nav_locations);
            } catch (Throwable ignored) {}
        });
        render(controller.state());
        return v;
    }

    private void onConnectClicked() {
        TunnelState s = controller.state();
        if (s.isBusy() || s.isConnected()) {
            controller.stop();
            TunnelService.stop(requireContext());
            return;
        }
        // the device-wide VPN needs the platform's one-time consent
        if (controller.prefs().deviceVpn()) {
            try {
                Intent prepare = VpnService.prepare(requireContext());
                if (prepare != null) {
                    vpnConsent.launch(prepare);
                    return;
                }
            } catch (Throwable ignored) {
                // no consent possible: connect with the app's own tunnel only
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && !notificationAsked
                && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationAsked = true;
            requestNotificationPermission();
            return;
        }
        connectNow();
    }

    /** Starts the tunnel and its foreground service (the VPN leg follows inside the service). */
    private void connectNow() {
        controller.start();
        TunnelService.start(requireContext());
    }

    /** Three-state flow: check, explain, then ask; a permanent denial points to the app settings. */
    private void requestNotificationPermission() {
        if (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.notif_permission_rationale)
                    .setPositiveButton(android.R.string.ok, (d, w) ->
                            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 701))
                    .setNegativeButton(R.string.action_cancel, (d, w) -> {
                        controller.start();
                        TunnelService.start(requireContext());
                    })
                    .show();
        } else {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 701);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != 701) return;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            TunnelService.start(requireContext());
        } else if (!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.notif_permission_rationale)
                    .setPositiveButton(R.string.notif_permission_settings, (d, w) -> {
                        try {
                            startActivity(new android.content.Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.fromParts("package", requireContext().getPackageName(), null)));
                        } catch (Throwable ignored) {}
                    })
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
        }
        // the tunnel starts regardless: the notification only decorates the background state
        controller.start();
    }

    @Override
    public void onStart() {
        super.onStart();
        controller.addListener(this);
    }

    @Override
    public void onStop() {
        controller.removeListener(this);
        super.onStop();
    }

    @Override
    public void onState(TunnelState s) {
        View root = getView();
        if (root == null) return;
        try {
            render(s);
        } catch (Throwable ignored) {
            // a dashboard glitch must never take the tunnel down
        }
    }

    private void render(TunnelState s) {
        int pillBg;
        int pillFg;
        String title;
        switch (s.status) {
            case CONNECTED:
                pillBg = R.drawable.pill_connected;
                pillFg = R.color.brand_dark;
                title = getString(R.string.status_connected);
                break;
            case CONNECTING:
            case PROVISIONING:
                pillBg = R.drawable.pill_connecting;
                pillFg = R.color.warn;
                title = getString(s.status == TunnelState.Status.PROVISIONING ? R.string.status_provisioning : R.string.status_connecting);
                break;
            case CLIENT_LIMIT:
            case ERROR:
                pillBg = R.drawable.pill_error;
                pillFg = R.color.danger;
                title = getString(s.status == TunnelState.Status.CLIENT_LIMIT ? R.string.status_client_limit : R.string.status_error);
                break;
            case SIGNED_OUT:
                pillBg = R.drawable.pill_stopped;
                pillFg = R.color.text_primary;
                title = getString(R.string.status_signed_out);
                break;
            default:
                pillBg = R.drawable.pill_stopped;
                pillFg = R.color.text_primary;
                title = getString(R.string.status_stopped);
        }
        statusPill.setBackgroundResource(pillBg);
        statusPill.setTextColor(ContextCompat.getColor(requireContext(), pillFg));
        statusPill.setText(title);

        String msg = s.message;
        if (TextUtils.isEmpty(msg)) {
            if (s.status == TunnelState.Status.STOPPED) msg = getString(R.string.hint_tap_connect);
            else if (s.status == TunnelState.Status.SIGNED_OUT) msg = getString(R.string.locations_need_login);
            else if (s.status == TunnelState.Status.CLIENT_LIMIT && s.clientLimitRetryAt > 0) {
                SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("UTC"));
                msg = getString(R.string.client_limit_retry, f.format(new Date(s.clientLimitRetryAt)));
            }
        }
        statusMessage.setText(msg);

        // the platform VPN leg: up, down, or an explanation why it could not start
        String vpnText;
        if (!s.deviceVpnError.isEmpty()) vpnText = getString(R.string.vpn_status_error, s.deviceVpnError);
        else if (s.deviceVpnActive) vpnText = getString(R.string.vpn_status_active);
        else if (s.isBusy() || s.isConnected()) vpnText = getString(R.string.vpn_status_inactive);
        else vpnText = "";
        vpnLine.setText(vpnText);
        vpnLine.setVisibility(vpnText.isEmpty() ? View.GONE : View.VISIBLE);

        // a chosen place that still has nothing responding after a while: offer the fallback
        if (s.status == TunnelState.Status.CONNECTING && !s.destinationBest && s.connectingSince > 0
                && System.currentTimeMillis() - s.connectingSince > 45_000 && !stallOffered) {
            stallOffered = true;
            offerFallbackToBest(s);
        } else if (s.status != TunnelState.Status.CONNECTING) {
            stallOffered = false;
        }

        sessionDuration.setText(s.sessionStartedAt > 0
                ? getString(R.string.dash_session) + " " + Format.duration(System.currentTimeMillis() - s.sessionStartedAt)
                : "");

        destinationButton.setText(s.destinationLabel == null || s.destinationLabel.isEmpty()
                ? getString(R.string.destination_best_available) : s.destinationLabel);
        exitIp.setText(s.exitIp.isEmpty() ? getString(R.string.value_unknown) : s.exitIp);
        exitIp.setTextIsSelectable(true);
        if (s.exitIp.isEmpty()) {
            exitIpFresh.setVisibility(View.GONE);
        } else {
            exitIpFresh.setVisibility(View.VISIBLE);
            if (s.exitIpFresh) {
                exitIpFresh.setText(getString(R.string.fresh_ip));
                exitIpFresh.setBackgroundResource(R.drawable.pill_connected);
            } else {
                exitIpFresh.setText(getString(R.string.used_ip));
                exitIpFresh.setBackgroundResource(R.drawable.pill_connecting);
            }
        }
        String prov = s.providerLabel;
        if (s.providersConnected == 0) prov = getString(R.string.value_unknown);
        else if (TextUtils.isEmpty(prov)) prov = getString(R.string.providers_count, s.providersConnected);
        else prov = prov + " · " + getString(R.string.providers_count, s.providersConnected);
        providerLabel.setText(prov);

        boolean busy = s.isBusy();
        connectButton.setEnabled(!busy);
        connectButton.setText(s.isConnected() ? getString(R.string.action_disconnect) : getString(R.string.action_connect));
        rotateButton.setEnabled(s.isConnected());
        checkIpButton.setEnabled(s.isConnected());

        // speed
        speedDown.setText(Format.bitsPerSecond(s.downBitsPerSecond));
        speedUp.setText(Format.bitsPerSecond(s.upBitsPerSecond));
        if (s.isConnected()) speedGraph.addSample(s.downBitsPerSecond, s.upBitsPerSecond);
        else speedGraph.reset();
        if (s.sdkDownBitsPerSecond > 0 || s.sdkUpBitsPerSecond > 0) {
            qualityLine.setText(getString(R.string.dash_quality)
                    + " " + qualityLabel(s.downQuality) + "/" + qualityLabel(s.upQuality));
            queueDelayLine.setText(getString(R.string.dash_queue_delay)
                    + " " + s.downQueueDelayMillis + " ms / " + s.upQueueDelayMillis + " ms"
                    + "  ·  SDK ▼ " + Format.bitsPerSecond(s.sdkDownBitsPerSecond)
                    + " · ▲ " + Format.bitsPerSecond(s.sdkUpBitsPerSecond));
        } else {
            qualityLine.setText("");
            queueDelayLine.setText(s.isConnected() ? "" : "");
        }

        // servers
        renderProviders(s);
        windowLine.setText(s.providersConnected > 0
                ? getString(R.string.dash_window, s.providersConnected, Math.max(s.providersTarget, s.providersConnected),
                yesNo(s.ipv6Available), yesNo(s.udpAvailable))
                : (s.stallReason == null || s.stallReason.isEmpty() ? "" : getString(R.string.status_connecting) + " · " + s.stallReason));

        // totals
        rxBytes.setText(BytesFormat.format(s.rxBytes));
        txBytes.setText(BytesFormat.format(s.txBytes));
        dataCap.setText(s.dataCapText == null || s.dataCapText.isEmpty() ? getString(R.string.data_cap_unknown) : s.dataCapText);

        // network & safety
        activeKeyLine.setText(getString(R.string.dash_active_key) + ": "
                + (s.activeKeyLabel.isEmpty() ? credentialLabel(s) : s.activeKeyLabel));
        activeNetworkLine.setText(getString(R.string.dash_active_network) + ": "
                + (s.networkName.isEmpty() ? "—" : s.networkName));
        activeClientLine.setText(getString(R.string.dash_client_id) + ": "
                + (s.clientId.isEmpty() ? "—" : shortId(s.clientId)));
        setDot(safetyShare, s.shareModeOff, s.shareModeOff ? getString(R.string.safety_share_off) : getString(R.string.safety_fail));
        setDot(safetyDirect, s.allowDirectOff, s.allowDirectOff ? getString(R.string.safety_direct_off) : getString(R.string.safety_fail));
        setDot(safetyPq, s.postQuantum || !s.isConnected(), s.postQuantum || !s.isConnected() ? getString(R.string.safety_pq_on) : getString(R.string.safety_fail));
        setDot(safetyShared, s.sharedBytes == 0, getString(R.string.safety_shared_zero));
        if (s.isConnected() || s.blockBlockedCount > 0) {
            blockerLine.setText(getString(R.string.dash_blocker, s.blockBlockedCount, s.blockAllowedCount, s.dnsBlockedCount));
            blockerLine.setVisibility(View.VISIBLE);
        } else {
            blockerLine.setVisibility(View.GONE);
        }

        renderHistory();
    }

    /** Offers "best available" when the chosen country/city has not produced a provider. */
    private void offerFallbackToBest(TunnelState s) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.location_stall_title)
                .setMessage(getString(R.string.location_stall_message, s.destinationLabel))
                .setPositiveButton(R.string.location_stall_fallback, (d, w) -> controller.setDestination(
                        LocationsFragment.destinationJson("best_available", "", "", "", "", "", ""), ""))
                .setNegativeButton(R.string.action_keep_waiting, null)
                .show();
    }

    private String credentialLabel(TunnelState s) {
        return "token_server".equals(controller.prefs().credentialMode()) ? "token server" : getString(R.string.mode_api_key);
    }

    private static String qualityLabel(double q) {
        // the SDK reports quality in 0..1 (1 best)
        if (q <= 0) return "—";
        return Math.round(q * 100) + "%";
    }

    private static String yesNo(boolean b) {
        return b ? "✓" : "✗";
    }

    private static String shortId(String id) {
        if (id.length() <= 13) return id;
        return id.substring(0, 8) + "…" + id.substring(id.length() - 4);
    }

    private void renderProviders(TunnelState s) {
        String json = s.providerDetailsJson;
        if (json == null) json = "";
        if (json.equals(lastProvidersJson)) return;
        lastProvidersJson = json;
        providerList.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        org.json.JSONArray a;
        try {
            a = json.isEmpty() ? new org.json.JSONArray() : new org.json.JSONArray(json);
        } catch (Exception e) {
            return;
        }
        if (a.length() == 0) {
            TextView t = new TextView(requireContext());
            t.setText(R.string.dash_providers_empty);
            t.setTextAppearance(R.style.Widget_UrVpn_Label);
            providerList.addView(t);
            return;
        }
        for (int i = 0; i < a.length() && i < 12; i++) {
            JSONObject p = a.optJSONObject(i);
            if (p == null) continue;
            View row = inflater.inflate(R.layout.item_provider_detail, providerList, false);
            String code = Json.str(p, "country_code");
            ((TextView) row.findViewById(R.id.pd_flag)).setText(dev.urvpn.tunnel.core.Flags.emoji(code));
            String city = Json.str(p, "city");
            String region = Json.str(p, "region");
            String country = Json.str(p, "country");
            String place = city.isEmpty() ? (region.isEmpty() ? country : region) : city;
            if (place.isEmpty()) place = "provider";
            String route = Json.str(p, "extender_ips");
            String family = Json.str(p, "ip_family_label");
            String placeLine = place + (country.isEmpty() || country.equals(place) ? "" : ", " + country);
            ((TextView) row.findViewById(R.id.pd_place)).setText(placeLine);
            TextView familyView = row.findViewById(R.id.pd_family);
            familyView.setText(family.isEmpty() ? "?" : family.toUpperCase(Locale.ROOT));
            long since = Json.num(p, "connected_since");
            ((TextView) row.findViewById(R.id.pd_since)).setText(
                    since > 0 ? getString(R.string.dash_provider_since, Format.duration(System.currentTimeMillis() - since))
                            + " · " + shortId(Json.str(p, "client_id"))
                            : shortId(Json.str(p, "client_id")));
            TextView routeView = row.findViewById(R.id.pd_route);
            if (route.isEmpty()) {
                routeView.setText(getString(R.string.dash_direct));
            } else {
                routeView.setText(getString(R.string.dash_via_extender) + " · "
                        + getString(R.string.dash_provider_route, route));
            }
            providerList.addView(row);
        }
    }

    private void renderHistory() {
        int stamp = controller.history().size();
        if (stamp == lastHistoryStamp) return;
        lastHistoryStamp = stamp;
        dashHistoryTitle.setText(getString(R.string.card_history_title, stamp));
        dashHistoryList.removeAllViews();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
        int shown = 0;
        for (ExitIpHistory.Entry e : controller.history().entries()) {
            if (shown++ >= 5) break;
            TextView t = new TextView(requireContext());
            t.setText(e.ip + "  ·  " + f.format(new Date(e.lastSeenMillis)));
            t.setTextAppearance(R.style.Widget_UrVpn_Label);
            dashHistoryList.addView(t);
        }
        if (stamp == 0) {
            TextView t = new TextView(requireContext());
            t.setText(R.string.history_empty);
            t.setTextAppearance(R.style.Widget_UrVpn_Label);
            dashHistoryList.addView(t);
        }
    }

    private void setDot(TextView view, boolean good, String text) {
        view.setText(text);
        Drawable d = ContextCompat.getDrawable(requireContext(), R.drawable.bg_status_dot);
        if (d != null) {
            d = d.mutate();
            d.setTint(ContextCompat.getColor(requireContext(), good ? R.color.connected : R.color.danger));
            view.setCompoundDrawablesRelativeWithIntrinsicBounds(d, null, null, null);
        }
    }
}
