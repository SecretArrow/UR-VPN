package dev.urvpn.tunnel.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelService;

/** One activity, four screens; the tunnel outlives screen changes because it is app-scoped. */
public final class MainActivity extends AppCompatActivity {
    private static final String TAG_HOME = "home";
    private static final String TAG_LOCATIONS = "locations";
    private static final String TAG_FETCH = "fetch";
    private static final String TAG_SETTINGS = "settings";

    private TunnelController controller;
    private boolean notificationAsked;

    /** The platform's VPN consent dialog; a grant is remembered by the system. */
    private final ActivityResultLauncher<Intent> vpnConsent =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) {
                    askNotificationsThenConnect();
                } else {
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.vpn_declined_title)
                            .setMessage(R.string.vpn_declined_message)
                            .setPositiveButton(R.string.vpn_declined_continue, (d, w) -> askNotificationsThenConnect())
                            .setNegativeButton(R.string.action_cancel, null)
                            .show();
                }
            });

    /** The notification permission; the tunnel starts regardless of the answer. */
    private final ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                    // permanently denied: point at the settings, then connect anyway
                    new MaterialAlertDialogBuilder(this)
                            .setMessage(R.string.notif_permission_rationale)
                            .setPositiveButton(R.string.notif_permission_settings, (d, w) -> {
                                try {
                                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            android.net.Uri.fromParts("package", getPackageName(), null)));
                                } catch (Throwable ignored) {}
                            })
                            .setNegativeButton(R.string.action_cancel, null)
                            .show();
                }
                connectTunnel();
            });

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
            else if (id == R.id.nav_fetch) show(TAG_FETCH, FetchFragment.class);
            else if (id == R.id.nav_settings) show(TAG_SETTINGS, SettingsFragment.class);
            else return false;
            return true;
        });
        if (savedInstanceState == null) {
            nav.setSelectedItemId(R.id.nav_home);
            show(TAG_HOME, HomeFragment.class);
        }
    }

    /**
     * The one connect flow for the whole app: the platform's VPN consent, then the notification
     * permission, then the tunnel itself. Every screen that starts a connection goes through
     * here so the flow behaves the same everywhere.
     */
    public void connect() {
        if (controller.prefs().deviceVpn()) {
            try {
                Intent prepare = VpnService.prepare(this);
                if (prepare != null) {
                    vpnConsent.launch(prepare);
                    return;
                }
            } catch (Throwable ignored) {
                // no consent possible: connect with the app's own tunnel only
            }
        }
        askNotificationsThenConnect();
    }

    private void askNotificationsThenConnect() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationAsked
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationAsked = true;
            if (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                new MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.notif_permission_rationale)
                        .setPositiveButton(android.R.string.ok, (d, w) ->
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS))
                        .setNegativeButton(R.string.action_cancel, (d, w) -> connectTunnel())
                        .show();
            } else {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
            }
            return;
        }
        connectTunnel();
    }

    private void connectTunnel() {
        controller.start();
        TunnelService.start(this);
    }

    /** Shows the Home tab (after picking a location, so the connection is visible). */
    public void showHome() {
        try {
            ((BottomNavigationView) findViewById(R.id.bottom_nav)).setSelectedItemId(R.id.nav_home);
        } catch (Throwable ignored) {}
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
