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

import java.io.IOException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One-shot background job that notifies the Cloudflare Worker about "Sürüş Aktif"
 * (1-minute pre-drive watch) toggled manually or by the selected paired Car Bluetooth device.
 */
public final class DriveWatchSyncJobService extends JobService {
    public static final int JOB_ID = 8206;
    public static final int RETRY_JOB_ID = 8207;
    private static final String EXTRA_ACTIVE = "active";
    private static final String EXTRA_SOURCE = "source";
    private static final String EXTRA_GEN = "gen";
    private static final String EXTRA_RETRY = "retry";
    private static final long INLINE_RETRY_DELAY_MS = 2_500L;
    private static final long BLUETOOTH_RETRY_LATENCY_MS = 15_000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger LATEST_GEN = new AtomicInteger(0);
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "togg-drive-watch-sync");
        thread.setDaemon(true);
        return thread;
    });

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
        int gen = LATEST_GEN.incrementAndGet();
        // Latest user/Bluetooth intent always wins over any stale pending request or retry.
        jobs.cancel(JOB_ID);
        jobs.cancel(RETRY_JOB_ID);
        PersistableBundle extras = new PersistableBundle();
        extras.putInt(EXTRA_ACTIVE, active ? 1 : 0);
        extras.putString(EXTRA_SOURCE, "bluetooth".equals(source) ? "bluetooth" : "manual");
        extras.putInt(EXTRA_GEN, gen);
        extras.putInt(EXTRA_RETRY, 0);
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
                // Android forbids combining setOverrideDeadline with setRequiredNetworkType.
                JobInfo job = new JobInfo.Builder(JOB_ID, component)
                        .setExtras(extras)
                        .setOverrideDeadline(0)
                        .build();
                accepted = jobs.schedule(job) == JobScheduler.RESULT_SUCCESS;
            } catch (RuntimeException ignored) {
            }
        }
        AppLog.event(app, "DRIVE_WATCH",
                (accepted ? "ENQUEUED " : "REJECTED ") + extras.getString(EXTRA_SOURCE) + " active=" + active);
        return accepted;
    }

    private static boolean scheduleBluetoothRetry(Context context, boolean active, int gen) {
        Context app = context.getApplicationContext();
        JobScheduler jobs = app.getSystemService(JobScheduler.class);
        if (jobs == null) return false;
        PersistableBundle extras = new PersistableBundle();
        extras.putInt(EXTRA_ACTIVE, active ? 1 : 0);
        extras.putString(EXTRA_SOURCE, "bluetooth");
        extras.putInt(EXTRA_GEN, gen);
        extras.putInt(EXTRA_RETRY, 1);
        ComponentName component = new ComponentName(app, DriveWatchSyncJobService.class);
        try {
            JobInfo retryJob = new JobInfo.Builder(RETRY_JOB_ID, component)
                    .setExtras(extras)
                    .setMinimumLatency(BLUETOOTH_RETRY_LATENCY_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build();
            return jobs.schedule(retryJob) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        PersistableBundle extras = params.getExtras();
        final boolean desiredActive = extras.getInt(EXTRA_ACTIVE, 0) == 1;
        final String source = "bluetooth".equals(extras.getString(EXTRA_SOURCE))
                ? "bluetooth" : "manual";
        final int gen = extras.getInt(EXTRA_GEN, 0);
        final int retryCount = extras.getInt(EXTRA_RETRY, 0);

        EXECUTOR.execute(() -> {
            if (gen > 0 && gen < LATEST_GEN.get()) {
                MAIN.post(() -> jobFinished(params, false));
                return;
            }
            SecureTokenStorage storage = new SecureTokenStorage(this);
            boolean scheduledRetry = false;
            try {
                if (!storage.hasTripBackendConfig()) {
                    storage.setDriveWatchState(0L, "");
                    AppLog.event(this, "DRIVE_WATCH", "BACKEND_UNCONFIGURED");
                    return;
                }
                TripBackendApiClient client = new TripBackendApiClient(storage);
                TripBackendApiClient.DriveWatchResponse res = null;
                IOException lastIo = null;
                for (int attempt = 0; attempt < 2; attempt++) {
                    if (gen > 0 && gen < LATEST_GEN.get()) {
                        return;
                    }
                    try {
                        res = client.setDriveWatchSync(desiredActive, source);
                        lastIo = null;
                        break;
                    } catch (IOException io) {
                        lastIo = io;
                        if (attempt == 0 && (gen == 0 || gen == LATEST_GEN.get())) {
                            try {
                                Thread.sleep(INLINE_RETRY_DELAY_MS);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                }
                if (lastIo != null) {
                    throw lastIo;
                }
                if (res != null) {
                    AppLog.event(this, "DRIVE_WATCH",
                            "SYNC_OK source=" + source + " active=" + res.active + " state=" + res.drivingState);
                }
            } catch (IOException err) {
                boolean isCurrent = (gen == 0 || gen == LATEST_GEN.get());
                if ("bluetooth".equals(source) && retryCount == 0 && isCurrent) {
                    scheduledRetry = scheduleBluetoothRetry(this, desiredActive, gen);
                }
                if (scheduledRetry) {
                    AppLog.event(this, "DRIVE_WATCH", "SYNC_RETRY_SCHEDULED " + err.getClass().getSimpleName());
                } else {
                    if (desiredActive && source.equals(storage.getDriveWatchSource()) && isCurrent) {
                        storage.setDriveWatchState(0L, "");
                    }
                    AppLog.event(this, "DRIVE_WATCH", "SYNC_FAILED " + err.getClass().getSimpleName());
                    if ("manual".equals(source) && isCurrent) {
                        MAIN.post(() -> Toast.makeText(
                                getApplicationContext(),
                                "Bulut sunucusuna ulaşılamadı. Sürüş Aktif güncellenemedi.",
                                Toast.LENGTH_SHORT
                        ).show());
                    }
                }
            } catch (Exception err) {
                boolean isCurrent = (gen == 0 || gen == LATEST_GEN.get());
                if (desiredActive && source.equals(storage.getDriveWatchSource()) && isCurrent) {
                    storage.setDriveWatchState(0L, "");
                }
                AppLog.event(this, "DRIVE_WATCH", "SYNC_FAILED " + err.getClass().getSimpleName());
                if ("manual".equals(source) && isCurrent) {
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
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
