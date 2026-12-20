package com.togg.companion.widget;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import com.togg.companion.core.AppLog;
import com.togg.companion.core.VehicleTelemetry;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.TelemetryDatabaseHelper;
import com.togg.companion.data.remote.TvaApiClient;
import java.util.concurrent.atomic.AtomicBoolean;

/** One user-requested live telemetry fetch, independent of Activity and broadcast lifetime. */
public final class WidgetRefreshJobService extends JobService {
    private static final int JOB_ID = 8203;
    private static volatile boolean running;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AtomicBoolean active;

    public static boolean request(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return false;
        // Repeated taps share the pending/running request instead of cancelling its callback.
        if (running || jobs.getPendingJob(JOB_ID) != null) return true;
        ComponentName component = new ComponentName(context, WidgetRefreshJobService.class);
        boolean accepted = false;
        if (Build.VERSION.SDK_INT >= 31) {
            try { accepted = jobs.schedule(new JobInfo.Builder(JOB_ID, component).setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS; }
            catch (RuntimeException ignored) { }
        }
        if (!accepted) {
            try { accepted = jobs.schedule(new JobInfo.Builder(JOB_ID, component).setOverrideDeadline(0).build()) == JobScheduler.RESULT_SUCCESS; }
            catch (RuntimeException ignored) { }
        }
        running = accepted;
        AppLog.event(context, "WIDGET", accepted ? "REFRESH_REQUESTED" : "REFRESH_REJECTED");
        ToggAppWidgetProvider.updateAllWidgets(context);
        return accepted;
    }
    public static boolean isRefreshing(Context context) { return running; }
    @Override public boolean onStartJob(JobParameters params) {
        AtomicBoolean session = new AtomicBoolean(true);
        active = session; running = true;
        // Encrypted storage/network initialization runs away from JobService's main-thread callbacks.
        new Thread(() -> {
            try {
                SecureTokenStorage storage = new SecureTokenStorage(this);
                String vin = storage.getVin();
                if (!storage.hasValidToken() || storage.isDemoMode() || storage.isDemoVin()) {
                    finish(params, session, "SESSION_UNAVAILABLE", false); return;
                }
                ToggAppWidgetProvider.updateAllWidgets(this);
                AppLog.event(this, "WIDGET", "FRESH_FETCH_START");
                new TvaApiClient(storage).fetchTelemetry(new TvaApiClient.TelemetryCallback() {
                    @Override public void onSuccess(VehicleTelemetry telemetry, boolean live) {
                        if (!session.get()) return;
                        try {
                            if (!live || telemetry == null || !vin.equalsIgnoreCase(telemetry.vin)
                                    || !vin.equalsIgnoreCase(storage.getVin()) || !storage.hasValidToken() || storage.isDemoMode()) {
                                finish(params, session, "IGNORED_NONLIVE_OR_CHANGED_CONTEXT", false); return;
                            }
                            VehicleTelemetry merged = telemetry;
                            VehicleTelemetry previous = storage.getActiveTelemetry();
                            if (previous != null && vin.equalsIgnoreCase(previous.vin)
                                    && !Double.isFinite(merged.targetHvacCelsius)) {
                                double target = Double.isFinite(previous.targetHvacCelsius)
                                        ? previous.targetHvacCelsius : storage.getClimateTargetTemp();
                                merged = merged.withClimate(target, previous.isClimateActive, previous.isDefrostActive);
                            }
                            boolean validCoords = Double.isFinite(merged.latitude) && Double.isFinite(merged.longitude)
                                    && merged.latitude >= -90.0 && merged.latitude <= 90.0
                                    && merged.longitude >= -180.0 && merged.longitude <= 180.0
                                    && !(merged.latitude == 0.0 && merged.longitude == 0.0);
                            if (validCoords) {
                                double savedLat = storage.getLastLat();
                                double savedLon = storage.getLastLon();
                                String savedAddr = storage.getLastAddress();
                                boolean nearSaved = storage.hasSavedLocation()
                                        && Math.abs(merged.latitude - savedLat) < 0.0002
                                        && Math.abs(merged.longitude - savedLon) < 0.0002;
                                boolean addrMissing = merged.parkAddress == null || merged.parkAddress.trim().isEmpty()
                                        || merged.parkAddress.toLowerCase(java.util.Locale.ROOT).contains("belirleniyor");
                                boolean savedMissing = savedAddr == null || savedAddr.trim().isEmpty()
                                        || savedAddr.toLowerCase(java.util.Locale.ROOT).contains("belirleniyor");
                                if (nearSaved && addrMissing && !savedMissing) {
                                    merged = merged.withLocation(merged.latitude, merged.longitude, savedAddr);
                                } else if (!nearSaved || (addrMissing && savedMissing)) {
                                    String geocoded = reverseGeocode(merged.latitude, merged.longitude);
                                    if (geocoded != null && !geocoded.isEmpty()) {
                                        merged = merged.withLocation(merged.latitude, merged.longitude, geocoded);
                                    }
                                    storage.saveLastLocation(merged.latitude, merged.longitude, merged.parkAddress);
                                }
                            }
                            storage.saveActiveTelemetry(merged);
                            try (TelemetryDatabaseHelper db = new TelemetryDatabaseHelper(WidgetRefreshJobService.this)) { db.insert(merged); }
                            if (merged.timestampMillis > 0) storage.setLastSync(merged.timestampMillis);
                            storage.setLastRefresh(System.currentTimeMillis());
                            com.togg.companion.wearable.WearSyncManager.syncTelemetry(WidgetRefreshJobService.this, merged);
                            finish(params, session, "FRESH_FETCH_OK ageMs=" + (merged.timestampMillis > 0
                                    ? Math.max(0, System.currentTimeMillis() - merged.timestampMillis) : -1), true);
                        } catch (Exception error) { finish(params, session, "SAVE_FAILED " + error.getClass().getSimpleName(), false); }
                    }
                    @Override public void onError(String message, VehicleTelemetry fallback) {
                        // Never write fallback/demo or advance timestamps when the live request fails.
                        finish(params, session, "FRESH_FETCH_FAILED " + message, false);
                    }
                });
            } catch (Exception error) { finish(params, session, "REFRESH_FAILED " + error.getClass().getSimpleName(), false); }
        }, "WidgetTelemetryFetch").start();
        return true;
    }
    private void finish(JobParameters params, AtomicBoolean session, String event, boolean success) {
        main.post(() -> {
            if (!session.compareAndSet(true, false)) return;
            running = false;
            AppLog.event(this, "WIDGET", event);
            jobFinished(params, false);
            ToggAppWidgetProvider.updateAllWidgets(this);
            if (!success) android.widget.Toast.makeText(this, "Araç verisi alınamadı. Önceki veri korunuyor.", android.widget.Toast.LENGTH_SHORT).show();
        });
    }
    private String reverseGeocode(double lat, double lon) {
        try {
            android.location.Geocoder geocoder = new android.location.Geocoder(this, new java.util.Locale("tr", "TR"));
            java.util.List<android.location.Address> addresses = geocoder.getFromLocation(lat, lon, 1);
            if (addresses != null && !addresses.isEmpty()) {
                android.location.Address a = addresses.get(0);
                StringBuilder sb = new StringBuilder();
                if (a.getSubLocality() != null) sb.append(a.getSubLocality()).append(", ");
                else if (a.getThoroughfare() != null) sb.append(a.getThoroughfare()).append(", ");
                if (a.getSubAdminArea() != null) sb.append(a.getSubAdminArea()).append(" / ");
                else if (a.getLocality() != null) sb.append(a.getLocality()).append(" / ");
                if (a.getAdminArea() != null) sb.append(a.getAdminArea());
                String res = sb.toString().trim();
                if (res.endsWith(",") || res.endsWith("/")) res = res.substring(0, res.length() - 1).trim();
                if (!res.isEmpty()) return res;
            }
        } catch (Exception ignored) { }
        return null;
    }
    @Override public boolean onStopJob(JobParameters params) {
        if (active != null) active.set(false);
        running = false;
        AppLog.event(this, "WIDGET", "REFRESH_STOPPED");
        main.post(() -> ToggAppWidgetProvider.updateAllWidgets(this));
        return false;
    }
}
