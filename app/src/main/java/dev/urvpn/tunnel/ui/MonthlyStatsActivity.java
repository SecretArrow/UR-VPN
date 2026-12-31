package dev.urvpn.tunnel.ui;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.UsageLog;

/** The last six months, one bucket per calendar month. */
public final class MonthlyStatsActivity extends UsageStatsActivity {
    @Override
    protected List<Bucket> buildBuckets(SortedMap<String, UsageLog.Day> days) {
        List<Bucket> out = new ArrayList<>();
        for (int m = 5; m >= 0; m--) {
            YearMonth month = YearMonth.now().minusMonths(m);
            long rx = 0, tx = 0;
            int sessions = 0;
            for (Map.Entry<String, UsageLog.Day> e : days.entrySet()) {
                if (e.getKey().startsWith(month.toString())) {
                    rx += e.getValue().rx;
                    tx += e.getValue().tx;
                    sessions += e.getValue().sessions;
                }
            }
            out.add(new Bucket(month.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault()), rx, tx, sessions));
        }
        return out;
    }

    @Override
    protected String periodTitle() {
        return getString(R.string.stats_monthly_title);
    }
}
