package dev.urvpn.tunnel.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The Locations screen's view of the location list: the filter (which kinds of places) and the
 * sort (which to show first), pure functions over the loaded entries so they can be tested
 * without a device. The choices persist; see {@link AppPrefs#locationsSort()}.
 */
public final class LocationQuery {

    /** Sorts. */
    public static final int SORT_PROVIDERS = 0; // most exits first (default)
    public static final int SORT_NAME = 1;       // alphabetical
    public static final int SORT_DEFAULT = 2;    // the order the network returns

    /** Filters. */
    public static final int FILTER_ALL = 0;
    public static final int FILTER_COUNTRIES = 1;
    public static final int FILTER_CITIES = 2;   // cities and regions

    private LocationQuery() {}

    public static boolean validSort(int sort) {
        return sort >= SORT_PROVIDERS && sort <= SORT_DEFAULT;
    }

    public static boolean validFilter(int filter) {
        return filter >= FILTER_ALL && filter <= FILTER_CITIES;
    }

    /** The entries as the screen shows them: filtered to the wanted kinds, then sorted. */
    public static List<LocationEntry> apply(List<LocationEntry> in, int sort, int filter) {
        List<LocationEntry> out = new ArrayList<>();
        if (in == null) return out;
        for (LocationEntry e : in) {
            if (e == null) continue;
            if (filter == FILTER_COUNTRIES && !"country".equals(e.type)) continue;
            if (filter == FILTER_CITIES && "country".equals(e.type)) continue;
            out.add(e);
        }
        if (sort == SORT_PROVIDERS) {
            out.sort(Comparator.comparingInt((LocationEntry e) -> -e.providerCount)
                    .thenComparing(e -> e.label().toLowerCase(Locale.ROOT)));
        } else if (sort == SORT_NAME) {
            out.sort(Comparator.comparing(e -> e.label().toLowerCase(Locale.ROOT)));
        }
        return out;
    }
}
