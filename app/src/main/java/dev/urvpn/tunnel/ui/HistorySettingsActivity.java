package dev.urvpn.tunnel.ui;

import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;

/** The exit-ip history category. */
public final class HistorySettingsActivity extends SectionActivity {
    @Override protected Fragment createFragment() { return new HistorySettingsFragment(); }
    @Override protected int sectionTitle() { return R.string.settings_cat_history; }
}
