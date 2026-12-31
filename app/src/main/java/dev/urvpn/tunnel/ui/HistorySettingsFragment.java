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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.ExitIpHistory;
import dev.urvpn.tunnel.core.TunnelController;

/** The exit-ip history category: every recorded exit address, newest first. */
public final class HistorySettingsFragment extends Fragment {
    private TunnelController controller;
    private TextView historyTitle;
    private LinearLayout historyList;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_settings_history, container, false);
        controller = TunnelController.get(requireContext());
        historyTitle = v.findViewById(R.id.history_title);
        historyList = v.findViewById(R.id.history_list);
        v.findViewById(R.id.clear_history_button).setOnClickListener(view ->
                new MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.clear_history_confirm)
                        .setNegativeButton(R.string.action_cancel, null)
                        .setPositiveButton(R.string.action_confirm, (d, w) -> {
                            controller.clearHistory();
                            renderHistory();
                        })
                        .show());
        renderHistory();
        return v;
    }

    private void renderHistory() {
        List<ExitIpHistory.Entry> entries = controller.history().entries();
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
        for (ExitIpHistory.Entry e : entries) {
            if (shown++ >= 50) break;
            View row = inflater.inflate(R.layout.item_history, historyList, false);
            ((TextView) row.findViewById(R.id.ip)).setText(e.ip);
            ((TextView) row.findViewById(R.id.seen)).setText(f.format(new Date(e.lastSeenMillis)));
            historyList.addView(row);
        }
    }
}
