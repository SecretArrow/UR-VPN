package dev.urvpn.tunnel.ui;

import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;

/** The credentials category: the token server, the api keys, the multi-key list. */
public final class CredentialSettingsActivity extends SectionActivity {
    @Override protected Fragment createFragment() { return new CredentialSettingsFragment(); }
    @Override protected int sectionTitle() { return R.string.settings_cat_credentials; }
}
