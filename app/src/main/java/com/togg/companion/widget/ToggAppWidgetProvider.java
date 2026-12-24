package com.togg.companion.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.util.SizeF;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import com.togg.companion.R;
import com.togg.companion.core.TelemetryParser;
import com.togg.companion.core.VehicleTelemetry;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.TelemetryDatabaseHelper;
import com.togg.companion.ui.MainActivity;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;

public final class ToggAppWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "com.togg.companion.widget.REFRESH";

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) updateWidget(context, manager, id);
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        updateWidget(context, manager, id, options);
    }

    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null || !ACTION_REFRESH.equals(intent.getAction())) return;

        // Hand network work to Android; a broadcast must not wait for HTTP/token refresh.
        if (!WidgetRefreshJobService.request(context)) {
            com.togg.companion.core.AppLog.event(context, "WIDGET", "REFRESH_SCHEDULE_FAILED");
            android.widget.Toast.makeText(context, "Araç verisi yenilemesi başlatılamadı. Yeniden deneyin.", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    public static void updateAllWidgets(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, ToggAppWidgetProvider.class));
        for (int id : ids) updateWidget(context, manager, id);
    }

    private static void updateWidget(Context context, AppWidgetManager manager, int id) {
        updateWidget(context, manager, id, null);
    }

    private static void updateWidget(Context context, AppWidgetManager manager, int id, Bundle suppliedOptions) {
        Bundle options = suppliedOptions != null ? suppliedOptions : manager.getAppWidgetOptions(id);
        int minWidth = options != null ? options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) : 0;
        int minHeight = options != null ? options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) : 0;
        boolean expanded = minHeight >= 160;
        int level = minWidth >= 310 || minWidth == 0 ? 0 : minWidth >= 240 ? 1 : 2;
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_togg);
        SecureTokenStorage storage = new SecureTokenStorage(context);
        VehicleTelemetry t = storage.getActiveTelemetry(context);
        if (t == null) {
            try (TelemetryDatabaseHelper db = new TelemetryDatabaseHelper(context)) { t = db.getLatest(); }
        }
        if (t != null && !storage.getVin().equalsIgnoreCase(t.vin)) t = null;
        boolean vehicleData = t != null && !storage.isDemoMode() && !storage.isDemoVin();
        if (t == null) t = TelemetryParser.createDemoSnapshot(storage.getVin(), storage.getPlate());
        boolean telemetryHasLocation = Double.isFinite(t.latitude) && Double.isFinite(t.longitude)
                && t.latitude >= -90.0 && t.latitude <= 90.0
                && t.longitude >= -180.0 && t.longitude <= 180.0
                && !(t.latitude == 0.0 && t.longitude == 0.0);
        double savedLat = storage.getLastLat();
        double savedLon = storage.getLastLon();
        boolean savedHasLocation = storage.hasSavedLocation()
                && Double.isFinite(savedLat) && Double.isFinite(savedLon)
                && savedLat >= -90.0 && savedLat <= 90.0 && savedLon >= -180.0 && savedLon <= 180.0
                && !(savedLat == 0.0 && savedLon == 0.0);
        String savedAddress = storage.getLastAddress();
        if (!telemetryHasLocation && savedHasLocation) {
            t = t.withLocation(savedLat, savedLon, savedAddress);
            telemetryHasLocation = true;
        } else if (telemetryHasLocation && savedHasLocation) {
            boolean nearSaved = Math.abs(t.latitude - savedLat) < 0.0002 && Math.abs(t.longitude - savedLon) < 0.0002;
            boolean missingAddr = t.parkAddress == null || t.parkAddress.trim().isEmpty()
                    || t.parkAddress.toLowerCase(Locale.ROOT).contains("belirleniyor");
            if (nearSaved && missingAddr && savedAddress != null && !savedAddress.trim().isEmpty()
                    && !savedAddress.toLowerCase(Locale.ROOT).contains("belirleniyor")) {
                t = t.withLocation(t.latitude, t.longitude, savedAddress);
            }
        }

        views.setTextViewText(R.id.widget_title, storage.getVehicleName());
        views.setTextViewText(R.id.widget_plate, t.plate != null && !t.plate.isEmpty() ? t.plate : storage.getPlate());
        views.setImageViewBitmap(R.id.widget_hv_battery_view, createHvBatteryBitmap(t.batterySocPercent));
        views.setImageViewBitmap(R.id.widget_range_view, createRoadRangeBitmap(t.estimatedRangeKm, t.isCharging));
        views.setTextViewText(R.id.widget_range, t.estimatedRangeKm + " km");
        views.setViewVisibility(R.id.widget_charging, t.isCharging ? View.VISIBLE : View.GONE);
        views.setImageViewBitmap(R.id.widget_12v_battery_view, create12vCarBatteryBitmap(t.lowVoltage12vPercent));
        setTirePressure(views, R.id.widget_tire_fl, t.getTirePressurePsiFL());
        setTirePressure(views, R.id.widget_tire_fr, t.getTirePressurePsiFR());
        setTirePressure(views, R.id.widget_tire_rl, t.getTirePressurePsiRL());
        setTirePressure(views, R.id.widget_tire_rr, t.getTirePressurePsiRR());

        double lat = telemetryHasLocation ? t.latitude : 0.0;
        double lon = telemetryHasLocation ? t.longitude : 0.0;
        boolean hasLocation = telemetryHasLocation;
        boolean oldDemoLocation = lat == 39.925054 && lon == 32.834755
                && (t.parkAddress == null || t.parkAddress.toLowerCase(Locale.ROOT).contains("belirleniyor"));
        if (oldDemoLocation) { lat = 0.0; lon = 0.0; hasLocation = false; }
        String addr = t.parkAddress != null && !t.parkAddress.trim().isEmpty()
                && !t.parkAddress.toLowerCase(Locale.ROOT).contains("belirleniyor")
                ? t.parkAddress : "";
        if (addr.isEmpty() && hasLocation && savedHasLocation
                && Math.abs(lat - savedLat) < 0.0002 && Math.abs(lon - savedLon) < 0.0002
                && savedAddress != null && !savedAddress.trim().isEmpty()
                && !savedAddress.toLowerCase(Locale.ROOT).contains("belirleniyor")) {
            addr = savedAddress;
        }
        if (addr.isEmpty()) {
            addr = hasLocation ? String.format(Locale.US, "GPS: %.4f, %.4f", lat, lon) : "Konum bulunamadı";
        }
        views.setTextViewText(R.id.widget_address, addr);
        views.setTextViewText(R.id.widget_coords, hasLocation
                ? String.format(Locale.US, "%.5f, %.5f", lat, lon) : "Konum yok");
        try {
            long vehicleSync = vehicleData ? t.timestampMillis : 0L;
            String mapTime = vehicleSync > 0
                    ? new SimpleDateFormat("d MMMM yyyy - HH:mm", new Locale("tr", "TR")).format(new Date(vehicleSync)) : "--:--";
            views.setImageViewBitmap(R.id.widget_map_view, createMapPreviewBitmap(context, lat, lon, mapTime));
        } catch (Throwable th) {
            views.setImageViewResource(R.id.widget_map_view, android.R.color.transparent);
        }
        Intent mapIntent;
        if (hasLocation) {
            Uri navigationUri = Uri.parse("google.navigation:q=" + lat + "," + lon + "&mode=d");
            mapIntent = new Intent(Intent.ACTION_VIEW, navigationUri);
            if (mapIntent.resolveActivity(context.getPackageManager()) == null) {
                mapIntent.setData(Uri.parse("geo:" + lat + "," + lon + "?q=" + lat + "," + lon + "(Togg T10F Park Yeri)"));
            }
        } else {
            mapIntent = new Intent(context, com.togg.companion.ui.MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        PendingIntent mapPending = PendingIntent.getActivity(context, id + 20000, mapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_location_container, mapPending);
        views.setOnClickPendingIntent(R.id.widget_map_view, mapPending);

        // This is the vehicle snapshot's own time, never the app/network refresh time.
        long vehicleTime = vehicleData ? t.timestampMillis : 0L;
        String timeStr = vehicleTime > 0
                ? new SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(new Date(vehicleTime)) : "--";
        views.setTextViewText(R.id.widget_updated, "Son Veri: " + timeStr);
        boolean refreshing = WidgetRefreshJobService.isRefreshing(context);
        views.setContentDescription(R.id.widget_refresh, refreshing ? "Araç telemetrisi yenileniyor" : "Araç telemetrisini yenile");
        views.setInt(R.id.widget_refresh, "setImageAlpha", refreshing ? 130 : 255);
        if (level == 2) {
            views.setViewVisibility(R.id.widget_charge_container, View.VISIBLE);
            views.setViewVisibility(R.id.widget_12v_battery_view, View.GONE);
            views.setViewVisibility(R.id.widget_tires_cross, View.GONE);
            views.setViewVisibility(R.id.widget_address_container, View.GONE);
        } else if (level == 1) {
            views.setViewVisibility(R.id.widget_charge_container, View.VISIBLE);
            views.setViewVisibility(R.id.widget_12v_battery_view, View.GONE);
            views.setViewVisibility(R.id.widget_tires_cross, View.VISIBLE);
            views.setViewVisibility(R.id.widget_address_container, View.VISIBLE);
            views.setTextViewTextSize(R.id.widget_location_title, TypedValue.COMPLEX_UNIT_SP, 9.5f);
            views.setTextViewTextSize(R.id.widget_address, TypedValue.COMPLEX_UNIT_SP, 9.5f);
            views.setTextViewTextSize(R.id.widget_coords, TypedValue.COMPLEX_UNIT_SP, 8.5f);
        } else {
            views.setViewVisibility(R.id.widget_charge_container, View.VISIBLE);
            views.setViewVisibility(R.id.widget_12v_battery_view, View.VISIBLE);
            views.setViewVisibility(R.id.widget_tires_cross, View.VISIBLE);
            views.setViewVisibility(R.id.widget_address_container, View.VISIBLE);
            views.setTextViewTextSize(R.id.widget_location_title, TypedValue.COMPLEX_UNIT_SP, 11.5f);
            views.setTextViewTextSize(R.id.widget_address, TypedValue.COMPLEX_UNIT_SP, 11.5f);
            views.setTextViewTextSize(R.id.widget_coords, TypedValue.COMPLEX_UNIT_SP, 10.0f);
        }
        views.setViewVisibility(R.id.widget_expanded_section, expanded ? View.VISIBLE : View.GONE);

        boolean driveWatchActive = storage.isDriveWatchActiveNow();
        views.setTextViewText(R.id.widget_abrp_toggle, driveWatchActive ? "Sürüş Aktif · 1 dk" : "Sürüş Aktif");
        views.setInt(R.id.widget_abrp_toggle, "setBackgroundResource", driveWatchActive ? R.drawable.bg_widget_abrp_active : R.drawable.bg_widget_abrp_inactive);
        views.setTextColor(R.id.widget_abrp_toggle, driveWatchActive ? 0xFF071A13 : 0xFFADB8C4);
        views.setContentDescription(R.id.widget_abrp_toggle, driveWatchActive
                ? "Sürüş Aktif açık (1 dakikalık bulut akışı). Kapatmak için dokunun."
                : "Sürüş Aktif kapalı. 1 dakikalık bulut veri akışını başlatmak için dokunun.");
        boolean configured = storage.hasTripBackendConfig();
        PendingIntent abrpToggle;
        if (configured || driveWatchActive) {
            abrpToggle = PendingIntent.getBroadcast(context, id + 30000,
                    new Intent(context, AbrpWidgetToggleReceiver.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } else {
            abrpToggle = PendingIntent.getActivity(context, id + 30000,
                    new Intent(context, com.togg.companion.ui.TripHistoryActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }
        views.setOnClickPendingIntent(R.id.widget_abrp_toggle, abrpToggle);
        views.setViewVisibility(R.id.widget_abrp_row, minHeight >= 250 ? View.VISIBLE : View.GONE);

        Intent open = new Intent(context, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(context, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_root, openPending);
        Intent refresh = new Intent(context, ToggAppWidgetProvider.class).setAction(ACTION_REFRESH);
        PendingIntent refreshPending = PendingIntent.getBroadcast(context, id + 10000, refresh,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshPending);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Map<SizeF, RemoteViews> variants = new HashMap<>();
            for (int width : new int[]{170, 240, 310}) {
                int variantLevel = width >= 310 ? 0 : width >= 240 ? 1 : 2;
                for (int height : new int[]{70, 160, 250})
                    variants.put(new SizeF(width, height), viewsForLevel(context, views, variantLevel, height));
            }
            manager.updateAppWidget(id, new RemoteViews(variants));
        } else manager.updateAppWidget(id, views);
    }

    @androidx.annotation.RequiresApi(31)
    private static RemoteViews viewsForLevel(Context context, RemoteViews source, int level, int height) {
        RemoteViews variant = new RemoteViews(source);
        variant.setViewVisibility(R.id.widget_charge_container, View.VISIBLE);
        variant.setViewVisibility(R.id.widget_hv_battery_view, View.VISIBLE);
        variant.setViewVisibility(R.id.widget_range_view, View.VISIBLE);
        variant.setViewVisibility(R.id.widget_12v_battery_view, level == 0 ? View.VISIBLE : View.GONE);
        variant.setViewVisibility(R.id.widget_tires_cross, level == 0 || level == 1 ? View.VISIBLE : View.GONE);
        variant.setViewVisibility(R.id.widget_address_container, level == 0 || level == 1 ? View.VISIBLE : View.GONE);
        variant.setViewVisibility(R.id.widget_map_view, View.VISIBLE);
        variant.setViewVisibility(R.id.widget_expanded_section, height >= 160 ? View.VISIBLE : View.GONE);
        variant.setTextViewTextSize(R.id.widget_location_title, TypedValue.COMPLEX_UNIT_SP, level == 1 ? 9.5f : 11.5f);
        variant.setTextViewTextSize(R.id.widget_address, TypedValue.COMPLEX_UNIT_SP, level == 1 ? 9.5f : 11.5f);
        variant.setTextViewTextSize(R.id.widget_coords, TypedValue.COMPLEX_UNIT_SP, level == 1 ? 8.5f : 10f);
        variant.setViewVisibility(R.id.widget_abrp_row, height >= 250 ? View.VISIBLE : View.GONE);
        return variant;
    }


    private static int batteryColor(int percent) {
        percent = Math.max(0, Math.min(100, percent));
        if (percent < 20) return 0xFFEF4444;
        if (percent < 50) return 0xFFFFB800;
        if (percent < 80) return 0xFF3E91FF;
        return 0xFF10B981;
    }

    private static int battery12vColor(int percent) {
        percent = Math.max(0, Math.min(100, percent));
        if (percent < 60) return 0xFFEF4444;
        if (percent < 80) return 0xFFFFB800;
        return 0xFF10B981;
    }

    private static Bitmap createHvBatteryBitmap(int percent) {
        percent = Math.max(0, Math.min(100, percent));
        Bitmap bitmap = Bitmap.createBitmap(160, 74, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        int color = batteryColor(percent);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG); fill.setColor(color);
        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG); outline.setColor(color); outline.setStyle(Paint.Style.STROKE); outline.setStrokeWidth(4f);
        canvas.drawRoundRect(new RectF(5, 5, 145, 67), 10, 10, outline);
        canvas.drawRoundRect(new RectF(147, 24, 157, 48), 3, 3, fill);
        if (percent > 0) canvas.drawRoundRect(new RectF(11, 11, 11 + 130f * percent / 100f, 61), 6, 6, fill);
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG); text.setColor(Color.WHITE);
        text.setTextSize(29f); text.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
        text.setTextAlign(Paint.Align.CENTER); text.setShadowLayer(2f, 0, 1, Color.BLACK);
        float bodyCenterX = (5f + 145f) / 2f;
        float bodyCenterY = (5f + 67f) / 2f;
        Paint.FontMetrics fm = text.getFontMetrics();
        float textY = bodyCenterY - (fm.ascent + fm.descent) / 2f;
        canvas.drawText("%" + percent, bodyCenterX, textY, text);
        return bitmap;
    }

    private static Bitmap create12vCarBatteryBitmap(int percent) {
        percent = Math.max(0, Math.min(100, percent));
        Bitmap bitmap = Bitmap.createBitmap(160, 72, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        int color = battery12vColor(percent);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG); fill.setColor(color);
        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG); outline.setColor(color); outline.setStyle(Paint.Style.STROKE); outline.setStrokeWidth(3f);
        canvas.drawRoundRect(new RectF(8, 14, 152, 68), 7f, 7f, outline);
        canvas.drawRoundRect(new RectF(22, 3, 48, 15), 2f, 2f, fill);
        canvas.drawRoundRect(new RectF(112, 3, 138, 15), 2f, 2f, fill);
        if (percent > 0) canvas.drawRoundRect(new RectF(12, 18, 12 + 136f * percent / 100f, 64), 4f, 4f, fill);
        Paint sign = new Paint(Paint.ANTI_ALIAS_FLAG); sign.setColor(0xFFFFFFFF); sign.setShadowLayer(2f, 0, 1, Color.BLACK); sign.setStrokeWidth(3f); sign.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(26, 28, 44, 28, sign);
        canvas.drawLine(116, 28, 134, 28, sign);
        canvas.drawLine(125, 20, 125, 36, sign);
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG); text.setColor(Color.WHITE);
        text.setTextSize(23f); text.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
        text.setTextAlign(Paint.Align.CENTER); text.setShadowLayer(2f, 0, 1, Color.BLACK);
        float bodyCenterX = (8f + 152f) / 2f;
        float bodyCenterY = (14f + 68f) / 2f;
        Paint.FontMetrics fm = text.getFontMetrics();
        float textY = bodyCenterY - (fm.ascent + fm.descent) / 2f;
        canvas.drawText("%" + percent, bodyCenterX, textY, text);
        return bitmap;
    }

    private static Bitmap createRoadRangeBitmap(int rangeKm, boolean isCharging) {
        Bitmap bitmap = Bitmap.createBitmap(160, 74, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint asphaltCard = new Paint(Paint.ANTI_ALIAS_FLAG); asphaltCard.setColor(0xFF091B30);
        canvas.drawRoundRect(new RectF(5, 5, 155, 67), 10f, 10f, asphaltCard);
        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG); border.setColor(0x554B91DF); border.setStyle(Paint.Style.STROKE); border.setStrokeWidth(2f);
        canvas.drawRoundRect(new RectF(5, 5, 155, 67), 10f, 10f, border);

        Path road = new Path();
        road.moveTo(34, 67); road.lineTo(54, 5); road.lineTo(106, 5); road.lineTo(126, 67); road.close();
        Paint roadFill = new Paint(Paint.ANTI_ALIAS_FLAG); roadFill.setColor(0xFF153658);
        canvas.drawPath(road, roadFill);

        Paint shoulders = new Paint(Paint.ANTI_ALIAS_FLAG); shoulders.setColor(0x883E91FF); shoulders.setStyle(Paint.Style.STROKE); shoulders.setStrokeWidth(2.5f);
        canvas.drawLine(34, 67, 54, 5, shoulders);
        canvas.drawLine(126, 67, 106, 5, shoulders);

        Paint centerLines = new Paint(Paint.ANTI_ALIAS_FLAG); centerLines.setColor(0xFFFFCA67); centerLines.setStyle(Paint.Style.STROKE); centerLines.setStrokeWidth(2.5f); centerLines.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(80, 10, 80, 18, centerLines);
        canvas.drawLine(80, 26, 80, 36, centerLines);
        canvas.drawLine(80, 44, 80, 56, centerLines);

        RectF plate = new RectF(16, 17, 144, 55);
        Paint plateFill = new Paint(Paint.ANTI_ALIAS_FLAG); plateFill.setColor(0xF0000000);
        canvas.drawRoundRect(plate, 8f, 8f, plateFill);
        Paint plateStroke = new Paint(Paint.ANTI_ALIAS_FLAG); plateStroke.setColor(isCharging ? 0xFF49DCA6 : 0xFF3E91FF); plateStroke.setStyle(Paint.Style.STROKE); plateStroke.setStrokeWidth(1.5f);
        canvas.drawRoundRect(plate, 8f, 8f, plateStroke);

        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(20f);
        textPaint.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setShadowLayer(2f, 0, 1, Color.BLACK);
        Paint.FontMetrics pfm = textPaint.getFontMetrics();
        float pTextY = plate.centerY() - (pfm.ascent + pfm.descent) / 2f;
        String label = (isCharging ? "ϟ " : " ") + rangeKm + " km";
        canvas.drawText(label, plate.centerX(), pTextY, textPaint);
        return bitmap;
    }

    private static void setTirePressure(RemoteViews views, int viewId, double pressurePsi) {
        views.setTextViewText(viewId, (pressurePsi < 32.0 ? "! " : "") + String.format(Locale.US, "%.1f", pressurePsi));
        views.setTextColor(viewId, pressurePsi < 32.0 ? 0xFFFF7D88 : 0xFFFFFFFF);
    }

    private static Bitmap createMapPreviewBitmap(Context context, double lat, double lon, String timeStr) {
        Bitmap bitmap = Bitmap.createBitmap(280, 140, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        boolean hasSnapshot = false;
        Bitmap snap = WidgetMapSnapshotStore.load(context, new SecureTokenStorage(context).getVin(), lat, lon);
        if (snap != null) {
            Rect src = new Rect(0, 0, snap.getWidth(), snap.getHeight());
            Rect dst = new Rect(0, 0, 280, 140);
            Paint snapshotPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
            android.graphics.ColorMatrix grayMap = new android.graphics.ColorMatrix();
            grayMap.setSaturation(0f);
            snapshotPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(grayMap));
            canvas.drawBitmap(snap, src, dst, snapshotPaint);
            Paint scrim = new Paint(); scrim.setColor(0x33000000);
            canvas.drawRect(0, 0, 280, 140, scrim);
            hasSnapshot = true;
            snap.recycle();
        }
        if (!hasSnapshot) {
            drawRadarFallback(canvas, lat, lon);
        }
        drawMapHud(canvas, lat, lon, timeStr);
        return bitmap;
    }

    private static void drawRadarFallback(Canvas canvas, double lat, double lon) {
        canvas.drawColor(0xFF081A2D);
        Paint radar = new Paint(Paint.ANTI_ALIAS_FLAG);
        radar.setColor(0x554B91DF); radar.setStyle(Paint.Style.STROKE); radar.setStrokeWidth(1f);
        for (int r = 20; r <= 60; r += 20) canvas.drawCircle(140, 70, r, radar);
        canvas.drawLine(140, 8, 140, 132, radar);
        canvas.drawLine(8, 70, 272, 70, radar);
        Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setColor(Color.WHITE); label.setTextSize(10f); label.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(" Harita önizlemesi için uygulamayı açın", 140f, 132f, label);
    }

    private static void drawMapHud(Canvas canvas, double lat, double lon, String syncDateStr) {
        float cx = 140f, cy = 70f;
        Paint time = new Paint(Paint.ANTI_ALIAS_FLAG);
        time.setColor(Color.WHITE);
        time.setTextSize(8.5f);
        time.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
        time.setTextAlign(Paint.Align.CENTER);
        String label = syncDateStr;
        float textWidth = time.measureText(label);
        float right = 274f;
        float left = Math.max(6f, right - textWidth - 14f);
        Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        badge.setColor(0xE6000000);
        canvas.drawRoundRect(new RectF(left, 6f, right, 24f), 7f, 7f, badge);
        canvas.drawText(label, (left + right) / 2f, 18.5f, time);
        Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG); halo.setColor(0x223E91FF); canvas.drawCircle(cx, cy, 29f, halo);
        Paint pulse = new Paint(Paint.ANTI_ALIAS_FLAG); pulse.setStyle(Paint.Style.STROKE); pulse.setStrokeWidth(2f);
        pulse.setColor(0x663E91FF); canvas.drawCircle(cx, cy, 24f, pulse);
        pulse.setColor(0xAA3E91FF); canvas.drawCircle(cx, cy, 15f, pulse);
        Paint pin = new Paint(Paint.ANTI_ALIAS_FLAG); pin.setColor(0xFF3E91FF); pin.setShadowLayer(5f, 0, 1, 0xAA3E91FF);
        canvas.drawCircle(cx, cy, 7f, pin);
        Paint center = new Paint(Paint.ANTI_ALIAS_FLAG); center.setColor(Color.WHITE);
        canvas.drawRoundRect(new RectF(cx - 3.5f, cy - 5.5f, cx + 3.5f, cy + 5.5f), 2f, 2f, center);
    }
}
