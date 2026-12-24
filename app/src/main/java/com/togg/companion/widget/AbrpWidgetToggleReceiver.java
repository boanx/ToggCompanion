package com.togg.companion.widget;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import com.togg.companion.core.AppLog;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.service.DriveWatchSyncJobService;
import com.togg.companion.ui.TripHistoryActivity;

/** Private target reached through the widget PendingIntent; toggles cloud "Sürüş Aktif" (1-min watch). */
public final class AbrpWidgetToggleReceiver extends BroadcastReceiver {
    private static final long MANUAL_OPTIMISTIC_TTL_MS = 30 * 60_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        SecureTokenStorage storage = new SecureTokenStorage(context);
        if (!storage.hasTripBackendConfig()) {
            storage.setDriveWatchState(0L, "");
            Toast.makeText(context, "Önce Bulut Yolculuk Kurulumunu tamamlayın.", Toast.LENGTH_LONG).show();
            try {
                context.startActivity(new Intent(context, TripHistoryActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            } catch (Exception ignored) {
            }
            ToggAppWidgetProvider.updateAllWidgets(context);
            return;
        }
        boolean nextActive = !storage.isDriveWatchActiveNow();
        storage.setDriveWatchState(
                nextActive ? System.currentTimeMillis() + MANUAL_OPTIMISTIC_TTL_MS : 0L,
                nextActive ? "manual" : ""
        );
        AppLog.event(context, "DRIVE_WATCH", nextActive ? "WIDGET_ENABLE" : "WIDGET_DISABLE");
        ToggAppWidgetProvider.updateAllWidgets(context);
        DriveWatchSyncJobService.notifyListenersOnMainThread();
        DriveWatchSyncJobService.enqueue(context, nextActive, "manual");
    }
}
