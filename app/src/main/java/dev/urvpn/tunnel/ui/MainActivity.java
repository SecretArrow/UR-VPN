package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.TunnelController;

/** One activity, four screens; the tunnel outlives screen changes because it is app-scoped. */
public final class MainActivity extends AppCompatActivity {
    private static final String TAG_HOME = "home";
    private static final String TAG_LOCATIONS = "locations";
    private static final String TAG_BRIDGE = "bridge";
    private static final String TAG_SETTINGS = "settings";

    private TunnelController controller;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        controller = TunnelController.get(this);
        BottomNavigationView nav = findViewById(R.id.bottom_nav);
        nav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_home) show(TAG_HOME, HomeFragment.class);
            else if (id == R.id.nav_locations) show(TAG_LOCATIONS, LocationsFragment.class);
            else if (id == R.id.nav_bridge) show(TAG_BRIDGE, BridgeFragment.class);
            else if (id == R.id.nav_settings) show(TAG_SETTINGS, SettingsFragment.class);
            else return false;
            return true;
        });
        if (savedInstanceState == null) {
            nav.setSelectedItemId(R.id.nav_home);
            show(TAG_HOME, HomeFragment.class);
        }
    }

    private void show(String tag, Class<? extends Fragment> cls) {
        try {
            Fragment current = getSupportFragmentManager().findFragmentById(R.id.container);
            if (current != null && tag.equals(current.getTag())) return;
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.container, cls.getDeclaredConstructor().newInstance(), tag)
                    .commitAllowingStateLoss();
        } catch (Throwable t) {
            // a screen that cannot be shown must not take the app down: keep the previous one
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        controller.onAppBackgrounded(false);
    }

    @Override
    protected void onStop() {
        controller.onAppBackgrounded(true);
        super.onStop();
    }

    public TunnelController controller() {
        return controller;
    }

    /** Views of fragments that show a state; the fragments implement it themselves. */
    public interface StateView {
        void render(@NonNull dev.urvpn.tunnel.core.TunnelState state);

        View rootView();
    }
}
