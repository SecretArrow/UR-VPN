package dev.urvpn.tunnel.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import dev.urvpn.tunnel.R;

/**
 * A rolling graph of the tunnel's down/up rates (no chart dependency): the filled area is the
 * down rate, the line above it the up rate, both auto-scaled to the recent maximum.
 */
public final class SpeedGraphView extends View {
    private static final int SAMPLES = 120;
    private final float[] down = new float[SAMPLES];
    private final float[] up = new float[SAMPLES];
    private int head;
    private int count;
    private final Paint downFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint downLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint upLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private final Path path = new Path();

    public SpeedGraphView(Context context) {
        this(context, null);
    }

    public SpeedGraphView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        int accent = context.getColor(R.color.accent);
        int brand = context.getColor(R.color.brand);
        downFill.setColor(brand);
        downFill.setAlpha(70);
        downFill.setStyle(Paint.Style.FILL);
        downLine.setColor(brand);
        downLine.setStrokeWidth(dp(2));
        downLine.setStyle(Paint.Style.STROKE);
        upLine.setColor(accent);
        upLine.setStrokeWidth(dp(2));
        upLine.setStyle(Paint.Style.STROKE);
        grid.setColor(0x22000000);
        grid.setStrokeWidth(dp(1));
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void reset() {
        count = 0;
        head = 0;
        invalidate();
    }

    public void addSample(float downBps, float upBps) {
        down[head] = Math.max(0, downBps);
        up[head] = Math.max(0, upBps);
        head = (head + 1) % SAMPLES;
        if (count < SAMPLES) count++;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w < 8 || h < 8) return;
        for (int i = 1; i < 4; i++) {
            canvas.drawLine(0, h * i / 4f, w, h * i / 4f, grid);
        }
        if (count < 2) return;
        float max = 1;
        for (int i = 0; i < count; i++) {
            max = Math.max(max, down[(head - count + i + SAMPLES) % SAMPLES]);
            max = Math.max(max, up[(head - count + i + SAMPLES) % SAMPLES]);
        }
        float step = w / (SAMPLES - 1);
        float startX = w - (count - 1) * step;
        // down: filled area to the bottom
        path.reset();
        for (int i = 0; i < count; i++) {
            float v = down[(head - count + i + SAMPLES) % SAMPLES];
            float x = startX + i * step;
            float y = h - (v / max) * (h - dp(4)) - dp(2);
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        Path fill = new Path(path);
        fill.lineTo(startX + (count - 1) * step, h);
        fill.lineTo(startX, h);
        fill.close();
        canvas.drawPath(fill, downFill);
        canvas.drawPath(path, downLine);
        // up: line
        path.reset();
        for (int i = 0; i < count; i++) {
            float v = up[(head - count + i + SAMPLES) % SAMPLES];
            float x = startX + i * step;
            float y = h - (v / max) * (h - dp(4)) - dp(2);
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        canvas.drawPath(path, upLine);
    }
}
