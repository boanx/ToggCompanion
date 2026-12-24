package com.togg.companion.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.togg.companion.R;
import com.togg.companion.core.TripEfficiencyRecord;
import com.togg.companion.core.VehicleBleManager;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.remote.TripBackendApiClient;
import com.togg.companion.service.DriveWatchSyncJobService;
import com.togg.companion.widget.ToggAppWidgetProvider;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;

/**
 * Harita tab cards:
 * 1) "Sürüş Aktif" (1-min cloud pre-drive watch + explicit paired Car Bluetooth device selector)
 * 2) "Bulut ABRP Eşitleme" (cloud-only Iternio telemetry upload via Cloudflare Worker)
 */
final class DirectionsPage {
    private static final long MANUAL_OPTIMISTIC_TTL_MS = 30 * 60_000L;
    private static final long BT_OPTIMISTIC_TTL_MS = 45 * 60_000L;
    private static final int REQ_BT_CONNECT = 304;

    private final Activity activity;
    private final SecureTokenStorage storage;
    private final TripBackendApiClient backendClient;

    private TextView watchState;
    private TextView btSelected;
    private Switch watchEnabled;

    private TextView abrpState;
    private TextView abrpLast;
    private Switch abrpEnabled;
    private boolean updating;
    private boolean abrpBusy;

    DirectionsPage(Activity activity, SecureTokenStorage storage) {
        this.activity = activity;
        this.storage = storage;
        this.backendClient = new TripBackendApiClient(storage);
    }

    View create(Runnable sendRoute) {
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);

        container.addView(buildDriveWatchCard());
        container.addView(buildCloudAbrpCard());

