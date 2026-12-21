package com.togg.companion.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import com.togg.companion.R;
import com.togg.companion.core.VehicleTelemetry;

import java.util.Locale;

/**
 * Minimalist top-down Fastback silhouette showing lock state, door/trunk/window alerts,
 * and all 4 tire pressures (PSI) visually.
 */
public final class VehicleStatusVisualView extends View {
    private final Paint bodyFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wheelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint alertPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint psiText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lockText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hoodLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path roofPath = new Path();

    private double flPsi = 0, frPsi = 0, rlPsi = 0, rrPsi = 0;
    private boolean flLow, frLow, rlLow, rrLow;
    private boolean locked = true;
    private boolean hasBleStatus;
    private boolean doorFL, doorFR, doorRL, doorRR, trunkOpen, winOpen;

    public VehicleStatusVisualView(Context context) {
        this(context, null);
    }

    public VehicleStatusVisualView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = context.getResources().getDisplayMetrics().density;

        bodyFill.setStyle(Paint.Style.FILL);
        bodyFill.setColor(0xFF1A2226);

        bodyStroke.setStyle(Paint.Style.STROKE);
        bodyStroke.setStrokeWidth(2f * d);
        bodyStroke.setColor(0x88A8DCC8);

        glassPaint.setStyle(Paint.Style.FILL);
        glassPaint.setColor(0xFF0C1216);

        wheelPaint.setStyle(Paint.Style.FILL);
        wheelPaint.setColor(0xFF2B3236);

        alertPaint.setStyle(Paint.Style.STROKE);
        alertPaint.setStrokeCap(Paint.Cap.ROUND);
        alertPaint.setStrokeWidth(4.5f * d);
        alertPaint.setColor(context.getColor(R.color.status_amber));

        pillFill.setStyle(Paint.Style.FILL);
        pillFill.setColor(0xB31E1E1E);

        pillStroke.setStyle(Paint.Style.STROKE);
        pillStroke.setStrokeWidth(1.2f * d);

        psiText.setTextAlign(Paint.Align.CENTER);
        psiText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        psiText.setTextSize(15f * d);

        labelText.setColor(context.getColor(R.color.text_muted));
        labelText.setTextAlign(Paint.Align.CENTER);
        labelText.setTextSize(10f * d);

        lockText.setTextAlign(Paint.Align.CENTER);
        lockText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        lockText.setTextSize(11f * d);

