package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.UsageLog;
import dev.urvpn.tunnel.util.BytesFormat;

/**
 * One screen of the usage statistics: the period's totals, its session count, the bar chart of
 * every bucket and a row per bucket. The period itself — daily, weekly or monthly — is the
 * subclass. Buckets come oldest first from {@link #buildBuckets}; the rows are newest first.
 */
public abstract class UsageStatsActivity extends AppCompatActivity {

    /** One period bucket: a label, the bytes down and up, and the session count. */
    static final class Bucket {
        final String label;
        final long down;
        final long up;
        final int sessions;

        Bucket(String label, long down, long up, int sessions) {
            this.label = label;
            this.down = down;
            this.up = up;
            this.sessions = sessions;
        }
    }

    /** The period's buckets, oldest first. */
    protected abstract List<Bucket> buildBuckets(SortedMap<String, UsageLog.Day> days);

    /** The period's name, shown as the screen title. */
    protected abstract String periodTitle();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_usage);
        setTitle(periodTitle());
        TextView total = findViewById(R.id.usage_total);
        TextView statsLine = findViewById(R.id.usage_stats_line);
        UsageBarsView chart = findViewById(R.id.usage_chart);
        LinearLayout rows = findViewById(R.id.usage_rows);
        LayoutInflater inflater = LayoutInflater.from(this);

        List<Bucket> buckets = buildBuckets(UsageLog.get(this).days());
        long rx = 0, tx = 0;
        int sessions = 0;
        for (Bucket b : buckets) {
            rx += b.down;
            tx += b.up;
            sessions += b.sessions;
        }
        total.setText("▼ " + BytesFormat.format(rx) + "   ▲ " + BytesFormat.format(tx));
        statsLine.setText(getString(R.string.usage_stats_line, sessions, BytesFormat.format(rx + tx)));

        List<UsageBarsView.Bar> chartBars = new ArrayList<>();
        for (Bucket b : buckets) chartBars.add(new UsageBarsView.Bar(b.down, b.up, b.label));
        chart.setBars(chartBars);

        rows.removeAllViews();
        if (buckets.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.usage_empty);
            empty.setTextAppearance(R.style.Widget_UrVpn_Label);
            rows.addView(empty);
            return;
        }
        for (int i = buckets.size() - 1; i >= 0; i--) {
            Bucket b = buckets.get(i);
            View row = inflater.inflate(R.layout.item_usage_row, rows, false);
            ((TextView) row.findViewById(R.id.usage_row_label)).setText(b.label);
            String value = "▼ " + BytesFormat.format(b.down) + "  ·  ▲ " + BytesFormat.format(b.up)
                    + (b.sessions > 0 ? "  ·  " + b.sessions : "");
            ((TextView) row.findViewById(R.id.usage_row_value)).setText(value);
            rows.addView(row);
        }
    }
}
