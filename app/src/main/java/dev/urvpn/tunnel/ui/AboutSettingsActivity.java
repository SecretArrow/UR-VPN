package dev.urvpn.tunnel.ui;

import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;

/** The about category: ids, version, licenses, the crash log. */
public final class AboutSettingsActivity extends SectionActivity {
    @Override protected Fragment createFragment() { return new AboutSettingsFragment(); }
    @Override protected int sectionTitle() { return R.string.settings_cat_about; }
}
