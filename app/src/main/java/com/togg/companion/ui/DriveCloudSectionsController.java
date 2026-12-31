package com.togg.companion.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.togg.companion.R;
import com.togg.companion.core.AppLog;
import com.togg.companion.core.CostOverviewRecord;
import com.togg.companion.core.TripEfficiencyRecord;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.remote.TripBackendApiClient;
import com.togg.companion.service.DriveWatchSyncJobService;
import com.togg.companion.widget.ToggAppWidgetProvider;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Renders the inline collapsible "Yolculuklar" and "Tüketim Maliyeti" sections
 * inside the Sürüş tab. No configuration forms or input buttons live in these menus;
 * all setup, tariff, manual add, and JSON import controls live in Ayarlar (⚙).
 */
final class DriveCloudSectionsController {
    private static final Locale TR = new Locale("tr", "TR");
    private static final int[] PERIOD_DAYS = {7, 30, 90, 180, 365, 3650};
    private static final String[] PERIOD_LABELS = {"7 Gün", "30 Gün", "90 Gün", "180 Gün", "365 Gün", "Tümü"};
    private static final String[] INVOICE_TYPE_LABELS = {"Şarj", "İşgaliye", "Hediye Kartı", "Ev Şarjı (AC)"};
    private static final String[] INVOICE_TYPE_VALUES = {"sarj", "isgaliye", "hediye_karti", "ev_sarji"};

    private final Activity activity;
    private final SecureTokenStorage storage;
    private final TripBackendApiClient client;
    private final LinearLayout root;

    // Collapsible Yolculuklar
    private boolean tripsExpanded = false;
    private boolean tripsLoadedOnce = false;
    private boolean tripsLoading = false;
    private boolean tripsDirty = false;
    private TextView tvTripsBadge;
    private TextView tvTripsChevron;
    private LinearLayout tripsBody;
    private TextView tvTripsStatus;
    private LinearLayout tripsList;
    private TripEfficiencyRecord.BackendPollerStatus latestStatus;

    // Collapsible Tüketim Maliyeti
    private boolean costsExpanded = false;
    private boolean costsLoadedOnce = false;
    private boolean costsLoading = false;
    private boolean costsDirty = false;
    private int selectedDays = 30;
    private TextView tvCostsBadge;
    private TextView tvCostsChevron;
    private LinearLayout costsBody;
    private TextView tvCostsStatus;
    private LinearLayout costsPeriodRow;
    private LinearLayout costsContent;
    private CostOverviewRecord latestOverview;

    DriveCloudSectionsController(Activity activity, SecureTokenStorage storage,
                                 TripBackendApiClient client, LinearLayout root) {
        this.activity = activity;
        this.storage = storage;
        this.client = client;
        this.root = root;
        buildLayout();
    }

    CostOverviewRecord.CostSettings getCachedCostSettings() {
        return latestOverview != null ? latestOverview.settings : null;
    }

    void onPullToRefresh() {
        if (tripsExpanded) {
            fetchTrips(true);
        } else {
            tripsDirty = true;
        }
        if (costsExpanded) {
            fetchCosts();
        } else {
            costsDirty = true;
        }
    }

    void onSettingsChanged() {
        tripsDirty = true;
        costsDirty = true;
        if (tripsExpanded) fetchTrips();
        if (costsExpanded) fetchCosts();
    }

    void refreshCostsSection() {
        costsDirty = true;
        if (costsExpanded) fetchCosts();
    }

    void refreshTripsSection() {
        tripsDirty = true;
        if (tripsExpanded) fetchTrips();
    }

