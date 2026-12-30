package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.util.BytesFormat;
import dev.urvpn.tunnel.util.Json;
import dev.urvpn.tunnel.core.LocationEntry;
import dev.urvpn.tunnel.core.ProviderEntry;
import dev.urvpn.tunnel.core.TunnelController;

/** Country / region / city picker, with an optional provider (exit node) pin. */
public final class LocationsFragment extends Fragment {
    private TunnelController controller;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<LocationEntry> items = new ArrayList<>();
    private final LocationAdapter adapter = new LocationAdapter();
    private EditText search;
    private TextView error;
    private ProgressBar progress;
    private int requestId;
    private Runnable pendingSearch;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_locations, container, false);
        controller = TunnelController.get(requireContext());
        search = v.findViewById(R.id.search_input);
        error = v.findViewById(R.id.locations_error);
        progress = new ProgressBar(requireContext());
        RecyclerView list = v.findViewById(R.id.locations_list);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setAdapter(adapter);
        v.findViewById(R.id.best_available_button).setOnClickListener(view -> controller.setDestination(
                destinationJson("best_available", "", "", "", "", "", ""), ""));
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(android.text.Editable s) {
                if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
                pendingSearch = () -> load(s.toString());
                handler.postDelayed(pendingSearch, 450);
            }
        });
        androidx.swiperefreshlayout.widget.SwipeRefreshLayout swipe = v.findViewById(R.id.swipe);
        swipe.setOnRefreshListener(() -> {
            load(search.getText().toString());
            swipe.setRefreshing(false);
        });
        return v;
    }

    @Override
    public void onStart() {
        super.onStart();
        if (items.isEmpty()) load(search == null ? "" : search.getText().toString());
    }

    @Override
    public void onStop() {
        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        super.onStop();
    }

    private void load(String query) {
        final int id = ++requestId;
        error.setVisibility(View.GONE);
        controller.locations(query, (locations, err) -> {
            if (id != requestId || getView() == null) return;
            items.clear();
            if (err != null) {
                String shown = "not_signed_in".equals(err) ? getString(R.string.locations_need_login) : getString(R.string.locations_error, err);
                error.setText(shown);
                error.setVisibility(View.VISIBLE);
            } else {
                items.addAll(locations);
                if (locations.isEmpty()) {
                    error.setText(getString(R.string.locations_error, "0"));
                    error.setVisibility(View.VISIBLE);
                }
            }
            adapter.notifyDataSetChanged();
        });
    }

    private void onPicked(LocationEntry entry) {
        if ("best_available".equals(entry.type)) {
            controller.setDestination(destinationJson("best_available", "", "", "", "", "", ""), "");
            return;
        }
        final String json = entry.toJson().toString();
        String[] autoLabel = new String[]{getString(R.string.provider_auto)};
        final List<ProviderEntry>[] holders = new List[]{new ArrayList<>()};
        controller.providers(entry.locationId, false, (providers, err) -> {
            if (getView() == null) return;
            List<String> labels = new ArrayList<>();
            labels.add(autoLabel[0]);
            holders[0] = providers == null ? new ArrayList<>() : providers;
            for (ProviderEntry p : holders[0]) {
                String speed = p.estimatedBytesPerSecond > 0 ? " · " + getString(R.string.provider_speed, BytesFormat.format(p.estimatedBytesPerSecond) + "/s") : "";
                labels.add(p.flagEmoji() + " " + p.label() + speed);
            }
            String message = getString(R.string.provider_pick_message);
            String error = providerErrorText(err);
            if (error != null) message += "\n" + error;
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.provider_pick_title)
                    .setMessage(message)
                    .setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> {
                        if (which == 0) {
                            controller.setDestination(toJson(json), "");
                        } else {
                            ProviderEntry p = holders[0].get(which - 1);
                            controller.setDestination(toJson(json), p.clientId);
                        }
                    })
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
        });
    }

    /** The provider dialog's error line, in the user's language; null when there was none. */
    private String providerErrorText(String err) {
        if (err == null) return null;
        if ("not_signed_in".equals(err)) return getString(R.string.locations_need_login);
        if ("upgrade_required".equals(err)) return getString(R.string.providers_error_upgrade);
        return getString(R.string.providers_error, err);
    }

    private static JSONObject toJson(String s) {
        try {
            return new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    static JSONObject destinationJson(String type, String locationId, String name, String city, String region, String country, String countryCode) {
        try {
            return new JSONObject()
                    .put("type", type)
                    .put("location_id", locationId)
                    .put("name", name)
                    .put("city", city)
                    .put("region", region)
                    .put("country", country)
                    .put("country_code", countryCode);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private final class LocationAdapter extends RecyclerView.Adapter<LocationHolder> {
        @NonNull
        @Override
        public LocationHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new LocationHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_location, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull LocationHolder h, int position) {
            LocationEntry e = items.get(position);
            h.bind(e);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private final class LocationHolder extends RecyclerView.ViewHolder {
        private final TextView flag;
        private final TextView name;
        private final TextView sub;
        private final TextView count;
        private final View radio;

        LocationHolder(View v) {
            super(v);
            flag = v.findViewById(R.id.flag);
            name = v.findViewById(R.id.name);
            sub = v.findViewById(R.id.sub);
            count = v.findViewById(R.id.count);
            radio = v.findViewById(R.id.radio);
        }

        void bind(LocationEntry e) {
            flag.setText(e.flagEmoji());
            name.setText(e.label());
            String typeLabel;
            if ("city".equals(e.type)) typeLabel = getString(R.string.location_type_city);
            else if ("region".equals(e.type)) typeLabel = getString(R.string.location_type_region);
            else typeLabel = getString(R.string.location_type_country);
            String where = e.country;
            if ("country".equals(e.type) && !e.countryCode.isEmpty()) where = e.countryCode.toUpperCase(Locale.ROOT);
            sub.setText(typeLabel + (where.isEmpty() ? "" : " · " + where));
            count.setText(getString(R.string.provider_count, e.providerCount));
            try {
                String dest = controller.prefs().destinationJson();
                JSONObject d = dest.isEmpty() ? null : new JSONObject(dest);
                boolean selected = d != null && e.locationId.equals(Json.str(d, "location_id"))
                        && e.type.equals(Json.str(d, "type"));
                ((android.widget.RadioButton) radio).setChecked(selected);
            } catch (Exception ex) {
                ((android.widget.RadioButton) radio).setChecked(false);
            }
            itemView.setOnClickListener(v -> onPicked(e));
        }
    }
}
