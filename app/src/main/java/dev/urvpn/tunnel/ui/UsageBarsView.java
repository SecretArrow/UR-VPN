package dev.urvpn.tunnel.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import dev.urvpn.tunnel.util.BytesFormat;

/**
 * A small flat bar chart of the usage over a period: one bar per bucket, the down transfer in
 * the accent color and the up transfer beside it in a softer tint, with the value of the
 * tallest bucket labelled on top. No third-party chart machinery; a few dozen lines of canvas.
 */
public final class UsageBarsView extends View {

    /** One bar pair: down and up bytes for a bucket with its label. */
    public static final class Bar {
        public final long down;
        public final long up;
        public final String label;

        public Bar(long down, long up, String label) {
            this.down = down;
            this.up = up;
            this.label = label;
        }
    }

    private final Paint downPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint upPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Bar> bars = new ArrayList<>();

    public UsageBarsView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        downPaint.setColor(0xFFFD7D00);
        upPaint.setColor(0xFFF6C489);
        textPaint.setColor(0xFF6E675E);
        textPaint.setTextSize(sp(11));
        labelPaint.setColor(0xFF6E675E);
        labelPaint.setTextSize(sp(10));
    }

    public void setBars(List<Bar> newBars) {
        bars.clear();
        if (newBars != null) bars.addAll(newBars);
        invalidate();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (bars.isEmpty() || getWidth() == 0 || getHeight() == 0) return;
        long max = 1;
        for (Bar b : bars) max = Math.max(max, Math.max(b.down, b.up));
        float labelH = sp(14);
        float topPad = sp(16);
        float chartH = getHeight() - topPad - labelH - getPaddingBottom();
        float gap = dp(6);
        float groupW = (getWidth() - getPaddingLeft() - getPaddingRight() - gap * (bars.size() - 1))
                / Math.max(1, bars.size());
        float barW = Math.max(dp(3), groupW / 2.6f);
        boolean labelled = false;
        for (int i = 0; i < bars.size(); i++) {
            Bar b = bars.get(i);
            float left = getPaddingLeft() + i * (groupW + gap) + (groupW - barW * 2 - dp(2)) / 2f;
            float hDown = chartH * b.down / max;
            float hUp = chartH * b.up / max;
            canvas.drawRect(left, getHeight() - labelH - getPaddingBottom() - hDown,
                    left + barW, getHeight() - labelH - getPaddingBottom(), downPaint);
            canvas.drawRect(left + barW + dp(2), getHeight() - labelH - getPaddingBottom() - hUp,
                    left + barW * 2 + dp(2), getHeight() - labelH - getPaddingBottom(), upPaint);
            // the value above the tallest pair states the bucket's scale
            if (!labelled && b.down + b.up >= max) {
                labelled = true;
                String value = BytesFormat.format(b.down + b.up);
                float cx = left + barW + dp(1);
                canvas.drawText(value, Math.max(getPaddingLeft(), Math.min(cx - textPaint.measureText(value) / 2, getWidth() - textPaint.measureText(value))),
                        topPad - sp(4), textPaint);
            }
            String label = b.label;
            float lw = labelPaint.measureText(label);
            float lx = left + barW + dp(1) - lw / 2;
            if (i == 0) lx = Math.max(getPaddingLeft(), lx);
            if (i == bars.size() - 1) lx = Math.min(getWidth() - lw, lx);
            canvas.drawText(label, lx, getHeight() - getPaddingBottom(), labelPaint);
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }
}
