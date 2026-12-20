package com.togg.companion.service;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.togg.companion.core.AppLog;
import com.togg.companion.data.OdometerExportStore;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.widget.ToggAppWidgetProvider;

/** Reschedules periodic odometer export, clears stale ABRP active flag, and refreshes widgets after boot. */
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
            OdometerExportStore exportStore = new OdometerExportStore(app);
            if (exportStore.enabled()) {
                OdometerExportJobService.schedule(app);
            }
            SecureTokenStorage storage = new SecureTokenStorage(app);
            if (storage.isAbrpEnabled() && !AbrpSyncService.isRunning()) {
                storage.setAbrpEnabled(false);
            }
            ToggAppWidgetProvider.updateAllWidgets(app);
            AppLog.event(app, "BOOT", "Handled " + action);
        } catch (Throwable error) {
            AppLog.event(app, "BOOT", "FAILED " + error.getClass().getSimpleName());
        }
    }
}
