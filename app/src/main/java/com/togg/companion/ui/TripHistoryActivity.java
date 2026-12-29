package com.togg.companion.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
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
import com.togg.companion.core.TripEfficiencyRecord;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.remote.TripBackendApiClient;
import com.togg.companion.service.DriveWatchSyncJobService;
import com.togg.companion.widget.ToggAppWidgetProvider;

import java.util.List;
import java.util.Locale;

/**
 * Consumer-friendly Trip History &amp; Efficiency screen with built-in one-card Cloudflare setup.
 */
public final class TripHistoryActivity extends Activity {
    private static final Locale TR = new Locale("tr", "TR");
    private static final int REQ_BACKEND_TOGG_LOGIN = 5101;

    private SecureTokenStorage storage;
    private TripBackendApiClient client;

    private TextView tvBackendStatus;
    private LinearLayout listContainer;
    private Button btnDriveWatch;
    private Button btnRefresh;
    private boolean loading;
    private boolean provisioning;
    private String pendingProvisionVin = "";
    private TripEfficiencyRecord.BackendPollerStatus latestStatus;
    private final Runnable driveWatchListener = this::updateDriveWatchButton;

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        android.content.res.Configuration config = new android.content.res.Configuration(
                newBase.getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                | android.content.res.Configuration.UI_MODE_NIGHT_YES;
        super.attachBaseContext(newBase.createConfigurationContext(config));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.Theme_ToggCompanion_Dark);
        super.onCreate(savedInstanceState);

        storage = new SecureTokenStorage(this);
        client = new TripBackendApiClient(storage);