        render();
        return container;
    }

    private View buildDriveWatchCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg_mint);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        card.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("Sürüş Aktif");
        title.setTextColor(activity.getColor(R.color.text_primary));
        title.setTextSize(15.5f);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        watchEnabled = new Switch(activity);
        header.addView(watchEnabled);
        card.addView(header);

        watchState = new TextView(activity);
        watchState.setTextColor(activity.getColor(R.color.accent_togg));
        watchState.setTextSize(12.5f);
        watchState.setTypeface(null, Typeface.BOLD);
        watchState.setPadding(0, dp(4), 0, 0);
        card.addView(watchState);

        btSelected = new TextView(activity);
        btSelected.setTextColor(activity.getColor(R.color.text_secondary));
        btSelected.setTextSize(12f);
        btSelected.setPadding(0, dp(6), 0, dp(10));
        card.addView(btSelected);

        watchEnabled.setOnCheckedChangeListener((view, checked) -> {
            if (updating) return;
            if (!storage.hasTripBackendConfig()) {
                message("Önce Bulut Yolculuk Kurulumunu tamamlayın.");
                openCloudSetup();
                render();
                return;
            }
            storage.setDriveWatchState(
                    checked ? System.currentTimeMillis() + MANUAL_OPTIMISTIC_TTL_MS : 0L,
                    checked ? "manual" : ""
            );
            ToggAppWidgetProvider.updateAllWidgets(activity);
            DriveWatchSyncJobService.notifyListenersOnMainThread();
            DriveWatchSyncJobService.enqueue(activity, checked, "manual");
            render();
        });

        Button btnPickBt = outlineButton("Araç Bluetooth Cihazı Seç", R.color.accent_togg);
        card.addView(btnPickBt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        btnPickBt.setOnClickListener(v -> showCarBluetoothPickerDialog());

        return card;
    }

    private View buildCloudAbrpCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(16);
        card.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("Bulut ABRP Eşitleme");
        title.setTextColor(activity.getColor(R.color.text_primary));
        title.setTextSize(15f);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        abrpEnabled = new Switch(activity);
        header.addView(abrpEnabled);
        card.addView(header);

        abrpState = new TextView(activity);
        abrpState.setTextColor(activity.getColor(R.color.accent_togg));
        abrpState.setTextSize(12.5f);
        abrpState.setTypeface(null, Typeface.BOLD);
        abrpState.setPadding(0, dp(4), 0, 0);
        card.addView(abrpState);

        abrpLast = new TextView(activity);
        abrpLast.setTextColor(activity.getColor(R.color.text_muted));
        abrpLast.setTextSize(11.5f);
        abrpLast.setPadding(0, dp(2), 0, dp(12));
        card.addView(abrpLast);

        abrpEnabled.setOnCheckedChangeListener((view, checked) -> {
            if (updating) return;
            if (!storage.hasTripBackendConfig()) {
                message("Önce Bulut Yolculuk Kurulumunu tamamlayın.");
                openCloudSetup();
                render();
                return;
            }
            String localToken = storage.getAbrpToken();
            if (checked && !storage.hasCloudAbrpToken() && localToken.isEmpty()) {
                render();
                showAbrpSettingsDialog();
                return;
            }
            if (abrpBusy) {
                render();
                return;
            }
            abrpBusy = true;
            String tokenToSend = !storage.hasCloudAbrpToken() ? localToken : "";
            backendClient.saveCloudAbrpConfig(checked, tokenToSend, storage.getAbrpCapacity(),
                    new TripBackendApiClient.AbrpActionCallback() {
                        @Override
                        public void onSuccess(TripEfficiencyRecord.AbrpCloudInfo abrp) {
                            activity.runOnUiThread(() -> {
                                abrpBusy = false;
                                if (activity.isDestroyed()) return;
                                render();
                                message(checked ? "Bulut ABRP açıldı." : "Bulut ABRP kapatıldı.");
                            });
                        }

                        @Override
                        public void onError(String err) {
                            activity.runOnUiThread(() -> {
                                abrpBusy = false;
                                if (activity.isDestroyed()) return;
                                render();
                                message(err);
                            });
                        }
                    });
        });

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button btnSend = outlineButton("Şimdi Gönder", R.color.accent_togg);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        b1.setMarginEnd(dp(4));
        row.addView(btnSend, b1);
        btnSend.setOnClickListener(v -> {
            if (!storage.hasTripBackendConfig()) {
                message("Önce Bulut Yolculuk Kurulumunu tamamlayın.");
                openCloudSetup();
                return;
            }
            if (!storage.hasCloudAbrpToken()) {
                showAbrpSettingsDialog();
                return;
            }
            btnSend.setEnabled(false);
            backendClient.sendCloudAbrpNow(new TripBackendApiClient.AbrpActionCallback() {
                @Override
                public void onSuccess(TripEfficiencyRecord.AbrpCloudInfo abrp) {
                    activity.runOnUiThread(() -> {
                        if (activity.isDestroyed()) return;
                        btnSend.setEnabled(true);
                        render();
                        message("ABRP buluttan güncellendi.");
                    });
                }

                @Override
                public void onError(String err) {
                    activity.runOnUiThread(() -> {
                        if (activity.isDestroyed()) return;
                        btnSend.setEnabled(true);
                        render();
                        message(err);
                    });
                }
            });
        });

        Button btnSettings = outlineButton("ABRP Ayarı", R.color.text_primary);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        b2.setMarginStart(dp(4));
        row.addView(btnSettings, b2);
        btnSettings.setOnClickListener(v -> showAbrpSettingsDialog());

        card.addView(row);

        Button btnOpen = outlineButton("ABRP Uygulamasını Aç", R.color.text_secondary);
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        oLp.topMargin = dp(8);
        card.addView(btnOpen, oLp);
        btnOpen.setOnClickListener(v -> {
            Intent app = activity.getPackageManager().getLaunchIntentForPackage("com.iternio.abrpapp");
            if (app == null) app = activity.getPackageManager().getLaunchIntentForPackage("com.iternio.abrp");
            try {
                activity.startActivity(app != null
                        ? app
                        : new Intent(Intent.ACTION_VIEW, Uri.parse("https://abetterrouteplanner.com/")));
            } catch (Exception error) {
                message("ABRP açılamadı.");
            }
        });

        return card;
    }

    private void showCarBluetoothPickerDialog() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (Build.VERSION.SDK_INT >= 31
                && activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT_CONNECT);
            message("Eşleşmiş cihazları listelemek için Bluetooth izni verin.");
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            message("Bu cihazda Bluetooth desteği bulunamadı.");
            return;
        }

        List<String> labels = new ArrayList<>();
        List<String> addresses = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<BluetoothDevice> deviceRefs = new ArrayList<>();

        labels.add("Kapalı (Otomatik tetikleme yok)");
        addresses.add("");
        names.add("");
        deviceRefs.add(null);

        String savedMac = storage.getCarBtWatchAddress();
        int checkedIndex = 0;

        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice device : bonded) {
                    String addr;
                    String name;
                    try {
                        addr = device.getAddress();
                        name = device.getName();
                    } catch (SecurityException ignored) {
                        continue;
                    }
                    if (addr == null || addr.trim().isEmpty()) continue;
                    String cleanAddr = addr.trim().toUpperCase(java.util.Locale.ROOT);
                    String cleanName = (name == null || name.trim().isEmpty()) ? cleanAddr : name.trim();
                    int idx = addresses.size();
                    labels.add(cleanName + " (" + cleanAddr + ")");
                    addresses.add(cleanAddr);
                    names.add(cleanName);
                    deviceRefs.add(device);
                    if (!savedMac.isEmpty() && savedMac.equalsIgnoreCase(cleanAddr)) {
                        checkedIndex = idx;
                    }
                }
            }
        } catch (SecurityException ignored) {
            message("Bluetooth izni gerekli.");
            return;
        }

        new AlertDialog.Builder(activity)
                .setTitle("Araç Bluetooth Cihazı")
                .setSingleChoiceItems(labels.toArray(new String[0]), checkedIndex, (dialog, which) -> {
                    String chosenAddr = addresses.get(which);
                    String chosenName = names.get(which);
                    storage.setCarBtWatchDevice(chosenAddr, chosenName);
                    BluetoothDevice chosenDev = deviceRefs.get(which);
                    if (chosenDev != null && storage.hasTripBackendConfig()
                            && VehicleBleManager.getInstance(activity).isDeviceConnected(chosenDev)) {
                        storage.setDriveWatchState(System.currentTimeMillis() + BT_OPTIMISTIC_TTL_MS, "bluetooth");
                        DriveWatchSyncJobService.enqueue(activity, true, "bluetooth");
                    } else if (chosenAddr.isEmpty() && "bluetooth".equals(storage.getDriveWatchSource())) {
                        storage.setDriveWatchState(0L, "");
                        DriveWatchSyncJobService.enqueue(activity, false, "bluetooth");
                    }
                    ToggAppWidgetProvider.updateAllWidgets(activity);
                    DriveWatchSyncJobService.notifyListenersOnMainThread();
                    render();
                    message(chosenAddr.isEmpty()
                            ? "Otomatik Bluetooth tetiklemesi kapatıldı."
                            : "Seçildi: " + chosenName);
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void showAbrpSettingsDialog() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(activity.getColor(R.color.card_bg));
        box.setPadding(dp(20), dp(16), dp(20), dp(10));

        TextView tokenLbl = new TextView(activity);
        tokenLbl.setText(storage.hasCloudAbrpToken()
                ? "ABRP Bağlantı Anahtarı (boş bırakırsanız mevcut korunur: " + storage.getCloudAbrpMaskedToken() + ")"
                : "ABRP Bağlantı Anahtarı");
        tokenLbl.setTextColor(activity.getColor(R.color.text_muted));
        tokenLbl.setTextSize(11.5f);
        box.addView(tokenLbl);

        EditText token = new EditText(activity);
        token.setSingleLine(true);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setHint("Generic Token");
        token.setHintTextColor(activity.getColor(R.color.text_muted));
        token.setText(storage.hasCloudAbrpToken() ? "" : storage.getAbrpToken());
        token.setTextColor(activity.getColor(R.color.text_primary));
        token.setBackgroundResource(R.drawable.tile_bg);
        token.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(4);
        tLp.bottomMargin = dp(12);
        box.addView(token, tLp);

        TextView capLbl = new TextView(activity);
        capLbl.setText("Batarya Kapasitesi");
        capLbl.setTextColor(activity.getColor(R.color.text_muted));
        capLbl.setTextSize(11.5f);
        box.addView(capLbl);

        RadioGroup capacity = new RadioGroup(activity);
        RadioButton longRange = new RadioButton(activity);
        longRange.setId(View.generateViewId());
        longRange.setText("88,5 kWh · Uzun Menzil");
        longRange.setTextColor(activity.getColor(R.color.text_primary));
        capacity.addView(longRange);

        RadioButton standard = new RadioButton(activity);
        standard.setId(View.generateViewId());
        standard.setText("52,4 kWh · Standart Menzil");
        standard.setTextColor(activity.getColor(R.color.text_primary));
        capacity.addView(standard);

        capacity.check(storage.getAbrpCapacity() < 70 ? standard.getId() : longRange.getId());
        box.addView(capacity);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Bulut ABRP Ayarları")
                .setView(box)
                .setPositiveButton("Kaydet", null)
                .setNegativeButton(R.string.btn_cancel, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!storage.hasTripBackendConfig()) {
                message("Önce Bulut Yolculuk Kurulumunu tamamlayın.");
                dialog.dismiss();
                openCloudSetup();
                return;
            }
            String value = token.getText().toString().trim();
            if (value.isEmpty() && !storage.hasCloudAbrpToken()) {
                message("ABRP anahtarını girin.");
                return;
            }
            double cap = capacity.getCheckedRadioButtonId() == standard.getId() ? 52.4 : 88.5;
            if (!value.isEmpty()) storage.setAbrpToken(value);
            storage.setAbrpCapacity(cap);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            backendClient.saveCloudAbrpConfig(true, value, cap,
                    new TripBackendApiClient.AbrpActionCallback() {
                        @Override
                        public void onSuccess(TripEfficiencyRecord.AbrpCloudInfo abrp) {
                            activity.runOnUiThread(() -> {
                                if (activity.isDestroyed()) return;
                                render();
                                message("ABRP bulut ayarları kaydedildi.");
                                dialog.dismiss();
                            });
                        }

                        @Override
                        public void onError(String err) {
                            activity.runOnUiThread(() -> {
                                if (activity.isDestroyed()) return;
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                                message(err);
                            });
                        }
                    });
        });
    }

    private void openCloudSetup() {
        activity.startActivity(new Intent(activity, TripHistoryActivity.class));
    }

    void close() {
    }

    void render() {
        if (watchState == null || watchEnabled == null || abrpState == null || abrpLast == null || abrpEnabled == null) {
            return;
        }
        updating = true;

        boolean watchActive = storage.isDriveWatchActiveNow();
        String watchSource = storage.getDriveWatchSource();
        watchEnabled.setChecked(watchActive);
        if (watchActive) {
            watchState.setText("bluetooth".equals(watchSource)
                    ? "Araç Bluetooth bağlı · 1 dk bulut izleme"
                    : "Aktif · 1 dk bulut akışı (odometre değişmeden sürüş sayılmaz)");
            watchState.setTextColor(activity.getColor(R.color.status_green));
        } else if (!storage.hasTripBackendConfig()) {
            watchState.setText("Bulut kurulumu gerekli");
            watchState.setTextColor(activity.getColor(R.color.status_amber));
        } else {
            watchState.setText("Park modu · 5 dk");
            watchState.setTextColor(activity.getColor(R.color.text_muted));
        }

        String btName = storage.getCarBtWatchName();
        String btAddr = storage.getCarBtWatchAddress();
        btSelected.setText("Otomatik Bluetooth: " + (btAddr.isEmpty() ? "Seçilmedi (Kapalı)" : btName));

        boolean cloudEnabled = storage.isCloudAbrpEnabled();
        abrpEnabled.setChecked(cloudEnabled);
        if (cloudEnabled) {
            abrpState.setText("Aktif · Bulut üzerinden 7/24");
            abrpState.setTextColor(activity.getColor(R.color.status_green));
        } else if (!storage.hasCloudAbrpToken()) {
            abrpState.setText("Bulut anahtarı tanımlı değil");
            abrpState.setTextColor(activity.getColor(R.color.text_muted));
        } else {
            abrpState.setText("Kapalı");
            abrpState.setTextColor(activity.getColor(R.color.text_muted));
        }

        long lastSent = storage.getCloudAbrpLastSentMs();
        String err = storage.getCloudAbrpLastError();
        if (lastSent > 0) {
            String time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(new Date(lastSent));
            abrpLast.setText("Son gönderim: " + time + (err.isEmpty() ? "" : " · Hata: " + err));
        } else if (!err.isEmpty()) {
            abrpLast.setText("Son durum: " + err);
        } else {
            abrpLast.setText("Henüz gönderim yok");
        }

        updating = false;
    }

    private Button outlineButton(String text, int color) {
        Button button = new Button(activity);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(12.5f);
        button.setTextColor(activity.getColor(color));
        button.setBackgroundResource(R.drawable.btn_outline);
        return button;
    }

    private void message(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
