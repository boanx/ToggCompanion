package com.togg.companion.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import com.togg.companion.R;

/**
 * Sleek 240-degree AMOLED arc gauge showing HV battery SoC, estimated range, and charging state.
 */
public final class BatteryArcGaugeView extends View {
    private static final float START_ANGLE = 150f;
    private static final float SWEEP_MAX = 240f;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint socPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rangePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    private int socPercent = 0;
    private int rangeKm = 0;
    private boolean charging = false;
    private String statusText = "";

    public BatteryArcGaugeView(Context context) {
        this(context, null);
    }

    public BatteryArcGaugeView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = context.getResources().getDisplayMetrics().density;

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setStrokeWidth(11f * d);
        trackPaint.setColor(0x28FFFFFF);

        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStrokeWidth(19f * d);
        glowPaint.setColor(0x33A8DCC8);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setStrokeWidth(11f * d);
        arcPaint.setColor(context.getColor(R.color.accent_togg));

        socPaint.setColor(context.getColor(R.color.text_primary));
        socPaint.setTextAlign(Paint.Align.CENTER);
        socPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        socPaint.setTextSize(42f * d);

        rangePaint.setColor(context.getColor(R.color.accent_togg));
        rangePaint.setTextAlign(Paint.Align.CENTER);
        rangePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        rangePaint.setTextSize(16f * d);

        statusPaint.setColor(context.getColor(R.color.text_secondary));
        statusPaint.setTextAlign(Paint.Align.CENTER);
        statusPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        statusPaint.setTextSize(12f * d);
    }

    public void setBatteryState(int socPercent, int rangeKm, boolean charging, String statusText) {
        this.socPercent = Math.max(0, Math.min(100, socPercent));
        this.rangeKm = Math.max(0, rangeKm);
        this.charging = charging;
        this.statusText = statusText == null ? "" : statusText.trim();
        setContentDescription("Batarya yüzde " + this.socPercent + ", " + this.rangeKm + " kilometre menzil"
                + (this.statusText.isEmpty() ? "" : ", " + this.statusText));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float d = getResources().getDisplayMetrics().density;
        int desiredW = Math.round(230f * d);
        int desiredH = Math.round(186f * d);
        int w = resolveSize(desiredW, widthMeasureSpec);
        int h = resolveSize(desiredH, heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        float size = Math.min(getWidth() - 24f * d, (getHeight() - 8f * d) / 0.86f);
        float cx = getWidth() / 2f;
        float cy = size * 0.50f + 12f * d;
        float radius = Math.max(20f, size * 0.44f);
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius);

        int accentColor = socPercent <= 10
                ? getContext().getColor(R.color.status_red)
                : socPercent <= 20
                    ? getContext().getColor(R.color.status_amber)
                    : getContext().getColor(R.color.accent_togg);

        arcPaint.setColor(accentColor);
        rangePaint.setColor(accentColor);
        glowPaint.setColor((charging ? 0x44000000 : 0x26000000) | (accentColor & 0x00FFFFFF));

        canvas.drawArc(oval, START_ANGLE, SWEEP_MAX, false, trackPaint);
        float sweep = SWEEP_MAX * (socPercent / 100f);
        if (sweep > 0.5f) {
            canvas.drawArc(oval, START_ANGLE, sweep, false, glowPaint);
            canvas.drawArc(oval, START_ANGLE, sweep, false, arcPaint);
        }

        canvas.drawText("%" + socPercent, cx, cy + 4f * d, socPaint);
        canvas.drawText(rangeKm + " km menzil", cx, cy + 30f * d, rangePaint);
        if (!statusText.isEmpty()) {
            statusPaint.setColor(charging
                    ? getContext().getColor(R.color.status_green)
                    : getContext().getColor(R.color.text_muted));
            canvas.drawText(statusText, cx, cy + 56f * d, statusPaint);
        }
    }
}
