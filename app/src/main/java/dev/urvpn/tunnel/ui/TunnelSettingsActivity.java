package dev.urvpn.tunnel.ui;

import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;

/** The tunnel category: the device VPN and the tunnel options. */
public final class TunnelSettingsActivity extends SectionActivity {
    @Override protected Fragment createFragment() { return new TunnelSettingsFragment(); }
    @Override protected int sectionTitle() { return R.string.settings_cat_tunnel; }
}
