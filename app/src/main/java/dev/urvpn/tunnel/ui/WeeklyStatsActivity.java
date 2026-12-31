package dev.urvpn.tunnel.ui;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.UsageLog;

/** The last eight weeks (Monday first), one bucket per week. */
public final class WeeklyStatsActivity extends UsageStatsActivity {
    @Override
    protected List<Bucket> buildBuckets(SortedMap<String, UsageLog.Day> days) {
        List<Bucket> out = new ArrayList<>();
        LocalDate thisMonday = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        for (int w = 7; w >= 0; w--) {
            LocalDate monday = thisMonday.minusWeeks(w);
            LocalDate sunday = monday.plusDays(6);
            String first = monday.toString();
            String last = sunday.toString();
            long rx = 0, tx = 0;
            int sessions = 0;
            for (Map.Entry<String, UsageLog.Day> e : days.entrySet()) {
                String k = e.getKey(); // day keys sort like dates: a plain range check is the slice
                if (k.compareTo(first) < 0 || k.compareTo(last) > 0) continue;
                rx += e.getValue().rx;
                tx += e.getValue().tx;
                sessions += e.getValue().sessions;
            }
            out.add(new Bucket(monday.getDayOfMonth() + "/" + monday.getMonthValue(), rx, tx, sessions));
        }
        return out;
    }

    @Override
    protected String periodTitle() {
        return getString(R.string.stats_weekly_title);
    }
}
