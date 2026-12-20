package com.togg.companion.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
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
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.service.AbrpSyncEngine;
import com.togg.companion.service.AbrpSyncService;

import java.text.DateFormat;
import java.util.Date;

/** Compact dark-styled ABRP live sync card embedded in the Harita tab. */
final class DirectionsPage {
    private final Activity activity;
    private final SecureTokenStorage storage;
    private TextView state;
    private TextView last;
    private Switch enabled;
    private boolean updating;
    private final Handler handler = new Handler(Looper.getMainLooper());

    DirectionsPage(Activity activity, SecureTokenStorage storage) {
        this.activity = activity;
        this.storage = storage;
    }

    View create(Runnable sendRoute) {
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
        title.setText("ABRP Canlı Eşitleme");
        title.setTextColor(activity.getColor(R.color.text_primary));
        title.setTextSize(15f);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        enabled = new Switch(activity);
        header.addView(enabled);
        card.addView(header);

        state = new TextView(activity);
        state.setTextColor(activity.getColor(R.color.accent_togg));
        state.setTextSize(12.5f);
        state.setTypeface(null, Typeface.BOLD);
        state.setPadding(0, dp(4), 0, 0);
        card.addView(state);

        last = new TextView(activity);
        last.setTextColor(activity.getColor(R.color.text_muted));
        last.setTextSize(11.5f);
        last.setPadding(0, dp(2), 0, dp(12));
        card.addView(last);

        enabled.setOnCheckedChangeListener((view, checked) -> {
            if (updating) return;
            if (checked && !canStart()) {
                message("Önce Togg ID ile giriş yapın ve ABRP anahtarını girin.");
                render();
                if (storage.getAbrpToken().isEmpty()) {
                    showAbrpSettingsDialog();
                }
                return;
            }
            storage.setAbrpEnabled(checked);
            if (checked) {
                if (Build.VERSION.SDK_INT >= 33
                        && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 302);
                }
                if (!AbrpSyncService.start(activity)) {
                    message("Arka plan aktarımı başlatılamadı.");
                }
            } else {
                AbrpSyncService.stop(activity);
            }
            handler.postDelayed(this::render, 300);
        });

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button btnSend = outlineButton("Şimdi Gönder", R.color.accent_togg);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        b1.setMarginEnd(dp(4));
        row.addView(btnSend, b1);
        btnSend.setOnClickListener(v -> {
            if (!canStart()) {
                message("Önce araç ve ABRP bağlantısını tamamlayın.");
                return;
            }
            btnSend.setEnabled(false);
            AbrpSyncEngine.send(activity, () -> !activity.isDestroyed(), ok -> activity.runOnUiThread(() -> {
                if (activity.isDestroyed()) return;
                btnSend.setEnabled(true);
                render();
                message(ok ? "ABRP güncellendi." : "Gönderilemedi. Bağlantıyı kontrol edin.");
            }));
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

        render();
        return card;
    }

    private void showAbrpSettingsDialog() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(activity.getColor(R.color.card_bg));
        box.setPadding(dp(20), dp(16), dp(20), dp(10));

        TextView tokenLbl = new TextView(activity);
        tokenLbl.setText("ABRP Bağlantı Anahtarı");
        tokenLbl.setTextColor(activity.getColor(R.color.text_muted));
        tokenLbl.setTextSize(11.5f);
        box.addView(tokenLbl);

        EditText token = new EditText(activity);
        token.setSingleLine(true);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setHint("Generic Token");
        token.setHintTextColor(activity.getColor(R.color.text_muted));
        token.setText(storage.getAbrpToken());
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
                .setTitle("ABRP Ayarları")
                .setView(box)
                .setPositiveButton("Kaydet", null)
                .setNegativeButton(R.string.btn_cancel, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = token.getText().toString().trim();
            if (value.isEmpty()) {
                message("ABRP anahtarını girin.");
                return;
            }
            storage.setAbrpToken(value);
            storage.setAbrpCapacity(capacity.getCheckedRadioButtonId() == standard.getId() ? 52.4 : 88.5);
            com.togg.companion.widget.ToggAppWidgetProvider.updateAllWidgets(activity);
            render();
            message("ABRP ayarları kaydedildi.");
            dialog.dismiss();
        });
    }

    void close() {
        handler.removeCallbacksAndMessages(null);
    }

    private boolean canStart() {
        return !storage.getAbrpToken().isEmpty()
                && storage.hasValidToken()
                && !storage.isDemoMode()
                && !storage.isDemoVin();
    }

    void render() {
        if (state == null || last == null || enabled == null) return;
        boolean active = storage.isAbrpEnabled() && AbrpSyncService.isRunning();
        state.setText(active ? "Aktif" : "Kapalı");
        state.setTextColor(activity.getColor(active ? R.color.status_green : R.color.text_muted));
        long time = storage.getAbrpLastSync();
        last.setText(time > 0
                ? "Son gönderim: " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(time))
                : "Henüz veri gönderilmedi");
        updating = true;
        enabled.setChecked(storage.isAbrpEnabled());
        updating = false;
    }

    private Button outlineButton(String text, int colorRes) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setTextColor(activity.getColor(colorRes));
        b.setBackgroundResource(R.drawable.btn_outline);
        return b;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private void message(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }
}
