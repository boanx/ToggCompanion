package com.togg.companion.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.togg.companion.R;
import com.togg.companion.core.CostOverviewRecord;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.remote.TripBackendApiClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Cloud consumption cost tracking screen backed by Cloudflare Workers + D1.
 * Supports daily cost rollups from live odometer/trip telemetry, weekly Drive JSON import,
 * manual invoice entry/deletion, and future-ready home AC tariff settings.
 */
public final class CostTrackingActivity extends Activity {
    private static final Locale TR = new Locale("tr", "TR");
    private static final int REQ_PICK_JSON = 5201;
    private static final int MAX_IMPORT_BYTES = 262_144;

    private SecureTokenStorage storage;
    private TripBackendApiClient client;

    private TextView tvStatus;
    private LinearLayout contentContainer;
    private Button btnRefresh;
    private int selectedDays = 30;
    private boolean loading;
    private CostOverviewRecord latestOverview;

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
            refreshCosts();
        } else {
            renderUnconfiguredState();
        }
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
        topBar.addView(btnBack, new LinearLayout.LayoutParams(dp(76), dp(40)));

        TextView title = new TextView(this);
        title.setText("Tüketim Maliyeti");
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(19f);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(12), 0, dp(8), 0);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnTariff = styledOutlineButton("Tarife", R.color.accent_togg);
        btnTariff.setTextSize(12f);
        btnTariff.setOnClickListener(v -> showSettingsDialog());
        topBar.addView(btnTariff, new LinearLayout.LayoutParams(dp(76), dp(40)));

        outer.addView(topBar);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setBackgroundResource(R.drawable.tile_bg);
        statusRow.setPadding(dp(14), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(12);
        stLp.bottomMargin = dp(10);
        statusRow.setLayoutParams(stLp);

        tvStatus = new TextView(this);
        tvStatus.setText("Maliyet verileri hazırlanıyor...");
        tvStatus.setTextColor(getColor(R.color.accent_togg));
        tvStatus.setTextSize(12f);
        tvStatus.setTypeface(null, Typeface.BOLD);
        statusRow.addView(tvStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnRefresh = styledOutlineButton("Yenile", R.color.text_primary);
        btnRefresh.setTextSize(11.5f);
        btnRefresh.setOnClickListener(v -> refreshCosts());
        statusRow.addView(btnRefresh, new LinearLayout.LayoutParams(dp(70), dp(34)));

        outer.addView(statusRow);

        // Period selector row
        HorizontalScrollView periodScroll = new HorizontalScrollView(this);
        periodScroll.setFillViewport(true);
        periodScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams perLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        perLp.bottomMargin = dp(10);
        periodScroll.setLayoutParams(perLp);

        LinearLayout periodRow = new LinearLayout(this);
        periodRow.setOrientation(LinearLayout.HORIZONTAL);

        int[] daysOpts = {7, 30, 90, 180, 365, 3650};
        String[] dayLabels = {"7 Gün", "30 Gün", "90 Gün", "180 Gün", "365 Gün", "Tümü"};
        Button[] dayButtons = new Button[daysOpts.length];
        for (int i = 0; i < daysOpts.length; i++) {
            final int dVal = daysOpts[i];
            Button b = styledOutlineButton(dayLabels[i],
                    dVal == selectedDays ? R.color.accent_togg : R.color.text_secondary);
            b.setTextSize(11.5f);
            b.setSingleLine(true);
            b.setPadding(dp(10), 0, dp(10), 0);
            dayButtons[i] = b;
            b.setOnClickListener(v -> {
                selectedDays = dVal;
                for (int j = 0; j < dayButtons.length; j++) {
                    dayButtons[j].setTextColor(getColor(daysOpts[j] == selectedDays
                            ? R.color.accent_togg : R.color.text_secondary));
                }
                refreshCosts();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36), 1f);
            if (i < daysOpts.length - 1) lp.setMarginEnd(dp(6));
            periodRow.addView(b, lp);
        }
        periodScroll.addView(periodRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        outer.addView(periodScroll);

        // Action row: + Fatura Ekle & JSON İçe Aktar
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.bottomMargin = dp(12);
        actionRow.setLayoutParams(actLp);

        Button btnAdd = new Button(this);
        btnAdd.setText("+ Fatura Ekle");
        btnAdd.setAllCaps(false);
        btnAdd.setTextSize(12.5f);
        btnAdd.setTypeface(null, Typeface.BOLD);
        btnAdd.setTextColor(getColor(R.color.white));
        btnAdd.setBackgroundResource(R.drawable.btn_gradient);
        btnAdd.setOnClickListener(v -> showAddInvoiceDialog());
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        addLp.setMarginEnd(dp(8));
        actionRow.addView(btnAdd, addLp);

        Button btnImport = styledOutlineButton("JSON İçe Aktar", R.color.accent_togg);
        btnImport.setTextSize(12.5f);
        btnImport.setOnClickListener(v -> launchJsonPicker());
        actionRow.addView(btnImport, new LinearLayout.LayoutParams(0, dp(40), 1f));

        outer.addView(actionRow);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(contentContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        outer.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return outer;
    }

    private void renderUnconfiguredState() {
        tvStatus.setText("Bulut kurulumu bekleniyor");
        contentContainer.removeAllViews();
        LinearLayout card = makeCard();
        TextView msg = makeText("Önce Bulut Yolculuklar ekranından Cloudflare sunucu bağlantısını tamamlayın.",
                R.color.text_secondary, 13.5f, false);
        card.addView(msg);
        Button openTrips = new Button(this);
        openTrips.setText("Bulut Kurulumunu Aç");
        openTrips.setAllCaps(false);
        openTrips.setTextColor(getColor(R.color.white));
        openTrips.setBackgroundResource(R.drawable.btn_gradient);
        openTrips.setOnClickListener(v -> {
            startActivity(new Intent(this, TripHistoryActivity.class));
            finish();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = dp(12);
        card.addView(openTrips, lp);
        contentContainer.addView(card);
    }

    private void refreshCosts() {
        if (loading) return;
        if (!storage.hasTripBackendConfig()) {
            renderUnconfiguredState();
            return;
        }
        loading = true;
        btnRefresh.setEnabled(false);
        tvStatus.setText("Yükleniyor...");
        client.fetchCostOverview(selectedDays, new TripBackendApiClient.CostOverviewCallback() {
            @Override public void onSuccess(CostOverviewRecord overview) {
                runOnUiThread(() -> {
                    loading = false;
                    btnRefresh.setEnabled(true);
                    latestOverview = overview;
                    renderOverview(overview);
                });
            }

            @Override public void onError(String message) {
                runOnUiThread(() -> {
                    loading = false;
                    btnRefresh.setEnabled(true);
                    tvStatus.setText("Yüklenemedi");
                    Toast.makeText(CostTrackingActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void renderOverview(CostOverviewRecord data) {
        String odoSrc = "live_cloud".equals(data.odometerSource) ? "Canlı Bulut"
                : "anchor".equals(data.odometerSource) ? "JSON Çapası" : "Yok";
        if (data.currentOdometerKm != null) {
            tvStatus.setText(String.format(TR, "Sayaç: %.0f km (%s)", data.currentOdometerKm, odoSrc));
        } else {
            tvStatus.setText("Bulut bağlı · Sayaç bekleniyor");
        }

        contentContainer.removeAllViews();

        // 2x2 KPI Grid (all bound to the selected timespan period)
        CostOverviewRecord.PeriodSummary period = data.period;
        boolean hasPeriodInvoices = period.totalTry > 0 || selectedDays >= 3650;
        String totalValue = hasPeriodInvoices
                ? fmtTry(period.totalTry)
                : (period.estimatedCostTry > 0 ? "~" + fmtTry(period.estimatedCostTry) : fmtTry(0));
        String totalSub = hasPeriodInvoices
                ? String.format(TR, "%d fatura · %.1f kWh%s",
                        period.energyInvoiceCount,
                        period.invoicedKwh,
                        period.unmatchedChargingKwh >= 1.0
                                ? String.format(TR, " (+%.0f bekleyen)", period.unmatchedChargingKwh)
                                : "")
                : "Dönemde fatura yok (tahmini)";

        String perKmVal = period.costPerKmTry != null
                ? String.format(TR, "%.2f TL/km", period.costPerKmTry)
                : (period.estimatedCostPerKmTry != null
                        ? String.format(TR, "~%.2f TL/km", period.estimatedCostPerKmTry)
                        : "—");
        String perKmSub = period.costPerKmTry != null
                ? (period.avgKwhPer100Km != null
                        ? String.format(TR, "Ort. %.1f kWh/100km", period.avgKwhPer100Km)
                        : "Sayaç bekleniyor")
                : (period.avgKwhPer100Km != null
                        ? String.format(TR, "Tahmini · %.1f kWh/100km", period.avgKwhPer100Km)
                        : "Tahmini tüketim");

        double unitPrice = period.blendedTryPerKwh != null ? period.blendedTryPerKwh : period.effectiveTryPerKwh;
        String unitSub = period.blendedTryPerKwh == null
                ? "Genel ort. (fatura yok)"
                : (period.idleFeesTry > 0 ? "İşgaliye: " + fmtTry(period.idleFeesTry) : "İşgaliye yok");

        String periodTitle = selectedDays >= 3650 ? "Dönem (Tümü)" : "Son " + selectedDays + " Gün";
        String periodSub = String.format(TR, "%.0f km · %.1f kWh%s",
                period.distanceKm,
                period.consumedKwh,
                period.untrackedDistanceKm >= 2.0
                        ? String.format(TR, " · +%.0f sayaçtan", period.untrackedDistanceKm)
                        : "");

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(makeKpiTile("Toplam Maliyet", totalValue, totalSub), kpiLp(true));
        row1.addView(makeKpiTile("Gerçek TL / km", perKmVal, perKmSub), kpiLp(false));
        contentContainer.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = dp(8);
        r2Lp.bottomMargin = dp(12);
        row2.setLayoutParams(r2Lp);
        row2.addView(makeKpiTile("Ort. Birim Fiyat", String.format(TR, "%.2f TL/kWh", unitPrice), unitSub), kpiLp(true));
        row2.addView(makeKpiTile(periodTitle, fmtTry(period.estimatedCostTry), periodSub), kpiLp(false));
        contentContainer.addView(row2);

        // Providers Card (period-scoped)
        List<CostOverviewRecord.ProviderSummary> providers =
                !period.providers.isEmpty() || selectedDays < 3650 ? period.providers : data.providers;
        if (!providers.isEmpty()) {
            LinearLayout provCard = makeCard();
            provCard.addView(makeText("Sağlayıcı Karşılaştırması", R.color.accent_togg, 13.5f, true));
            for (CostOverviewRecord.ProviderSummary p : providers) {
                LinearLayout line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setPadding(0, dp(7), 0, dp(4));
                line.addView(makeText(p.provider + " (" + p.count + ")", R.color.text_primary, 12.5f, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                String right = p.avgTryPerKwh != null
                        ? String.format(TR, "%s · %.2f TL/kWh", fmtTry(p.totalTry), p.avgTryPerKwh)
                        : fmtTry(p.totalTry);
                line.addView(makeText(right, R.color.text_secondary, 12f, false));
                provCard.addView(line);
            }
            contentContainer.addView(provCard);
        }

        // Daily breakdown Card
        LinearLayout dailyCard = makeCard();
        dailyCard.addView(makeText("Günlük Tüketim ve Maliyet", R.color.accent_togg, 13.5f, true));
        if (data.daily.isEmpty()) {
            TextView empty = makeText("Seçili dönemde günlük tüketim kaydı yok.", R.color.text_secondary, 12.5f, false);
            empty.setPadding(0, dp(8), 0, 0);
            dailyCard.addView(empty);
        } else {
            int maxDaily = Math.min(data.daily.size(), 45);
            for (int i = 0; i < maxDaily; i++) {
                CostOverviewRecord.DailyEntry d = data.daily.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, dp(7), 0, dp(7));
                String left = d.date + (d.distanceKm > 0 ? String.format(TR, "  ·  %.1f km", d.distanceKm) : "");
                row.addView(makeText(left, R.color.text_primary, 12.5f, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                boolean isEstOrBlended = "estimated".equals(d.kwhSource) || "blended".equals(d.kwhSource);
                StringBuilder right = new StringBuilder();
                if (d.estimatedCostTry > 0) {
                    if (isEstOrBlended) right.append("~");
                    right.append(fmtTry(d.estimatedCostTry));
                }
                if (d.invoicedTry > 0) {
                    if (right.length() > 0) right.append(" | ");
                    right.append("Fatura ").append(fmtTry(d.invoicedTry));
                }
                if (right.length() == 0) right.append("—");
                row.addView(makeText(right.toString(),
                        d.invoicedTry > 0 ? R.color.status_green : R.color.text_secondary, 11.5f, false));
                dailyCard.addView(row);
            }
        }
        contentContainer.addView(dailyCard);

        // Invoices Card
        LinearLayout invCard = makeCard();
        invCard.addView(makeText("Şarj Faturaları (" + data.invoices.size() + ")", R.color.accent_togg, 13.5f, true));
        if (data.invoices.isEmpty()) {
            TextView empty = makeText("Henüz şarj faturası yüklenmedi. JSON İçe Aktar ile haftalık özeti yükleyebilirsiniz.",
                    R.color.text_secondary, 12.5f, false);
            empty.setPadding(0, dp(8), 0, 0);
            invCard.addView(empty);
        } else {
            int maxInv = Math.min(data.invoices.size(), 60);
            for (int i = 0; i < maxInv; i++) {
                CostOverviewRecord.InvoiceEntry inv = data.invoices.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(8), 0, dp(8));
                row.setClickable(true);
                row.setLongClickable(true);
                row.setFocusable(true);
                row.setOnLongClickListener(v -> {
                    DriveCloudSectionsController.showInvoiceContextMenu(
                            CostTrackingActivity.this, client, inv, this::refreshCosts);
                    return true;
                });

                LinearLayout leftCol = new LinearLayout(this);
                leftCol.setOrientation(LinearLayout.VERTICAL);
                leftCol.addView(makeText(inv.provider + " · " + inv.typeLabelTr(), R.color.text_primary, 12.5f, true));
                String sub = (inv.chargedDate.isEmpty() ? "Tarihsiz" : inv.chargedDate)
                        + (inv.kwh > 0 ? String.format(TR, " · %.2f kWh", inv.kwh) : "")
                        + (inv.invoiceNo.isEmpty() ? "" : " · " + inv.invoiceNo);
                leftCol.addView(makeText(sub, R.color.text_secondary, 11f, false));
                row.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                String unit = inv.unitPriceTry != null ? String.format(TR, "\n%.2f TL/kWh", inv.unitPriceTry) : "";
                TextView rightTv = makeText(fmtTry(inv.totalTry) + unit, R.color.text_primary, 12f, true);
                rightTv.setGravity(Gravity.END);
                row.addView(rightTv);
                invCard.addView(row);
            }
            TextView hint = makeText("Düzenle, kopyala veya silmek için fatura satırına basılı tutun.", R.color.text_muted, 11f, false);
            hint.setPadding(0, dp(6), 0, 0);
            invCard.addView(hint);
        }
        contentContainer.addView(invCard);

        // Auto-detected charging sessions (when present)
        if (!data.chargingSessions.isEmpty()) {
            LinearLayout sessCard = makeCard();
            sessCard.addView(makeText("Algılanan Şarj Oturumları (" + data.chargingSessions.size() + ")",
                    R.color.accent_togg, 13.5f, true));
            for (CostOverviewRecord.ChargingSessionEntry s : data.chargingSessions) {
                String soc = (s.socStart != null ? Math.round(s.socStart) + "%" : "?")
                        + " → " + (s.socEnd != null ? Math.round(s.socEnd) + "%" : "?");
                String status = s.isHome ? "Ev AC · " + fmtTry(s.estimatedCostTry != null ? s.estimatedCostTry : 0)
                        : s.matchedInvoiceId != null ? "Fatura eşleşti" : "Fatura bekleniyor";
                TextView tv = makeText(String.format(TR, "%s · %s · %.1f kWh · %s",
                        s.chargedDate, soc, s.estimatedKwh, status),
                        s.matchedInvoiceId != null || s.isHome ? R.color.status_green : R.color.text_secondary,
                        12f, false);
                tv.setPadding(0, dp(6), 0, 0);
                sessCard.addView(tv);
            }
            contentContainer.addView(sessCard);
        }
    }

    private void confirmDeleteInvoice(CostOverviewRecord.InvoiceEntry inv) {
        new AlertDialog.Builder(this)
                .setTitle("Fatura Sil")
                .setMessage(inv.provider + " (" + fmtTry(inv.totalTry) + ") kaydı silinsin mi?")
                .setPositiveButton("Sil", (d, w) -> client.deleteInvoice(inv.id,
                        new TripBackendApiClient.SimpleActionCallback() {
                            @Override public void onSuccess() {
                                runOnUiThread(() -> {
                                    Toast.makeText(CostTrackingActivity.this, "Fatura silindi.", Toast.LENGTH_SHORT).show();
                                    refreshCosts();
                                });
                            }
                            @Override public void onError(String message) {
                                runOnUiThread(() -> Toast.makeText(CostTrackingActivity.this, message, Toast.LENGTH_LONG).show());
                            }
                        }))
                .setNegativeButton("Vazgeç", null)
                .show();
    }

    private void launchJsonPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain"});
        startActivityForResult(intent, REQ_PICK_JSON);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_JSON && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importJsonFromUri(data.getData());
        }
    }

    private void importJsonFromUri(Uri uri) {
        tvStatus.setText("JSON yükleniyor...");
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IllegalStateException("Dosya açılamadı.");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > MAX_IMPORT_BYTES) {
                        throw new IllegalArgumentException("JSON dosyası 256 KB sınırını aşıyor.");
                    }
                    out.write(buf, 0, n);
                }
                String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
                client.uploadInvoiceJson(json, new TripBackendApiClient.InvoiceImportCallback() {
                    @Override public void onSuccess(CostOverviewRecord.InvoiceImportResult result) {
                        runOnUiThread(() -> {
                            String msg = String.format(TR,
                                    "İçe aktarıldı: %d yeni, %d güncellenen, %d km çapası.",
                                    result.inserted, result.updated, result.anchorsUpserted);
                            Toast.makeText(CostTrackingActivity.this, msg, Toast.LENGTH_LONG).show();
                            refreshCosts();
                        });
                    }
                    @Override public void onError(String message) {
                        runOnUiThread(() -> {
                            tvStatus.setText("Yükleme başarısız");
                            Toast.makeText(CostTrackingActivity.this, message, Toast.LENGTH_LONG).show();
                        });
                    }
                });
            } catch (Exception err) {
                runOnUiThread(() -> {
                    tvStatus.setText("Dosya okunamadı");
                    Toast.makeText(CostTrackingActivity.this, err.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "togg-invoice-read").start();
    }

    private void showAddInvoiceDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(10), dp(20), dp(4));

        EditText etDate = makeInput("Tarih (YYYY-AA-GG)",
                new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()), InputType.TYPE_CLASS_TEXT);
        EditText etProvider = makeInput("Sağlayıcı (Trugo, Zeplin, ZES...)", "", InputType.TYPE_CLASS_TEXT);
        Spinner spType = new Spinner(this);
        String[] typeLabels = {"Şarj", "İşgaliye", "Hediye Kartı", "Ev Şarjı (AC)"};
        String[] typeValues = {"sarj", "isgaliye", "hediye_karti", "ev_sarji"};
        spType.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, typeLabels));
        EditText etInvoiceNo = makeInput("Fatura No (opsiyonel)", "", InputType.TYPE_CLASS_TEXT);
        EditText etKwh = makeInput("Enerji (kWh)", "0", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText etTry = makeInput("Tutar (TL)", "", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);

        form.addView(etDate);
        form.addView(etProvider);
        form.addView(spType);
        form.addView(etInvoiceNo);
        form.addView(etKwh);
        form.addView(etTry);

        new AlertDialog.Builder(this)
                .setTitle("Fatura / Şarj Kaydı Ekle")
                .setView(form)
                .setPositiveButton("Kaydet", (d, w) -> {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("tarih", etDate.getText().toString().trim());
                        body.put("saglayici", etProvider.getText().toString().trim());
                        body.put("tur", typeValues[spType.getSelectedItemPosition()]);
                        body.put("fatura_no", etInvoiceNo.getText().toString().trim());
                        body.put("kwh", parseDecimal(etKwh.getText().toString(), 0));
                        body.put("tutar_tl", parseDecimal(etTry.getText().toString(), 0));
                        body.put("kaynak", "Android uygulaması");
                        client.uploadInvoiceJson(body.toString(), new TripBackendApiClient.InvoiceImportCallback() {
                            @Override public void onSuccess(CostOverviewRecord.InvoiceImportResult result) {
                                runOnUiThread(() -> {
                                    Toast.makeText(CostTrackingActivity.this, "Fatura kaydedildi.", Toast.LENGTH_SHORT).show();
                                    refreshCosts();
                                });
                            }
                            @Override public void onError(String message) {
                                runOnUiThread(() -> Toast.makeText(CostTrackingActivity.this, message, Toast.LENGTH_LONG).show());
                            }
                        });
                    } catch (Exception err) {
                        Toast.makeText(this, "Lütfen geçerli değerler girin.", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private void showSettingsDialog() {
        CostOverviewRecord.CostSettings cur = latestOverview != null && latestOverview.settings != null
                ? latestOverview.settings
                : new CostOverviewRecord.CostSettings(false, 2.59, 10.0, 9.5, true, true);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(10), dp(20), dp(4));

        CheckBox cbHome = new CheckBox(this);
        cbHome.setText("Ev Şarjı (AC) otomatik hesaplama etkin");
        cbHome.setChecked(cur.homeChargingEnabled);

        CheckBox cbGifts = new CheckBox(this);
        cbGifts.setText("Hediye kartlarını toplama dahil et");
        cbGifts.setChecked(cur.includeGiftCards);

        CheckBox cbIdle = new CheckBox(this);
        cbIdle.setText("İşgaliye ücretlerini toplama dahil et");
        cbIdle.setChecked(cur.includeIdleFees);

        EditText etTariff = makeInput("Ev AC Tarifesi (TL/kWh)", String.valueOf(cur.homeTariffTryPerKwh),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText etLoss = makeInput("AC Şarj Kaybı (%)", String.valueOf(cur.homeAcLossPct),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText etFallback = makeInput("Varsayılan TL/kWh (fatura yokken)", String.valueOf(cur.fallbackTryPerKwh),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);

        form.addView(cbHome);
        form.addView(cbGifts);
        form.addView(cbIdle);
        form.addView(etTariff);
        form.addView(etLoss);
        form.addView(etFallback);

        new AlertDialog.Builder(this)
                .setTitle("Tarife ve Ev Şarjı Ayarları")
                .setView(form)
                .setPositiveButton("Kaydet", (d, w) -> {
                    CostOverviewRecord.CostSettings next = new CostOverviewRecord.CostSettings(
                            cbHome.isChecked(),
                            parseDecimal(etTariff.getText().toString(), cur.homeTariffTryPerKwh),
                            parseDecimal(etLoss.getText().toString(), cur.homeAcLossPct),
                            parseDecimal(etFallback.getText().toString(), cur.fallbackTryPerKwh),
                            cbGifts.isChecked(),
                            cbIdle.isChecked()
                    );
                    client.saveCostSettings(next, new TripBackendApiClient.CostSettingsCallback() {
                        @Override public void onSuccess(CostOverviewRecord.CostSettings saved) {
                            runOnUiThread(() -> {
                                Toast.makeText(CostTrackingActivity.this, "Tarife ayarları kaydedildi.", Toast.LENGTH_SHORT).show();
                                refreshCosts();
                            });
                        }
                        @Override public void onError(String message) {
                            runOnUiThread(() -> Toast.makeText(CostTrackingActivity.this, message, Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout makeKpiTile(String label, String value, String sub) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackgroundResource(R.drawable.tile_bg);
        tile.setPadding(dp(12), dp(10), dp(12), dp(10));
        tile.addView(makeText(label, R.color.text_muted, 11f, false));
        TextView valTv = makeText(value, R.color.text_primary, 16f, true);
        valTv.setPadding(0, dp(3), 0, dp(2));
        tile.addView(valTv);
        tile.addView(makeText(sub, R.color.text_secondary, 10.5f, false));
        return tile;
    }

    private LinearLayout.LayoutParams kpiLp(boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (left) lp.setMarginEnd(dp(4));
        else lp.setMarginStart(dp(4));
        return lp;
    }

    private TextView makeText(String text, int colorRes, float sizeSp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(getColor(colorRes));
        tv.setTextSize(sizeSp);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private EditText makeInput(String hint, String value, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value);
        et.setInputType(inputType);
        et.setSingleLine(true);
        return et;
    }

    private Button styledOutlineButton(String text, int colorRes) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(getColor(colorRes));
        b.setBackgroundResource(R.drawable.btn_outline);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(8), 0, dp(8), 0);
        return b;
    }

    private String fmtTry(double val) {
        return String.format(TR, "%,.2f TL", val);
    }

    private double parseDecimal(String raw, double fallback) {
        try {
            return Double.parseDouble(raw.trim().replace(',', '.'));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
