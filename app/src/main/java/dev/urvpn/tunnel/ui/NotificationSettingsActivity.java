package dev.urvpn.tunnel.ui;

import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;

/** The notifications category: the realtime event switches. */
public final class NotificationSettingsActivity extends SectionActivity {
    @Override protected Fragment createFragment() { return new NotificationSettingsFragment(); }
    @Override protected int sectionTitle() { return R.string.settings_cat_notifications; }
}