        hoodLinePaint.setColor(0x28FFFFFF);
        hoodLinePaint.setStrokeWidth(1.2f * d);
    }

    public void setTelemetry(VehicleTelemetry t) {
        if (t == null) return;
        flPsi = t.getTirePressurePsiFL();
        frPsi = t.getTirePressurePsiFR();
        rlPsi = t.getTirePressurePsiRL();
        rrPsi = t.getTirePressurePsiRR();
        flLow = t.tirePressureFL > 0 && t.tirePressureFL < 2.2;
        frLow = t.tirePressureFR > 0 && t.tirePressureFR < 2.2;
        rlLow = t.tirePressureRL > 0 && t.tirePressureRL < 2.2;
        rrLow = t.tirePressureRR > 0 && t.tirePressureRR < 2.2;
        locked = t.isLocked;
        hasBleStatus = t.hasBleWindowTelemetry;
        doorFL = t.doorOpenFL;
        doorFR = t.doorOpenFR;
        doorRL = t.doorOpenRL;
        doorRR = t.doorOpenRR;
        trunkOpen = t.trunkOpen;
        winOpen = t.isAnyWindowOpen();
        setContentDescription(String.format(Locale.US,
                "Araç durumu: %s. Lastikler ön sol %.1f, ön sağ %.1f, arka sol %.1f, arka sağ %.1f PSI",
                locked ? "Kilitli" : "Açık", flPsi, frPsi, rlPsi, rrPsi));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float d = getResources().getDisplayMetrics().density;
        int w = resolveSize(Math.round(320f * d), widthMeasureSpec);
        int h = resolveSize(Math.round(196f * d), heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float carW = 76f * d;
        float carH = 158f * d;
        float left = cx - carW / 2f;
        float top = cy - carH / 2f;
        float right = cx + carW / 2f;
        float bottom = cy + carH / 2f;

        // Subtle wheel bumps
        float ww = 7f * d;
        float wh = 24f * d;
        drawWheel(canvas, left - ww + 2f * d, top + 20f * d, ww, wh, flLow);
        drawWheel(canvas, right - 2f * d, top + 20f * d, ww, wh, frLow);
        drawWheel(canvas, left - ww + 2f * d, bottom - 44f * d, ww, wh, rlLow);
        drawWheel(canvas, right - 2f * d, bottom - 44f * d, ww, wh, rrLow);

        // Car body outline
        rect.set(left, top, right, bottom);
        canvas.drawRoundRect(rect, 26f * d, 30f * d, bodyFill);
        bodyStroke.setColor(locked ? 0x99A8DCC8 : 0xFFE5CAA2);
        canvas.drawRoundRect(rect, 26f * d, 30f * d, bodyStroke);

        // Panoramic glass roof + windshield
        roofPath.reset();
        rect.set(left + 10f * d, top + 36f * d, right - 10f * d, bottom - 28f * d);
        canvas.drawRoundRect(rect, 14f * d, 18f * d, glassPaint);

        // Subtle hood crest lines
        canvas.drawLine(left + 16f * d, top + 12f * d, left + 18f * d, top + 30f * d, hoodLinePaint);
        canvas.drawLine(right - 16f * d, top + 12f * d, right - 18f * d, top + 30f * d, hoodLinePaint);

        // Open door / trunk amber edge highlights
        if (hasBleStatus) {
            if (doorFL) canvas.drawLine(left - 2f * d, top + 46f * d, left - 2f * d, top + 78f * d, alertPaint);
            if (doorFR) canvas.drawLine(right + 2f * d, top + 46f * d, right + 2f * d, top + 78f * d, alertPaint);
            if (doorRL) canvas.drawLine(left - 2f * d, top + 86f * d, left - 2f * d, top + 118f * d, alertPaint);
            if (doorRR) canvas.drawLine(right + 2f * d, top + 86f * d, right + 2f * d, top + 118f * d, alertPaint);
            if (trunkOpen) canvas.drawLine(left + 14f * d, bottom + 2f * d, right - 14f * d, bottom + 2f * d, alertPaint);
        }

        // Center lock/window state on roof
        boolean warnCenter = !locked || (hasBleStatus && winOpen);
        lockText.setColor(getContext().getColor(warnCenter ? R.color.status_amber : R.color.accent_togg));
        String centerLabel = (hasBleStatus && winOpen) ? "Cam Açık" : (locked ? "Kilitli" : "Açık");
        canvas.drawText(centerLabel, cx, cy + 4f * d, lockText);

        // 4 Corner Tire Pressure Pills
        float pillW = Math.min(84f * d, (getWidth() - carW - 36f * d) / 2f);
        float pillH = 48f * d;
        float leftPillCx = Math.max(pillW / 2f + 4f * d, left - 18f * d - pillW / 2f);
        float rightPillCx = Math.min(getWidth() - pillW / 2f - 4f * d, right + 18f * d + pillW / 2f);

        drawTirePill(canvas, leftPillCx, top + 34f * d, pillW, pillH, "Ön Sol", flPsi, flLow);
        drawTirePill(canvas, rightPillCx, top + 34f * d, pillW, pillH, "Ön Sağ", frPsi, frLow);
        drawTirePill(canvas, leftPillCx, bottom - 34f * d, pillW, pillH, "Arka Sol", rlPsi, rlLow);
        drawTirePill(canvas, rightPillCx, bottom - 34f * d, pillW, pillH, "Arka Sağ", rrPsi, rrLow);
    }

    private void drawWheel(Canvas canvas, float x, float y, float w, float h, boolean low) {
        wheelPaint.setColor(low ? getContext().getColor(R.color.status_red) : 0xFF333B40);
        rect.set(x, y, x + w, y + h);
        canvas.drawRoundRect(rect, w / 2f, w / 2f, wheelPaint);
    }

    private void drawTirePill(Canvas canvas, float cx, float cy, float w, float h,
                              String title, double psi, boolean low) {
        float d = getResources().getDisplayMetrics().density;
        rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
        pillFill.setColor(low ? getContext().getColor(R.color.tire_low_bg) : 0xB31E1E1E);
        pillStroke.setColor(low ? getContext().getColor(R.color.tire_low_stroke) : 0x2EFFFFFF);
        canvas.drawRoundRect(rect, 14f * d, 14f * d, pillFill);
        canvas.drawRoundRect(rect, 14f * d, 14f * d, pillStroke);

        psiText.setColor(getContext().getColor(low ? R.color.status_red : R.color.text_primary));
        String val = psi > 0.1 ? String.format(Locale.US, "%.1f", psi) : "—";
        canvas.drawText(val, cx, cy + 1f * d, psiText);
        canvas.drawText(title, cx, cy + 16f * d, labelText);
    }
}
