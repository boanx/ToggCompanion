package com.togg.companion.service;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.widget.Toast;

import com.togg.companion.core.AppLog;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.remote.TripBackendApiClient;
import com.togg.companion.widget.ToggAppWidgetProvider;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One-shot background job that notifies the Cloudflare Worker about "Sürüş Aktif"
 * (1-minute pre-drive watch) toggled manually or by the selected paired Car Bluetooth device.
 */
public final class DriveWatchSyncJobService extends JobService {
    public static final int JOB_ID = 8206;
    private static final String EXTRA_ACTIVE = "active";
    private static final String EXTRA_SOURCE = "source";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    public static void addListener(Runnable listener) {
        if (listener != null) LISTENERS.addIfAbsent(listener);
    }

    public static void removeListener(Runnable listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    public static void notifyListenersOnMainThread() {
        MAIN.post(() -> {
            for (Runnable listener : LISTENERS) {
                try {
                    listener.run();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public static boolean enqueue(Context context, boolean active, String source) {
        Context app = context.getApplicationContext();
        JobScheduler jobs = app.getSystemService(JobScheduler.class);
        if (jobs == null) return false;
        // Latest user/Bluetooth intent always wins over any stale pending request.
        jobs.cancel(JOB_ID);
        PersistableBundle extras = new PersistableBundle();
        extras.putInt(EXTRA_ACTIVE, active ? 1 : 0);
        extras.putString(EXTRA_SOURCE, "bluetooth".equals(source) ? "bluetooth" : "manual");
        ComponentName component = new ComponentName(app, DriveWatchSyncJobService.class);

        boolean accepted = false;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                JobInfo job = new JobInfo.Builder(JOB_ID, component)
                        .setExtras(extras)
                        .setExpedited(true)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .build();
                accepted = jobs.schedule(job) == JobScheduler.RESULT_SUCCESS;
            } catch (RuntimeException ignored) {
            }
        }
        if (!accepted) {
            try {
                JobInfo job = new JobInfo.Builder(JOB_ID, component)
                        .setExtras(extras)
                        .setOverrideDeadline(0)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .build();
                accepted = jobs.schedule(job) == JobScheduler.RESULT_SUCCESS;
            } catch (RuntimeException ignored) {
            }
        }
        AppLog.event(app, "DRIVE_WATCH",
                (accepted ? "ENQUEUED " : "REJECTED ") + extras.getString(EXTRA_SOURCE) + " active=" + active);
        return accepted;
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        final boolean desiredActive = params.getExtras().getInt(EXTRA_ACTIVE, 0) == 1;
        final String source = "bluetooth".equals(params.getExtras().getString(EXTRA_SOURCE))
                ? "bluetooth" : "manual";

        new Thread(() -> {
            SecureTokenStorage storage = new SecureTokenStorage(this);
            try {
                if (!storage.hasTripBackendConfig()) {
                    storage.setDriveWatchState(0L, "");
                    AppLog.event(this, "DRIVE_WATCH", "BACKEND_UNCONFIGURED");
                    return;
                }
                TripBackendApiClient client = new TripBackendApiClient(storage);
                TripBackendApiClient.DriveWatchResponse res = client.setDriveWatchSync(desiredActive, source);
                AppLog.event(this, "DRIVE_WATCH",
                        "SYNC_OK source=" + source + " active=" + res.active + " state=" + res.drivingState);
            } catch (Exception err) {
                if (desiredActive && source.equals(storage.getDriveWatchSource())) {
                    storage.setDriveWatchState(0L, "");
                }
                AppLog.event(this, "DRIVE_WATCH", "SYNC_FAILED " + err.getClass().getSimpleName());
                if ("manual".equals(source)) {
                    MAIN.post(() -> Toast.makeText(
                            getApplicationContext(),
                            "Bulut sunucusuna ulaşılamadı. Sürüş Aktif güncellenemedi.",
                            Toast.LENGTH_SHORT
                    ).show());
                }
            } finally {
                MAIN.post(() -> {
                    ToggAppWidgetProvider.updateAllWidgets(getApplicationContext());
                    notifyListenersOnMainThread();
                    jobFinished(params, false);
                });
            }
        }, "togg-drive-watch-sync").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
