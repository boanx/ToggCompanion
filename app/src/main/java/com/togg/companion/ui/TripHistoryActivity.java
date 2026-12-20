package com.togg.companion.ui;

import android.app.Activity;
import android.app.AlertDialog;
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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Read-only Trip History and Efficiency viewer ({@code Yolculuk Geçmişi ve Verimlilik}).
 *
 * <p>Displays completed trips and efficiency scores exclusively from the independent backend's
 * authenticated read-only API. Never polls Trumore, collects local telemetry, or uploads trips.
 */
public final class TripHistoryActivity extends Activity {
    private static final Locale TR = new Locale("tr", "TR");

    private SecureTokenStorage storage;
    private TripBackendApiClient client;

    private TextView tvBackendStatus;
    private LinearLayout listContainer;
    private Button btnRefresh;
    private boolean loading;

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
        if (storage.hasTripBackendConfig()) {
            refreshTrips();
        } else {
            renderUnconfiguredState();
        }
    }

    private View buildRootLayout() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(getColor(R.color.bg_dark));
        outer.setPadding(dp(18), dp(54), dp(18), dp(24));

        // Top Header Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button btnBack = new Button(this);
        btnBack.setText("← Geri");
        btnBack.setAllCaps(false);
        btnBack.setTextSize(12);
        btnBack.setTextColor(getColor(R.color.text_primary));
        btnBack.setBackgroundResource(R.drawable.btn_outline);
        btnBack.setOnClickListener(v -> finish());
        topBar.addView(btnBack, new LinearLayout.LayoutParams(dp(74), dp(38)));

        TextView title = new TextView(this);
        title.setText("Yolculuk Geçmişi ve Verimlilik");
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(16.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(10), 0, dp(6), 0);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        outer.addView(topBar);

        // Action Buttons Row
        LinearLayout actionsRow = new LinearLayout(this);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = dp(12);
        actionsLp.bottomMargin = dp(10);
        actionsRow.setLayoutParams(actionsLp);

        btnRefresh = new Button(this);
        btnRefresh.setText("Yenile");
        btnRefresh.setAllCaps(false);
        btnRefresh.setTextSize(12.5f);
        btnRefresh.setTextColor(getColor(R.color.white));
        btnRefresh.setBackgroundResource(R.drawable.btn_gradient);
        btnRefresh.setOnClickListener(v -> refreshTrips());
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        refLp.setMarginEnd(dp(6));
        actionsRow.addView(btnRefresh, refLp);

        Button btnConfig = new Button(this);
        btnConfig.setText("Sunucu Ayarları");
        btnConfig.setAllCaps(false);
        btnConfig.setTextSize(12.5f);
        btnConfig.setTextColor(getColor(R.color.accent_togg));
        btnConfig.setBackgroundResource(R.drawable.btn_outline);
        btnConfig.setOnClickListener(v -> showBackendSettingsDialog());
        LinearLayout.LayoutParams cfgLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        cfgLp.setMarginStart(dp(6));
        actionsRow.addView(btnConfig, cfgLp);

        outer.addView(actionsRow);

        // Status & Privacy Note Card
        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackgroundResource(R.drawable.tile_bg);
        statusCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = dp(12);
        statusCard.setLayoutParams(stLp);

        tvBackendStatus = new TextView(this);
        tvBackendStatus.setText("Sunucu yapılandırması bekleniyor");
        tvBackendStatus.setTextColor(getColor(R.color.accent_togg));
        tvBackendStatus.setTextSize(12.5f);
        tvBackendStatus.setTypeface(null, Typeface.BOLD);
        statusCard.addView(tvBackendStatus);

        TextView note = new TextView(this);
        note.setText("Salt okunur görünüm · Bu ekran Trumore'u sorgulamaz ve telefondan yolculuk verisi yüklemez.");
        note.setTextColor(getColor(R.color.text_muted));
        note.setTextSize(11f);
        note.setPadding(0, dp(3), 0, 0);
        statusCard.addView(note);

        outer.addView(statusCard);

        // Scrollable Trip List
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        outer.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return outer;
    }

    private void renderUnconfiguredState() {
        tvBackendStatus.setText("Sunucu adresi ve API anahtarı ayarlanmadı");
        listContainer.removeAllViews();
        TextView empty = new TextView(this);
        empty.setText("Bağımsız yolculuk ve verimlilik sunucunuzun HTTPS adresini ve salt okunur API erişim anahtarını girmek için 'Sunucu Ayarları' düğmesine dokunun.");
        empty.setTextColor(getColor(R.color.text_secondary));
        empty.setTextSize(13.5f);
        empty.setPadding(dp(14), dp(24), dp(14), dp(24));
        listContainer.addView(empty);
    }

    private void refreshTrips() {
        if (loading) return;
        if (!storage.hasTripBackendConfig()) {
            renderUnconfiguredState();
            showBackendSettingsDialog();
            return;
        }
        loading = true;
        btnRefresh.setEnabled(false);
        tvBackendStatus.setText("Yolculuk listesi yükleniyor...");

        client.fetchTrips(60, new TripBackendApiClient.TripListCallback() {
            @Override
            public void onSuccess(TripEfficiencyRecord.TripListPayload payload) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    loading = false;
                    btnRefresh.setEnabled(true);
                    tvBackendStatus.setText(payload.status.formatSummaryTr()
                            + " · " + payload.trips.size() + " kayıt");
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
                });
            }
        });
    }

    private void renderTripList(List<TripEfficiencyRecord> trips,
                                TripEfficiencyRecord.BackendPollerStatus status) {
        listContainer.removeAllViews();
        if (status != null && status.latestVehicle != null) {
            listContainer.addView(buildLatestVehicleCard(status.latestVehicle));
        }
        if (trips == null || trips.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(status != null
                    ? status.formatEmptyListMessageTr()
                    : "Sunucuda henüz kaydedilmiş yolculuk bulunmuyor.");
            empty.setTextColor(getColor(R.color.text_secondary));
            empty.setTextSize(13.5f);
            empty.setPadding(dp(12), dp(24), dp(12), dp(24));
            listContainer.addView(empty);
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
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Son Araç Durumu (Salt Okunur)");
        title.setTextColor(getColor(R.color.accent_togg));
        title.setTextSize(13f);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView stateBadge = new TextView(this);
        stateBadge.setBackgroundResource(R.drawable.badge_pill);
        stateBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        stateBadge.setText(snap.formatDrivingStateTr());
        stateBadge.setTextColor(getColor("DRIVING".equals(snap.drivingState) ? R.color.status_green : R.color.text_secondary));
        stateBadge.setTextSize(11f);
        stateBadge.setTypeface(null, Typeface.BOLD);
        header.addView(stateBadge);
        card.addView(header);

        StringBuilder line1 = new StringBuilder();
        line1.append("Batarya: ").append(snap.batterySoc != null ? "%" + snap.batterySoc : "—");
        if (snap.estimatedRangeKm != null) line1.append(" · ").append(snap.estimatedRangeKm).append(" km");
        if (Boolean.TRUE.equals(snap.isCharging)) {
            line1.append(" · Şarj oluyor");
            if (Double.isFinite(snap.chargePowerKw) && snap.chargePowerKw > 0) {
                line1.append(String.format(TR, " (%.1f kW)", snap.chargePowerKw));
            }
        }
        TextView tvLine1 = new TextView(this);
        tvLine1.setText(line1.toString());
        tvLine1.setTextColor(getColor(R.color.text_primary));
        tvLine1.setTextSize(13f);
        tvLine1.setTypeface(null, Typeface.BOLD);
        tvLine1.setPadding(0, dp(6), 0, dp(2));
        card.addView(tvLine1);

        StringBuilder line2 = new StringBuilder();
        line2.append("12V: ").append(snap.lowVoltageSoc != null ? "%" + snap.lowVoltageSoc : "—");
        line2.append(" · Kilit: ").append(snap.isLocked == null ? "—" : snap.isLocked ? "Kilitli" : "Açık");
        if (Double.isFinite(snap.odometerKm) && snap.odometerKm > 0) {
            line2.append(String.format(TR, " · %.0f km", snap.odometerKm));
        }
        TextView tvLine2 = new TextView(this);
        tvLine2.setText(line2.toString());
        tvLine2.setTextColor(getColor(R.color.text_secondary));
        tvLine2.setTextSize(12f);
        card.addView(tvLine2);

        String cabinStr = Double.isFinite(snap.cabinTempC) ? String.format(TR, "%.1f°C", snap.cabinTempC) : "—";
        String outStr = Double.isFinite(snap.outsideTempC) ? String.format(TR, "%.1f°C", snap.outsideTempC) : "—";
        TextView tvLine3 = new TextView(this);
        tvLine3.setText("Kabin: " + cabinStr + " · Dış: " + outStr + " · Ölçüm: " + snap.formatMeasuredDateTr());
        tvLine3.setTextColor(getColor(R.color.text_muted));
        tvLine3.setTextSize(11.5f);
        tvLine3.setPadding(0, dp(2), 0, 0);
        card.addView(tvLine3);

        if (snap.hasUsableCoordinates()) {
            Button btnMap = new Button(this);
            btnMap.setText("Haritada Aç");
            btnMap.setTextColor(getColor(R.color.accent_togg));
            btnMap.setBackgroundResource(R.drawable.btn_outline);
            btnMap.setTextSize(12f);
            LinearLayout.LayoutParams mapLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
            mapLp.topMargin = dp(8);
            btnMap.setLayoutParams(mapLp);
            btnMap.setPadding(dp(14), 0, dp(14), 0);
            btnMap.setOnClickListener(v -> openCoordinatesInMap(snap.latitude, snap.longitude));
            card.addView(btnMap);
        }
        return card;
    }

    private void openCoordinatesInMap(double lat, double lon) {
        android.net.Uri geoUri = android.net.Uri.parse(
                String.format(Locale.US, "geo:%f,%f?q=%f,%f(Togg)", lat, lon, lat, lon));
        android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW, geoUri);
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
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> openTripDetail(t));

        // Header row: Date + Score Pill
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView dateTv = new TextView(this);
        dateTv.setText(t.formatEndedDateTr());
        dateTv.setTextColor(getColor(R.color.text_primary));
        dateTv.setTextSize(13.5f);
        dateTv.setTypeface(null, Typeface.BOLD);
        header.addView(dateTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView scoreBadge = new TextView(this);
        scoreBadge.setBackgroundResource(R.drawable.badge_pill);
        scoreBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        scoreBadge.setTypeface(null, Typeface.BOLD);
        if (t.hasScore()) {
            int sc = t.efficiencyScore;
            scoreBadge.setText("Puan: " + sc + " / 100");
            scoreBadge.setTextSize(12f);
            int color = sc >= 58 ? R.color.status_green : sc >= 43 ? R.color.accent_togg : R.color.status_amber;
            scoreBadge.setTextColor(getColor(color));
        } else {
            scoreBadge.setText(t.dataStatusLabel);
            scoreBadge.setTextSize(11f);
            scoreBadge.setTextColor(getColor(
                    "INSUFFICIENT_HVAC_DATA".equals(t.scoreWithheldReason)
                            ? R.color.status_amber : R.color.text_muted));
        }
        header.addView(scoreBadge);
        card.addView(header);

        // Metrics row: Distance, Duration, Actual & Expected Consumption
        String expectedStr = Double.isFinite(t.expectedConsumptionKwhPer100Km)
                ? String.format(TR, " (Beklenen %.1f)", t.expectedConsumptionKwhPer100Km)
                : "";
        TextView metricsTv = new TextView(this);
        metricsTv.setText(String.format(TR, "%.1f km · %s · %.1f kWh/100 km%s",
                t.distanceKm, t.formatDurationTr(), t.actualConsumptionKwhPer100Km, expectedStr));
        metricsTv.setTextColor(getColor(R.color.accent_togg));
        metricsTv.setTextSize(12.5f);
        metricsTv.setPadding(0, dp(5), 0, dp(2));
        card.addView(metricsTv);

        // Temperature, HVAC Summary & Status
        TextView subTv = new TextView(this);
        subTv.setText(t.formatTemperatureSummaryTr() + " · " + t.hvacSummary + " · Durum: " + t.dataStatusLabel);
        subTv.setTextColor(getColor(R.color.text_secondary));
        subTv.setTextSize(11.5f);
        card.addView(subTv);

        return card;
    }

    private void openTripDetail(final TripEfficiencyRecord summaryRecord) {
        final TextView[] distValueRef = new TextView[1];
        final AlertDialog dialog = showTripDetailDialog(summaryRecord, distValueRef);
        client.fetchTripDetailFull(summaryRecord.id, new TripBackendApiClient.TripDetailFullCallback() {
            @Override
            public void onSuccess(TripEfficiencyRecord.TripDetailPayload detail) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || dialog == null || !dialog.isShowing()) return;
                    if (distValueRef[0] == null) return;
                    if (detail != null && detail.distribution != null) {
                        distValueRef[0].setText(detail.distribution.formatSummaryTr());
                    } else {
                        distValueRef[0].setText("Kalibrasyon verisi henüz yeterli değil");
                    }
                });
            }

            @Override
            public void onError(String message) {
                AppLog.event(TripHistoryActivity.this, "TRIPS_API", "DETAIL_READ_WARN " + message);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || dialog == null || !dialog.isShowing()) return;
                    if (distValueRef[0] != null) {
                        distValueRef[0].setText("Kalibrasyon dağılımı alınamadı");
                    }
                });
            }
        });
    }

    private AlertDialog showTripDetailDialog(TripEfficiencyRecord t, TextView[] distValueRef) {
        if (isFinishing() || isDestroyed()) return null;

        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(14));
        scroll.addView(box);

        String scoreText = t.hasScore() ? (t.efficiencyScore + " / 100 (50 = Beklenen)") : "— (Hesaplanmadı)";
        String expectedText = Double.isFinite(t.expectedConsumptionKwhPer100Km)
                ? String.format(TR, "%.1f kWh/100 km", t.expectedConsumptionKwhPer100Km)
                : "—";
        String diffText = Double.isFinite(t.residualKwhPer100Km)
                ? String.format(TR, "%+.2f kWh/100 km", t.residualKwhPer100Km)
                : "—";
        String speedText = Double.isFinite(t.avgSpeedKmh)
                ? String.format(TR, "%.1f km/s", t.avgSpeedKmh) : "—";
        String dirText = !t.routeSector.isEmpty() && Double.isFinite(t.routeBearingDeg)
                ? String.format(TR, "%s (%.0f°)", t.routeSector, t.routeBearingDeg) : "Bilgi yok";
        String heatLoad = Double.isFinite(t.heatingDegreeMinutes)
                ? String.format(TR, "%.1f °C·dk", t.heatingDegreeMinutes) : "—";
        String coolLoad = Double.isFinite(t.coolingDegreeMinutes)
                ? String.format(TR, "%.1f °C·dk", t.coolingDegreeMinutes) : "—";
        String autoPct = Double.isFinite(t.hvacAutoRatio)
                ? "%" + Math.round(t.hvacAutoRatio * 100) : "—";
        String fanAvg = Double.isFinite(t.fanSpeedTimeWeighted)
                ? String.format(TR, "%.1f", t.fanSpeedTimeWeighted) : "Kaynak sağlamıyor";
        String recordedStr = t.recordedAtMs > 0
                ? new SimpleDateFormat("dd.MM.yyyy HH:mm", TR).format(new Date(t.recordedAtMs)) : "—";

        addDetailRow(box, "Tarih (Araç Ölçümü)", t.formatEndedDateTr());
        addDetailRow(box, "Sunucu Kayıt Zamanı", recordedStr + (t.capturedBetweenPolls ? " (Park yoklamaları arası)" : ""));
        addDetailRow(box, "Veri Durumu", t.dataStatusLabel);
        addDetailRow(box, "Verimlilik Puanı", scoreText);
        addDetailRow(box, "Puanlama Yöntemi", t.getScoringMethodLabelTr());
        addDetailRow(box, "Süre ve Mesafe", String.format(TR, "%s · %.1f km (Ort. %s)", t.formatDurationTr(), t.distanceKm, speedText));
        addDetailRow(box, "Rota Yönü", dirText);
        addDetailRow(box, "Gerçekleşen Tüketim", String.format(TR, "%.1f kWh/100 km", t.actualConsumptionKwhPer100Km));
        addDetailRow(box, "Beklenen Tüketim", expectedText + " (Fark: " + diffText + ")");
        addDetailRow(box, "Dış ve Hedef Sıcaklık", t.formatTemperatureSummaryTr());
        addDetailRow(box, "Kabin Sıcaklığı", t.formatCabinSummaryTr());
        addDetailRow(box, "İklimlendirme Özeti", t.hvacSummary);
        if (!t.hvacSegmentLabels.isEmpty()) {
            StringBuilder timeline = new StringBuilder();
            for (int i = 0; i < t.hvacSegmentLabels.size(); i++) {
                if (i > 0) timeline.append('\n');
                timeline.append("• ").append(t.hvacSegmentLabels.get(i));
            }
            addDetailRow(box, "İklimlendirme Zaman Çizelgesi", timeline.toString());
        }
        addDetailRow(box, "Isıtma / Soğutma Yükü", "Isıtma: " + heatLoad + " · Soğutma: " + coolLoad);
        addDetailRow(box, "Otomatik Mod ve Fan", "Otomatik: " + autoPct + " · Fan: " + fanAvg);
        addDetailRow(box, "Gözlem Kapsamı ve Model",
                String.format(TR, "Klima kapsamı %%%d (%d örnek) · Kalibrasyon: %d yolculuk · %s",
                        Math.round(t.hvacCoverageRatio * 100), t.observationCount, t.calibrationTripCount, t.modelVersion));
        distValueRef[0] = addDetailRow(box, "Kalibrasyon Dağılımı (LOOCV)", "Yükleniyor...");

        return new AlertDialog.Builder(this)
                .setTitle("Yolculuk Verimlilik Detayı")
                .setView(scroll)
                .setPositiveButton("Kapat", null)
                .show();
    }

    private TextView addDetailRow(LinearLayout parent, String label, String value) {
        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(getColor(R.color.text_muted));
        lbl.setTextSize(11f);
        lbl.setPadding(0, dp(6), 0, 0);
        parent.addView(lbl);

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(getColor(R.color.text_primary));
        val.setTextSize(13f);
        val.setTypeface(null, Typeface.BOLD);
        parent.addView(val);
        return val;
    }

    private void showBackendSettingsDialog() {
        if (isFinishing() || isDestroyed()) return;

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(12));

        TextView desc = new TextView(this);
        desc.setText("Cloudflare Workers yolculuk sunucunuzun HTTPS adresini ve salt okunur API erişim anahtarını girin. Bu bilgiler şifreli yerel depoda saklanır; Togg ID oturumunuz sunucuya gönderilmez.");
        desc.setTextColor(getColor(R.color.text_secondary));
        desc.setTextSize(12f);
        desc.setPadding(0, 0, 0, dp(10));
        form.addView(desc);

        TextView urlLabel = new TextView(this);
        urlLabel.setText("Sunucu Adresi (HTTPS)");
        urlLabel.setTextColor(getColor(R.color.text_muted));
        urlLabel.setTextSize(11.5f);
        form.addView(urlLabel);

        final EditText etUrl = new EditText(this);
        etUrl.setSingleLine(true);
        etUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etUrl.setHint("https://togg-trip-efficiency.ornek.workers.dev");
        etUrl.setText(storage.getTripBackendUrl());
        form.addView(etUrl);

        TextView tokenLabel = new TextView(this);
        tokenLabel.setText("Salt Okunur API Erişim Anahtarı");
        tokenLabel.setTextColor(getColor(R.color.text_muted));
        tokenLabel.setTextSize(11.5f);
        tokenLabel.setPadding(0, dp(10), 0, 0);
        form.addView(tokenLabel);

        final EditText etToken = new EditText(this);
        etToken.setSingleLine(true);
        etToken.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etToken.setHint("TRIP_API_TOKEN");
        etToken.setText(storage.getTripBackendToken());
        form.addView(etToken);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Yolculuk Sunucusu Ayarları")
                .setView(form)
                .setPositiveButton(R.string.btn_save, null)
                .setNeutralButton("Temizle", (d, w) -> {
                    storage.setTripBackendUrl("");
                    storage.setTripBackendToken("");
                    renderUnconfiguredState();
                    Toast.makeText(this, "Yolculuk sunucusu bilgileri temizlendi.", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String validUrl = TripBackendApiClient.normalizeAndValidateBaseUrl(etUrl.getText().toString());
                String rawTok = etToken.getText().toString().trim();
                if (rawTok.length() < 12) {
                    etToken.setError("API anahtarı en az 12 karakter olmalıdır.");
                    Toast.makeText(this, "API anahtarı en az 12 karakter olmalıdır.", Toast.LENGTH_LONG).show();
                    return;
                }
                storage.setTripBackendUrl(validUrl);
                storage.setTripBackendToken(rawTok);
                Toast.makeText(this, "Yolculuk sunucusu ayarları kaydedildi.", Toast.LENGTH_SHORT).show();
                dialog.dismiss();
                refreshTrips();
            } catch (IllegalArgumentException err) {
                etUrl.setError(err.getMessage());
                Toast.makeText(this, err.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