        setContentView(buildRootLayout());
        DriveWatchSyncJobService.addListener(driveWatchListener);
        updateDriveWatchButton();
        if (storage.hasTripBackendConfig()) {
            refreshTrips();
        } else {
            renderInlineSetupCard(null);
        }
    }

    @Override
    protected void onDestroy() {
        DriveWatchSyncJobService.removeListener(driveWatchListener);
        super.onDestroy();
    }

    private void updateDriveWatchButton() {
        if (btnDriveWatch == null || storage == null) return;
        boolean active = storage.isDriveWatchActiveNow();
        btnDriveWatch.setText(active ? "Aktif · 1dk" : "Sürüş Aktif");
        btnDriveWatch.setTextColor(getColor(active ? R.color.status_green : R.color.accent_togg));
    }

    private View buildRootLayout() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(getColor(R.color.bg_dark));
        outer.setPadding(dp(18), dp(52), dp(18), dp(20));

        outer.setOnApplyWindowInsetsListener((view, insets) -> {
            int top = Math.max(insets.getSystemWindowInsetTop() + dp(12), dp(52));
            int bottom = Math.max(insets.getSystemWindowInsetBottom() + dp(12), dp(20));
            outer.setPadding(dp(18), top, dp(18), bottom);
            return insets;
        });

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button btnBack = styledOutlineButton("← Geri", R.color.text_primary);
        btnBack.setTextSize(12.5f);
        btnBack.setOnClickListener(v -> finish());
        topBar.addView(btnBack, new LinearLayout.LayoutParams(dp(78), dp(40)));

        TextView title = new TextView(this);
        title.setText("Yolculuklar");
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(20f);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(12), 0, dp(8), 0);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnCost = styledOutlineButton("Maliyet", R.color.accent_togg);
        btnCost.setTextSize(12f);
        btnCost.setOnClickListener(v -> startActivity(new Intent(this, CostTrackingActivity.class)));
        LinearLayout.LayoutParams costLp = new LinearLayout.LayoutParams(dp(74), dp(40));
        costLp.setMarginEnd(dp(6));
        topBar.addView(btnCost, costLp);

        Button btnConfig = styledOutlineButton("Ayarlar", R.color.accent_togg);
        btnConfig.setTextSize(12.5f);
        btnConfig.setOnClickListener(v -> showBackendSettingsDialog());
        topBar.addView(btnConfig, new LinearLayout.LayoutParams(dp(78), dp(40)));

        outer.addView(topBar);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setBackgroundResource(R.drawable.tile_bg);
        statusRow.setPadding(dp(14), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(14);
        stLp.bottomMargin = dp(14);
        statusRow.setLayoutParams(stLp);

        tvBackendStatus = new TextView(this);
        tvBackendStatus.setText("Kurulum bekleniyor");
        tvBackendStatus.setTextColor(getColor(R.color.accent_togg));
        tvBackendStatus.setTextSize(12f);
        tvBackendStatus.setTypeface(null, Typeface.BOLD);
        statusRow.addView(tvBackendStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnDriveWatch = styledOutlineButton("Sürüş Aktif", R.color.accent_togg);
        btnDriveWatch.setTextSize(11f);
        btnDriveWatch.setOnClickListener(v -> {
            if (!storage.hasTripBackendConfig()) {
                Toast.makeText(this, "Önce bulut kurulumunu tamamlayın.", Toast.LENGTH_SHORT).show();
                return;
            }
            boolean nextActive = !storage.isDriveWatchActiveNow();
            storage.setDriveWatchState(
                    nextActive ? System.currentTimeMillis() + 30 * 60_000L : 0L,
                    nextActive ? "manual" : ""
            );
            updateDriveWatchButton();
            ToggAppWidgetProvider.updateAllWidgets(this);
            DriveWatchSyncJobService.enqueue(this, nextActive, "manual");
        });
        LinearLayout.LayoutParams dwLp = new LinearLayout.LayoutParams(dp(90), dp(34));
        dwLp.setMarginEnd(dp(6));
        statusRow.addView(btnDriveWatch, dwLp);

        btnRefresh = styledOutlineButton("Yenile", R.color.text_primary);
        btnRefresh.setTextSize(11f);
        btnRefresh.setOnClickListener(v -> refreshTrips());
        statusRow.addView(btnRefresh, new LinearLayout.LayoutParams(dp(66), dp(34)));

        outer.addView(statusRow);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        outer.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return outer;
    }

    private void renderInlineSetupCard(TripEfficiencyRecord.BackendPollerStatus status) {
        if (status == null) {
            tvBackendStatus.setText("Bulut kaydı henüz bağlanmadı");
        }
        listContainer.removeAllViews();
        listContainer.addView(buildSetupCard(status));
    }

    private View buildSetupCard(TripEfficiencyRecord.BackendPollerStatus status) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(14);
        card.setLayoutParams(cardLp);

        TextView heading = new TextView(this);
        boolean expired = status != null && "TOGG_AUTH_EXPIRED".equals(status.lastErrorCode);
        heading.setText(expired ? "Bulut Oturumunu Yenile" : "Bulut Yolculuk Kurulumu");
        heading.setTextColor(getColor(R.color.text_primary));
        heading.setTextSize(16.5f);
        heading.setTypeface(null, Typeface.BOLD);
        card.addView(heading);

        TextView sub = new TextView(this);
        sub.setText(expired
                ? "Oturum süresi doldu. Togg ID ile tekrar bağlayarak kaydı sürdürün."
                : "Bilgileri girip Togg ID hesabınızı bağlayın; sürüşler otomatik kaydedilsin.");
        sub.setTextColor(getColor(R.color.text_secondary));
        sub.setTextSize(12.5f);
        sub.setPadding(0, dp(4), 0, dp(14));
        card.addView(sub);

        final EditText etUrl = addStyledField(card, "Sunucu Adresi",
                storage.getTripBackendUrl().isEmpty()
                        ? SecureTokenStorage.DEFAULT_TRIP_BACKEND_URL
                        : storage.getTripBackendUrl(),
                "https://...workers.dev",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        final EditText etToken = addStyledField(card, "API Anahtarı",
                storage.getTripBackendToken(),
                "Sunucu erişim anahtarı",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        final EditText etVin = addStyledField(card, "Araç Şasi Numarası (VIN)",
                storage.isDemoVin() ? "" : storage.getVin(),
                "NL1...",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);

        Button btnConnect = new Button(this);
        btnConnect.setText("Togg ID ile Bağla ve Başlat");
        btnConnect.setAllCaps(false);
        btnConnect.setTextSize(13.5f);
        btnConnect.setTypeface(null, Typeface.BOLD);
        btnConnect.setTextColor(getColor(R.color.white));
        btnConnect.setBackgroundResource(R.drawable.btn_gradient);
        btnConnect.setEnabled(!provisioning);
        LinearLayout.LayoutParams connLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        connLp.topMargin = dp(6);
        card.addView(btnConnect, connLp);
        btnConnect.setOnClickListener(v -> beginCloudProvisioning(etUrl, etToken, etVin));

        Button btnViewOnly = styledOutlineButton("Yalnızca Sunucuya Bağlan", R.color.accent_togg);
        btnViewOnly.setTextSize(12.5f);
        LinearLayout.LayoutParams viewLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        viewLp.topMargin = dp(8);
        card.addView(btnViewOnly, viewLp);
        btnViewOnly.setOnClickListener(v -> {
            if (!saveServerFields(etUrl, etToken)) return;
            refreshTrips();
        });

        return card;
    }

    private EditText addStyledField(LinearLayout parent, String labelText, String value, String hint, int inputType) {
        TextView lbl = new TextView(this);
        lbl.setText(labelText);
        lbl.setTextColor(getColor(R.color.text_muted));
        lbl.setTextSize(11.5f);
        parent.addView(lbl);

        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setHint(hint);
        et.setHintTextColor(getColor(R.color.text_muted));
        et.setText(value);
        et.setTextColor(getColor(R.color.text_primary));
        et.setTextSize(13.5f);
        et.setBackgroundResource(R.drawable.tile_bg);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(10);
        parent.addView(et, lp);
        return et;
    }

    private boolean saveServerFields(EditText etUrl, EditText etToken) {
        try {
            String validUrl = TripBackendApiClient.normalizeAndValidateBaseUrl(etUrl.getText().toString());
            String rawTok = etToken.getText().toString().trim();
            if (rawTok.length() < 12) {
                etToken.setError("En az 12 karakter gerekli.");
                Toast.makeText(this, "API anahtarı en az 12 karakter olmalıdır.", Toast.LENGTH_LONG).show();
                return false;
            }
            storage.setTripBackendUrl(validUrl);
            storage.setTripBackendToken(rawTok);
            return true;
        } catch (IllegalArgumentException err) {
            etUrl.setError(err.getMessage());
            Toast.makeText(this, err.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private void beginCloudProvisioning(EditText etUrl, EditText etToken, EditText etVin) {
        if (!saveServerFields(etUrl, etToken)) return;
        String vin = etVin.getText().toString().trim().toUpperCase(Locale.ROOT);
        if (!vin.matches("[A-HJ-NPR-Z0-9]{17}") || SecureTokenStorage.DEMO_VIN.equalsIgnoreCase(vin)) {
            etVin.setError("17 haneli geçerli VIN girin.");
            Toast.makeText(this, "17 haneli geçerli bir şasi numarası (VIN) girin.", Toast.LENGTH_LONG).show();
            return;
        }
        if (storage.isDemoVin()) {
            storage.setVin(vin);
        }
        pendingProvisionVin = vin;
        Intent intent = new Intent(this, ToggLoginActivity.class)
                .putExtra(ToggLoginActivity.EXTRA_BACKEND_POLLER_ACCOUNT, true);
        startActivityForResult(intent, REQ_BACKEND_TOGG_LOGIN);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_BACKEND_TOGG_LOGIN || resultCode != RESULT_OK || data == null) return;
        String refreshToken = data.getStringExtra(ToggLoginActivity.RESULT_EXTRA_REFRESH_TOKEN);
        if (refreshToken == null || refreshToken.trim().isEmpty()) {
            Toast.makeText(this, "Togg ID oturum anahtarı alınamadı.", Toast.LENGTH_LONG).show();
            return;
        }
        String vin = pendingProvisionVin.isEmpty() ? storage.getVin() : pendingProvisionVin;
        provisioning = true;
        btnRefresh.setEnabled(false);
        tvBackendStatus.setText("Araç bağlantısı doğrulanıyor...");

        client.saveLiveVehicleConfig(vin, storage.getOwnerId(), refreshToken,
                new TripBackendApiClient.ConfigActionCallback() {
                    @Override
                    public void onSuccess(String maskedVin) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            provisioning = false;
                            btnRefresh.setEnabled(true);
                            String msg = maskedVin.isEmpty()
                                    ? "Bulut yolculuk kaydı etkinleştirildi."
                                    : "Bulut kaydı etkinleştirildi (" + maskedVin + ")";
                            Toast.makeText(TripHistoryActivity.this, msg, Toast.LENGTH_LONG).show();
                            refreshTrips();
                        });
                    }

                    @Override
                    public void onError(String message) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            provisioning = false;
                            btnRefresh.setEnabled(true);
                            String clean = AppLog.userMessage(TripHistoryActivity.this, "TRIPS_CONFIG", message,
                                    "Araç bağlantısı doğrulanamadı.");
                            tvBackendStatus.setText(clean);
                            Toast.makeText(TripHistoryActivity.this, clean, Toast.LENGTH_LONG).show();
                        });
                    }
                });
    }

    private void refreshTrips() {
        if (loading || provisioning) return;
        if (!storage.hasTripBackendConfig()) {
            renderInlineSetupCard(null);
            return;
        }
        loading = true;
        btnRefresh.setEnabled(false);
        tvBackendStatus.setText("Yükleniyor...");

        client.fetchTrips(60, new TripBackendApiClient.TripListCallback() {
            @Override
            public void onSuccess(TripEfficiencyRecord.TripListPayload payload) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    loading = false;
                    btnRefresh.setEnabled(true);
                    latestStatus = payload.status;
                    if (payload.status.driveWatch != null) {
                        storage.setDriveWatchState(
                                payload.status.driveWatch.active ? payload.status.driveWatch.untilMs : 0L,
                                payload.status.driveWatch.active ? payload.status.driveWatch.source : ""
                        );
                    }
                    if (payload.status.abrp != null) {
                        storage.setCloudAbrpCachedStatus(
                                payload.status.abrp.enabled,
                                payload.status.abrp.hasToken,
                                payload.status.abrp.maskedToken,
                                payload.status.abrp.capacityKwh,
                                payload.status.abrp.lastSentAtMs,
                                payload.status.abrp.lastError
                        );
                    }
                    updateDriveWatchButton();
                    ToggAppWidgetProvider.updateAllWidgets(TripHistoryActivity.this);
                    DriveWatchSyncJobService.notifyListenersOnMainThread();
                    tvBackendStatus.setText(payload.status.formatSummaryTr()
                            + (payload.trips.isEmpty() ? "" : " · " + payload.trips.size() + " kayıt"));
                    renderTripList(payload.trips, payload.status);
                });
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    loading = false;
                    btnRefresh.setEnabled(true);
                    String clean = AppLog.userMessage(TripHistoryActivity.this, "TRIPS_API", message,
                            "Yolculuk verileri alınamadı.");
                    tvBackendStatus.setText(clean);
                    Toast.makeText(TripHistoryActivity.this, clean, Toast.LENGTH_LONG).show();
                    if (latestStatus == null) {
                        renderInlineSetupCard(null);
                    }
                });
            }
        });
    }

    private void renderTripList(List<TripEfficiencyRecord> trips,
                                TripEfficiencyRecord.BackendPollerStatus status) {
        listContainer.removeAllViews();
        boolean needsSetup = status != null
                && (!status.liveSecretsConfigured || "TOGG_AUTH_EXPIRED".equals(status.lastErrorCode));
        if (needsSetup) {
            listContainer.addView(buildSetupCard(status));
        }
        if (status != null && status.latestVehicle != null) {
            listContainer.addView(buildLatestVehicleCard(status.latestVehicle));
        }
        if (trips == null || trips.isEmpty()) {
            if (!needsSetup) {
                TextView empty = new TextView(this);
                empty.setText(status != null
                        ? status.formatEmptyListMessageTr()
                        : "Henüz kaydedilmiş yolculuk bulunmuyor.");
                empty.setTextColor(getColor(R.color.text_secondary));
                empty.setTextSize(13.5f);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(16), dp(28), dp(16), dp(28));
                listContainer.addView(empty);
            }
            return;
        }

        for (TripEfficiencyRecord t : trips) {
            listContainer.addView(buildTripCard(t));
        }
    }

    private View buildLatestVehicleCard(TripEfficiencyRecord.LatestVehicleSnapshot snap) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg_mint);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Son Bulut Ölçümü");
        title.setTextColor(getColor(R.color.accent_togg));
        title.setTextSize(13f);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView stateBadge = new TextView(this);
        stateBadge.setBackgroundResource(R.drawable.badge_pill);
        stateBadge.setPadding(dp(10), dp(3), dp(10), dp(3));
        stateBadge.setText(snap.formatDrivingStateTr());
        stateBadge.setTextColor(getColor("DRIVING".equals(snap.drivingState) ? R.color.status_green : R.color.text_secondary));
        stateBadge.setTextSize(11f);
        stateBadge.setTypeface(null, Typeface.BOLD);
        header.addView(stateBadge);
        card.addView(header);

        StringBuilder line1 = new StringBuilder();
        line1.append(snap.batterySoc != null ? "%" + snap.batterySoc : "—");
        if (snap.estimatedRangeKm != null) line1.append(" · ").append(snap.estimatedRangeKm).append(" km");
        if (Boolean.TRUE.equals(snap.isCharging)) {
            line1.append(" · Şarjda");
            if (Double.isFinite(snap.chargePowerKw) && snap.chargePowerKw > 0) {
                line1.append(String.format(TR, " %.1f kW", snap.chargePowerKw));
            }
        }
        TextView tvLine1 = new TextView(this);
        tvLine1.setText(line1.toString());
        tvLine1.setTextColor(getColor(R.color.text_primary));
        tvLine1.setTextSize(20f);
        tvLine1.setTypeface(null, Typeface.BOLD);
        tvLine1.setPadding(0, dp(6), 0, dp(4));
        card.addView(tvLine1);

        StringBuilder line2 = new StringBuilder();
        if (Double.isFinite(snap.odometerKm) && snap.odometerKm > 0) {
            line2.append(String.format(TR, "%.0f km · ", snap.odometerKm));
        }
        line2.append(snap.isLocked == null ? "Kilit —" : snap.isLocked ? "Kilitli" : "Açık");
        if (Double.isFinite(snap.outsideTempC)) {
            line2.append(String.format(TR, " · Dış %.0f°C", snap.outsideTempC));
        }
        line2.append(" · ").append(snap.formatMeasuredDateTr());

        TextView tvLine2 = new TextView(this);
        tvLine2.setText(line2.toString());
        tvLine2.setTextColor(getColor(R.color.text_secondary));
        tvLine2.setTextSize(12f);
        card.addView(tvLine2);

        if (snap.hasUsableCoordinates()) {
            Button btnMap = styledOutlineButton("Haritada Gör", R.color.accent_togg);
            btnMap.setTextSize(12f);
            LinearLayout.LayoutParams mapLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            mapLp.topMargin = dp(10);
            btnMap.setPadding(dp(14), 0, dp(14), 0);
            btnMap.setOnClickListener(v -> openCoordinatesInMap(snap.latitude, snap.longitude));
            card.addView(btnMap, mapLp);
        }
        return card;
    }

    private void openCoordinatesInMap(double lat, double lon) {
        android.net.Uri geoUri = android.net.Uri.parse(
                String.format(Locale.US, "geo:%f,%f?q=%f,%f(Togg)", lat, lon, lat, lon));
        Intent intent = new Intent(Intent.ACTION_VIEW, geoUri);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Harita uygulaması bulunamadı.", Toast.LENGTH_SHORT).show();
        }
    }

    private View buildTripCard(final TripEfficiencyRecord t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> showTripDetailDialog(t));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView dateTv = new TextView(this);
        dateTv.setText(t.formatEndedDateTr());
        dateTv.setTextColor(getColor(R.color.text_primary));
        dateTv.setTextSize(14f);
        dateTv.setTypeface(null, Typeface.BOLD);
        header.addView(dateTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView scoreBadge = new TextView(this);
        scoreBadge.setBackgroundResource(R.drawable.badge_pill);
        scoreBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        scoreBadge.setTypeface(null, Typeface.BOLD);
        if (t.hasScore()) {
            int sc = t.efficiencyScore;
            scoreBadge.setText(sc + " puan");
            scoreBadge.setTextSize(12f);
            int color = sc >= 58 ? R.color.status_green : sc >= 43 ? R.color.accent_togg : R.color.status_amber;
            scoreBadge.setTextColor(getColor(color));
        } else {
            scoreBadge.setText(t.dataStatusLabel);
            scoreBadge.setTextSize(11f);
            scoreBadge.setTextColor(getColor(R.color.text_muted));
        }
        header.addView(scoreBadge);
        card.addView(header);

        TextView metricsTv = new TextView(this);
        metricsTv.setText(String.format(TR, "%.1f km · %s · %.1f kWh/100 km",
                t.distanceKm, t.formatDurationTr(), t.actualConsumptionKwhPer100Km));
        metricsTv.setTextColor(getColor(R.color.accent_togg));
        metricsTv.setTextSize(13f);
        metricsTv.setPadding(0, dp(6), 0, dp(2));
        card.addView(metricsTv);

        TextView subTv = new TextView(this);
        subTv.setText(t.formatTemperatureSummaryTr());
        subTv.setTextColor(getColor(R.color.text_muted));
        subTv.setTextSize(11.5f);
        card.addView(subTv);

        return card;
    }

    private void showTripDetailDialog(TripEfficiencyRecord t) {
        if (isFinishing() || isDestroyed()) return;

        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(getColor(R.color.card_bg));
        box.setPadding(dp(20), dp(18), dp(20), dp(16));
        scroll.addView(box);

        if (t.hasScore()) {
            LinearLayout scoreHero = new LinearLayout(this);
            scoreHero.setOrientation(LinearLayout.VERTICAL);
            scoreHero.setGravity(Gravity.CENTER);
            scoreHero.setBackgroundResource(R.drawable.tile_bg);
            scoreHero.setPadding(dp(14), dp(14), dp(14), dp(14));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.bottomMargin = dp(10);
            scoreHero.setLayoutParams(sLp);

            int sc = t.efficiencyScore;
            int color = sc >= 58 ? R.color.status_green : sc >= 43 ? R.color.accent_togg : R.color.status_amber;
            TextView scoreNum = new TextView(this);
            scoreNum.setText(sc + " / 100");
            scoreNum.setTextColor(getColor(color));
            scoreNum.setTextSize(30f);
            scoreNum.setTypeface(null, Typeface.BOLD);
            scoreHero.addView(scoreNum);

            TextView scoreCap = new TextView(this);
            scoreCap.setText("Verimlilik Puanı");
            scoreCap.setTextColor(getColor(R.color.text_muted));
            scoreCap.setTextSize(12f);
            scoreHero.addView(scoreCap);
            box.addView(scoreHero);
        }

        String speedText = Double.isFinite(t.avgSpeedKmh)
                ? String.format(TR, " · Ort. %.0f km/s", t.avgSpeedKmh) : "";
        String expectedText = Double.isFinite(t.expectedConsumptionKwhPer100Km)
                ? String.format(TR, " (Beklenen %.1f)", t.expectedConsumptionKwhPer100Km) : "";

        addDetailRow(box, "Tarih", t.formatEndedDateTr());
        addDetailRow(box, "Mesafe ve Süre",
                String.format(TR, "%.1f km · %s%s", t.distanceKm, t.formatDurationTr(), speedText));
        addDetailRow(box, "Tüketim",
                String.format(TR, "%.1f kWh/100 km%s", t.actualConsumptionKwhPer100Km, expectedText));
        addDetailRow(box, "Sıcaklık",
                t.formatTemperatureSummaryTr() + "\n" + t.formatCabinSummaryTr());
        if (t.hvacSummary != null && !t.hvacSummary.trim().isEmpty()) {
            addDetailRow(box, "İklimlendirme", t.hvacSummary);
        }

        new AlertDialog.Builder(this)
                .setTitle("Yolculuk Özeti")
                .setView(scroll)
                .setPositiveButton("Kapat", null)
                .show();
    }

    private void addDetailRow(LinearLayout parent, String label, String value) {
        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(getColor(R.color.text_muted));
        lbl.setTextSize(11.5f);
        lbl.setPadding(0, dp(8), 0, 0);
        parent.addView(lbl);

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(getColor(R.color.text_primary));
        val.setTextSize(14f);
        val.setTypeface(null, Typeface.BOLD);
        parent.addView(val);
    }

    private void showBackendSettingsDialog() {
        if (isFinishing() || isDestroyed()) return;

        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackgroundColor(getColor(R.color.card_bg));
        form.setPadding(dp(20), dp(16), dp(20), dp(12));
        scroll.addView(form);

        final EditText etUrl = addStyledField(form, "Sunucu Adresi",
                storage.getTripBackendUrl().isEmpty()
                        ? SecureTokenStorage.DEFAULT_TRIP_BACKEND_URL
                        : storage.getTripBackendUrl(),
                "https://...workers.dev",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        final EditText etToken = addStyledField(form, "API Anahtarı",
                storage.getTripBackendToken(),
                "Sunucu erişim anahtarı",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        final EditText etVin = addStyledField(form, "Araç Şasi Numarası (VIN)",
                storage.isDemoVin() ? "" : storage.getVin(),
                "NL1...",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Bulut Sunucu Ayarları")
                .setView(scroll)
                .setPositiveButton("Kaydet", null)
                .setNegativeButton(R.string.btn_cancel, null)
                .create();

        Button btnRelink = new Button(this);
        btnRelink.setText("Togg ID ile Yeniden Bağla");
        btnRelink.setAllCaps(false);
        btnRelink.setTextSize(13f);
        btnRelink.setTypeface(null, Typeface.BOLD);
        btnRelink.setTextColor(getColor(R.color.white));
        btnRelink.setBackgroundResource(R.drawable.btn_gradient);
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        rlLp.topMargin = dp(4);
        form.addView(btnRelink, rlLp);
        btnRelink.setOnClickListener(v -> {
            dialog.dismiss();
            beginCloudProvisioning(etUrl, etToken, etVin);
        });

        if (latestStatus != null && "app".equals(latestStatus.configSource)) {
            Button btnDisconnect = styledOutlineButton("Bulut Araç Bağlantısını Kaldır", R.color.status_red);
            btnDisconnect.setTextSize(12.5f);
            LinearLayout.LayoutParams dcLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
            dcLp.topMargin = dp(8);
            form.addView(btnDisconnect, dcLp);
            btnDisconnect.setOnClickListener(v -> {
                dialog.dismiss();
                clearRemoteConfig();
            });
        }

        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!saveServerFields(etUrl, etToken)) return;
            Toast.makeText(this, "Sunucu ayarları kaydedildi.", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
            refreshTrips();
        });
    }

    private void clearRemoteConfig() {
        tvBackendStatus.setText("Bağlantı kaldırılıyor...");
        client.clearLiveVehicleConfig(new TripBackendApiClient.ConfigActionCallback() {
            @Override
            public void onSuccess(String maskedVin) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    latestStatus = null;
                    Toast.makeText(TripHistoryActivity.this, "Bulut araç bağlantısı kaldırıldı.", Toast.LENGTH_SHORT).show();
                    renderInlineSetupCard(null);
                });
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(TripHistoryActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private Button styledOutlineButton(String label, int textColorRes) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(getColor(textColorRes));
        b.setBackgroundResource(R.drawable.btn_outline);
        return b;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
