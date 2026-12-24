package com.togg.companion.service;

import android.Manifest;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import com.togg.companion.core.AppLog;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.widget.ToggAppWidgetProvider;

/**
 * Triggers 1-minute cloud pre-drive watch strictly when the user's explicitly selected
 * paired Car Bluetooth device connects or disconnects. Never matches unselected devices.
 */
public final class CarBluetoothConnectionReceiver extends BroadcastReceiver {
    private static final long BT_OPTIMISTIC_TTL_MS = 45 * 60_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        boolean isConnected = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action);
        boolean isDisconnected = BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action);
        if (!isConnected && !isDisconnected) return;

        Context app = context.getApplicationContext();
        SecureTokenStorage storage = new SecureTokenStorage(app);
        String selectedMac = storage.getCarBtWatchAddress();
        if (selectedMac.isEmpty() || !storage.hasTripBackendConfig()) return;

        if (Build.VERSION.SDK_INT >= 31
                && app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        BluetoothDevice device = getDeviceExtra(intent);
        if (device == null) return;

        String address;
        try {
            address = device.getAddress();
        } catch (SecurityException ignored) {
            return;
        }
        if (address == null || !selectedMac.equalsIgnoreCase(address.trim())) {
            return;
        }

        long nowMs = System.currentTimeMillis();
        if (isConnected) {
            boolean keepManual = "manual".equals(storage.getDriveWatchSource())
                    && storage.getDriveWatchUntilMs() > nowMs;
            if (!keepManual) {
                storage.setDriveWatchState(nowMs + BT_OPTIMISTIC_TTL_MS, "bluetooth");
            }
            AppLog.event(app, "DRIVE_WATCH", "BT_CONNECTED");
            ToggAppWidgetProvider.updateAllWidgets(app);
            DriveWatchSyncJobService.notifyListenersOnMainThread();
            DriveWatchSyncJobService.enqueue(app, true, "bluetooth");
        } else {
            if ("bluetooth".equals(storage.getDriveWatchSource())) {
                storage.setDriveWatchState(0L, "");
            }
            AppLog.event(app, "DRIVE_WATCH", "BT_DISCONNECTED");
            ToggAppWidgetProvider.updateAllWidgets(app);
            DriveWatchSyncJobService.notifyListenersOnMainThread();
            DriveWatchSyncJobService.enqueue(app, false, "bluetooth");
        }
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice getDeviceExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }
}
