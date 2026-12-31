package dev.urvpn.tunnel.core;

import org.json.JSONArray;
import dev.urvpn.tunnel.util.Json;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * An immutable snapshot of the tunnel for the UI. Built by
 * {@link TunnelController}; never holds a credential.
 */
public final class TunnelState {
    public enum Status {
        STOPPED, PROVISIONING, CONNECTING, CONNECTED, CLIENT_LIMIT, SIGNED_OUT, ERROR
    }

    public final Status status;
    public final String message;          // human readable, never a secret
    public final String clientId;
    public final String installationId;
    public final String exitIp;            // "" until checked
    public final boolean exitIpFresh;      // false when the exit is in the history or unverified
    public final long exitIpCheckedAt;     // unix millis, 0 when never
    public final String destinationJson;   // the selected country/region/city or best available
    public final String destinationLabel;
    public final boolean destinationBest;  // true when the destination is best-available
    public final String pinnedProviderId;  // "" when the location's best provider is used
    public final int providersConnected;
    public final String providerLabel;     // "Jakarta, Indonesia · 2 provider"
    public final long rxBytes;
    public final long txBytes;
    public final long sharedBytes;         // bytes carried for others: always 0, shown as proof
    public final boolean shareModeOff;
    public final boolean allowDirectOff;
    public final boolean postQuantum;
    public final boolean avoidUsedIp;
    public final boolean uniqueIpPro;      // the network is on UR Pro and Unique IP is engaged
    public final long clientLimitRetryAt;  // unix millis, 0 when none
    public final String dataCapText;       // "" when unavailable
    public final int historySize;
    public final String activeKeyId;
    public final String activeKeyLabel;
    public final String networkName;
    public final long downBitsPerSecond;
    public final long upBitsPerSecond;
    public final long sdkDownBitsPerSecond;
    public final long sdkUpBitsPerSecond;
    public final long downQueueDelayMillis;
    public final long upQueueDelayMillis;
    public final double downQuality;
    public final double upQuality;
    public final long dnsBlockedCount;
    public final long blockAllowedCount;
    public final long blockBlockedCount;
    public final boolean ipv6Available;
    public final boolean udpAvailable;
    public final boolean windowFilled;
    public final int providersTarget;
    public final int providersDualstack;
    public final int providersV4Only;
    public final int providersV6Only;
    public final String stallReason;
    public final long sessionStartedAt;
    public final String providerDetailsJson;
    public final boolean deviceVpnActive;  // the platform TUN interface is up (all apps tunneled)
    public final boolean deviceVpnEnabled; // the device-wide VPN is switched on in Settings
    public final String deviceVpnError;    // "" or why the TUN could not be established
    public final String hotspotProxyJson;  // "" or the hotspot proxy's status and devices
    public final long connectingSince;     // unix millis while CONNECTING, 0 otherwise
    public final long updatedAt;

    private TunnelState(Builder b) {
        this.status = b.status;
        this.message = b.message;
        this.clientId = b.clientId;
        this.installationId = b.installationId;
        this.exitIp = b.exitIp;
        this.exitIpFresh = b.exitIpFresh;
        this.exitIpCheckedAt = b.exitIpCheckedAt;
        this.destinationJson = b.destinationJson;
        this.destinationLabel = b.destinationLabel;
        this.destinationBest = b.destinationBest;
        this.pinnedProviderId = b.pinnedProviderId;
        this.providersConnected = b.providersConnected;
        this.providerLabel = b.providerLabel;
        this.rxBytes = b.rxBytes;
        this.txBytes = b.txBytes;
        this.sharedBytes = b.sharedBytes;
        this.shareModeOff = b.shareModeOff;
        this.allowDirectOff = b.allowDirectOff;
        this.postQuantum = b.postQuantum;
        this.avoidUsedIp = b.avoidUsedIp;
        this.uniqueIpPro = b.uniqueIpPro;
        this.clientLimitRetryAt = b.clientLimitRetryAt;
        this.dataCapText = b.dataCapText;
        this.historySize = b.historySize;
        this.activeKeyId = b.activeKeyId;
        this.activeKeyLabel = b.activeKeyLabel;
        this.networkName = b.networkName;
        this.downBitsPerSecond = b.downBitsPerSecond;
        this.upBitsPerSecond = b.upBitsPerSecond;
        this.sdkDownBitsPerSecond = b.sdkDownBitsPerSecond;
        this.sdkUpBitsPerSecond = b.sdkUpBitsPerSecond;
        this.downQueueDelayMillis = b.downQueueDelayMillis;
        this.upQueueDelayMillis = b.upQueueDelayMillis;
        this.downQuality = b.downQuality;
        this.upQuality = b.upQuality;
        this.dnsBlockedCount = b.dnsBlockedCount;
        this.blockAllowedCount = b.blockAllowedCount;
        this.blockBlockedCount = b.blockBlockedCount;
        this.ipv6Available = b.ipv6Available;
        this.udpAvailable = b.udpAvailable;
        this.windowFilled = b.windowFilled;
        this.providersTarget = b.providersTarget;
        this.providersDualstack = b.providersDualstack;
        this.providersV4Only = b.providersV4Only;
        this.providersV6Only = b.providersV6Only;
        this.stallReason = b.stallReason;
        this.sessionStartedAt = b.sessionStartedAt;
        this.providerDetailsJson = b.providerDetailsJson;
        this.deviceVpnActive = b.deviceVpnActive;
        this.deviceVpnEnabled = b.deviceVpnEnabled;
        this.deviceVpnError = b.deviceVpnError;
        this.hotspotProxyJson = b.hotspotProxyJson;
        this.connectingSince = b.connectingSince;
        this.updatedAt = System.currentTimeMillis();
    }

