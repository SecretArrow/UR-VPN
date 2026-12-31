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
import dev.urvpn.tunnel.core.LocationQuery;
import dev.urvpn.tunnel.core.ProviderEntry;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelState;

/**
 * Country / region / city picker: tapping a row uses the place at once. The list can be sorted
 * (most exits first, alphabetical, or as the network returns it) and filtered (countries only,
 * or cities and regions), and the sort and filter last between runs. The provider-count chip on
 * a row opens the optional node picker.
 */
public final class LocationsFragment extends Fragment {
    private TunnelController controller;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<LocationEntry> items = new ArrayList<>();
    private final List<LocationEntry> visible = new ArrayList<>();
    private final LocationAdapter adapter = new LocationAdapter();
    private EditText search;
    private TextView error;
    private ProgressBar progress;
    private TextView sortButton;
    private TextView filterButton;
    private int requestId;
    private int nodeRequestId;
    private Runnable pendingSearch;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_locations, container, false);
        controller = TunnelController.get(requireContext());
        search = v.findViewById(R.id.search_input);
        error = v.findViewById(R.id.locations_error);
        progress = v.findViewById(R.id.locations_progress);
        sortButton = v.findViewById(R.id.sort_button);
        filterButton = v.findViewById(R.id.filter_button);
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
        sortButton.setOnClickListener(view -> pickSort());
        filterButton.setOnClickListener(view -> pickFilter());
        updatePickerLabels();
        return v;
    }

    @Override
    public void onStart() {
        super.onStart();
        if (items.isEmpty()) load(search == null ? "" : search.getText().toString());
        else applyView();
    }

    @Override
    public void onStop() {
        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        super.onStop();
    }

    // ------------------------------------------------------------------ list loading

    private void load(String query) {
        final int id = ++requestId;
        error.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        controller.locations(query, (locations, err) -> {
            if (id != requestId || getView() == null) return;
            progress.setVisibility(View.GONE);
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
            applyView();
        });
    }

    /** Rebuilds the visible list with the chosen sort and filter. */
    private void applyView() {
        visible.clear();
        visible.addAll(LocationQuery.apply(items,
                controller.prefs().locationsSort(), controller.prefs().locationsFilter()));
        adapter.notifyDataSetChanged();
        updatePickerLabels();
    }

    // ------------------------------------------------------------------ sort and filter

    private void pickSort() {
        String[] labels = {getString(R.string.sort_providers), getString(R.string.sort_name), getString(R.string.sort_default)};
        int current = controller.prefs().locationsSort();
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.sort_label)
                .setSingleChoiceItems(labels, current, (dialog, which) -> {
                    controller.prefs().locationsSort(which);
                    applyView();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void pickFilter() {
        String[] labels = {getString(R.string.filter_all), getString(R.string.filter_countries), getString(R.string.filter_cities)};
        int current = controller.prefs().locationsFilter();
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.filter_label)
                .setSingleChoiceItems(labels, current, (dialog, which) -> {
                    controller.prefs().locationsFilter(which);
                    applyView();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void updatePickerLabels() {
        int sort = controller == null ? 0 : controller.prefs().locationsSort();
        int filter = controller == null ? 0 : controller.prefs().locationsFilter();
        String sortLabel;
        switch (sort) {
            case LocationQuery.SORT_NAME: sortLabel = getString(R.string.sort_name); break;
            case LocationQuery.SORT_DEFAULT: sortLabel = getString(R.string.sort_default); break;
            default: sortLabel = getString(R.string.sort_providers); break;
        }
        sortButton.setText(getString(R.string.sort_button, sortLabel));
        String filterLabel;
        switch (filter) {
            case LocationQuery.FILTER_COUNTRIES: filterLabel = getString(R.string.filter_countries); break;
            case LocationQuery.FILTER_CITIES: filterLabel = getString(R.string.filter_cities); break;
            default: filterLabel = getString(R.string.filter_all); break;
        }
        filterButton.setText(getString(R.string.filter_button, filterLabel));
    }

    // ------------------------------------------------------------------ picking

    /**
     * Picking a place means using it: the destination applies at once and, when the tunnel is
     * idle, connects with it right away. No provider list stands between the user and the
     * location — the SDK chooses the exits inside it.
     */
    private void onPicked(LocationEntry entry) {
        if ("best_available".equals(entry.type)) {
            controller.setDestination(destinationJson("best_available", "", "", "", "", "", ""), "");
        } else {
            controller.setDestination(entry.toJson(), "");
        }
        TunnelState s = controller.state();
        if (!s.isBusy() && !s.isConnected() && s.status != TunnelState.Status.SIGNED_OUT) {
            ((MainActivity) requireActivity()).connect();
        }
        ((MainActivity) requireActivity()).showHome();
    }

    /**
     * The optional node picker: lists the location's exit nodes so one can be pinned. A loading
     * dialog covers the fetch; when it fails, the location stays usable (it was already applied)
     * and the dialog only offers a retry.
     */
    private void onPickNode(LocationEntry entry) {
        if ("best_available".equals(entry.type)) return;
        final String json = entry.toJson().toString();
        final int id = ++nodeRequestId;
        final android.app.Dialog loading = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.provider_pick_title)
                .setMessage(R.string.loading_nodes)
                .setView(new ProgressBar(requireContext()))
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        loading.setCanceledOnTouchOutside(false);
        loading.show();
        controller.providers(entry.locationId, false, (providers, err) -> {
            if (getActivity() == null) return;
            try {
                loading.dismiss();
            } catch (Throwable ignored) {}
            if (id != nodeRequestId) return; // a newer chip took over
            if (err != null) {
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.provider_pick_title)
                        .setMessage(getString(R.string.provider_pick_message) + "\n\n" + providerErrorText(err))
                        .setPositiveButton(R.string.action_retry, (d, w) -> onPickNode(entry))
                        .setNegativeButton(R.string.action_cancel, null)
                        .show();
                return;
            }
            String[] autoLabel = new String[]{getString(R.string.provider_auto)};
            final List<ProviderEntry>[] holders = new List[]{new ArrayList<>()};
            List<String> labels = new ArrayList<>();
            labels.add(autoLabel[0]);
            holders[0] = providers == null ? new ArrayList<>() : providers;
            for (ProviderEntry p : holders[0]) {
                String speed = p.estimatedBytesPerSecond > 0 ? " · " + getString(R.string.provider_speed, BytesFormat.format(p.estimatedBytesPerSecond) + "/s") : "";
                labels.add(p.flagEmoji() + " " + p.label() + speed);
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.provider_pick_title)
                    .setMessage(getString(R.string.provider_pick_message))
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

    // ------------------------------------------------------------------ the list

    private final class LocationAdapter extends RecyclerView.Adapter<LocationHolder> {
        @NonNull
        @Override
        public LocationHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new LocationHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_location, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull LocationHolder h, int position) {
            h.bind(visible.get(position));
        }

        @Override
        public int getItemCount() {
            return visible.size();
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
            // tapping the row uses the place; tapping the count chip picks a specific node
            itemView.setOnClickListener(v -> onPicked(e));
            count.setOnClickListener(v -> onPickNode(e));
            count.setClickable(true);
        }
    }
}
