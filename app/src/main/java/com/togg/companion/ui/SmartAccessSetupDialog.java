package com.togg.companion.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.togg.companion.R;
import com.togg.companion.core.AppLog;
import com.togg.companion.core.SmartAccessCertificate;
import com.togg.companion.core.VehicleBleManager;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.SmartAccessAccountStorage;
import com.togg.companion.data.remote.SmartAccessInvitationClient;

import java.util.Locale;

/** Streamlined dark-glass Smart Access key setup with Shared vs Master mode switch. */
final class SmartAccessSetupDialog {
    private SmartAccessSetupDialog() { }

    static AlertDialog show(Activity activity, SecureTokenStorage storage, VehicleBleManager manager,
                            Runnable onStatusChanged) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(activity.getColor(R.color.card_bg));
        content.setPadding(dp(activity, 20), dp(activity, 16), dp(activity, 20), dp(activity, 12));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);

        // 2-pill mode selector
        LinearLayout modeRow = new LinearLayout(activity);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setBackgroundResource(R.drawable.tile_bg);
        modeRow.setPadding(dp(activity, 4), dp(activity, 4), dp(activity, 4), dp(activity, 4));
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrLp.bottomMargin = dp(activity, 12);
        content.addView(modeRow, mrLp);

        TextView tabShared = modePill(activity, "Paylaşılan (Önerilen)");
        TextView tabMaster = modePill(activity, "Ana Anahtar");
        modeRow.addView(tabShared, new LinearLayout.LayoutParams(0, dp(activity, 36), 1f));
        modeRow.addView(tabMaster, new LinearLayout.LayoutParams(0, dp(activity, 36), 1f));

        TextView hint = new TextView(activity);
        hint.setTextColor(activity.getColor(R.color.text_secondary));
        hint.setTextSize(12.5f);
        hint.setPadding(0, 0, 0, dp(activity, 10));
        content.addView(hint);

        TextView vinLabel = new TextView(activity);
        vinLabel.setText("Şasi Numarası (VIN)");
        vinLabel.setTextColor(activity.getColor(R.color.text_muted));
        vinLabel.setTextSize(11.5f);
        content.addView(vinLabel);

        EditText vinInput = new EditText(activity);
        vinInput.setSingleLine(true);
        vinInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        vinInput.setText(storage.isDemoVin() ? "" : storage.getVin());
        vinInput.setHint("17 haneli VIN");
        vinInput.setHintTextColor(activity.getColor(R.color.text_muted));
        vinInput.setTextColor(activity.getColor(R.color.text_primary));
        vinInput.setBackgroundResource(R.drawable.tile_bg);
        vinInput.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        LinearLayout.LayoutParams viLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        viLp.topMargin = dp(activity, 4);
        viLp.bottomMargin = dp(activity, 12);
        content.addView(vinInput, viLp);

        // Hidden internal truId holder synced automatically from manager
        EditText identityInput = new EditText(activity);
        String configured = manager.getConfiguredTruId();
        identityInput.setText(configured == null || configured.trim().isEmpty()
                ? manager.getSuggestedTruId() : configured);

        TextView status = new TextView(activity);
        status.setBackgroundResource(R.drawable.tile_bg);
        status.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        status.setTextColor(activity.getColor(R.color.accent_togg));
        status.setTextSize(12.5f);
        status.setText(AppLog.userMessage(activity, "BLE", manager.getAccessStatusText(),
                "Anahtar kurulumu bekleniyor."));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = dp(activity, 12);
        content.addView(status, stLp);

        SmartAccessAccountStorage guestStorage = new SmartAccessAccountStorage(activity);

        // Shared mode container
        LinearLayout sharedPane = new LinearLayout(activity);
        sharedPane.setOrientation(LinearLayout.VERTICAL);
        Button guestLogin = primaryButton(activity, guestStorage.hasAccount()
                ? "Paylaşılan Hesabı Yenile" : "Paylaşılan Hesapla Giriş");
        guestLogin.setEnabled(guestStorage.isAvailable());
        addBtn(sharedPane, guestLogin, activity);

        Button invitationPreview = outlineButton(activity, "Davet Bağlantısını İncele", R.color.accent_togg);
        invitationPreview.setEnabled(guestStorage.isAvailable());
        addBtn(sharedPane, invitationPreview, activity);

        Button acceptInvitation = outlineButton(activity, "Daveti Kabul Et", R.color.status_green);
        acceptInvitation.setEnabled(false);
        acceptInvitation.setVisibility(View.GONE);
        addBtn(sharedPane, acceptInvitation, activity);

        Button guestCertificate = outlineButton(activity, "Paylaşılan Anahtarı Etkinleştir", R.color.text_primary);
        guestCertificate.setEnabled(guestStorage.isAvailable());
        addBtn(sharedPane, guestCertificate, activity);
        content.addView(sharedPane);

        // Master mode container
        LinearLayout masterPane = new LinearLayout(activity);
        masterPane.setOrientation(LinearLayout.VERTICAL);
        Button fetch = primaryButton(activity, "Dijital Anahtarı Etkinleştir");
        addBtn(masterPane, fetch, activity);
        Button authenticate = outlineButton(activity, "Kayıtlı Anahtarla Oturum Aç", R.color.accent_togg);
        addBtn(masterPane, authenticate, activity);
        Button create = outlineButton(activity, "Yeni Anahtar Oluştur", R.color.status_amber);
        addBtn(masterPane, create, activity);
        Button login = outlineButton(activity, "Togg ID Girişi", R.color.text_secondary);
        addBtn(masterPane, login, activity);
        content.addView(masterPane);

        boolean[] isSharedMode = {true};
        String[] selectedInvitation = {null};

        Runnable updateModeUi = () -> {
            boolean shared = isSharedMode[0];
            tabShared.setBackgroundResource(shared ? R.drawable.tab_selected_bg : android.R.color.transparent);
            tabShared.setTextColor(activity.getColor(shared ? R.color.accent_togg : R.color.text_muted));
            tabShared.setTypeface(null, shared ? Typeface.BOLD : Typeface.NORMAL);
            tabMaster.setBackgroundResource(!shared ? R.drawable.tab_selected_bg : android.R.color.transparent);
            tabMaster.setTextColor(activity.getColor(!shared ? R.color.accent_togg : R.color.text_muted));
            tabMaster.setTypeface(null, !shared ? Typeface.BOLD : Typeface.NORMAL);
            sharedPane.setVisibility(shared ? View.VISIBLE : View.GONE);
            masterPane.setVisibility(shared ? View.GONE : View.VISIBLE);
            hint.setText(shared
                    ? "Mevcut Trumore anahtarınızı etkilemeden ayrı hesapla davet kullanır."
                    : "Yeni ana anahtar oluşturmak Trumore'daki mevcut anahtarı sıfırlayabilir.");
        };
        tabShared.setOnClickListener(v -> { isSharedMode[0] = true; updateModeUi.run(); });
        tabMaster.setOnClickListener(v -> { isSharedMode[0] = false; updateModeUi.run(); });
        updateModeUi.run();

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Dijital Anahtar Kurulumu")
                .setView(scroll)
                .setNegativeButton("Kapat", null)
                .create();

        VehicleBleManager.OnAccessStateChangeListener listener = state -> activity.runOnUiThread(() -> {
            if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
            status.setText(AppLog.userMessage(activity, "BLE", manager.getAccessStatusText(),
                    "Anahtar kurulumu bekleniyor."));
            onStatusChanged.run();
        });

        VehicleBleManager.AccessCallback callback = (success, message) -> activity.runOnUiThread(() -> {
            if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
            fetch.setEnabled(true);
            authenticate.setEnabled(true);
            create.setEnabled(true);
            status.setText(AppLog.userMessage(activity, "BLE", message,
                    success ? "Dijital anahtar hazır." : "Anahtar yetkilendirilemedi."));
            onStatusChanged.run();
        });

        Runnable markPending = () -> {
            fetch.setEnabled(false);
            authenticate.setEnabled(false);
            create.setEnabled(false);
            status.setText("İşlem sürüyor...");
        };

        fetch.setOnClickListener(view -> {
            syncIdentityInput(manager, identityInput);
            if (!saveInputs(activity, storage, manager, vinInput, identityInput, status)) return;
            markPending.run();
            manager.prepareSmartAccess(identityInput.getText().toString().trim(), true, callback);
        });
        authenticate.setOnClickListener(view -> {
            syncIdentityInput(manager, identityInput);
            String configuredIdentity = manager.getConfiguredTruId();
            if (configuredIdentity == null || !identityInput.getText().toString().trim().equals(configuredIdentity)) {
                String msg = "Önce dijital anahtarı etkinleştirin.";
                status.setText(msg);
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
                return;
            }
            if (!saveInputs(activity, storage, manager, vinInput, identityInput, status)) return;
            markPending.run();
            manager.authenticateSmartAccess(callback);
        });
        create.setOnClickListener(view -> {
            syncIdentityInput(manager, identityInput);
            if (!saveInputs(activity, storage, manager, vinInput, identityInput, status)) return;
            markPending.run();
            manager.createSmartAccessCertificate(identityInput.getText().toString().trim(), callback);
        });
        login.setOnClickListener(view -> {
            dialog.dismiss();
            activity.startActivityForResult(new Intent(activity, ToggLoginActivity.class), 101);
        });
        guestLogin.setOnClickListener(view -> {
            dialog.dismiss();
            activity.startActivity(new Intent(activity, ToggLoginActivity.class)
                    .putExtra(ToggLoginActivity.EXTRA_SMART_ACCESS_ACCOUNT, true));
        });
        invitationPreview.setOnClickListener(view -> {
            EditText linkInput = new EditText(activity);
            linkInput.setHint("Trumore davet bağlantısı");
            linkInput.setTextColor(activity.getColor(R.color.text_primary));
            linkInput.setHintTextColor(activity.getColor(R.color.text_muted));
            linkInput.setBackgroundResource(R.drawable.tile_bg);
            linkInput.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
            linkInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            new AlertDialog.Builder(activity)
                    .setTitle("Davet Bağlantısı")
                    .setView(linkInput)
                    .setNegativeButton("İptal", null)
                    .setPositiveButton("İncele", (prompt, which) -> {
                        String selectedLink = linkInput.getText().toString();
                        selectedInvitation[0] = null;
                        acceptInvitation.setEnabled(false);
                        acceptInvitation.setVisibility(View.GONE);
                        invitationPreview.setEnabled(false);
                        status.setText("Davet inceleniyor...");
                        new SmartAccessInvitationClient(activity).preview(selectedLink,
                                new SmartAccessInvitationClient.Callback() {
                                    private void showMsg(String message) {
                                        activity.runOnUiThread(() -> {
                                            if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                                            invitationPreview.setEnabled(true);
                                            status.setText(AppLog.userMessage(activity, "KEY", message,
                                                    "Davet okunamadı."));
                                        });
                                    }

                                    @Override
                                    public void onPreview(String message) {
                                        activity.runOnUiThread(() -> {
                                            if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                                            selectedInvitation[0] = selectedLink;
                                            acceptInvitation.setEnabled(true);
                                            acceptInvitation.setVisibility(View.VISIBLE);
                                        });
                                        showMsg(message);
                                    }

                                    @Override
                                    public void onError(String message) {
                                        showMsg(message);
                                    }
                                });
                    }).show();
        });

        SmartAccessInvitationClient.AccessCallback guestCallback = new SmartAccessInvitationClient.AccessCallback() {
            private void showMsg(String message) {
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                    invitationPreview.setEnabled(true);
                    guestCertificate.setEnabled(true);
                    guestLogin.setEnabled(true);
                    status.setText(AppLog.userMessage(activity, "KEY", message,
                            "İşlem tamamlanamadı."));
                });
            }

            @Override
            public void onAccepted(String message) {
                AppLog.event(activity, "KEY", message);
                showMsg("Davet kabul edildi. Araç sahibi onayından sonra anahtarı etkinleştirin.");
            }

            @Override
            public void onError(String message) {
                showMsg(message);
            }

            @Override
            public void onCertificate(SmartAccessCertificate value) {
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                    identityInput.setText(value.truId);
                    manager.useSharedCertificate(value, (success, message) -> {
                        AppLog.event(activity, "KEY", message);
                        showMsg(success ? "Paylaşılan anahtar hazır." : "Anahtar etkinleştirilemedi.");
                    });
                });
            }
        };

        Runnable guestPending = () -> {
            acceptInvitation.setEnabled(false);
            guestCertificate.setEnabled(false);
            invitationPreview.setEnabled(false);
            guestLogin.setEnabled(false);
            status.setText("İşlem sürüyor...");
        };
        acceptInvitation.setOnClickListener(view -> {
            String link = selectedInvitation[0];
            if (link == null) return;
            guestPending.run();
            new SmartAccessInvitationClient(activity).accept(link, storage.getVin(), guestCallback);
        });
        guestCertificate.setOnClickListener(view -> {
            guestPending.run();
            new SmartAccessInvitationClient(activity).fetchCertificate(storage.getVin(), guestCallback);
        });

        dialog.setOnShowListener(ignored -> manager.addAccessListener(listener));
        dialog.setOnDismissListener(ignored -> manager.removeAccessListener(listener));
        dialog.show();
        return dialog;
    }

    private static void syncIdentityInput(VehicleBleManager manager, EditText identityInput) {
        if (!identityInput.getText().toString().trim().isEmpty()) return;
        String configured = manager.getConfiguredTruId();
        String candidate = (configured == null || configured.trim().isEmpty())
                ? manager.getSuggestedTruId() : configured;
        if (candidate != null && !candidate.trim().isEmpty()) {
            identityInput.setText(candidate.trim());
        }
    }

    private static boolean saveInputs(Activity activity, SecureTokenStorage storage, VehicleBleManager manager,
                                      EditText vinInput, EditText identityInput, TextView status) {
        String vin = vinInput.getText().toString().trim().toUpperCase(Locale.ROOT);
        if (!vin.matches("[A-HJ-NPR-Z0-9]{17}")) {
            vinInput.setError("17 haneli VIN girin.");
            return false;
        }
        if (identityInput.getText().toString().trim().isEmpty()) {
            String msg = "Togg ID ile yeniden giriş yapın.";
            status.setText(msg);
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
            return false;
        }
        if (!vin.equals(storage.getVin()) || manager.isDemoConnected()) manager.disconnect();
        storage.setVin(vin);
        storage.setDemoMode(false);
        return true;
    }

    private static TextView modePill(Activity activity, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12f);
        tv.setGravity(Gravity.CENTER);
        return tv;
    }

    private static Button primaryButton(Activity activity, String text) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(activity.getColor(R.color.white));
        b.setBackgroundResource(R.drawable.btn_gradient);
        return b;
    }

    private static Button outlineButton(Activity activity, String text, int colorRes) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12.5f);
        b.setTextColor(activity.getColor(colorRes));
        b.setBackgroundResource(R.drawable.btn_outline);
        return b;
    }

    private static void addBtn(LinearLayout parent, Button b, Activity activity) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 44));
        lp.bottomMargin = dp(activity, 8);
        parent.addView(b, lp);
    }

    private static int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
