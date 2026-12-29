package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.radiobutton.MaterialRadioButton;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import dev.urvpn.tunnel.BuildConfig;
import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.UrVpnApp;
import dev.urvpn.tunnel.core.ApiKeyManager;
import dev.urvpn.tunnel.core.SecretStore;
import dev.urvpn.tunnel.core.TunnelController;

/** Credentials, tunnel options, the exit-IP history and about. */
public final class SettingsFragment extends Fragment {
    private TunnelController controller;
    private MaterialRadioButton modeTokenServer;
    private MaterialRadioButton modeApiKey;
    private View tokenServerBlock;
    private View apiKeyBlock;
    private EditText tokenServerUrl;
    private EditText sessionToken;
    private EditText apiKeyInput;
    private TextView credentialResult;
    private TextView historyTitle;
    private LinearLayout historyList;
    private TextView keysTitle;
    private TextView keysSelected;
    private LinearLayout keysList;
    private int lastKeysStamp = -1;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings, container, false);
        controller = TunnelController.get(requireContext());
        modeTokenServer = v.findViewById(R.id.mode_token_server);
        modeApiKey = v.findViewById(R.id.mode_api_key);
        tokenServerBlock = v.findViewById(R.id.token_server_block);
        apiKeyBlock = v.findViewById(R.id.api_key_block);
        tokenServerUrl = v.findViewById(R.id.token_server_url);
        sessionToken = v.findViewById(R.id.session_token);
        apiKeyInput = v.findViewById(R.id.api_key_input);
        credentialResult = v.findViewById(R.id.credential_result);
        historyTitle = v.findViewById(R.id.history_title);
        historyList = v.findViewById(R.id.history_list);
        keysTitle = v.findViewById(R.id.keys_title);
        keysSelected = v.findViewById(R.id.keys_selected);
        keysList = v.findViewById(R.id.keys_list);
        v.findViewById(R.id.add_key_button).setOnClickListener(view -> showAddKeyDialog());

        boolean tokenMode = "token_server".equals(controller.prefs().credentialMode());
        modeTokenServer.setChecked(tokenMode);
        modeApiKey.setChecked(!tokenMode);
        tokenServerUrl.setText(controller.prefs().tokenServerUrl());
        // secrets are never echoed back into the fields: the user re-enters them to change them
        sessionToken.setHint(controller.secrets().has(SecretStore.SESSION) ? "•••••••• (tersimpan)" : getString(R.string.hint_session_token));
        View.OnClickListener modeClick = view -> applyMode();
        modeTokenServer.setOnClickListener(modeClick);
        modeApiKey.setOnClickListener(modeClick);
        applyMode();

        v.findViewById(R.id.save_credential_button).setOnClickListener(view -> saveCredential());
        v.findViewById(R.id.test_credential_button).setOnClickListener(view -> testCredential());
        v.findViewById(R.id.delete_client_button).setOnClickListener(view -> confirmDeleteClient());

        MaterialSwitch avoid = v.findViewById(R.id.opt_avoid_used_ip);
        MaterialSwitch single = v.findViewById(R.id.opt_single_exit);
        MaterialSwitch blocker = v.findViewById(R.id.opt_blocker);
        MaterialSwitch bridge = v.findViewById(R.id.opt_bridge);
        MaterialSwitch sdkLog = v.findViewById(R.id.opt_sdk_log);
        EditText historyDays = v.findViewById(R.id.opt_history_days_input);
        EditText maxAttempts = v.findViewById(R.id.opt_max_attempts_input);
        EditText origins = v.findViewById(R.id.opt_bridge_origins_input);
        avoid.setChecked(controller.prefs().avoidUsedIp());
        single.setChecked(controller.prefs().singleExit());
        blocker.setChecked(controller.prefs().blockerEnabled());
        bridge.setChecked(controller.prefs().bridgeEnabled());
        sdkLog.setChecked(controller.prefs().sdkLogEnabled());
        historyDays.setText(String.valueOf(controller.prefs().historyDays()));
        maxAttempts.setText(String.valueOf(controller.prefs().maxAttempts()));
        origins.setText(controller.prefs().bridgeOrigins());
        v.findViewById(R.id.save_options_button).setOnClickListener(view -> {
            controller.prefs().avoidUsedIp(avoid.isChecked());
            controller.prefs().singleExit(single.isChecked());
            controller.prefs().blockerEnabled(blocker.isChecked());
            controller.prefs().bridgeEnabled(bridge.isChecked());
            controller.prefs().sdkLogEnabled(sdkLog.isChecked());
            controller.prefs().historyDays(clamp(historyDays.getText().toString(), 1, 3650, 30));
            controller.prefs().maxAttempts(clamp(maxAttempts.getText().toString(), 1, 20, 6));
            controller.prefs().bridgeOrigins(origins.getText().toString());
            controller.setBlocker(blocker.isChecked());
            controller.optionsChanged();
            renderHistory();
            toast(R.string.options_saved);
        });
        v.findViewById(R.id.clear_history_button).setOnClickListener(view ->
                new MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.clear_history_confirm)
                        .setNegativeButton(R.string.action_cancel, null)
                        .setPositiveButton(R.string.action_confirm, (d, w) -> {
                            controller.clearHistory();
                            renderHistory();
                        })
                        .show());
        TextView ids = v.findViewById(R.id.about_ids);
        ids.setText("client: " + emptyDash(controller.prefs().clientId()) + "\ninstallation: " + emptyDash(controller.installationId())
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
        renderKeys();
        renderHistory();
        return v;
    }

    private void renderKeys() {
        java.util.List<ApiKeyManager.Entry> entries = controller.keys().list();
        int stamp = entries.size() * 1000 + controller.keys().enabled().size();
        if (stamp == lastKeysStamp && keysList.getChildCount() == entries.size()) return;
        lastKeysStamp = stamp;
        keysList.removeAllViews();
        int selected = controller.keys().enabled().size();
        keysSelected.setText(selected == 0 ? getString(R.string.keys_selected_none)
                : selected == 1 ? getString(R.string.keys_selected_one, 1)
                : getString(R.string.keys_selected_many, selected));
        if (entries.isEmpty()) {
            TextView t = new TextView(requireContext());
            t.setText(R.string.keys_empty);
            t.setTextAppearance(R.style.Widget_UrVpn_Label);
            keysList.addView(t);
            return;
        }
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (ApiKeyManager.Entry e : entries) {
            View row = inflater.inflate(R.layout.item_api_key, keysList, false);
            android.widget.CheckBox check = row.findViewById(R.id.key_check);
            TextView label = row.findViewById(R.id.key_label);
            TextView masked = row.findViewById(R.id.key_masked);
            View delete = row.findViewById(R.id.key_delete);
            check.setChecked(e.enabled);
            String network = "";
            String cid = controller.keys().prefsFor(e.id).clientId();
            if (!cid.isEmpty()) network = " · " + getString(R.string.dash_client_id) + " " + shortId(cid);
            label.setText(e.label + network);
            masked.setText(e.key.substring(0, Math.min(e.key.length(), 10)) + "…" + e.key.substring(Math.max(0, e.key.length() - 4)));
            check.setOnCheckedChangeListener((b, isChecked) -> {
                controller.keys().setEnabled(e.id, isChecked);
                renderKeys();
                controller.optionsChanged();
            });
            delete.setOnClickListener(view -> new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(getString(R.string.key_delete_confirm, e.label))
                    .setNegativeButton(R.string.action_cancel, null)
                    .setPositiveButton(R.string.action_confirm, (d, w) -> {
                        controller.keys().remove(e.id);
                        lastKeysStamp = -1;
                        renderKeys();
                        controller.optionsChanged();
                    })
                    .show());
            keysList.addView(row);
        }
    }

    private void showAddKeyDialog() {
        View form = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_add_key, null, false);
        final com.google.android.material.textfield.TextInputEditText labelInput =
                form.findViewById(R.id.add_key_label);
        final com.google.android.material.textfield.TextInputEditText keyInput =
                form.findViewById(R.id.add_key_value);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.key_add)
                .setView(form)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String label = labelInput.getText() == null ? "" : labelInput.getText().toString();
                    String key = keyInput.getText() == null ? "" : keyInput.getText().toString();
                    if (!controller.keys().add(label, key)) {
                        credentialResult.setText(key.trim().startsWith("urn_")
                                ? getString(R.string.key_duplicate) : getString(R.string.key_invalid));
                        return;
                    }
                    lastKeysStamp = -1;
                    renderKeys();
                    controller.optionsChanged();
                })
                .show();
    }

    private void applyMode() {
        boolean token = modeTokenServer.isChecked();
        tokenServerBlock.setVisibility(token ? View.VISIBLE : View.GONE);
        apiKeyBlock.setVisibility(token ? View.GONE : View.VISIBLE);
    }

    private void saveCredential() {
        String mode = modeTokenServer.isChecked() ? "token_server" : "api_key";
        if ("token_server".equals(mode)) {
            String url = tokenServerUrl.getText().toString().trim();
            controller.prefs().tokenServerUrl(url);
            String session = sessionToken.getText().toString().trim();
            if (!session.isEmpty() && !controller.secrets().put(SecretStore.SESSION, session)) {
                credentialResult.setText(R.string.credential_keystore_failed);
                return;
            }
            if (session.isEmpty() && !controller.secrets().has(SecretStore.SESSION)) {
                credentialResult.setText(getString(R.string.credential_test_failed, getString(R.string.hint_session_token)));
                return;
            }
        } else {
            String key = apiKeyInput.getText() == null ? "" : apiKeyInput.getText().toString().trim();
            // a key typed here is imported into the managed key list (it can be selected with
            // the checkboxes and combined with the others)
            if (!key.isEmpty() && !controller.keys().add(null, key)) {
                credentialResult.setText(key.startsWith("urn_")
                        ? getString(R.string.key_duplicate) : getString(R.string.key_invalid));
                return;
            }
        }
        controller.prefs().credentialMode(mode);
        apiKeyInput.setText("");
        sessionToken.setText("");
        controller.resetCredential();
        lastKeysStamp = -1;
        renderKeys();
        credentialResult.setText(R.string.credential_saved);
    }

    private void testCredential() {
        credentialResult.setText(R.string.credential_test_running);
        controller.testCredential((ok, error) -> {
            if (getView() == null) return;
            if (ok) credentialResult.setText(getString(R.string.credential_test_ok, controller.prefs().clientId()));
            else credentialResult.setText(getString(R.string.credential_test_failed, error == null ? "?" : error));
        });
    }

    private void confirmDeleteClient() {
        new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.delete_client_confirm)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_confirm, (d, w) -> controller.deleteClient((ok, error) -> {
                    if (getView() == null) return;
                    credentialResult.setText(ok ? getString(R.string.credential_test_ok, "dihapus")
                            : getString(R.string.credential_test_failed, error == null ? "?" : error));
                }))
                .show();
    }

    private void renderHistory() {
        List<dev.urvpn.tunnel.core.ExitIpHistory.Entry> entries = controller.history().entries();
        historyTitle.setText(getString(R.string.card_history_title, entries.size()));
        historyList.removeAllViews();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
        if (entries.isEmpty()) {
            TextView t = new TextView(requireContext());
            t.setText(R.string.history_empty);
            t.setTextAppearance(R.style.Widget_UrVpn_Label);
            historyList.addView(t);
            return;
        }
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        int shown = 0;
        for (dev.urvpn.tunnel.core.ExitIpHistory.Entry e : entries) {
            if (shown++ >= 50) break;
            View row = inflater.inflate(R.layout.item_history, historyList, false);
            ((TextView) row.findViewById(R.id.ip)).setText(e.ip);
            ((TextView) row.findViewById(R.id.seen)).setText(f.format(new Date(e.lastSeenMillis)));
            historyList.addView(row);
        }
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

    private void toast(int res) {
        credentialResult.setText(res);
    }

    private static int clamp(String s, int min, int max, int dflt) {
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return dflt;
        }
    }

    private static String shortId(String id) {
        if (id == null || id.length() <= 13) return id == null ? "" : id;
        return id.substring(0, 8) + "…" + id.substring(id.length() - 4);
    }

    private static String emptyDash(String s) {
        return s == null || s.isEmpty() ? "—" : s;
    }
}
