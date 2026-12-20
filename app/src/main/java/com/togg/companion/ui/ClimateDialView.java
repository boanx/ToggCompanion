package com.togg.companion.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import com.togg.companion.R;
import com.togg.companion.core.ClimateControlStatus;

import java.util.Locale;

/**
 * Interactive circular thermostat dial (16.0°C – 30.0°C, 0.5°C step).
 */
public final class ClimateDialView extends View {
    public interface OnTemperatureChangeListener {
        void onTemperatureChanged(double temperatureC);
    }

    private static final float START_ANGLE = 135f;
    private static final float SWEEP_MAX = 270f;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tempPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    private double temperatureC = ClimateControlStatus.DEFAULT_TEMP_C;
    private boolean climateActive = false;
    private boolean interactive = true;
    private OnTemperatureChangeListener listener;

    private float cx;
    private float cy;
    private float radius;

    public ClimateDialView(Context context) {
        this(context, null);
    }

    public ClimateDialView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = context.getResources().getDisplayMetrics().density;

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setStrokeWidth(14f * d);
        trackPaint.setColor(0x22FFFFFF);

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        tickPaint.setStrokeWidth(1.5f * d);
        tickPaint.setColor(0x38FFFFFF);

        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStrokeWidth(22f * d);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setStrokeWidth(14f * d);

        thumbPaint.setStyle(Paint.Style.FILL);
        thumbPaint.setColor(context.getColor(R.color.white));

        thumbBorderPaint.setStyle(Paint.Style.STROKE);
        thumbBorderPaint.setStrokeWidth(3f * d);

        tempPaint.setColor(context.getColor(R.color.text_primary));
        tempPaint.setTextAlign(Paint.Align.CENTER);
        tempPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tempPaint.setTextSize(42f * d);

        statePaint.setTextAlign(Paint.Align.CENTER);
        statePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        statePaint.setTextSize(12.5f * d);
    }

    public void setOnTemperatureChangeListener(OnTemperatureChangeListener listener) {
        this.listener = listener;
    }

    public void setState(double temperatureC, boolean active, boolean interactive) {
        this.temperatureC = ClimateControlStatus.clampTemperature(temperatureC);
        this.climateActive = active;
        this.interactive = interactive;
        setContentDescription(String.format(Locale.US, "Hedef sıcaklık %.1f derece, %s",
                this.temperatureC, active ? "Açık" : "Kapalı"));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float d = getResources().getDisplayMetrics().density;
        int desired = Math.round(236f * d);
        int w = resolveSize(desired, widthMeasureSpec);
        int h = resolveSize(desired, heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        cx = getWidth() / 2f;
        cy = getHeight() / 2f;
        radius = Math.max(24f, Math.min(getWidth(), getHeight()) / 2f - 26f * d);
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius);

        double ratio = (temperatureC - ClimateControlStatus.MIN_TEMP_C)
                / (ClimateControlStatus.MAX_TEMP_C - ClimateControlStatus.MIN_TEMP_C);
        ratio = Math.max(0.0, Math.min(1.0, ratio));

        int accentColor = ratio > 0.65
                ? getContext().getColor(R.color.status_amber)
                : ratio < 0.25
                    ? getContext().getColor(R.color.accent_blue)
                    : getContext().getColor(R.color.accent_togg);

        arcPaint.setColor(accentColor);
        thumbBorderPaint.setColor(accentColor);
        glowPaint.setColor((climateActive ? 0x4A000000 : 0x20000000) | (accentColor & 0x00FFFFFF));

        // Subtle outer scale ticks
        for (int i = 0; i <= 14; i++) {
            float angleDeg = START_ANGLE + (SWEEP_MAX * i / 14f);
            double rad = Math.toRadians(angleDeg);
            float r1 = radius + 14f * d;
            float r2 = radius + (i % 7 == 0 ? 21f : 18f) * d;
            canvas.drawLine(
                    cx + (float) Math.cos(rad) * r1,
                    cy + (float) Math.sin(rad) * r1,
                    cx + (float) Math.cos(rad) * r2,
                    cy + (float) Math.sin(rad) * r2,
                    tickPaint
            );
        }

        canvas.drawArc(oval, START_ANGLE, SWEEP_MAX, false, trackPaint);
        float sweep = (float) (SWEEP_MAX * ratio);
        if (sweep > 0.5f) {
            canvas.drawArc(oval, START_ANGLE, sweep, false, glowPaint);
            canvas.drawArc(oval, START_ANGLE, sweep, false, arcPaint);
        }

        double thumbRad = Math.toRadians(START_ANGLE + sweep);
        float tx = cx + (float) Math.cos(thumbRad) * radius;
        float ty = cy + (float) Math.sin(thumbRad) * radius;
        canvas.drawCircle(tx, ty, 10f * d, thumbPaint);
        canvas.drawCircle(tx, ty, 10f * d, thumbBorderPaint);

        canvas.drawText(String.format(Locale.US, "%.1f°", temperatureC), cx, cy + 8f * d, tempPaint);
        statePaint.setColor(climateActive
                ? getContext().getColor(R.color.status_green)
                : getContext().getColor(R.color.text_muted));
        canvas.drawText(climateActive ? "AKTİF" : "KAPALI", cx, cy + 32f * d, statePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!interactive) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float dx = event.getX() - cx;
            float dy = event.getY() - cy;
            float dist = (float) Math.hypot(dx, dy);
            float d = getResources().getDisplayMetrics().density;
            if (dist < radius - 34f * d || dist > radius + 34f * d) {
                return false;
            }
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            updateTempFromPoint(dx, dy);
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            updateTempFromPoint(event.getX() - cx, event.getY() - cy);
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            performClick();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void updateTempFromPoint(float dx, float dy) {
        double angle = Math.toDegrees(Math.atan2(dy, dx));
        if (angle < 0) angle += 360.0;
        double rel = (angle - START_ANGLE + 360.0) % 360.0;
        if (rel > SWEEP_MAX) {
            rel = rel < (SWEEP_MAX + 45.0) ? SWEEP_MAX : 0.0;
        }
        double ratio = rel / SWEEP_MAX;
        double raw = ClimateControlStatus.MIN_TEMP_C
                + ratio * (ClimateControlStatus.MAX_TEMP_C - ClimateControlStatus.MIN_TEMP_C);
        double snapped = ClimateControlStatus.clampTemperature(Math.round(raw * 2.0) / 2.0);
        if (Math.abs(snapped - temperatureC) >= 0.01) {
            temperatureC = snapped;
            invalidate();
            if (listener != null) {
                listener.onTemperatureChanged(snapped);
            }
        }
    }
}
