package com.togg.companion.service;

import android.Manifest;
import android.app.job.JobScheduler;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import com.togg.companion.core.AppLog;
import com.togg.companion.core.VehicleBleManager;
import com.togg.companion.data.OdometerExportStore;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.widget.ToggAppWidgetProvider;

/** Reschedules odometer export, cleans retired ABRP jobs, checks selected Car BT watch, and refreshes widgets. */
public final class BootCompletedReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        Context app = context.getApplicationContext();
        try {
            JobScheduler jobs = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (jobs != null) {
                jobs.cancel(8201);
                jobs.cancel(8202);
            }
            OdometerExportStore exportStore = new OdometerExportStore(app);
            if (exportStore.enabled()) {
                OdometerExportJobService.schedule(app);
            }
            SecureTokenStorage storage = new SecureTokenStorage(app);
            storage.setAbrpEnabled(false);
            if (!storage.isDriveWatchActiveNow()) {
                storage.setDriveWatchState(0L, "");
            }
            String selectedMac = storage.getCarBtWatchAddress();
            if (!selectedMac.isEmpty() && storage.hasTripBackendConfig()
                    && (Build.VERSION.SDK_INT < 31
                    || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)) {
                VehicleBleManager ble = VehicleBleManager.getInstance(app);
                for (BluetoothDevice device : ble.getAllPairedDevices()) {
                    try {
                        String addr = device.getAddress();
                        if (addr != null && selectedMac.equalsIgnoreCase(addr.trim())
                                && ble.isDeviceConnected(device)) {
                            storage.setDriveWatchState(System.currentTimeMillis() + 45 * 60_000L, "bluetooth");
                            DriveWatchSyncJobService.enqueue(app, true, "bluetooth");
                            break;
                        }
                    } catch (SecurityException ignored) {
                    }
                }
            }
            ToggAppWidgetProvider.updateAllWidgets(app);
            AppLog.event(app, "BOOT", "Handled " + action);
        } catch (Throwable error) {
            AppLog.event(app, "BOOT", "FAILED " + error.getClass().getSimpleName());
        }
    }
}
