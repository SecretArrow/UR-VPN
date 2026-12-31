package dev.urvpn.tunnel.ui;

import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;

import dev.urvpn.tunnel.R;

/** One settings category per screen: a titled activity hosting just that category's fragment. */
public abstract class SectionActivity extends AppCompatActivity {

    /** The fragment with this category's content. */
    protected abstract Fragment createFragment();

    /** The category's name, as the screen title. */
    @StringRes protected abstract int sectionTitle();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_section);
        setTitle(getString(sectionTitle()));
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.section_container, createFragment())
                    .commit();
        }
    }
}
