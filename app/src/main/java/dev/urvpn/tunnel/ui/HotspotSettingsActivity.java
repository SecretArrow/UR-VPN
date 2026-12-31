package dev.urvpn.tunnel.ui;

import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;

/** The hotspot proxy category. */
public final class HotspotSettingsActivity extends SectionActivity {
    @Override protected Fragment createFragment() { return new HotspotSettingsFragment(); }
    @Override protected int sectionTitle() { return R.string.settings_cat_hotspot; }
}