    private void buildLayout() {
        if (root == null) return;
        root.removeAllViews();

        // Section 1: Yolculuklar
        LinearLayout tripsCard = makeCard(R.drawable.card_bg_blue);
        LinearLayout tripsHeader = new LinearLayout(activity);
        tripsHeader.setOrientation(LinearLayout.HORIZONTAL);
        tripsHeader.setGravity(Gravity.CENTER_VERTICAL);
        tripsHeader.setClickable(true);
        tripsHeader.setFocusable(true);
        tripsHeader.setPadding(0, dp(2), 0, dp(2));

        TextView tripsTitle = makeText("Yolculuklar", R.color.text_primary, 15f, true);
        tripsHeader.addView(tripsTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvTripsBadge = makeText("—", R.color.accent_togg, 11f, true);
        tvTripsBadge.setBackgroundResource(R.drawable.badge_pill);
        tvTripsBadge.setPadding(dp(10), dp(3), dp(10), dp(3));
        tripsHeader.addView(tvTripsBadge);

        tvTripsChevron = makeText("▾", R.color.text_secondary, 16f, true);
        tvTripsChevron.setPadding(dp(10), 0, dp(2), 0);
        tripsHeader.addView(tvTripsChevron);
        tripsCard.addView(tripsHeader);

        tripsBody = new LinearLayout(activity);
        tripsBody.setOrientation(LinearLayout.VERTICAL);
        tripsBody.setVisibility(View.GONE);
        tripsBody.setPadding(0, dp(10), 0, 0);

        tvTripsStatus = makeText("", R.color.text_secondary, 12f, false);
        tvTripsStatus.setPadding(0, 0, 0, dp(8));
        tripsBody.addView(tvTripsStatus);

        tripsList = new LinearLayout(activity);
        tripsList.setOrientation(LinearLayout.VERTICAL);
        tripsBody.addView(tripsList);
        tripsCard.addView(tripsBody);

        tripsHeader.setOnClickListener(v -> {
            tripsExpanded = !tripsExpanded;
            tripsBody.setVisibility(tripsExpanded ? View.VISIBLE : View.GONE);
            tvTripsChevron.setText(tripsExpanded ? "▴" : "▾");
            if (tripsExpanded && (!tripsLoadedOnce || tripsDirty)) {
                fetchTrips();
            }
        });
        root.addView(tripsCard);

        // Section 2: Tüketim Maliyeti
        LinearLayout costsCard = makeCard(R.drawable.card_bg);
        LinearLayout costsHeader = new LinearLayout(activity);
        costsHeader.setOrientation(LinearLayout.HORIZONTAL);
        costsHeader.setGravity(Gravity.CENTER_VERTICAL);
        costsHeader.setClickable(true);
        costsHeader.setFocusable(true);
        costsHeader.setPadding(0, dp(2), 0, dp(2));

        TextView costsTitle = makeText("Tüketim Maliyeti", R.color.text_primary, 15f, true);
        costsHeader.addView(costsTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvCostsBadge = makeText("—", R.color.accent_togg, 11f, true);
        tvCostsBadge.setBackgroundResource(R.drawable.badge_pill);
        tvCostsBadge.setPadding(dp(10), dp(3), dp(10), dp(3));
        costsHeader.addView(tvCostsBadge);

        tvCostsChevron = makeText("▾", R.color.text_secondary, 16f, true);
        tvCostsChevron.setPadding(dp(10), 0, dp(2), 0);
        costsHeader.addView(tvCostsChevron);
        costsCard.addView(costsHeader);

        costsBody = new LinearLayout(activity);
        costsBody.setOrientation(LinearLayout.VERTICAL);
        costsBody.setVisibility(View.GONE);
        costsBody.setPadding(0, dp(10), 0, 0);

        tvCostsStatus = makeText("", R.color.text_secondary, 12f, false);
        tvCostsStatus.setPadding(0, 0, 0, dp(8));
        costsBody.addView(tvCostsStatus);

        HorizontalScrollView periodScroll = new HorizontalScrollView(activity);
        periodScroll.setFillViewport(true);
        periodScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.bottomMargin = dp(10);

        costsPeriodRow = new LinearLayout(activity);
        costsPeriodRow.setOrientation(LinearLayout.HORIZONTAL);
        costsPeriodRow.setBackgroundResource(R.drawable.tile_bg);
        costsPeriodRow.setPadding(dp(3), dp(3), dp(3), dp(3));
        periodScroll.addView(costsPeriodRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        costsBody.addView(periodScroll, pLp);
        buildPeriodPills();

        costsContent = new LinearLayout(activity);
        costsContent.setOrientation(LinearLayout.VERTICAL);
        costsBody.addView(costsContent);
        costsCard.addView(costsBody);

        costsHeader.setOnClickListener(v -> {
            costsExpanded = !costsExpanded;
            costsBody.setVisibility(costsExpanded ? View.VISIBLE : View.GONE);
            tvCostsChevron.setText(costsExpanded ? "▴" : "▾");
            if (costsExpanded && (!costsLoadedOnce || costsDirty)) {
                fetchCosts();
            }
        });
        root.addView(costsCard);
    }

    private void buildPeriodPills() {
        if (costsPeriodRow == null) return;
        costsPeriodRow.removeAllViews();
        for (int i = 0; i < PERIOD_DAYS.length; i++) {
            final int days = PERIOD_DAYS[i];
            boolean active = days == selectedDays;
            TextView pill = new TextView(activity);
            pill.setText(PERIOD_LABELS[i]);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine(true);
            pill.setTextSize(11.5f);
            pill.setPadding(dp(10), 0, dp(10), 0);
            pill.setTextColor(activity.getColor(active ? R.color.accent_togg : R.color.text_secondary));
            pill.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            pill.setBackgroundResource(active ? R.drawable.tab_selected_bg : android.R.color.transparent);
            pill.setClickable(true);
            pill.setFocusable(true);
            pill.setOnClickListener(v -> {
                if (selectedDays == days) return;
                selectedDays = days;
                buildPeriodPills();
                fetchCosts();
            });
            costsPeriodRow.addView(pill, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(34), 1f));
        }
    }

    private void fetchTrips() {
        fetchTrips(false);
    }

    private void fetchTrips(boolean forceRefresh) {
        if (tripsLoading) return;
        if (!storage.hasTripBackendConfig()) {
            tripsLoadedOnce = true;
            tripsDirty = false;
            tvTripsBadge.setText("Kurulum yok");
            tvTripsStatus.setText("Bulut bağlantısı üstteki Ayarlar (⚙) ekranından yapılandırılır.");
            tripsList.removeAllViews();
            return;
        }
        tripsLoading = true;
        tvTripsStatus.setText("Yükleniyor...");
        client.fetchTrips(60, forceRefresh, new TripBackendApiClient.TripListCallback() {
            @Override
            public void onSuccess(TripEfficiencyRecord.TripListPayload payload) {
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    tripsLoading = false;
                    tripsLoadedOnce = true;
                    tripsDirty = false;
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
                    ToggAppWidgetProvider.updateAllWidgets(activity);
                    DriveWatchSyncJobService.notifyListenersOnMainThread();
                    renderTrips(payload.trips, payload.status);
                });
            }

            @Override
            public void onError(String message) {
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    tripsLoading = false;
                    String clean = AppLog.userMessage(activity, "TRIPS_API", message,
                            "Yolculuk verileri alınamadı.");
                    tvTripsStatus.setText(clean);
                    tvTripsBadge.setText("Hata");
                });
            }
        });
    }

    private void renderTrips(List<TripEfficiencyRecord> trips,
                             TripEfficiencyRecord.BackendPollerStatus status) {
        tripsList.removeAllViews();
        int count = trips == null ? 0 : trips.size();
        tvTripsBadge.setText(count > 0 ? count + " kayıt" : "0 kayıt");

        boolean unconfigured = status != null
                && (!status.liveSecretsConfigured || "TOGG_AUTH_EXPIRED".equals(status.lastErrorCode));
        StringBuilder stLine = new StringBuilder();
        if (status != null) {
            stLine.append(status.formatSummaryTr());
            if (status.weeklyCurve != null && !status.weeklyCurve.weekKey.isEmpty()) {
                stLine.append(" · Eğri: Pzt 06:00 (").append(status.weeklyCurve.weekKey).append(")");
            } else {
                stLine.append(" · Eğri: Pzt 06:00");
            }
        }
        tvTripsStatus.setText(stLine.toString());

        if (unconfigured) {
            TextView notice = makeText(
                    "Bulut bağlantısı üstteki Ayarlar (⚙) ekranından yapılandırılır.",
                    R.color.status_amber, 12.5f, false);
            notice.setBackgroundResource(R.drawable.tile_bg);
            notice.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nLp.bottomMargin = dp(8);
            tripsList.addView(notice, nLp);
        }

        if (status != null && status.latestVehicle != null) {
            tripsList.addView(buildLatestSnapshotRow(status.latestVehicle));
        }

        if (trips == null || trips.isEmpty()) {
            if (!unconfigured) {
                TextView empty = makeText("Henüz kaydedilmiş yolculuk bulunmuyor.",
                        R.color.text_secondary, 12.5f, false);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(8), dp(14), dp(8), dp(10));
                tripsList.addView(empty);
            }
            return;
        }

        if (status != null && status.latestVehicle != null
                && "PARKED".equals(status.latestVehicle.drivingState)
                && Double.isFinite(status.latestVehicle.odometerKm)) {
            double[] firstBounds = TripEfficiencyRecord.parseOdoSegmentBoundsKm(trips.get(0).id);
            if (firstBounds != null) {
                double topGap = status.latestVehicle.odometerKm - firstBounds[1];
                if (topGap >= 1.0) {
                    tripsList.addView(buildOdoGapRow(topGap));
                }
            }
        }

        Double prevStartKm = null;
        for (TripEfficiencyRecord t : trips) {
            double[] bounds = TripEfficiencyRecord.parseOdoSegmentBoundsKm(t.id);
            if (bounds != null && prevStartKm != null) {
                double midGap = prevStartKm - bounds[1];
                if (midGap >= 1.0) {
                    tripsList.addView(buildOdoGapRow(midGap));
                }
            }
            if (bounds != null) {
                prevStartKm = bounds[0];
            }
            tripsList.addView(buildTripRow(t));
        }
    }

    private View buildOdoGapRow(double gapKm) {
        TextView tv = makeText(
                String.format(TR, "Telemetri kesintisi · +%.1f km (sayaçtan maliyete dahil edildi)", gapKm),
                R.color.text_muted, 11f, false);
        tv.setBackgroundResource(R.drawable.tile_bg);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setAlpha(0.75f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private View buildLatestSnapshotRow(TripEfficiencyRecord.LatestVehicleSnapshot snap) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.tile_bg);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        box.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(makeText("Son Bulut Ölçümü", R.color.accent_togg, 12f, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView state = makeText(snap.formatDrivingStateTr(),
                "DRIVING".equals(snap.drivingState) ? R.color.status_green : R.color.text_secondary,
                11f, true);
        header.addView(state);
        box.addView(header);

        StringBuilder l1 = new StringBuilder();
        if (snap.batterySoc != null) l1.append("%").append(snap.batterySoc);
        if (snap.estimatedRangeKm != null) {
            if (l1.length() > 0) l1.append(" · ");
            l1.append(snap.estimatedRangeKm).append(" km");
        }
        if (Double.isFinite(snap.odometerKm)) {
            if (l1.length() > 0) l1.append(" · ");
            l1.append(String.format(TR, "%.0f km top.", snap.odometerKm));
        }
        if (Double.isFinite(snap.outsideTempC)) {
            if (l1.length() > 0) l1.append(" · ");
            l1.append(String.format(TR, "Dış %.0f°C", snap.outsideTempC));
        }
        if (l1.length() > 0) {
            TextView tv = makeText(l1.toString(), R.color.text_primary, 12f, false);
            tv.setPadding(0, dp(3), 0, 0);
            box.addView(tv);
        }
        return box;
    }

    private View buildTripRow(final TripEfficiencyRecord t) {
        boolean scored = t.hasScore();
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundResource(R.drawable.tile_bg);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        row.setClickable(true);
        row.setFocusable(true);
        if (!scored) {
            row.setAlpha(0.52f);
        }
        row.setOnClickListener(v -> showTripDetailDialog(activity, t, latestStatus));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView dateTv = makeText(t.formatEndedDateTr(),
                scored ? R.color.text_primary : R.color.text_muted, 13f, true);
        header.addView(dateTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(activity);
        TripEfficiencyRecord.ScoreTier tier = TripEfficiencyRecord.resolveScoreTier(t.efficiencyScore);
        badge.setText(scored ? TripEfficiencyRecord.formatScorePercent(t.efficiencyScore) : t.dataStatusLabel);
        badge.setTextSize(scored ? 12.5f : 10.5f);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        applyScoreBadgeStyle(activity, badge, tier);
        header.addView(badge);
        row.addView(header);

        TextView metrics = makeText(String.format(TR, "%.1f km · %s · %.1f kWh/100 km",
                t.distanceKm, t.formatDurationTr(), t.actualConsumptionKwhPer100Km),
                scored ? R.color.accent_togg : R.color.text_muted, 12f, false);
        metrics.setPadding(0, dp(5), 0, dp(2));
        row.addView(metrics);

        row.addView(makeText(t.formatTemperatureSummaryTr(), R.color.text_muted, 11f, false));
        return row;
    }

    static void applyScoreBadgeStyle(Context ctx, TextView view, TripEfficiencyRecord.ScoreTier tier) {
        int bg;
        int stroke;
        int textColorRes;
        switch (tier) {
            case RED:
                bg = Color.parseColor("#38E6AFB4");
                stroke = Color.parseColor("#99E6AFB4");
                textColorRes = R.color.status_red;
                break;
            case AMBER:
                bg = Color.parseColor("#38E5CAA2");
                stroke = Color.parseColor("#99E5CAA2");
                textColorRes = R.color.status_amber;
                break;
            case BLUE:
                bg = Color.parseColor("#38ABCDEF");
                stroke = Color.parseColor("#99ABCDEF");
                textColorRes = R.color.accent_blue;
                break;
            case GREEN:
                bg = Color.parseColor("#38A8DCC8");
                stroke = Color.parseColor("#99A8DCC8");
                textColorRes = R.color.status_green;
                break;
            case GRAY:
            default:
                bg = Color.parseColor("#26303030");
                stroke = Color.parseColor("#555555");
                textColorRes = R.color.text_muted;
                break;
        }
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadius(Math.round(8 * ctx.getResources().getDisplayMetrics().density));
        drawable.setColor(bg);
        drawable.setStroke(Math.max(1, Math.round(ctx.getResources().getDisplayMetrics().density)), stroke);
        view.setBackground(drawable);
        view.setTextColor(ctx.getColor(textColorRes));
    }

    static void showTripDetailDialog(Activity activity, TripEfficiencyRecord t,
                                     TripEfficiencyRecord.BackendPollerStatus status) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        float d = activity.getResources().getDisplayMetrics().density;
        ScrollView scroll = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(activity.getColor(R.color.card_bg));
        box.setPadding(Math.round(20 * d), Math.round(18 * d), Math.round(20 * d), Math.round(16 * d));
        scroll.addView(box);

        LinearLayout scoreHero = new LinearLayout(activity);
        scoreHero.setOrientation(LinearLayout.VERTICAL);
        scoreHero.setGravity(Gravity.CENTER);
        scoreHero.setPadding(Math.round(14 * d), Math.round(14 * d), Math.round(14 * d), Math.round(14 * d));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.bottomMargin = Math.round(10 * d);
        scoreHero.setLayoutParams(sLp);

        TripEfficiencyRecord.ScoreTier tier = TripEfficiencyRecord.resolveScoreTier(t.efficiencyScore);
        TextView scoreNum = new TextView(activity);
        scoreNum.setText(t.hasScore() ? TripEfficiencyRecord.formatScorePercent(t.efficiencyScore) : t.dataStatusLabel);
        scoreNum.setTextSize(t.hasScore() ? 30f : 16f);
        scoreNum.setTypeface(null, Typeface.BOLD);
        scoreNum.setGravity(Gravity.CENTER);
        scoreNum.setPadding(Math.round(18 * d), Math.round(8 * d), Math.round(18 * d), Math.round(8 * d));
        applyScoreBadgeStyle(activity, scoreNum, tier);
        scoreHero.addView(scoreNum);

        TextView scoreCap = new TextView(activity);
        String capText;
        if (t.hasScore()) {
            capText = "Verimlilik Yüzdesi · Her Pazartesi 06:00 güncellenir";
        } else if ("Eksik telemetri".equals(t.dataStatusLabel)) {
            capText = "Sürüş sırasında araç telemetrisi yüklenmedi; mesafe ve maliyet sayaçtan korundu.";
        } else {
            capText = "Puan hesaplanmadı · Her Pazartesi 06:00 güncellenir";
        }
        scoreCap.setText(capText);
        scoreCap.setTextColor(activity.getColor(R.color.text_muted));
        scoreCap.setTextSize(11.5f);
        scoreCap.setPadding(0, Math.round(6 * d), 0, 0);
        scoreCap.setGravity(Gravity.CENTER);
        scoreHero.addView(scoreCap);
        box.addView(scoreHero);

        String speedText = Double.isFinite(t.avgSpeedKmh)
                ? String.format(TR, " · Ort. %.0f km/s", t.avgSpeedKmh) : "";
        String expectedText = Double.isFinite(t.expectedConsumptionKwhPer100Km)
                ? String.format(TR, " (Beklenen %.1f)", t.expectedConsumptionKwhPer100Km) : "";

        addDetailRow(activity, box, "Tarih", t.formatEndedDateTr());
        addDetailRow(activity, box, "Mesafe ve Süre",
                String.format(TR, "%.1f km · %s%s", t.distanceKm, t.formatDurationTr(), speedText));
        addDetailRow(activity, box, "Tüketim",
                String.format(TR, "%.1f kWh/100 km%s", t.actualConsumptionKwhPer100Km, expectedText));
        addDetailRow(activity, box, "Sıcaklık",
                t.formatTemperatureSummaryTr() + "\n" + t.formatCabinSummaryTr());
        if (t.hvacSummary != null && !t.hvacSummary.trim().isEmpty()) {
            addDetailRow(activity, box, "İklimlendirme", t.hvacSummary);
        }
        if (status != null && status.weeklyCurve != null && !status.weeklyCurve.weekKey.isEmpty()) {
            addDetailRow(activity, box, "Eğri Dönemi",
                    status.weeklyCurve.weekKey + " Pazartesi 06:00 (" + status.weeklyCurve.sampleCount + " örnek)");
        }

        new AlertDialog.Builder(activity)
                .setTitle("Yolculuk Özeti")
                .setView(scroll)
                .setPositiveButton("Kapat", null)
                .show();
    }

    private static void addDetailRow(Activity activity, LinearLayout parent, String label, String value) {
        float d = activity.getResources().getDisplayMetrics().density;
        TextView lbl = new TextView(activity);
        lbl.setText(label);
        lbl.setTextColor(activity.getColor(R.color.text_muted));
        lbl.setTextSize(11.5f);
        lbl.setPadding(0, Math.round(8 * d), 0, 0);
        parent.addView(lbl);

        TextView val = new TextView(activity);
        val.setText(value);
        val.setTextColor(activity.getColor(R.color.text_primary));
        val.setTextSize(14f);
        val.setTypeface(null, Typeface.BOLD);
        parent.addView(val);
    }

    private void fetchCosts() {
        if (costsLoading) return;
        if (!storage.hasTripBackendConfig()) {
            costsLoadedOnce = true;
            costsDirty = false;
            tvCostsBadge.setText("Kurulum yok");
            tvCostsStatus.setText("Bulut bağlantısı üstteki Ayarlar (⚙) ekranından yapılandırılır.");
            costsContent.removeAllViews();
            return;
        }
        costsLoading = true;
        tvCostsStatus.setText("Yükleniyor...");
        client.fetchCostOverview(selectedDays, new TripBackendApiClient.CostOverviewCallback() {
            @Override
            public void onSuccess(CostOverviewRecord overview) {
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    costsLoading = false;
                    costsLoadedOnce = true;
                    costsDirty = false;
                    latestOverview = overview;
                    renderCosts(overview);
                });
            }

            @Override
            public void onError(String message) {
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    costsLoading = false;
                    tvCostsStatus.setText(message);
                    tvCostsBadge.setText("Hata");
                });
            }
        });
    }

    private void renderCosts(CostOverviewRecord data) {
        costsContent.removeAllViews();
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

        tvCostsBadge.setText(totalValue);
        String odoText = data.currentOdometerKm != null
                ? String.format(TR, "Sayaç: %,.0f km", data.currentOdometerKm)
                : "Sayaç bekleniyor";
        String statusText = odoText + " · " + period.energyInvoiceCount + " fatura";
        if (period.untrackedDistanceKm >= 2.0) {
            statusText += String.format(TR, " · +%.0f km sayaçtan tamamlandı", period.untrackedDistanceKm);
        }
        tvCostsStatus.setText(statusText);

        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(makeKpiTile("Toplam Maliyet", totalValue, totalSub), kpiLp(true));
        row1.addView(makeKpiTile("Gerçek TL / km", perKmVal, perKmSub), kpiLp(false));
        costsContent.addView(row1);

        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = dp(8);
        r2Lp.bottomMargin = dp(10);
        row2.setLayoutParams(r2Lp);
        row2.addView(makeKpiTile("Ort. Birim Fiyat", String.format(TR, "%.2f TL/kWh", unitPrice), unitSub), kpiLp(true));
        row2.addView(makeKpiTile(periodTitle, fmtTry(period.estimatedCostTry), periodSub), kpiLp(false));
        costsContent.addView(row2);

        List<CostOverviewRecord.ProviderSummary> providers =
                !period.providers.isEmpty() || selectedDays < 3650 ? period.providers : data.providers;
        if (!providers.isEmpty()) {
            LinearLayout provBox = makeInnerSection();
            provBox.addView(makeText("Sağlayıcı Karşılaştırması", R.color.accent_togg, 12.5f, true));
            for (CostOverviewRecord.ProviderSummary p : providers) {
                LinearLayout line = new LinearLayout(activity);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setPadding(0, dp(6), 0, dp(2));
                line.addView(makeText(p.provider + " (" + p.count + ")", R.color.text_primary, 12f, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                String right = p.avgTryPerKwh != null
                        ? String.format(TR, "%s · %.2f TL/kWh", fmtTry(p.totalTry), p.avgTryPerKwh)
                        : fmtTry(p.totalTry);
                line.addView(makeText(right, R.color.text_secondary, 11.5f, false));
                provBox.addView(line);
            }
            costsContent.addView(provBox);
        }

        LinearLayout dailyBox = makeInnerSection();
        dailyBox.addView(makeText("Günlük Tüketim ve Maliyet", R.color.accent_togg, 12.5f, true));
        if (data.daily.isEmpty()) {
            TextView empty = makeText("Seçili dönemde günlük tüketim kaydı yok.", R.color.text_secondary, 12f, false);
            empty.setPadding(0, dp(6), 0, 0);
            dailyBox.addView(empty);
        } else {
            int maxDaily = Math.min(data.daily.size(), 45);
            for (int i = 0; i < maxDaily; i++) {
                CostOverviewRecord.DailyEntry d = data.daily.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, dp(6), 0, dp(5));
                String left = d.date + (d.distanceKm > 0 ? String.format(TR, " · %.1f km", d.distanceKm) : "");
                row.addView(makeText(left, R.color.text_primary, 12f, true),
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
                        d.invoicedTry > 0 ? R.color.status_green : R.color.text_secondary, 11f, false));
                dailyBox.addView(row);
            }
        }
        costsContent.addView(dailyBox);

        // Şarj Faturaları with long-press context menu (Düzenle / Kopyala / Sil / İptal)
        LinearLayout invBox = makeInnerSection();
        invBox.addView(makeText("Şarj Faturaları (" + data.invoices.size() + ")", R.color.accent_togg, 12.5f, true));
        if (data.invoices.isEmpty()) {
            TextView empty = makeText(
                    "Henüz fatura yüklenmedi. Fatura ekleme ve JSON içe aktarma Ayarlar (⚙) ekranındadır.",
                    R.color.text_secondary, 12f, false);
            empty.setPadding(0, dp(6), 0, 0);
            invBox.addView(empty);
        } else {
            int maxInv = Math.min(data.invoices.size(), 60);
            for (int i = 0; i < maxInv; i++) {
                final CostOverviewRecord.InvoiceEntry inv = data.invoices.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(8), 0, dp(8));
                row.setLongClickable(true);
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnLongClickListener(v -> {
                    showInvoiceContextMenu(activity, client, inv, this::fetchCosts);
                    return true;
                });

                LinearLayout leftCol = new LinearLayout(activity);
                leftCol.setOrientation(LinearLayout.VERTICAL);
                leftCol.addView(makeText(inv.provider + " · " + inv.typeLabelTr(), R.color.text_primary, 12f, true));
                String sub = (inv.chargedDate.isEmpty() ? "Tarihsiz" : inv.chargedDate)
                        + (inv.kwh > 0 ? String.format(TR, " · %.2f kWh", inv.kwh) : "")
                        + (inv.invoiceNo.isEmpty() ? "" : " · " + inv.invoiceNo);
                leftCol.addView(makeText(sub, R.color.text_secondary, 11f, false));
                row.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                String unit = inv.unitPriceTry != null ? String.format(TR, "\n%.2f TL/kWh", inv.unitPriceTry) : "";
                TextView rightTv = makeText(fmtTry(inv.totalTry) + unit, R.color.text_primary, 12f, true);
                rightTv.setGravity(Gravity.END);
                row.addView(rightTv);
                invBox.addView(row);
            }
            TextView hint = makeText("Düzenle, kopyala veya silmek için fatura satırına basılı tutun.",
                    R.color.text_muted, 11f, false);
            hint.setPadding(0, dp(4), 0, 0);
            invBox.addView(hint);
        }
        costsContent.addView(invBox);

        if (!data.chargingSessions.isEmpty()) {
            LinearLayout sessBox = makeInnerSection();
            sessBox.addView(makeText("Algılanan Şarj Oturumları (" + data.chargingSessions.size() + ")",
                    R.color.accent_togg, 12.5f, true));
            for (CostOverviewRecord.ChargingSessionEntry s : data.chargingSessions) {
                String soc = (s.socStart != null ? Math.round(s.socStart) + "%" : "?")
                        + " → " + (s.socEnd != null ? Math.round(s.socEnd) + "%" : "?");
                String status = s.isHome ? "Ev AC · " + fmtTry(s.estimatedCostTry != null ? s.estimatedCostTry : 0)
                        : s.matchedInvoiceId != null ? "Fatura eşleşti" : "Fatura bekleniyor";
                TextView tv = makeText(String.format(TR, "%s · %s · %.1f kWh · %s",
                        s.chargedDate, soc, s.estimatedKwh, status),
                        s.matchedInvoiceId != null || s.isHome ? R.color.status_green : R.color.text_secondary,
                        11.5f, false);
                tv.setPadding(0, dp(5), 0, 0);
                sessBox.addView(tv);
            }
            costsContent.addView(sessBox);
        }
    }

    static void showInvoiceContextMenu(Activity activity, TripBackendApiClient client,
                                       CostOverviewRecord.InvoiceEntry inv, Runnable onChanged) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        String[] options = {"Düzenle", "Kopyala", "Sil", "İptal"};
        new AlertDialog.Builder(activity)
                .setTitle(inv.provider + " · " + fmtTry(inv.totalTry))
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        showInvoiceFormDialog(activity, client, inv, "edit", onChanged);
                    } else if (which == 1) {
                        copyInvoiceSummaryToClipboard(activity, inv);
                        showInvoiceFormDialog(activity, client, inv, "copy", onChanged);
                    } else if (which == 2) {
                        confirmDeleteInvoice(activity, client, inv, onChanged);
                    } else {
                        dialog.dismiss();
                    }
                })
                .show();
    }

    private static void copyInvoiceSummaryToClipboard(Activity activity, CostOverviewRecord.InvoiceEntry inv) {
        try {
            String summary = String.format(TR, "%s | %s | %s | %.2f kWh | %.2f TL%s",
                    inv.chargedDate.isEmpty() ? "Tarihsiz" : inv.chargedDate,
                    inv.provider,
                    inv.typeLabelTr(),
                    inv.kwh,
                    inv.totalTry,
                    inv.invoiceNo.isEmpty() ? "" : " | No: " + inv.invoiceNo);
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Fatura Özeti", summary));
            }
        } catch (Exception ignored) {
        }
    }

    static void showInvoiceFormDialog(Activity activity, TripBackendApiClient client,
                                      CostOverviewRecord.InvoiceEntry existing,
                                      String mode, Runnable onChanged) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        boolean isEdit = "edit".equals(mode) && existing != null;
        boolean isCopy = "copy".equals(mode) && existing != null;
        float d = activity.getResources().getDisplayMetrics().density;

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Math.round(20 * d), Math.round(10 * d), Math.round(20 * d), Math.round(4 * d));

        String defaultDate = existing != null && !existing.chargedDate.isEmpty()
                ? existing.chargedDate
                : new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        EditText etDate = makeInput(activity, "Tarih (YYYY-AA-GG)", defaultDate, InputType.TYPE_CLASS_TEXT);
        EditText etProvider = makeInput(activity, "Sağlayıcı (Trugo, Zeplin, ZES...)",
                existing != null ? existing.provider : "", InputType.TYPE_CLASS_TEXT);
        Spinner spType = new Spinner(activity);
        spType.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, INVOICE_TYPE_LABELS));
        if (existing != null) {
            for (int i = 0; i < INVOICE_TYPE_VALUES.length; i++) {
                if (INVOICE_TYPE_VALUES[i].equals(existing.entryType)) {
                    spType.setSelection(i);
                    break;
                }
            }
        }
        EditText etInvoiceNo = makeInput(activity, "Fatura No (opsiyonel)",
                existing != null ? existing.invoiceNo : "", InputType.TYPE_CLASS_TEXT);
        EditText etKwh = makeInput(activity, "Enerji (kWh)",
                existing != null ? String.valueOf(existing.kwh) : "0",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText etTry = makeInput(activity, "Tutar (TL)",
                existing != null ? String.valueOf(existing.totalTry) : "",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);

        form.addView(etDate);
        form.addView(etProvider);
        form.addView(spType);
        form.addView(etInvoiceNo);
        form.addView(etKwh);
        form.addView(etTry);

        String title = isEdit ? "Faturayı Düzenle"
                : isCopy ? "Faturayı Kopyala"
                : "Fatura / Şarj Kaydı Ekle";
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(form)
                .setPositiveButton("Kaydet", (dlg, w) -> {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("tarih", etDate.getText().toString().trim());
                        body.put("saglayici", etProvider.getText().toString().trim());
                        body.put("tur", INVOICE_TYPE_VALUES[spType.getSelectedItemPosition()]);
                        body.put("fatura_no", etInvoiceNo.getText().toString().trim());
                        body.put("kwh", parseDecimal(etKwh.getText().toString(), 0));
                        body.put("tutar_tl", parseDecimal(etTry.getText().toString(), 0));
                        body.put("kaynak", "Android uygulaması");
                        if (isEdit) {
                            client.updateInvoice(existing.id, body.toString(),
                                    new TripBackendApiClient.SimpleActionCallback() {
                                        @Override public void onSuccess() {
                                            activity.runOnUiThread(() -> {
                                                Toast.makeText(activity, "Fatura güncellendi.", Toast.LENGTH_SHORT).show();
                                                if (onChanged != null) onChanged.run();
                                            });
                                        }
                                        @Override public void onError(String message) {
                                            activity.runOnUiThread(() ->
                                                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show());
                                        }
                                    });
                        } else {
                            if (isCopy) {
                                body.put("dedupKey", "copy:" + UUID.randomUUID().toString());
                            }
                            client.uploadInvoiceJson(body.toString(),
                                    new TripBackendApiClient.InvoiceImportCallback() {
                                        @Override public void onSuccess(CostOverviewRecord.InvoiceImportResult result) {
                                            activity.runOnUiThread(() -> {
                                                Toast.makeText(activity,
                                                        isCopy ? "Fatura kopyalandı." : "Fatura kaydedildi.",
                                                        Toast.LENGTH_SHORT).show();
                                                if (onChanged != null) onChanged.run();
                                            });
                                        }
                                        @Override public void onError(String message) {
                                            activity.runOnUiThread(() ->
                                                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show());
                                        }
                                    });
                        }
                    } catch (Exception err) {
                        Toast.makeText(activity, "Lütfen geçerli değerler girin.", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    static void confirmDeleteInvoice(Activity activity, TripBackendApiClient client,
                                     CostOverviewRecord.InvoiceEntry inv, Runnable onChanged) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new AlertDialog.Builder(activity)
                .setTitle("Fatura Sil")
                .setMessage(inv.provider + " (" + fmtTry(inv.totalTry) + ") kaydı silinsin mi?")
                .setPositiveButton("Sil", (d, w) -> client.deleteInvoice(inv.id,
                        new TripBackendApiClient.SimpleActionCallback() {
                            @Override public void onSuccess() {
                                activity.runOnUiThread(() -> {
                                    Toast.makeText(activity, "Fatura silindi.", Toast.LENGTH_SHORT).show();
                                    if (onChanged != null) onChanged.run();
                                });
                            }
                            @Override public void onError(String message) {
                                activity.runOnUiThread(() ->
                                        Toast.makeText(activity, message, Toast.LENGTH_LONG).show());
                            }
                        }))
                .setNegativeButton("İptal", null)
                .show();
    }

    static void showCostSettingsDialog(Activity activity, TripBackendApiClient client,
                                       CostOverviewRecord.CostSettings currentOrNull, Runnable onSaved) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        CostOverviewRecord.CostSettings cur = currentOrNull != null
                ? currentOrNull
                : new CostOverviewRecord.CostSettings(false, 2.59, 10.0, 9.5, true, true);
        float d = activity.getResources().getDisplayMetrics().density;

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Math.round(20 * d), Math.round(10 * d), Math.round(20 * d), Math.round(4 * d));

        CheckBox cbHome = new CheckBox(activity);
        cbHome.setText("Ev Şarjı (AC) otomatik hesaplama etkin");
        cbHome.setChecked(cur.homeChargingEnabled);

        CheckBox cbGifts = new CheckBox(activity);
        cbGifts.setText("Hediye kartlarını toplama dahil et");
        cbGifts.setChecked(cur.includeGiftCards);

        CheckBox cbIdle = new CheckBox(activity);
        cbIdle.setText("İşgaliye ücretlerini toplama dahil et");
        cbIdle.setChecked(cur.includeIdleFees);

        EditText etTariff = makeInput(activity, "Ev AC Tarifesi (TL/kWh)", String.valueOf(cur.homeTariffTryPerKwh),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText etLoss = makeInput(activity, "AC Şarj Kaybı (%)", String.valueOf(cur.homeAcLossPct),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText etFallback = makeInput(activity, "Varsayılan TL/kWh (fatura yokken)", String.valueOf(cur.fallbackTryPerKwh),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);

        form.addView(cbHome);
        form.addView(cbGifts);
        form.addView(cbIdle);
        form.addView(etTariff);
        form.addView(etLoss);
        form.addView(etFallback);

        new AlertDialog.Builder(activity)
                .setTitle("Tarife ve Ev Şarjı Ayarları")
                .setView(form)
                .setPositiveButton("Kaydet", (dlg, w) -> {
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
                            activity.runOnUiThread(() -> {
                                Toast.makeText(activity, "Tarife ayarları kaydedildi.", Toast.LENGTH_SHORT).show();
                                if (onSaved != null) onSaved.run();
                            });
                        }
                        @Override public void onError(String message) {
                            activity.runOnUiThread(() ->
                                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private LinearLayout makeCard(int bgRes) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(bgRes);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout makeInnerSection() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.tile_bg);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        box.setLayoutParams(lp);
        return box;
    }

    private LinearLayout makeKpiTile(String label, String value, String sub) {
        LinearLayout tile = new LinearLayout(activity);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackgroundResource(R.drawable.tile_bg);
        tile.setPadding(dp(12), dp(10), dp(12), dp(10));
        tile.addView(makeText(label, R.color.text_muted, 10.5f, false));
        TextView valTv = makeText(value, R.color.text_primary, 15.5f, true);
        valTv.setPadding(0, dp(3), 0, dp(2));
        tile.addView(valTv);
        tile.addView(makeText(sub, R.color.text_secondary, 10f, false));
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
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(activity.getColor(colorRes));
        tv.setTextSize(sizeSp);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private static EditText makeInput(Activity activity, String hint, String value, int inputType) {
        EditText et = new EditText(activity);
        et.setHint(hint);
        et.setText(value);
        et.setInputType(inputType);
        et.setSingleLine(true);
        return et;
    }

    static String fmtTry(double val) {
        return String.format(TR, "%,.2f TL", val);
    }

    private static double parseDecimal(String raw, double fallback) {
        try {
            return Double.parseDouble(raw.trim().replace(',', '.'));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