    public boolean isConnected() {
        return status == Status.CONNECTED;
    }

    public boolean isBusy() {
        return status == Status.PROVISIONING || status == Status.CONNECTING;
    }

    public String statusText() {
        switch (status) {
            case STOPPED: return "stopped";
            case PROVISIONING: return "provisioning";
            case CONNECTING: return "connecting";
            case CONNECTED: return "connected";
            case CLIENT_LIMIT: return "client_limit";
            case SIGNED_OUT: return "signed_out";
            default: return "error";
        }
    }

    public JSONObject toJson() {
        try {
            JSONObject o = new JSONObject()
                    .put("status", statusText())
                    .put("connected", isConnected())
                    .put("message", message)
                    .put("client_id", clientId)
                    .put("installation_id", installationId)
                    .put("exit_ip", exitIp)
                    .put("exit_ip_fresh", exitIpFresh)
                    .put("exit_ip_checked_at", exitIpCheckedAt)
                    .put("pinned_provider_id", pinnedProviderId)
                    .put("providers_connected", providersConnected)
                    .put("provider_label", providerLabel)
                    .put("rx_bytes", rxBytes)
                    .put("tx_bytes", txBytes)
                    .put("shared_bytes", sharedBytes)
                    .put("share_mode_off", shareModeOff)
                    .put("allow_direct_off", allowDirectOff)
                    .put("post_quantum", postQuantum)
                    .put("avoid_used_ip", avoidUsedIp)
                    .put("unique_ip_pro", uniqueIpPro)
                    .put("client_limit_retry_at", clientLimitRetryAt)
                    .put("data_cap", dataCapText)
                    .put("history_size", historySize)
                    .put("active_key_id", activeKeyId)
                    .put("active_key_label", activeKeyLabel)
                    .put("network_name", networkName)
                    .put("down_bps", downBitsPerSecond)
                    .put("up_bps", upBitsPerSecond)
                    .put("sdk_down_bps", sdkDownBitsPerSecond)
                    .put("sdk_up_bps", sdkUpBitsPerSecond)
                    .put("down_queue_delay_ms", downQueueDelayMillis)
                    .put("up_queue_delay_ms", upQueueDelayMillis)
                    .put("down_quality", downQuality)
                    .put("up_quality", upQuality)
                    .put("dns_blocked", dnsBlockedCount)
                    .put("block_allowed", blockAllowedCount)
                    .put("block_blocked", blockBlockedCount)
                    .put("ipv6_available", ipv6Available)
                    .put("udp_available", udpAvailable)
                    .put("window_filled", windowFilled)
                    .put("providers_target", providersTarget)
                    .put("providers_dualstack", providersDualstack)
                    .put("providers_v4only", providersV4Only)
                    .put("providers_v6only", providersV6Only)
                    .put("stall_reason", stallReason)
                    .put("session_started_at", sessionStartedAt)
                    .put("device_vpn_active", deviceVpnActive)
                    .put("device_vpn_enabled", deviceVpnEnabled)
                    .put("device_vpn_error", deviceVpnError)
                    .put("connecting_since", connectingSince)
                    .put("updated_at", updatedAt);
            if (!destinationJson.isEmpty()) {
                try { o.put("destination", new JSONObject(destinationJson)); } catch (Exception ignored) {}
            }
            if (!providerDetailsJson.isEmpty()) {
                try { o.put("providers_detail", new org.json.JSONArray(providerDetailsJson)); } catch (Exception ignored) {}
            }
            if (!hotspotProxyJson.isEmpty()) {
                try { o.put("hotspot_proxy", new JSONObject(hotspotProxyJson)); } catch (Exception ignored) {}
            }
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static final class Builder {
        Status status = Status.STOPPED;
        String message = "";
        String clientId = "";
        String installationId = "";
        String exitIp = "";
        boolean exitIpFresh;
        long exitIpCheckedAt;
        String destinationJson = "";
        String destinationLabel = "";
        boolean destinationBest = true;
        String pinnedProviderId = "";
        int providersConnected;
        String providerLabel = "";
        long rxBytes;
        long txBytes;
        long sharedBytes;
        boolean shareModeOff = true;
        boolean allowDirectOff = true;
        boolean postQuantum = true;
        boolean avoidUsedIp;
        boolean uniqueIpPro;
        long clientLimitRetryAt;
        String dataCapText = "";
        int historySize;
        String activeKeyId = "";
        String activeKeyLabel = "";
        String networkName = "";
        long downBitsPerSecond;
        long upBitsPerSecond;
        long sdkDownBitsPerSecond;
        long sdkUpBitsPerSecond;
        long downQueueDelayMillis;
        long upQueueDelayMillis;
        double downQuality;
        double upQuality;
        long dnsBlockedCount;
        long blockAllowedCount;
        long blockBlockedCount;
        boolean ipv6Available;
        boolean udpAvailable;
        boolean windowFilled;
        int providersTarget;
        int providersDualstack;
        int providersV4Only;
        int providersV6Only;
        String stallReason = "";
        long sessionStartedAt;
        String providerDetailsJson = "";
        boolean deviceVpnActive;
        boolean deviceVpnEnabled = true;
        String deviceVpnError = "";
        String hotspotProxyJson = "";
        long connectingSince;

        TunnelState build() {
            return new TunnelState(this);
        }
    }
}
