package dev.urvpn.tunnel.ui;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.UsageLog;

/** The last seven days, one bucket per day. */
public final class DailyStatsActivity extends UsageStatsActivity {
    @Override
    protected List<Bucket> buildBuckets(SortedMap<String, UsageLog.Day> days) {
        List<Bucket> out = new ArrayList<>();
        LocalDate start = LocalDate.now().minusDays(6);
        for (int i = 0; i < 7; i++) {
            String key = UsageLog.dayKey(start.plusDays(i).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
            UsageLog.Day d = days.get(key);
            out.add(new Bucket(start.plusDays(i).getDayOfMonth() + "/" + start.plusDays(i).getMonthValue(),
                    d == null ? 0 : d.rx, d == null ? 0 : d.tx, d == null ? 0 : d.sessions));
        }
        return out;
    }

    @Override
    protected String periodTitle() {
        return getString(R.string.stats_daily_title);
    }
}
