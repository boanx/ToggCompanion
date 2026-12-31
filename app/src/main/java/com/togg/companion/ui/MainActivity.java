package com.togg.companion.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.Manifest;
import android.bluetooth.BluetoothDevice;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.content.Intent;
import android.content.ComponentName;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.graphics.Typeface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.location.Address;
import android.location.Geocoder;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RadioGroup;
import android.widget.RadioButton;

import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.togg.companion.R;
import com.togg.companion.core.ClimateControlStatus;
import com.togg.companion.core.DigitalKey;
import com.togg.companion.core.GezRouteBridge;
import com.togg.companion.core.DigitalKeyManager;
import com.togg.companion.core.TelemetryParser;
import com.togg.companion.core.TrumoreBridge;
import com.togg.companion.core.VehicleTelemetry;
import com.togg.companion.core.VehicleBleManager;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.data.TelemetryDatabaseHelper;
import com.togg.companion.core.CostOverviewRecord;
import com.togg.companion.data.remote.TripBackendApiClient;
import com.togg.companion.data.remote.TvaApiClient;
import com.togg.companion.data.remote.TvaClimateGrpcClient;
import com.togg.companion.core.AppLog;
import com.togg.companion.service.DriveWatchSyncJobService;
import com.togg.companion.wearable.WearSyncManager;
import com.togg.companion.widget.ToggAppWidgetProvider;

public final class MainActivity extends Activity {
    public static final String ACTION_WIDGET_REFRESH = "com.togg.companion.widget.OPEN_AND_REFRESH";

    private static MainActivity instance;

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        SecureTokenStorage prefs = new SecureTokenStorage(newBase);
        android.content.res.Configuration config = new android.content.res.Configuration(newBase.getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                | android.content.res.Configuration.UI_MODE_NIGHT_YES;
        super.attachBaseContext(newBase.createConfigurationContext(config));
    }

    public static MainActivity getInstance() {
        return instance;
    }

    public VehicleTelemetry getCurrentTelemetry() {
        return currentTelemetry;
    }

    private SecureTokenStorage storage;
    private TelemetryDatabaseHelper dbHelper;
    private TvaApiClient apiClient;
    private TvaClimateGrpcClient climateClient;
    private TripBackendApiClient tripBackendClient;
    private DriveCloudSectionsController driveCloudSectionsController;
    private String pendingProvisionVin = "";

    private SwipeRefreshLayout swipeRefresh;
    private ScrollView scrollRoot;
    private HorizontalScrollView tabScrollView;
    private View statusBarSpacer;
    private View navBarSpacer;

    // Header Views
    private TextView tvVehicleTitle;
    private TextView tvVehiclePlate;
    private TextView tvVehicleVin;
    private TextView tvAppRefreshTime;
    private TextView tvSyncStatus;

    // Tab Navigation Elements (5 visible tabs: Ana Sayfa, Araç, İklim, Sürüş, Harita)
    public static final String EXTRA_DIRECTIONS = "open_directions";
    private static final int TAB_HOME = 0;
    private static final int TAB_VEHICLE = 1;
    private static final int TAB_BATTERY = 1;
    private static final int TAB_AUX_BATTERY = 1;
    private static final int TAB_TIRES = 1;
    private static final int TAB_CLIMATE = 4;
    private static final int TAB_SECURITY = 1;
    private static final int TAB_DRIVE = 6;
    private static final int TAB_LOCATION = 7;
    private static final int TAB_DIRECTIONS = 8;
    private DirectionsPage directionsPage;
    private TextView[] tabButtons;
    private View[] tabPages;
    private int selectedTabIndex = 0;
    private android.window.OnBackInvokedCallback homeBackCallback;
    private boolean homeBackCallbackRegistered = false;

    // Page 0: Ana Sayfa
    private LinearLayout homeCardsContainer;
    private TextView btnCustomizeHome;
    private TextView tvHomeSummary;

    // Araç Tab: Batarya & Şarj
    private TextView tvBatterySoc;
    private TextView tvRangeKm;
    private TextView tvChargingStatus;
    private TextView tvChargeMode;
    private TextView tvChargePower;
    private TextView tvBatteryCapacity;
    private TextView tvLastChargeKwh;
    private TextView tvBatteryDiagnostics;

    // Araç Tab: 12V Akü & Sistem
    private TextView tv12vSoc;
    private TextView tv12vStatus;
    private TextView tv12vVolts;

    // Araç Tab: Lastikler & TPMS
    private TextView tvTpFL;
    private TextView tvTpFR;
    private TextView tvTpRL;
    private TextView tvTpRR;
    private BatteryArcGaugeView batteryDetailGauge;

    // İklim Tab: HVAC
    private TextView tvCabinTemp;
    private TextView tvTargetHvac;
    private TextView tvOutdoorTemp;
    private TextView tvClimateStatus;
    private TextView tvControlTargetTemp;
    private ClimateDialView climateDialView;
    private Button btnTempMinus;
    private Button btnTempPlus;
    private Button btnClimateToggle;
    private Button btnDefrost;

    // Araç Tab: Kapılar & Güvenlik
    private TextView tvDoorStatus;
    private Button btnDoorToggle;
    private TextView tvTrunkStatus;
    private Button btnTrunkToggle;
    private TextView tvSecFrontDoors;
    private TextView tvSecRearDoors;
    private TextView tvSecApertures;
    private TextView tvSecWindows;
    private TextView tvSecBleCapabilities;
    private TextView tvSecVehicleWarnings;

    // Page 6: Sürüş İstatistikleri
    private TextView tvDriveMode;
    private LinearLayout driveOdometerContainer;
    private TextView tvTripDist;
    private TextView tvTripDur;
    private TextView tvTripConsumption;
    private TextView tvTripSpeed;
    private TextView btnTripCurrent;
    private TextView btnTripCharge;
    private TextView btnTripMy;
    private int selectedTripType = 0; // 0 = current, 1 = lastCharge, 2 = myTrip

    // Page 7: Konum & Park
    private TextView tvParkAddress;
    private TextView tvGpsCoords;
    private TextView tvParkDuration;
    private Button btnWalkToCar;
    private LinearLayout locationMapContainer;

    // Global Actions

    // Interactive State
    private boolean isDoorLocked = true;
    private boolean isTrunkOpen = false;
    private boolean isClimateActive = false;
    private boolean isDefrostActive = false;
    private boolean isHeadlightsOn = false;
    private boolean climateCommandPending = false;
    private boolean hasLiveClimateReadback = false;
    private long lastClimateUpdateElapsedMs = 0L;
    private TextView homeLocationAddressTv;
    private String climateStatusDetail = "";
    private double currentTargetTemp = ClimateControlStatus.DEFAULT_TEMP_C;
    private VehicleTelemetry currentTelemetry;

    // Quick Actions Bar
    private LinearLayout llQuickActionsRow;
    private View emotorReadyCard;
    private TextView tvEmotorState;
    private ImageView ivEmotorIcon;
    private TextView tvBleStatus;
    private VehicleBleManager bleManager;
    private AlertDialog smartAccessSetupDialog;
    private final VehicleBleManager.OnAccessStateChangeListener accessListener = state -> runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        com.togg.companion.core.SmartAccessProtocol.RawStatus signed = bleManager.getSmartAccessStatus();
        if (signed != null) {
            if (signed.lockState != com.togg.companion.core.SmartAccessProtocol.LockState.INIT_STATE)
                isDoorLocked = signed.lockState == com.togg.companion.core.SmartAccessProtocol.LockState.CLOSED;
            isTrunkOpen = signed.ajarTrunkLid;
            if (currentTelemetry != null) {
                currentTelemetry = currentTelemetry.withSmartAccessStatus(signed);
            }
            updateDoorUi(); updateTrunkUi();
        }
        updateSecurityTelemetryUi(currentTelemetry, storage != null && storage.isDemoMode());
        updateBleStatus(); updateEmotorCard(); renderHomeCards();
    });
    private final VehicleBleManager.OnBleStateChangeListener bleListener = state -> {
        updateBleStatus();
        String error = bleManager == null ? null : bleManager.getConnectionError();
        if (state == VehicleBleManager.ConnectionState.DISCONNECTED && error != null && !error.isEmpty()) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show();
        }
    };
    private final VehicleBleManager.OnBleTelemetryListener bleTelemetryListener = updated -> {
        currentTelemetry = updated;
        dbHelper.insert(updated);
        storage.saveActiveTelemetry(updated);
        updateEmotorCard();
        updateDoorUi();
        updateTrunkUi();
        updateSecurityTelemetryUi(updated, storage != null && storage.isDemoMode());
        updateHeroCarVisual();
        renderQuickActionsBar();
        renderHomeCards();
        ToggAppWidgetProvider.updateAllWidgets(this);
        WearSyncManager.syncTelemetry(this, updated);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try { WebView.enableSlowWholeDocumentDraw(); } catch (Throwable ignored) {}
        super.onCreate(savedInstanceState);
        instance = this;
        storage = new SecureTokenStorage(this);
        bleManager = VehicleBleManager.getInstance(this);
        bleManager.addListener(bleListener);
        bleManager.addTelemetryListener(bleTelemetryListener);
        bleManager.addAccessListener(accessListener);
        applyThemeBeforeContent();
        setContentView(R.layout.activity_main);
        dbHelper = new TelemetryDatabaseHelper(this);
        apiClient = new TvaApiClient(storage);
        climateClient = new TvaClimateGrpcClient(storage);
        tripBackendClient = new TripBackendApiClient(storage);
        currentTargetTemp = storage.getClimateTargetTemp();

        bindViews();
        directionsPage = new DirectionsPage(this, storage);
        ((LinearLayout) findViewById(R.id.page_directions)).addView(directionsPage.create(() -> showSendToGezDialog(null)));
        setupWindowInsets();
        setupSwipeRefresh();
        setupListeners();
        updateBleStatus();

        // Default to Tab 0 (Ana Sayfa)
        selectTab(getIntent().getBooleanExtra(EXTRA_DIRECTIONS, false) ? TAB_DIRECTIONS : TAB_HOME);

        isHeadlightsOn = storage.isHeadlightsOn();
        renderQuickActionsBar();
        updateEmotorCard();

        // Load full cached telemetry if present, otherwise fall back to SQLite snapshot
        VehicleTelemetry cached = storage.getActiveTelemetry();
        if (cached != null && !storage.getVin().equalsIgnoreCase(cached.vin)) cached = null;
        if (cached == null) cached = dbHelper.getLatest();
        if (cached != null && !storage.getVin().equalsIgnoreCase(cached.vin)) cached = null;
        if (cached != null) {
            boolean oldDemoLocation = cached.latitude == 39.925054 && cached.longitude == 32.834755
                    && (cached.parkAddress == null || cached.parkAddress.toLowerCase(Locale.ROOT).contains("belirleniyor"));
            if (hasUsableCoordinates(cached.latitude, cached.longitude) && !oldDemoLocation) {
                storage.saveLastLocation(cached.latitude, cached.longitude, cached.parkAddress);
            } else if (storage.hasSavedLocation() && !(oldDemoLocation
                    && storage.getLastLat() == 39.925054 && storage.getLastLon() == 32.834755)) {
                cached = cached.withLocation(storage.getLastLat(), storage.getLastLon(), storage.getLastAddress());
            } else if (oldDemoLocation) {
                cached = cached.withLocation(0.0, 0.0, "Aracın konumu mevcut değil");
            }
            currentTelemetry = cached;
            isDoorLocked = cached.isLocked;
            isTrunkOpen = cached.trunkOpen;
            isHeadlightsOn = cached.headlightsOn;
            isClimateActive = cached.isClimateActive;
            currentTargetTemp = Double.isFinite(cached.targetHvacCelsius) && cached.targetHvacCelsius >= 15.0
                    ? ClimateControlStatus.clampTemperature(cached.targetHvacCelsius)
                    : storage.getClimateTargetTemp();
            renderTelemetry(cached, storage.isDemoMode());
            updateHeroCarVisual();
            renderQuickActionsBar();
            ToggAppWidgetProvider.updateAllWidgets(this);
        } else if (storage.hasSavedLocation()) {
            VehicleTelemetry demo = TelemetryParser.createDemoSnapshot(storage.getVin(), storage.getPlate());
            demo = demo.withLocation(storage.getLastLat(), storage.getLastLon(), storage.getLastAddress());
            currentTelemetry = demo;
            renderTelemetry(demo, storage.isDemoMode());
            updateHeroCarVisual();
            renderQuickActionsBar();
        }
        refreshTelemetry();

        handleActionIntent(getIntent());
        handleDigitalKeyIntent(getIntent());
        handleGezShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_DIRECTIONS, false)) selectTab(TAB_DIRECTIONS);
        if (intent != null && (ACTION_WIDGET_REFRESH.equals(intent.getAction())
                || intent.getBooleanExtra("auto_refresh", false))) {
            refreshTelemetry();
        }
        handleActionIntent(intent);
        handleDigitalKeyIntent(intent);
        handleGezShareIntent(intent);
    }

    private void handleGezShareIntent(Intent intent) {
        if (intent == null) return;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (sharedText == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
                CharSequence clipText = intent.getClipData().getItemAt(0).coerceToText(this);
                if (clipText != null) sharedText = clipText.toString();
            }
            if (sharedText != null && !sharedText.trim().isEmpty()
                    && DigitalKeyManager.parseFromInput(sharedText) == null) showSendToGezDialog(sharedText);
        } else if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            Uri data = intent.getData();
            if (data == null || DigitalKeyManager.parseFromUri(data) != null) return;
            showSendToGezDialog(data.toString());
        }
    }

    private final Runnable driveWatchUiListener = () -> {
        updateAbrpHomeStatus();
        if (directionsPage != null) directionsPage.render();
    };

    @Override
    protected void onResume() {
        super.onResume();
        DriveWatchSyncJobService.addListener(driveWatchUiListener);
        if (storage != null) {
            storage.setAbrpEnabled(false);
            if (!storage.isDriveWatchActiveNow()) {
                storage.setDriveWatchState(0L, "");
            }
            String selectedMac = storage.getCarBtWatchAddress();
            if (!selectedMac.isEmpty() && storage.hasTripBackendConfig() && bleManager != null
                    && bleManager.hasConnectPermission()) {
                for (BluetoothDevice device : bleManager.getAllPairedDevices()) {
                    try {
                        String addr = device.getAddress();
                        if (addr != null && selectedMac.equalsIgnoreCase(addr.trim())
                                && bleManager.isDeviceConnected(device)
                                && !storage.isDriveWatchActiveNow()) {
                            storage.setDriveWatchState(System.currentTimeMillis() + 45 * 60_000L, "bluetooth");
                            DriveWatchSyncJobService.enqueue(this, true, "bluetooth");
                            break;
                        }
                    } catch (SecurityException ignored) {
                    }
                }
            }
        }
        abrpUiHandler.removeCallbacks(abrpUiTick); abrpUiHandler.post(abrpUiTick);
    }

    private void bindViews() {
        swipeRefresh = findViewById(R.id.swipe_refresh);
        scrollRoot = findViewById(R.id.scroll_root);
        tabScrollView = findViewById(R.id.tab_scroll_view);
        statusBarSpacer = findViewById(R.id.status_bar_spacer);
        navBarSpacer = findViewById(R.id.nav_bar_spacer);

        tvVehicleTitle = findViewById(R.id.tv_vehicle_title);
        tvVehicleTitle.setText(storage.getVehicleName());
        tvVehicleTitle.setClickable(false);
        tvVehicleTitle.setFocusable(false);
        tvVehiclePlate = findViewById(R.id.tv_vehicle_plate);
        tvVehicleVin = findViewById(R.id.tv_vehicle_vin);
        tvAppRefreshTime = findViewById(R.id.tv_app_refresh_time);
        tvSyncStatus = findViewById(R.id.tv_sync_status);

        // 5 Visible Tab Selector Buttons (legacy indices 2, 3, 5 kept null so TAB_VEHICLE isn't duplicated)
        TextView tabVehicle = findViewById(R.id.tab_vehicle);
        tabButtons = new TextView[]{
                findViewById(R.id.tab_home),
                tabVehicle,
                null,
                null,
                findViewById(R.id.tab_climate),
                null,
                findViewById(R.id.tab_drive),
                findViewById(R.id.tab_location),
                findViewById(R.id.tab_directions)
        };

        // Consolidated Page Containers (legacy indices 2, 3, 5 kept null; selectTab routes them to TAB_VEHICLE)
        View pageVehicle = findViewById(R.id.page_vehicle);
        tabPages = new View[]{
                findViewById(R.id.page_home),
                pageVehicle,
                null,
                null,
                findViewById(R.id.page_climate),
                null,
                findViewById(R.id.page_drive),
                findViewById(R.id.page_location),
                findViewById(R.id.page_directions)
        };

        // Page 0: Ana Sayfa
        homeCardsContainer = findViewById(R.id.home_cards_container);
        btnCustomizeHome = null;

        // Araç Tab: Batarya & Şarj
        tvBatterySoc = findViewById(R.id.tv_battery_soc);
        tvRangeKm = findViewById(R.id.tv_range_km);
        tvChargingStatus = findViewById(R.id.tv_charging_status);
        tvChargeMode = findViewById(R.id.tv_charge_mode);
        tvChargePower = findViewById(R.id.tv_charge_power);
        tvBatteryCapacity = findViewById(R.id.tv_battery_capacity);
        tvLastChargeKwh = findViewById(R.id.tv_last_charge_kwh);
        tvBatteryDiagnostics = findViewById(R.id.tv_battery_diagnostics);
        batteryDetailGauge = findViewById(R.id.battery_detail_gauge);

        // Araç Tab: 12V Akü & Sistem
        tv12vSoc = findViewById(R.id.tv_12v_soc);
        tv12vStatus = findViewById(R.id.tv_12v_status);
        tv12vVolts = findViewById(R.id.tv_12v_volts);

        // Araç Tab: Lastikler & TPMS
        tvTpFL = findViewById(R.id.tv_tp_fl);
        tvTpFR = findViewById(R.id.tv_tp_fr);
        tvTpRL = findViewById(R.id.tv_tp_rl);
        tvTpRR = findViewById(R.id.tv_tp_rr);

        // İklim Tab: HVAC
        tvCabinTemp = findViewById(R.id.tv_cabin_temp);
        tvTargetHvac = findViewById(R.id.tv_target_hvac);
        tvOutdoorTemp = findViewById(R.id.tv_outdoor_temp);
        tvClimateStatus = findViewById(R.id.tv_climate_status);
        tvControlTargetTemp = findViewById(R.id.tv_control_target_temp);
        btnTempMinus = findViewById(R.id.btn_temp_minus);
        btnTempPlus = findViewById(R.id.btn_temp_plus);
        btnClimateToggle = findViewById(R.id.btn_climate_toggle);
        btnDefrost = findViewById(R.id.btn_defrost);
        climateDialView = findViewById(R.id.climate_dial_view);
        if (climateDialView != null) {
            climateDialView.setOnTemperatureChangeListener(this::setTargetTemperature);
        }

        // Araç Tab: Kapılar & Güvenlik
        tvDoorStatus = findViewById(R.id.tv_door_status);
        btnDoorToggle = findViewById(R.id.btn_door_toggle);
        tvTrunkStatus = findViewById(R.id.tv_trunk_status);
        btnTrunkToggle = findViewById(R.id.btn_trunk_toggle);
        tvSecFrontDoors = findViewById(R.id.tv_sec_front_doors);
        tvSecRearDoors = findViewById(R.id.tv_sec_rear_doors);
        tvSecApertures = findViewById(R.id.tv_sec_apertures);
        tvSecWindows = findViewById(R.id.tv_sec_windows);
        tvSecBleCapabilities = findViewById(R.id.tv_sec_ble_capabilities);
        tvSecVehicleWarnings = findViewById(R.id.tv_sec_vehicle_warnings);

        // Sürüş Tab: İstatistikler + Inline Collapsible Bulut Bölümleri
        tvDriveMode = findViewById(R.id.tv_drive_mode);
        tvDriveMode.setClickable(false);
        tvDriveMode.setFocusable(false);
        driveOdometerContainer = findViewById(R.id.drive_odometer_container);
        tvTripDist = findViewById(R.id.tv_trip_dist);
        tvTripDur = findViewById(R.id.tv_trip_dur);
        tvTripConsumption = findViewById(R.id.tv_trip_consumption);
        tvTripSpeed = findViewById(R.id.tv_trip_speed);
        btnTripCurrent = findViewById(R.id.btn_trip_current);
        btnTripCharge = findViewById(R.id.btn_trip_charge);
        btnTripMy = findViewById(R.id.btn_trip_my);
        LinearLayout driveCloudContainer = findViewById(R.id.drive_cloud_sections_container);
        if (driveCloudContainer != null) {
            driveCloudSectionsController = new DriveCloudSectionsController(
                    this, storage, tripBackendClient, driveCloudContainer);
        }

        // Harita Tab: Konum & Park
        tvParkAddress = findViewById(R.id.tv_park_address);
        tvGpsCoords = findViewById(R.id.tv_gps_coords);
        tvParkDuration = findViewById(R.id.tv_park_duration);
        btnWalkToCar = findViewById(R.id.btn_walk_to_car);
        locationMapContainer = findViewById(R.id.location_map_container);
        View btnSendRouteFromMap = findViewById(R.id.btn_send_route_from_map);
        if (btnSendRouteFromMap != null) {
            btnSendRouteFromMap.setOnClickListener(v -> showSendToGezDialog(null));
        }

        // Page 0: Ana Sayfa Yakınlık Anahtarı Pane
        llQuickActionsRow = findViewById(R.id.ll_quick_actions_row);
        emotorReadyCard = findViewById(R.id.card_emotor_ready);
        tvEmotorState = findViewById(R.id.tv_emotor_state);
        ivEmotorIcon = findViewById(R.id.iv_emotor_icon);
        tvBleStatus = findViewById(R.id.tv_ble_status);
        tvBleStatus.setOnClickListener(v -> showBleConnectionDialog());
        emotorReadyCard.setOnClickListener(v -> toggleReadyToDrive());
    }

    private void setupWindowInsets() {
        View decor = getWindow().getDecorView();
        decor.setOnApplyWindowInsetsListener((view, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();

            if (statusBarSpacer != null) {
                // Ensure at least 60dp on S25 Ultra to clear status bar + camera punch hole comfortably
                int calculatedTop = Math.max(top + dpToPx(14), dpToPx(60));
                statusBarSpacer.getLayoutParams().height = calculatedTop;
                statusBarSpacer.requestLayout();
            }

            if (navBarSpacer != null) {
                int calculatedBottom = Math.max(bottom + dpToPx(16), dpToPx(32));
                navBarSpacer.getLayoutParams().height = calculatedBottom;
                navBarSpacer.requestLayout();
            }

            return view.onApplyWindowInsets(insets);
        });
    }

    private void setupSwipeRefresh() {
        swipeRefresh.setColorSchemeColors(
                getColor(R.color.accent_togg),
                getColor(R.color.accent_blue)
        );
        swipeRefresh.setProgressBackgroundColorSchemeColor(getColor(R.color.card_bg));
        swipeRefresh.setOnRefreshListener(this::refreshTelemetry);
    }

    private void setupListeners() {
        // Tab Selection Click Listeners
        for (int i = 0; i < tabButtons.length; i++) {
            final int index = i;
            if (tabButtons[i] != null) {
                tabButtons[i].setOnClickListener(v -> selectTab(index));
            }
        }

        // Trumore Bridge Launches
        findViewById(R.id.btn_open_trumore).setOnClickListener(v -> {
            boolean opened = TrumoreBridge.openSmartDevice(this);
            if (!opened) {
                Toast.makeText(this, "Trumore uygulaması bulunamadı", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btn_settings).setOnClickListener(v -> showSettingsDialog());

        tvSyncStatus.setOnClickListener(v -> {
            if (storage.isDemoMode() || !storage.hasValidToken()) {
                launchToggLogin();
            } else {
                showSettingsDialog();
            }
        });

        // Vehicle Controls: Door Lock Toggle
        btnDoorToggle.setOnClickListener(v -> toggleDoorLock());

        // Vehicle Controls: Trunk Open/Close with safety confirmation
        btnTrunkToggle.setOnClickListener(v -> confirmAndToggleTrunk());

        // Remote HVAC controls via Togg TVA gRPC service (tva-api.togg.cloud:9443).
        btnTempMinus.setOnClickListener(v -> adjustTargetTemperature(-ClimateControlStatus.STEP_C));
        btnTempPlus.setOnClickListener(v -> adjustTargetTemperature(ClimateControlStatus.STEP_C));
        btnClimateToggle.setOnClickListener(v -> toggleClimate());
        btnDefrost.setOnClickListener(v -> toggleDefrost());
        updateClimateUi();

        // Page 7: Walk to Car Map Navigation
        if (btnWalkToCar != null) {
            btnWalkToCar.setOnClickListener(v -> openNavigationToCar());
        }

        // Page 0: Ana Sayfayı Özelleştir
        if (btnCustomizeHome != null) {
            btnCustomizeHome.setOnClickListener(v -> showCustomizeHomeDialog());
        }

        // Page 6: 3-Way Trip Selector
        if (btnTripCurrent != null) {
            btnTripCurrent.setOnClickListener(v -> setTripType(0));
        }
        if (btnTripCharge != null) {
            btnTripCharge.setOnClickListener(v -> setTripType(1));
        }
        if (btnTripMy != null) {
            btnTripMy.setOnClickListener(v -> setTripType(2));
        }
    }

    public void selectTab(int index) {
        if (index == 2 || index == 3 || index == 5) {
            index = TAB_VEHICLE;
        }
        if (index == TAB_DIRECTIONS) {
            index = TAB_LOCATION;
        }
        if (index < 0 || index >= tabPages.length || tabPages[index] == null) return;
        selectedTabIndex = index;

        int activeNavTab = (index == TAB_VEHICLE) ? TAB_VEHICLE
                : (index == TAB_CLIMATE) ? TAB_CLIMATE
                : (index == TAB_DRIVE) ? TAB_DRIVE
                : (index == TAB_LOCATION) ? TAB_LOCATION
                : TAB_HOME;

        int[] visibleTabs = {TAB_HOME, TAB_VEHICLE, TAB_CLIMATE, TAB_DRIVE, TAB_LOCATION};
        for (int t : visibleTabs) {
            boolean isActive = (t == activeNavTab);
            if (tabButtons[t] != null) {
                tabButtons[t].setBackgroundResource(isActive ? R.drawable.tab_selected_bg : android.R.color.transparent);
                tabButtons[t].setTextColor(getColor(isActive ? R.color.accent_togg : R.color.text_secondary));
                tabButtons[t].setTypeface(null, isActive ? Typeface.BOLD : Typeface.NORMAL);
            }
        }

        for (int i = 0; i < tabPages.length; i++) {
            if (i == TAB_DIRECTIONS) {
                // page_directions is nested inside page_location and stays visible with Harita.
                if (tabPages[i] != null) tabPages[i].setVisibility(View.VISIBLE);
                continue;
            }
            if (tabPages[i] != null) {
                tabPages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            }
        }

        if (scrollRoot != null) {
            scrollRoot.smoothScrollTo(0, 0);
        }
        updateBackNavigationCallback();
    }

    private void openNavigationToCar() {
        double lat = currentTelemetry != null ? currentTelemetry.latitude : storage.getLastLat();
        double lon = currentTelemetry != null ? currentTelemetry.longitude : storage.getLastLon();
        if (!hasUsableCoordinates(lat, lon) && storage.hasSavedLocation()) {
            lat = storage.getLastLat();
            lon = storage.getLastLon();
        }
        if (!hasUsableCoordinates(lat, lon)) {
            Toast.makeText(this, "Aracın kayıtlı konumu yok; navigasyon başlatılamadı.", Toast.LENGTH_LONG).show();
            return;
        }
        Uri gmmIntentUri = Uri.parse("geo:" + lat + "," + lon + "?q=" + lat + "," + lon + "(Togg T10F Park Yeri)");
        Intent mapIntent = new Intent(Intent.ACTION_VIEW, gmmIntentUri);
        mapIntent.setPackage("com.google.android.apps.maps");
        try {
            startActivity(mapIntent);
        } catch (Exception e) {
            Intent webMaps = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=" + lat + "," + lon));
            startActivity(webMaps);
        }
    }

    private static boolean hasUsableCoordinates(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon)
                && lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0
                && !(lat == 0.0 && lon == 0.0);
    }

    public void toggleHeadlights() {
        Toast.makeText(this, "Far kontrolü araçta henüz etkin değil.", Toast.LENGTH_SHORT).show();
    }

    private void updateHeroCarVisual() {
        // The former hero car overlays are no longer part of the dashboard layout.
        updateEmotorCard();
    }

    private void renderQuickActionsBar() {
        if (llQuickActionsRow == null) return;
        llQuickActionsRow.removeAllViews();
        String[] keys = {"lock", "trunk", "climate", "route", "locate", "drive_active"};
        String[] labels = {"Kap\u0131 Kilidi", "Bagaj", "Klima", "Rota Aktar", "Konum", "S\u00fcr\u00fc\u015f Aktif"};
        int[] icons = {
                R.drawable.ic_lock_glass,
                R.drawable.ic_trunk_glass,
                R.drawable.ic_climate_glass,
                R.drawable.ic_route_glass,
                R.drawable.ic_locate_glass,
                R.drawable.ic_drive_active_glass
        };
        String[] actions = storage.getQuickActionsOrder().split(",");
        List<Integer> enabledIndices = new ArrayList<>();
        List<String> enabledKeys = new ArrayList<>();
        for (String raw : actions) {
            String act = raw.trim().toLowerCase(Locale.ROOT);
            int index = Arrays.asList(keys).indexOf(act);
            if (index >= 0 && !enabledKeys.contains(act)) {
                enabledKeys.add(act);
                enabledIndices.add(index);
            }
        }
        int activeCount = enabledIndices.size();
        boolean compact = activeCount > 3;
        int circlePx = dpToPx(compact ? 54 : 64);
        int glyphPx = dpToPx(compact ? 22 : 24);
        int hMargin = dpToPx(compact ? 3 : 8);
        for (int pos = 0; pos < activeCount; pos++) {
            final String act = enabledKeys.get(pos);
            int index = enabledIndices.get(pos);
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams itemLp = compact
                    ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
                    : new LinearLayout.LayoutParams(dpToPx(100), ViewGroup.LayoutParams.WRAP_CONTENT);
            itemLp.setMargins(hMargin, 0, hMargin, 0);
            item.setLayoutParams(itemLp);
            FrameLayout iconSurface = new FrameLayout(this);
            iconSurface.setBackgroundResource(R.drawable.btn_action_circle);
            ImageView glyph = new ImageView(this);
            glyph.setImageResource(icons[index]);
            FrameLayout.LayoutParams glyphLp = new FrameLayout.LayoutParams(glyphPx, glyphPx, Gravity.CENTER);
            iconSurface.addView(glyph, glyphLp);
            View icon = iconSurface;
            item.addView(icon, new LinearLayout.LayoutParams(circlePx, circlePx));
            TextView label = new TextView(this);
            label.setText(labels[index]);
            label.setTextSize(compact ? 10.5f : 12f);
            label.setMaxLines(2);
            label.setTextColor(getColor(R.color.text_secondary));
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dpToPx(compact ? 6 : 8), 0, 0);
            item.addView(label);
            icon.setOnClickListener(v -> dispatchQuickAction(act));
            icon.setContentDescription(labels[index]);
            icon.setFocusable(true);
            item.setOnClickListener(v -> dispatchQuickAction(act));
            llQuickActionsRow.addView(item);
        }
        updateEmotorCard();
    }

    private void updateEmotorCard() {
        boolean connected = bleManager != null && bleManager.isConnected();
        boolean authorized = bleManager != null && bleManager.isCommandReady();
        boolean ready = isReadyToDriveNow();
        if (emotorReadyCard != null) {
            emotorReadyCard.setVisibility(connected ? View.VISIBLE : View.GONE);
        }
        int color;
        String state;
        if (!connected) {
            color = getColor(R.color.text_muted);
            state = "Bağlı Değil";
        } else if (!authorized) {
            color = getColor(R.color.status_amber);
            state = "Anahtar onayı gerekli";
        } else if (!ready) {
            color = getColor(R.color.text_secondary);
            state = "Sürüşe hazır değil";
        } else {
            color = getColor(R.color.status_green);
            state = "Sürüşe Hazır";
        }
        if (tvEmotorState != null) {
            tvEmotorState.setText(state);
            tvEmotorState.setTextColor(color);
        }
        if (ivEmotorIcon != null) ivEmotorIcon.setColorFilter(color);
    }

    private void dispatchQuickAction(String action) {
        switch (action) {
            case "lock": toggleDoorLock(); break;
            case "trunk": confirmAndToggleTrunk(); break;
            case "locate": openNavigationToCar(); break;
            case "route": showSendToGezDialog(null); break;
            case "climate": toggleClimate(); break;
            case "drive_active": toggleDriveWatchFromUi(); break;
            case "defrost": toggleDefrost(); break;
            case "headlights": case "drive_mode":
                Toast.makeText(this, "Bu araç kontrolü henüz etkin değil.", Toast.LENGTH_SHORT).show(); break;
            default: Toast.makeText(this, "Desteklenmeyen araç işlemi.", Toast.LENGTH_SHORT).show(); break;
        }
    }

    private void toggleDriveWatchFromUi() {
        if (!storage.hasTripBackendConfig()) {
            Toast.makeText(this, "Önce Bulut Yolculuk Kurulumunu tamamlayın.", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, TripHistoryActivity.class));
            return;
        }
        boolean nextActive = !storage.isDriveWatchActiveNow();
        storage.setDriveWatchState(
                nextActive ? System.currentTimeMillis() + 30 * 60_000L : 0L,
                nextActive ? "manual" : ""
        );
        updateAbrpHomeStatus();
        if (directionsPage != null) directionsPage.render();
        ToggAppWidgetProvider.updateAllWidgets(this);
        DriveWatchSyncJobService.enqueue(this, nextActive, "manual");
        Toast.makeText(this, nextActive ? "Sürüş Aktif · 1 dk veri akışı başlatıldı" : "Sürüş Aktif kapatıldı", Toast.LENGTH_SHORT).show();
    }

    static class ActionItem {
        final String key;
        final String title;
        boolean visible;
        ActionItem(String key, String title, boolean visible) {
            this.key = key;
            this.title = title;
            this.visible = visible;
        }
    }

    private void showQuickActionsEditorDialog() {
        if (isFinishing() || isDestroyed()) return;

        Map<String, String> nameMap = new LinkedHashMap<>();
        nameMap.put("lock", "Kapı Kilidi");
        nameMap.put("trunk", "Bagaj Kapağı");
        nameMap.put("climate", "Uzaktan Klima");
        nameMap.put("route", "Rota Aktar");
        nameMap.put("locate", "Aracımın Konumu");
        nameMap.put("drive_active", "Sürüş Aktif");

        Set<String> enabledSet = new HashSet<>();
        List<ActionItem> items = new ArrayList<>();
        for (String raw : storage.getQuickActionsOrder().split(",")) {
            String key = raw.trim().toLowerCase(Locale.ROOT);
            if (nameMap.containsKey(key) && enabledSet.add(key)) {
                items.add(new ActionItem(key, nameMap.get(key), true));
            }
        }
        for (Map.Entry<String, String> entry : nameMap.entrySet()) {
            if (!enabledSet.contains(entry.getKey())) {
                items.add(new ActionItem(entry.getKey(), entry.getValue(), false));
            }
        }

        ScrollView sv = new ScrollView(this);
        LinearLayout listLayout = new LinearLayout(this);
        listLayout.setOrientation(LinearLayout.VERTICAL);
        listLayout.setPadding(dpToPx(18), dpToPx(12), dpToPx(18), dpToPx(12));
        sv.addView(listLayout);

        Runnable[] refreshList = new Runnable[1];
        refreshList[0] = () -> {
            listLayout.removeAllViews();
            TextView desc = new TextView(this);
            desc.setText("Görünmesini istediğiniz hızlı komut butonlarını seçin ve ▲ ▼ butonlarıyla sıralayın (en az 1 buton seçili olmalı):");
            desc.setTextColor(getColor(R.color.text_secondary));
            desc.setTextSize(12);
            desc.setPadding(0, 0, 0, dpToPx(10));
            listLayout.addView(desc);

            for (int i = 0; i < items.size(); i++) {
                final int pos = i;
                final ActionItem it = items.get(pos);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dpToPx(4), 0, dpToPx(4));

                CheckBox cb = new CheckBox(this);
                cb.setChecked(it.visible);
                cb.setOnCheckedChangeListener((btn, isChecked) -> it.visible = isChecked);
                row.addView(cb);

                TextView tv = new TextView(this);
                tv.setText(it.title);
                tv.setTextSize(13.5f);
                tv.setTextColor(getColor(R.color.text_primary));
                tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
                row.addView(tv);

                Button upBtn = new Button(this);
                upBtn.setText("▲");
                upBtn.setTextSize(12);
                upBtn.setEnabled(pos > 0);
                upBtn.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(42), dpToPx(38)));
                upBtn.setOnClickListener(v -> {
                    if (pos > 0) {
                        Collections.swap(items, pos, pos - 1);
                        refreshList[0].run();
                    }
                });
                row.addView(upBtn);

                Button downBtn = new Button(this);
                downBtn.setText("▼");
                downBtn.setTextSize(12);
                downBtn.setEnabled(pos < items.size() - 1);
                downBtn.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(42), dpToPx(38)));
                downBtn.setOnClickListener(v -> {
                    if (pos < items.size() - 1) {
                        Collections.swap(items, pos, pos + 1);
                        refreshList[0].run();
                    }
                });
                row.addView(downBtn);

                listLayout.addView(row);
            }
        };

        refreshList[0].run();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Hızlı Komut Butonlarını Düzenle")
                .setView(sv)
                .setPositiveButton("Kaydet", null)
                .setNeutralButton("Varsayılan", (d, which) -> {
                    storage.setQuickActionsOrder(SecureTokenStorage.DEFAULT_QUICK_ACTIONS);
                    renderQuickActionsBar();
                    Toast.makeText(this, "Hızlı komut butonları varsayılana sıfırlandı.", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("İptal", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder();
            for (ActionItem it : items) {
                if (it.visible) {
                    if (sb.length() > 0) sb.append(",");
                    sb.append(it.key);
                }
            }
            if (sb.length() == 0) {
                Toast.makeText(this, "En az bir hızlı komut butonu seçili olmalıdır.", Toast.LENGTH_SHORT).show();
                return;
            }
            storage.setQuickActionsOrder(sb.toString());
            renderQuickActionsBar();
            dialog.dismiss();
            Toast.makeText(this, "Hızlı komut butonları kaydedildi.", Toast.LENGTH_SHORT).show();
        });
    }

    private void toggleDoorLock() {
        executeDigitalKeyAction(isDoorLocked ? "unlock" : "lock");
    }

    private boolean requireBleConnection() {
        if (bleManager.isCommandReady()) return true;
        VehicleBleManager.AccessState access = bleManager.getAccessState();
        if (access == VehicleBleManager.AccessState.COMMAND_PENDING
                || access == VehicleBleManager.AccessState.AUTHENTICATING
                || access == VehicleBleManager.AccessState.PREPARING_KEY
                || access == VehicleBleManager.AccessState.FETCHING_CERTIFICATE) {
            Toast.makeText(this, "Dijital anahtar işlemi sürüyor…", Toast.LENGTH_LONG).show();
            return false;
        }
        if (bleManager.isGattReady()) {
            new AlertDialog.Builder(this).setTitle("Smart Access oturumu gerekli")
                    .setMessage("Araç kontrolü için dijital anahtarınızı yetkilendirin.")
                    .setPositiveButton("Oturumu yetkilendir", (d, w) -> authenticateSmartAccess())
                    .setNeutralButton("Kurulum", (d, w) -> showSmartAccessSetupDialog())
                    .setNegativeButton("İptal", null).show();
            return false;
        }
        new AlertDialog.Builder(this).setTitle("Bluetooth Bağlantısı Gerekli")
                .setMessage("Araç kontrolü için aracın yakınında Bluetooth bağlantısı kurun.")
                .setPositiveButton("Smart Access Tara", (d, w) -> showBleConnectionDialog())
                .setNegativeButton("İptal", null).show();
        return false;
    }

    private void sendVehicleCommand(VehicleBleManager.VehicleCommand command) {
        if (!requireBleConnection()) return;
        bleManager.setTelemetry(currentTelemetry);
        bleManager.sendCommand(command, (success, message, updated) -> runOnUiThread(() -> {
            Toast.makeText(this, AppLog.userMessage(this, "BLE", message, "İşlem tamamlanamadı. Bağlantıyı ve dijital anahtar kurulumunu kontrol edin."), Toast.LENGTH_LONG).show();
            updateBleStatus();
            if (!success || updated == null) return;
            onVehicleCommandCompleted(updated);
        }));
        updateBleStatus();
    }

    public void onVehicleCommandCompleted(VehicleTelemetry updated) {
        if (updated == null) return;
        runOnUiThread(() -> {
            currentTelemetry = updated;
            isDoorLocked = updated.isLocked;
            isTrunkOpen = updated.trunkOpen;
            isClimateActive = updated.isClimateActive;
            if (Double.isFinite(updated.targetHvacCelsius) && updated.targetHvacCelsius >= 15.0) {
                currentTargetTemp = ClimateControlStatus.clampTemperature(updated.targetHvacCelsius);
                hasLiveClimateReadback = true;
                lastClimateUpdateElapsedMs = android.os.SystemClock.elapsedRealtime();
            }
            dbHelper.insert(updated);
            storage.saveActiveTelemetry(updated);
            updateDoorUi();
            updateTrunkUi();
            updateClimateUi();
            updateSecurityTelemetryUi(updated, storage != null && storage.isDemoMode());
            updateEmotorCard();
            updateHeroCarVisual();
            renderQuickActionsBar();
            ToggAppWidgetProvider.updateAllWidgets(this);
            renderHomeCards();
            WearSyncManager.syncTelemetry(this, updated);
        });
    }

    private void updateBleStatus() {
        updateEmotorCard();
        if (tvBleStatus == null || bleManager == null) return;
        String status;
        int color = R.color.status_amber;
        switch (bleManager.getAccessState()) {
            case READY:
                status = bleManager.isDemoConnected() ? "Demo" : "Hazır";
                color = R.color.status_green;
                break;
            case TRANSPORT_READY:
                status = "Onayla";
                break;
            case PREPARING_KEY:
            case FETCHING_CERTIFICATE:
                status = "Anahtar hazırlanıyor...";
                break;
            case AUTHENTICATING:
                status = "Doğrulanıyor...";
                break;
            case COMMAND_PENDING:
                status = "Araç yanıtı bekleniyor...";
                break;
            case ERROR:
                status = "Anahtar hatası · Kurulum";
                color = R.color.status_red;
                break;
            default:
                if (bleManager.getConnectionState() == VehicleBleManager.ConnectionState.CONNECTING) {
                    status = "Bağlanıyor...";
                } else if (bleManager.getConnectionState() == VehicleBleManager.ConnectionState.SCANNING) {
                    status = "Araç aranıyor...";
                } else {
                    status = "Bağlan";
                    color = R.color.text_secondary;
                }
                break;
        }
        String result = bleManager.getLastCommandResult();

        tvBleStatus.setText(status);
        tvBleStatus.setTextColor(getColor(color));
    }

    private DigitalKey getRelayKey() {
        return bleManager.isDemoConnected() ? new DigitalKeyManager(this).getActiveKey()
                : bleManager.getSmartAccessKeyMetadata();
    }

    private void showSmartAccessSetupDialog() {
        if (smartAccessSetupDialog != null && smartAccessSetupDialog.isShowing()) smartAccessSetupDialog.dismiss();
        smartAccessSetupDialog = SmartAccessSetupDialog.show(this, storage, bleManager, this::updateBleStatus);
    }

    private void authenticateSmartAccess() {
        bleManager.authenticateSmartAccess((success, message) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            updateBleStatus();
            Toast.makeText(this, AppLog.userMessage(this, "BLE", message, "İşlem tamamlanamadı. Bağlantıyı ve dijital anahtar kurulumunu kontrol edin."), Toast.LENGTH_LONG).show();
        }));
        updateBleStatus();
    }

    private void showSmartAccessDiagnostics() {
        AppLog.event(this, "BLE", bleManager.getDiagnosticsText());
        AppLog.share(this);
    }

    private void showBleConnectionDialog() {
        boolean needsPermission = Build.VERSION.SDK_INT >= 31 && (!bleManager.hasConnectPermission()
                || checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                || (Build.VERSION.SDK_INT < 31 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED);
        if (needsPermission) {
            new AlertDialog.Builder(this).setTitle("Bluetooth İzni Gerekli")
                    .setMessage("Eşleşmiş cihazları görmek ve BLE taraması için Bluetooth izinleri gerekli.")
                    .setPositiveButton("Bluetooth İzinlerini Ver", (d, w) -> requestPermissions(
                            (Build.VERSION.SDK_INT >= 31 ? new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}
                                    : new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}), 301))
                    .setNegativeButton("İptal", null).show();
            return;
        }
        List<BluetoothDevice> devices = bleManager.getPairedToggDevices();
        List<BluetoothDevice> allDevices = bleManager.getAllPairedDevices();
        List<BluetoothDevice> otherDevices = new ArrayList<>();
        List<String> options = new ArrayList<>();
        int scanIndex = options.size(); options.add(" Smart Access cihazını tara");
        final int pairedStartIndex = options.size();
        for (BluetoothDevice device : devices) options.add(bleManager.getDiscoveryLabel(device));
        int setupIndex = options.size(); options.add("Smart Access kurulumu");
        int authorizeIndex = options.size(); options.add("Smart Access oturumunu yetkilendir");
        int diagnosticsIndex = options.size(); options.add("Uygulama günlüğünü paylaş");
        for (BluetoothDevice device : allDevices) if (!devices.contains(device)) otherDevices.add(device);
        int otherIndex = -1;
        if (!otherDevices.isEmpty()) { otherIndex = options.size(); options.add(" Diğer Eşleşmiş Bluetooth Cihazları"); }
        int demoIndex = -1;
        if (storage.isDemoMode()) { demoIndex = options.size(); options.add("Demo BLE Bağlantısı"); }
        int disconnectIndex = -1;
        if (bleManager.isConnected()) { disconnectIndex = options.size(); options.add("Bağlantıyı Kes"); }
        int openIndex = -1;
        if (!bleManager.isBluetoothEnabled()) { openIndex = options.size(); options.add("Bluetooth'u Aç"); }
        final int pairedCount = devices.size(), scanChoice = scanIndex, othersChoice = otherIndex;
        final int setupChoice = setupIndex, authorizeChoice = authorizeIndex, diagnosticsChoice = diagnosticsIndex;
        final int demoChoice = demoIndex, disconnectChoice = disconnectIndex, openChoice = openIndex;
        new AlertDialog.Builder(this).setTitle("Araç Smart Access BLE Bağlantısı")
                .setItems(options.toArray(new String[0]), (dialog, which) -> {
                    if (which >= pairedStartIndex && which < pairedStartIndex + pairedCount)
                        bleManager.connectToVehicle(this, devices.get(which - pairedStartIndex));
                    else if (which == scanChoice) {
                        Toast.makeText(this, "Çevredeki Togg BLE cihazları taranıyor...", Toast.LENGTH_SHORT).show();
                        bleManager.scanForToggDevices(found -> {
                            List<String> names = new ArrayList<>();
                            for (BluetoothDevice item : found) names.add(bleManager.getDiscoveryLabel(item));
                            if (names.isEmpty()) { Toast.makeText(this, "Togg BLE cihazı bulunamadı.", Toast.LENGTH_SHORT).show(); return; }
                            new AlertDialog.Builder(this).setTitle("Bulunan Togg BLE Cihazları").setItems(names.toArray(new String[0]),
                                    (d, choice) -> bleManager.connectToVehicle(this, found.get(choice))).setNegativeButton("İptal", null).show();
                        });
                    } else if (which == setupChoice) showSmartAccessSetupDialog();
                    else if (which == authorizeChoice) authenticateSmartAccess();
                    else if (which == diagnosticsChoice) showSmartAccessDiagnostics();
                    else if (which == othersChoice) {
                        List<String> names = new ArrayList<>();
                        for (BluetoothDevice item : otherDevices) names.add(item.getName() + (bleManager.isDeviceConnected(item) ? "  [Bağlı]" : " [Eşleşmiş]"));
                        new AlertDialog.Builder(this).setTitle("Eşleşmiş Bluetooth Cihazları").setItems(names.toArray(new String[0]),
                                (d, choice) -> bleManager.connectToVehicle(this, otherDevices.get(choice))).setNegativeButton("İptal", null).show();
                    } else if (which == demoChoice) bleManager.setDemoConnected(true);
                    else if (which == disconnectChoice) bleManager.disconnect();
                    else if (which == openChoice) startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
                }).setNegativeButton("İptal", null).show();
    }    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 301 && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            showBleConnectionDialog();
        }
    }

    private void updateDoorUi() {
        if (tvDoorStatus == null) return;
        if (isDoorLocked) {
            tvDoorStatus.setText(R.string.door_locked);
            tvDoorStatus.setTextColor(getColor(R.color.status_green));
            if (btnDoorToggle != null) {
                btnDoorToggle.setText("Kapı Kilitlerini Aç");
            }
        } else {
            tvDoorStatus.setText(R.string.door_unlocked);
            tvDoorStatus.setTextColor(getColor(R.color.status_amber));
            if (btnDoorToggle != null) {
                btnDoorToggle.setText("Kapıları Kilitle");
            }
        }
    }

    private void confirmAndToggleTrunk() {
        if (!requireBleConnection()) return;
        new AlertDialog.Builder(this).setTitle("Bagaj işlemi")
                .setItems(new String[]{"Bagajı aç", "Bagajı kapat"},
                        (dialog, which) -> executeDigitalKeyAction(which == 0 ? "trunk_open" : "trunk_close"))
                .setNegativeButton(R.string.btn_cancel, null).show();
    }

    private void updateTrunkUi() {
        if (tvTrunkStatus == null) return;
        if (isTrunkOpen) {
            tvTrunkStatus.setText(R.string.trunk_opened);
            tvTrunkStatus.setTextColor(getColor(R.color.status_amber));
            if (btnTrunkToggle != null) {
                btnTrunkToggle.setText("Bagajı Kapat");
            }
        } else {
            tvTrunkStatus.setText(R.string.trunk_closed);
            tvTrunkStatus.setTextColor(getColor(R.color.text_muted));
            if (btnTrunkToggle != null) {
                btnTrunkToggle.setText("Bagajı Aç");
            }
        }
    }

    private void adjustTargetTemperature(double delta) {
        setTargetTemperature(ClimateControlStatus.stepTemperature(currentTargetTemp, delta));
    }

    private void setTargetTemperature(double celsius) {
        if (climateCommandPending) return;
        currentTargetTemp = ClimateControlStatus.clampTemperature(celsius);
        storage.setClimateTargetTemp(currentTargetTemp);
        if (tvTargetHvac != null) tvTargetHvac.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
        if (tvControlTargetTemp != null) tvControlTargetTemp.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
        if (isClimateActive) {
            climateStatusDetail = String.format(Locale.US, "Yeni hedef: %.1f°C", currentTargetTemp);
        }
        updateClimateUi();
        renderHomeCards();
    }

    private void toggleClimate() {
        if (climateCommandPending) {
            Toast.makeText(this, "İklimlendirme komutu gönderiliyor, lütfen bekleyin...", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!storage.isDemoMode() && (!storage.hasValidToken() || storage.isDemoVin())) {
            new AlertDialog.Builder(this)
                    .setTitle("Uzaktan İklimlendirme")
                    .setMessage("Uzaktan iklimlendirme için Togg ID ile giriş yapın ve aracınızın gerçek 17 haneli VIN numarasını kaydedin.")
                    .setPositiveButton(storage.hasValidToken() ? "VIN Gir" : "Togg ID Girişi",
                            (d, w) -> { if (storage.hasValidToken()) showVinInputDialog(null); else launchToggLogin(); })
                    .setNegativeButton(R.string.btn_cancel, null)
                    .show();
            return;
        }
        boolean targetChangedWhileActive = isClimateActive && currentTelemetry != null
                && Double.isFinite(currentTelemetry.targetHvacCelsius)
                && Math.abs(currentTargetTemp - currentTelemetry.targetHvacCelsius) >= 0.25;
        if (targetChangedWhileActive) {
            new AlertDialog.Builder(this)
                    .setTitle("Uzaktan İklimlendirme")
                    .setItems(new String[]{
                            String.format(Locale.US, "Sıcaklığı %.1f°C olarak güncelle", currentTargetTemp),
                            "İklimlendirmeyi Kapat"
                    }, (d, which) -> sendClimateCommand(which == 0, currentTargetTemp))
                    .setNegativeButton(R.string.btn_cancel, null)
                    .show();
            return;
        }
        final boolean targetActivate = !isClimateActive;
        String title = targetActivate ? "İklimlendirmeyi Başlat" : "İklimlendirmeyi Kapat";
        String msg = targetActivate
                ? String.format(Locale.US, "Aracın kabin iklimlendirmesi %.1f°C hedef sıcaklıkla başlatılsın mı?\n\n• Etkinleştikten sonra %d dakika boyunca açık kalır.\n• Uyku modundaki aracın uyanması 1-2 dakika sürebilir.",
                        currentTargetTemp, ClimateControlStatus.RUNTIME_MINUTES)
                : "Uzaktan iklimlendirme kapatılsın mı?";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(targetActivate ? "Başlat" : "Kapat", (d, w) -> sendClimateCommand(targetActivate, currentTargetTemp))
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void sendClimateCommand(final boolean activate, final double targetCelsius) {
        if (climateClient == null) climateClient = new TvaClimateGrpcClient(storage);
        climateCommandPending = true;
        climateStatusDetail = activate ? "Başlatma komutu gönderiliyor..." : "Kapatma komutu gönderiliyor...";
        updateClimateUi();
        climateClient.sendCommand(activate, targetCelsius, new TvaClimateGrpcClient.CommandCallback() {
            @Override
            public void onSuccess(ClimateControlStatus status, String message, boolean isLive) {
                runOnUiThread(() -> applyClimateResult(status, message, false));
            }

            @Override
            public void onAccepted(ClimateControlStatus optimisticStatus, String message) {
                runOnUiThread(() -> applyClimateResult(optimisticStatus, message, true));
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    climateCommandPending = false;
                    climateStatusDetail = "";
                    updateClimateUi();
                    Toast.makeText(MainActivity.this, AppLog.userMessage(MainActivity.this, "CLIMATE", message,
                            "İklimlendirme komutu tamamlanamadı."), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void applyClimateResult(ClimateControlStatus status, String message, boolean pendingWakeup) {
        if (isFinishing() || isDestroyed()) return;
        climateCommandPending = false;
        if (status != null) {
            isClimateActive = status.active;
            currentTargetTemp = status.targetOrDefault(currentTargetTemp);
            hasLiveClimateReadback = true;
            lastClimateUpdateElapsedMs = android.os.SystemClock.elapsedRealtime();
            storage.setClimateTargetTemp(currentTargetTemp);
            if (currentTelemetry != null) {
                currentTelemetry = currentTelemetry.withClimate(currentTargetTemp, isClimateActive, isDefrostActive);
                storage.saveActiveTelemetry(currentTelemetry);
                dbHelper.insert(currentTelemetry);
                ToggAppWidgetProvider.updateAllWidgets(this);
                WearSyncManager.syncTelemetry(this, currentTelemetry);
            }
        }
        climateStatusDetail = pendingWakeup
                ? (isClimateActive ? "Sunucu kabul etti · Araç uyanıyor" : "Kapatma iletildi · Araç onayı bekleniyor")
                : "";
        if (tvTargetHvac != null) tvTargetHvac.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
        if (tvControlTargetTemp != null) tvControlTargetTemp.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
        updateClimateUi();
        renderHomeCards();
        renderQuickActionsBar();
        Toast.makeText(this, AppLog.userMessage(this, "CLIMATE", message, "İklimlendirme durumu güncellendi."), Toast.LENGTH_LONG).show();
    }

    private void refreshClimateStatus() {
        if (climateClient == null) climateClient = new TvaClimateGrpcClient(storage);
        climateClient.fetchStatus(new TvaClimateGrpcClient.StatusCallback() {
            @Override
            public void onSuccess(ClimateControlStatus status, boolean isLive) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || status == null) return;
                    isClimateActive = status.active;
                    if (status.hasTemperature) {
                        currentTargetTemp = status.targetTemperatureCelsius;
                    }
                    hasLiveClimateReadback = true;
                    lastClimateUpdateElapsedMs = android.os.SystemClock.elapsedRealtime();
                    climateStatusDetail = "";
                    if (currentTelemetry != null) {
                        currentTelemetry = currentTelemetry.withClimate(currentTargetTemp, isClimateActive, currentTelemetry.isDefrostActive);
                        storage.saveActiveTelemetry(currentTelemetry);
                        ToggAppWidgetProvider.updateAllWidgets(MainActivity.this);
                        WearSyncManager.syncTelemetry(MainActivity.this, currentTelemetry);
                    }
                    if (tvTargetHvac != null) tvTargetHvac.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
                    if (tvControlTargetTemp != null) tvControlTargetTemp.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
                    updateClimateUi();
                    renderHomeCards();
                });
            }

            @Override
            public void onError(String message) {
                AppLog.event(MainActivity.this, "CLIMATE", "STATUS_FETCH_SKIPPED " + message);
            }
        });
    }

    private void toggleDefrost() {
        Toast.makeText(this, "Buğu çözme alanı Togg TVA uzaktan iklimlendirme protokolünde (HvacInfo) bulunmuyor.", Toast.LENGTH_LONG).show();
    }

    private void updateClimateUi() {
        boolean targetChangedWhileActive = isClimateActive && currentTelemetry != null
                && Double.isFinite(currentTelemetry.targetHvacCelsius)
                && Math.abs(currentTargetTemp - currentTelemetry.targetHvacCelsius) >= 0.25;
        if (tvClimateStatus != null) {
            if (climateCommandPending) {
                tvClimateStatus.setText(climateStatusDetail.isEmpty() ? "Komut gönderiliyor..." : climateStatusDetail);
                tvClimateStatus.setTextColor(getColor(R.color.status_amber));
            } else if (!climateStatusDetail.isEmpty()) {
                tvClimateStatus.setText(climateStatusDetail);
                tvClimateStatus.setTextColor(getColor(R.color.status_amber));
            } else if (isClimateActive) {
                tvClimateStatus.setText(String.format(Locale.US, "%s (%.1f°C)", getString(R.string.climate_running), currentTargetTemp));
                tvClimateStatus.setTextColor(getColor(R.color.status_green));
            } else {
                tvClimateStatus.setText(R.string.climate_off);
                tvClimateStatus.setTextColor(getColor(R.color.text_muted));
            }
        }
        if (btnClimateToggle != null) {
            btnClimateToggle.setEnabled(!climateCommandPending);
            if (climateCommandPending) {
                btnClimateToggle.setText("Gönderiliyor...");
            } else if (targetChangedWhileActive) {
                btnClimateToggle.setText(String.format(Locale.US, "%.1f°C Uygula / Kapat", currentTargetTemp));
            } else {
                btnClimateToggle.setText(isClimateActive ? R.string.action_stop_climate : R.string.action_start_climate);
            }
        }
        if (btnDefrost != null) {
            btnDefrost.setEnabled(true);
            btnDefrost.setAlpha(0.6f);
            btnDefrost.setTextColor(getColor(R.color.text_muted));
        }
        if (climateDialView != null) {
            climateDialView.setState(currentTargetTemp, isClimateActive, !climateCommandPending);
        }
        if (btnTempMinus != null) {
            btnTempMinus.setEnabled(!climateCommandPending && currentTargetTemp > ClimateControlStatus.MIN_TEMP_C + 0.01);
        }
        if (btnTempPlus != null) {
            btnTempPlus.setEnabled(!climateCommandPending && currentTargetTemp < ClimateControlStatus.MAX_TEMP_C - 0.01);
        }
    }

    private void refreshTelemetry() {
        swipeRefresh.setRefreshing(true);
        tvSyncStatus.setText("GÜNCELLENİYOR...");
        refreshClimateStatus();
        if (driveCloudSectionsController != null) {
            driveCloudSectionsController.onPullToRefresh();
        }

        apiClient.fetchTelemetry(new TvaApiClient.TelemetryCallback() {
            @Override
            public void onSuccess(VehicleTelemetry telemetry, boolean isLive) {
                VehicleTelemetry incoming = telemetry != null ? telemetry : currentTelemetry;
                if (incoming == null) {
                    runOnUiThread(() -> { swipeRefresh.setRefreshing(false); tvSyncStatus.setText("VERİ YOK"); });
                    return;
                }
                if (hasLiveClimateReadback && !Double.isFinite(incoming.targetHvacCelsius)) {
                    incoming = incoming.withClimate(currentTargetTemp, isClimateActive, incoming.isDefrostActive);
                } else if (!hasLiveClimateReadback && !Double.isFinite(incoming.targetHvacCelsius)
                        && currentTelemetry != null && storage.getVin().equalsIgnoreCase(currentTelemetry.vin)
                        && currentTelemetry.isClimateActive) {
                    incoming = incoming.withClimate(
                            Double.isFinite(currentTelemetry.targetHvacCelsius) ? currentTelemetry.targetHvacCelsius : currentTargetTemp,
                            true, incoming.isDefrostActive);
                }
                final VehicleTelemetry updatedTelemetry = incoming;
                currentTelemetry = updatedTelemetry;
                dbHelper.insert(updatedTelemetry);
                storage.saveActiveTelemetry(updatedTelemetry);
                ToggAppWidgetProvider.updateAllWidgets(MainActivity.this);
                storage.setLastRefresh(System.currentTimeMillis());
                if (updatedTelemetry.timestampMillis > 0) {
                    storage.setLastSync(updatedTelemetry.timestampMillis);
                }
                runOnUiThread(() -> {
                    AppLog.event(MainActivity.this, "TELEMETRY", "DRIVE_MODE " + (updatedTelemetry.driveMode.isEmpty() ? "UNKNOWN" : updatedTelemetry.driveMode) + " source=" + (isLive ? "CLOUD" : "CACHE_OR_DEMO") + " vehicleDataTime=" + updatedTelemetry.timestampMillis);
                    renderTelemetry(updatedTelemetry, !isLive);
                    swipeRefresh.setRefreshing(false);
                    if (isLive) {
                        Toast.makeText(MainActivity.this, "Canlı telemetri alındı", Toast.LENGTH_SHORT).show();
                    }
                });
            }

            @Override
            public void onError(String message, VehicleTelemetry fallback) {
                currentTelemetry = fallback;
                if (fallback != null) dbHelper.insert(fallback);
                ToggAppWidgetProvider.updateAllWidgets(MainActivity.this);
                runOnUiThread(() -> {
                    renderTelemetry(fallback, true);
                    swipeRefresh.setRefreshing(false);
                    Toast.makeText(MainActivity.this, AppLog.userMessage(MainActivity.this, "TELEMETRY", message, "Araç verileri alınamadı. Bağlantınızı ve oturumunuzu kontrol edin."), Toast.LENGTH_LONG).show();

                    // If VIN is missing, default demo VIN, or vehicle permission error
                    if (storage.isDemoVin() || (message != null && (message.contains("Şasi") || message.contains("şasi") || message.contains("VIN") || message.contains("permission") || message.contains("access")))) {
                        showVinInputDialog("Araç bilgilerinizi ve erişim yetkinizi kontrol edin.");
                    } else if (message != null && (message.contains("Oturum Süresi Doldu") || !storage.hasValidToken())) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Togg ID Girişi")
                                .setMessage("Togg ID oturumunuzun süresi doldu veya yetkilendirme yenilenemedi. Yeniden giriş yapmak ister misiniz?")
                                .setPositiveButton("Giriş Yap", (dialog, which) -> launchToggLogin())
                                .setNegativeButton("Daha Sonra", null)
                                .show();
                    }
                });
            }
        });
    }

    private void renderTelemetry(VehicleTelemetry t, boolean isDemo) {
        if (t == null) return;
        com.togg.companion.core.SmartAccessProtocol.RawStatus signed = bleManager == null ? null : bleManager.getSmartAccessStatus();
        if (!isDemo && signed != null && storage.getVin().equalsIgnoreCase(t.vin)) {
            t = t.withSmartAccessStatus(signed);
            currentTelemetry = t;
        }
        if (bleManager != null) bleManager.setTelemetry(t);
        storage.saveActiveTelemetry(t);
        ToggAppWidgetProvider.updateAllWidgets(this);

        // Vehicle Header with single clean timestamp
        tvVehicleTitle.setText(storage.getVehicleName());
        tvVehiclePlate.setText(t.plate != null && !t.plate.isEmpty() ? t.plate : getString(R.string.plate_placeholder));
        if (tvVehicleVin != null) {
            long vehicleSync = t.timestampMillis > 0 ? t.timestampMillis : storage.getLastRefresh();
            String syncLabel = vehicleSync > 0 ? formatTrumoreSyncTime(vehicleSync) : "--:--";
            tvVehicleVin.setText("Son güncelleme: " + syncLabel);
        }
        tvSyncStatus.setText(isDemo ? "Demo" : "Canlı");
        updateEmotorCard();

        // 1. Batarya & Şarj
        String chargeStatusText = com.togg.companion.core.ChargingInfo.statusText(t.isCharging, t.chargePowerKw);
        tvBatterySoc.setText(t.batterySocPercent + "%");
        tvRangeKm.setText(t.estimatedRangeKm + " km");
        tvChargingStatus.setText(chargeStatusText);
        if (batteryDetailGauge != null) {
            batteryDetailGauge.setBatteryState(t.batterySocPercent, t.estimatedRangeKm,
                    t.isCharging, t.isCharging ? chargeStatusText : (t.chargeMode != null ? t.chargeMode : ""));
        }
        if (tvChargeMode != null) {
            tvChargeMode.setText(t.chargeMode != null ? t.chargeMode : "—");
        }
        if (tvChargePower != null) {
            ((View) tvChargePower.getParent()).setVisibility(t.isCharging
                    && !com.togg.companion.core.ChargingInfo.knownPower(t.chargePowerKw) ? View.GONE : View.VISIBLE);
            tvChargePower.setText(com.togg.companion.core.ChargingInfo.powerText(t.chargePowerKw));
        }
        if (tvBatteryCapacity != null) {
            tvBatteryCapacity.setText(String.format("%.1f kWh", t.batteryTotalCapacityKwh));
        }
        if (tvLastChargeKwh != null) {
            tvLastChargeKwh.setText(Double.isFinite(t.lastChargeEnergyKwh)
                    ? String.format(Locale.US, "+%.1f kWh", t.lastChargeEnergyKwh) : "—");
        }
        if (tvBatteryDiagnostics != null) {
            List<String> battInfo = new ArrayList<>();
            if (Double.isFinite(t.batteryTempCelsius)) {
                battInfo.add(String.format(Locale.US, "Sıcaklık: %.1f°C", t.batteryTempCelsius));
            }
            if (t.batteryCycleCount >= 0) {
                battInfo.add("Çevrim: " + t.batteryCycleCount);
            }
            tvBatteryDiagnostics.setVisibility(battInfo.isEmpty() ? View.GONE : View.VISIBLE);
            tvBatteryDiagnostics.setText(String.join("  ·  ", battInfo));
        }

        // 2. 12V Akü & Sistem
        tv12vSoc.setText("%" + t.lowVoltage12vPercent);
        if (t.is12vBatteryLow()) {
            tv12vStatus.setText(getString(R.string.aux_battery_warn));
            tv12vStatus.setTextColor(getColor(R.color.status_red));
            tv12vSoc.setTextColor(getColor(R.color.status_red));
        } else {
            tv12vStatus.setText(getString(R.string.aux_battery_ok));
            tv12vStatus.setTextColor(getColor(R.color.status_green));
            tv12vSoc.setTextColor(getColor(R.color.status_green));
        }
        if (tv12vVolts != null) {
            tv12vVolts.setText(Double.isFinite(t.lowVoltage12vVolts)
                    ? String.format(Locale.US, "%.1f V", t.lowVoltage12vVolts) : "—");
        }

        // 3. Lastikler & TPMS (PSI olarak gösterim)
        tvTpFL.setText(formatWheelPressureAndTemp(t.getTirePressurePsiFL(), t.tireTempFL));
        tvTpFR.setText(formatWheelPressureAndTemp(t.getTirePressurePsiFR(), t.tireTempFR));
        tvTpRL.setText(formatWheelPressureAndTemp(t.getTirePressurePsiRL(), t.tireTempRL));
        tvTpRR.setText(formatWheelPressureAndTemp(t.getTirePressurePsiRR(), t.tireTempRR));

        // 4. İklimlendirme / HVAC
        tvCabinTemp.setText(Double.isFinite(t.cabinTempCelsius) ? String.format(Locale.US, "%.1f°C", t.cabinTempCelsius) : "—");
        currentTargetTemp = Double.isFinite(t.targetHvacCelsius) && t.targetHvacCelsius >= 15.0
                ? ClimateControlStatus.clampTemperature(t.targetHvacCelsius)
                : storage.getClimateTargetTemp();
        tvTargetHvac.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
        tvControlTargetTemp.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
        tvOutdoorTemp.setText(Double.isFinite(t.outdoorTempCelsius) ? String.format(Locale.US, "%.1f°C", t.outdoorTempCelsius) : "—");

        isClimateActive = t.isClimateActive;
        isDefrostActive = t.isDefrostActive;
        updateClimateUi();

        // 5. Kapılar & Güvenlik
        isDoorLocked = t.isLocked;
        isTrunkOpen = t.trunkOpen;
        updateDoorUi();
        updateTrunkUi();
        updateSecurityTelemetryUi(t, isDemo);

        // 6. Sürüş İstatistikleri
        if (tvDriveMode != null) {
            tvDriveMode.setText(formatDriveMode(t.driveMode));
        }
        if (driveOdometerContainer != null) {
            driveOdometerContainer.removeAllViews();
            driveOdometerContainer.addView(buildOdometerCard(t));
        }
        updateTripStatsUi();

        // 7. Konum & Park (Harita tab)
        resolveParkAddress(t.latitude, t.longitude);
        updateParkDuration(t.timestampMillis);
        renderLocationMapInTab(t);

        // 0. Ana Sayfa Kartları (Custom Order)
        renderHomeCards();

        // 5. Dijital Anahtar Kartı

        // Sync to Samsung Galaxy Watch (Wear OS)
        com.togg.companion.wearable.WearSyncManager.syncTelemetry(this, t);
    }

    private void handleActionIntent(Intent intent) {
        if (intent == null) return;
        String cmd = intent.getStringExtra("action_command");
        if (cmd == null && intent.getAction() != null) {
            String act = intent.getAction();
            if (act.contains("LOCK") && !act.contains("UNLOCK")) cmd = "lock";
            else if (act.contains("UNLOCK")) cmd = "unlock";
            else if (act.contains("CLIMATE_START")) cmd = "climate_start";
            else if (act.contains("CLIMATE_STOP")) cmd = "climate_stop";
            else if (act.contains("DEFROST")) cmd = "defrost";
            else if (act.contains("TRUNK")) cmd = "trunk";
            else if (act.contains("LOCATE")) cmd = "locate";
        }
        if (cmd != null) {
            switch (cmd.toLowerCase(Locale.ROOT)) {
                case "lock":
                    if (!isDoorLocked) executeDigitalKeyAction("lock");
                    break;
                case "unlock":
                    if (isDoorLocked) executeDigitalKeyAction("unlock");
                    break;
                case "climate_start":
                    selectTab(TAB_CLIMATE);
                    sendClimateCommand(true, currentTargetTemp);
                    break;
                case "climate_stop":
                    selectTab(TAB_CLIMATE);
                    sendClimateCommand(false, currentTargetTemp);
                    break;
                case "defrost":
                    toggleDefrost();
                    break;
                case "trunk":
                    confirmAndToggleTrunk();
                    break;
                case "locate":
                    openNavigationToCar();
                    break;
            }
        }
    }

    public void executeDigitalKeyAction(String action) {
        if ("emotor".equalsIgnoreCase(action) || "start_drive".equalsIgnoreCase(action)) {
            toggleReadyToDrive();
            return;
        }
        VehicleBleManager.VehicleCommand command;
        if ("lock".equalsIgnoreCase(action)) {
            command = VehicleBleManager.VehicleCommand.LOCK;
        } else if ("unlock".equalsIgnoreCase(action)) {
            command = VehicleBleManager.VehicleCommand.UNLOCK;
        } else if ("trunk".equalsIgnoreCase(action)) {
            confirmAndToggleTrunk();
            return;
        } else if ("trunk_open".equalsIgnoreCase(action)) {
            command = VehicleBleManager.VehicleCommand.TRUNK_OPEN;
        } else if ("trunk_close".equalsIgnoreCase(action)) {
            command = VehicleBleManager.VehicleCommand.TRUNK_CLOSE;
        } else {
            Toast.makeText(this, "Bu araç kontrolü henüz etkin değil.", Toast.LENGTH_SHORT).show();
            return;
        }
        sendVehicleCommand(command);
    }

    private boolean isReadyToDriveNow() {
        com.togg.companion.core.SmartAccessProtocol.RawStatus signed = bleManager.getSmartAccessStatus();
        return signed != null ? signed.vehStat == com.togg.companion.core.SmartAccessProtocol.PowerState.DRIVING
                : currentTelemetry != null && currentTelemetry.isReadyToDrive;
    }

    private void toggleReadyToDrive() {
        if (isReadyToDriveNow()) {
            Toast.makeText(this, "Araç READY modunda. Motor durdurma komutu henüz desteklenmiyor.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!requireBleConnection()) return;
        sendVehicleCommand(VehicleBleManager.VehicleCommand.EMOTOR_START);
    }

    private void handleDigitalKeyIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        DigitalKey parsedKey = null;

        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            parsedKey = DigitalKeyManager.parseFromUri(intent.getData());
        } else if (Intent.ACTION_SEND.equals(action)) {
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (sharedText == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
                CharSequence clipText = intent.getClipData().getItemAt(0).coerceToText(this);
                if (clipText != null) sharedText = clipText.toString();
            }
            if (sharedText != null) {
                parsedKey = DigitalKeyManager.parseFromInput(sharedText);
            }
        }

        if (parsedKey != null) {
            showRegisterDigitalKeyDialog(parsedKey);
        }
    }

    private void showRegisterDigitalKeyDialog(DigitalKey key) {
        if (key == null || isFinishing() || isDestroyed()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(" Trumore Dijital Anahtar Paylaşımı");

        String msg = "Trumore uygulamasından yeni bir dijital anahtar paylaşımı algılandı:\n\n"
                + "• Plaka / Araç: " + key.getVehicleDisplay() + "\n"
                + "• Kullanıcı: " + key.recipientName + "\n"
                + "• Geçerlilik: " + key.getRemainingTimeDisplay() + "\n"
                + "• Yetkiler: " + key.getPermissionsSummary() + "\n\n"
                + "Bu davet henüz etkin bir araç anahtarı değildir. Smart Access kurulumu doğrulandıktan sonra araç erişimi sağlanabilir. Daveti kaydetmek istiyor musunuz?";
        builder.setMessage(msg);

        builder.setPositiveButton("Daveti Kaydet", (dialog, which) -> {
            DigitalKeyManager mgr = new DigitalKeyManager(this);
            mgr.saveKey(key);
            WearSyncManager.syncDigitalKey(this, key);
                renderHomeCards();
            selectTab(TAB_SECURITY); // Switch to Security tab
            Toast.makeText(this, "Davet kaydedildi; araç anahtarı aktivasyonu bekleniyor.", Toast.LENGTH_LONG).show();
        });

        builder.setNeutralButton("Trumore'u Aç", (dialog, which) -> {
            if (!TrumoreBridge.openSmartDevice(this)) Toast.makeText(this, "Trumore uygulaması açılamadı.", Toast.LENGTH_SHORT).show();
        });

        builder.setNegativeButton("İptal", null);
        builder.show();
    }

    private void showManageDigitalKeyDialog() {
        if (isFinishing() || isDestroyed()) return;

        DigitalKeyManager keyMgr = new DigitalKeyManager(this);
        DigitalKey currentKey = keyMgr.getActiveKey();

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(" Trumore Dijital Anahtar Yönetimi");

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dpToPx(20), dpToPx(12), dpToPx(20), dpToPx(12));

        Button setupAccess = new Button(this);
        setupAccess.setText("Smart Access kurulumu ve yetkilendirme");
        layout.addView(setupAccess);
        Button diagnostics = new Button(this);
        diagnostics.setText("Uygulama günlüğünü paylaş");
        layout.addView(diagnostics);

        if (currentKey != null) {
            TextView tvCur = new TextView(this);
            tvCur.setText("Mevcut Kayıt:\n• Araç: " + currentKey.getVehicleDisplay() + "\n• Süre: " + currentKey.getRemainingTimeDisplay() + "\n• Durum: " + (currentKey.isValid() ? "Yerel kayıt geçerli" : currentKey.isExpired() ? "Süresi dolmuş" : "Aktivasyon bekleniyor"));
            tvCur.setTextColor(getColor(R.color.text_primary));
            tvCur.setTextSize(13);
            tvCur.setPadding(0, 0, 0, dpToPx(10));
            layout.addView(tvCur);
        }

        TextView tvPrompt = new TextView(this);
        tvPrompt.setText("Trumore'dan paylaşılan dijital anahtar davetini yapıştırın:");
        tvPrompt.setTextColor(getColor(R.color.text_secondary));
        tvPrompt.setTextSize(12);
        layout.addView(tvPrompt);

        final EditText etKeyInput = new EditText(this);
        etKeyInput.setHint("Davet bağlantısı veya mesajı");
        etKeyInput.setTextSize(14);
        layout.addView(etKeyInput);

        ScrollView keyScroll = new ScrollView(this);
        keyScroll.addView(layout);
        builder.setView(keyScroll);

        builder.setPositiveButton("Daveti Kaydet", (dialog, which) -> {
            String input = etKeyInput.getText().toString().trim();
            if (input.isEmpty()) {
                if (currentKey != null && currentKey.isValid()) {
                    WearSyncManager.syncDigitalKey(this, currentKey);
                    Toast.makeText(this, "Mevcut anahtar akıllı saate aktarıldı! ", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "Lütfen bir anahtar bağlantısı veya kodu giriniz.", Toast.LENGTH_SHORT).show();
                }
                return;
            }

            DigitalKey parsed = DigitalKeyManager.parseFromInput(input);
            if (parsed != null) {
                keyMgr.saveKey(parsed);
                WearSyncManager.syncDigitalKey(this, parsed);
                        renderHomeCards();
                Toast.makeText(this, "Davet kaydedildi; araç anahtarı aktivasyonu bekleniyor.", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "Geçersiz anahtar formatı! Trumore bağlantısı veya SE- referans kodu bekleniyor.", Toast.LENGTH_LONG).show();
            }
        });

        if (currentKey != null) {
            builder.setNeutralButton(" Sil", (dialog, which) -> {
                keyMgr.removeKey();
                WearSyncManager.syncDigitalKey(this, null);
                        renderHomeCards();
                Toast.makeText(this, "Dijital anahtar silindi ve saatten kaldırıldı.", Toast.LENGTH_SHORT).show();
            });
        }

        builder.setNegativeButton("Kapat", null);
        AlertDialog keyDialog = builder.create();
        setupAccess.setOnClickListener(view -> { keyDialog.dismiss(); showSmartAccessSetupDialog(); });
        diagnostics.setOnClickListener(view -> { keyDialog.dismiss(); showSmartAccessDiagnostics(); });
        keyDialog.show();
    }

    // ==========================================
    // SÜRÜŞ MODU, YOLCULUK İSTATİSTİKLERİ & PARK
    // ==========================================

    private void setTripType(int type) {
        selectedTripType = type;
        if (btnTripCurrent != null) {
            boolean active = (type == 0);
            btnTripCurrent.setBackgroundResource(active ? R.drawable.tab_selected_bg : android.R.color.transparent);
            btnTripCurrent.setTextColor(getColor(active ? R.color.accent_togg : R.color.text_secondary));
            btnTripCurrent.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (btnTripCharge != null) {
            boolean active = (type == 1);
            btnTripCharge.setBackgroundResource(active ? R.drawable.tab_selected_bg : android.R.color.transparent);
            btnTripCharge.setTextColor(getColor(active ? R.color.accent_togg : R.color.text_secondary));
            btnTripCharge.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (btnTripMy != null) {
            boolean active = (type == 2);
            btnTripMy.setBackgroundResource(active ? R.drawable.tab_selected_bg : android.R.color.transparent);
            btnTripMy.setTextColor(getColor(active ? R.color.accent_togg : R.color.text_secondary));
            btnTripMy.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
        updateTripStatsUi();
    }

    private void updateTripStatsUi() {
        if (currentTelemetry == null) return;
        VehicleTelemetry.TripData trip;
        if (selectedTripType == 0) {
            trip = currentTelemetry.currentTrip != null ? currentTelemetry.currentTrip :
                    new VehicleTelemetry.TripData(currentTelemetry.lastTripDistanceKm, currentTelemetry.lastTripDurationMin, currentTelemetry.lastTripAvgConsumption, currentTelemetry.lastTripAvgSpeed);
        } else if (selectedTripType == 1) {
            trip = currentTelemetry.lastChargeTrip != null ? currentTelemetry.lastChargeTrip :
                    new VehicleTelemetry.TripData(0.0, 0, 0.0, 0);
        } else {
            trip = currentTelemetry.myTrip != null ? currentTelemetry.myTrip :
                    new VehicleTelemetry.TripData(0.0, 0, 0.0, 0);
        }

        if (tvTripDist != null) {
            tvTripDist.setText(String.format(Locale.getDefault(), "%d km", Math.round(trip.distanceKm)));
        }
        if (tvTripDur != null) {
            int h = trip.durationMinutes / 60;
            int m = trip.durationMinutes % 60;
            if (h > 0) {
                tvTripDur.setText(String.format(Locale.getDefault(), "%d sa %d dk", h, m));
            } else {
                tvTripDur.setText(String.format(Locale.getDefault(), "%d dk", m));
            }
        }
        if (tvTripConsumption != null) {
            tvTripConsumption.setText(String.format(Locale.US, "%.1f kWh/100 km", trip.avgConsumption));
        }
        if (tvTripSpeed != null) {
            tvTripSpeed.setText(String.format(Locale.getDefault(), "%d km/s", trip.avgSpeed));
        }
    }

    private String formatDriveMode(String rawMode) {
        return "Mod: " + com.togg.companion.core.DriveMode.label(rawMode);
    }

    private void showDriveModeSelector() {
        Toast.makeText(this, "Sürüş modu kontrolü araçta henüz etkin değil.", Toast.LENGTH_SHORT).show();
    }

    private void activateDriveMode(String mode) {
        Toast.makeText(this, "Sürüş modu kontrolü araçta henüz etkin değil.", Toast.LENGTH_SHORT).show();
    }

    private void resolveParkAddress(double lat, double lon) {
        if (tvGpsCoords != null) {
            tvGpsCoords.setText(hasUsableCoordinates(lat, lon)
                    ? String.format(Locale.US, "%.5f, %.5f", lat, lon)
                    : "");
        }
        if (!hasUsableCoordinates(lat, lon)) {
            if (tvParkAddress != null) tvParkAddress.setText("Konum mevcut değil");
            return;
        }
        new Thread(() -> {
            try {
                Geocoder geocoder = new Geocoder(MainActivity.this, new Locale("tr", "TR"));
                List<Address> addresses = geocoder.getFromLocation(lat, lon, 1);
                if (addresses != null && !addresses.isEmpty()) {
                    Address a = addresses.get(0);
                    StringBuilder sb = new StringBuilder();
                    if (a.getSubLocality() != null) {
                        sb.append(a.getSubLocality()).append(", ");
                    } else if (a.getThoroughfare() != null) {
                        sb.append(a.getThoroughfare()).append(", ");
                    }
                    if (a.getSubAdminArea() != null) {
                        sb.append(a.getSubAdminArea()).append(" / ");
                    } else if (a.getLocality() != null) {
                        sb.append(a.getLocality()).append(" / ");
                    }
                    if (a.getAdminArea() != null) {
                        sb.append(a.getAdminArea());
                    }
                    String res = sb.toString().trim();
                    if (res.endsWith(",") || res.endsWith("/")) {
                        res = res.substring(0, res.length() - 1).trim();
                    }
                    if (!res.isEmpty()) {
                        String finalRes = res;
                        storage.saveLastLocation(lat, lon, finalRes);
                        if (currentTelemetry != null) {
                            currentTelemetry = currentTelemetry.withLocation(lat, lon, finalRes);
                            storage.saveActiveTelemetry(currentTelemetry);
                            dbHelper.insert(currentTelemetry);
                            WearSyncManager.syncTelemetry(MainActivity.this, currentTelemetry);
                        }
                        ToggAppWidgetProvider.updateAllWidgets(MainActivity.this);
                        runOnUiThread(() -> {
                            if (tvParkAddress != null) tvParkAddress.setText(finalRes);
                            if (homeLocationAddressTv != null) homeLocationAddressTv.setText(finalRes);
                        });
                        return;
                    }
                }
            } catch (Exception ignored) {}
            runOnUiThread(() -> {
                if (tvParkAddress != null) {
                    tvParkAddress.setText(String.format(Locale.US, "%.4f, %.4f", lat, lon));
                }
            });
        }).start();
    }

    private void updateParkDuration(long timestampMillis) {
        if (tvParkDuration == null) return;
        if (timestampMillis <= 0) {
            tvParkDuration.setText("");
            return;
        }
        long elapsed = Math.max(0L, System.currentTimeMillis() - timestampMillis);
        long minutes = elapsed / (1000 * 60);
        if (minutes < 1) {
            tvParkDuration.setText("Az önce güncellendi");
        } else if (minutes < 60) {
            tvParkDuration.setText(String.format(Locale.getDefault(), "%d dk önce", minutes));
        } else {
            long h = minutes / 60;
            long m = minutes % 60;
            tvParkDuration.setText(String.format(Locale.getDefault(), "%d sa %d dk", h, m));
        }
    }

    private void renderLocationMapInTab(VehicleTelemetry t) {
        if (locationMapContainer == null || t == null) return;
        double lat = hasUsableCoordinates(t.latitude, t.longitude) ? t.latitude : storage.getLastLat();
        double lon = hasUsableCoordinates(t.latitude, t.longitude) ? t.longitude : storage.getLastLon();
        String key = hasUsableCoordinates(lat, lon)
                ? String.format(Locale.US, "%.4f,%.4f", lat, lon) : "none";
        if (key.equals(locationMapContainer.getTag()) && locationMapContainer.getChildCount() > 0) {
            return;
        }
        locationMapContainer.setTag(key);
        locationMapContainer.removeAllViews();
        if (!hasUsableCoordinates(lat, lon)) {
            TextView empty = new TextView(this);
            empty.setText("Araç konumu henüz alınmadı");
            empty.setTextColor(getColor(R.color.text_muted));
            empty.setGravity(Gravity.CENTER);
            empty.setBackgroundResource(R.drawable.tile_bg);
            locationMapContainer.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(140)));
            return;
        }
        WebView mapWebView = new WebView(this);
        mapWebView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(220)));
        mapWebView.setBackgroundResource(R.drawable.bg_map_frame);
        mapWebView.setClipToOutline(true);
        android.graphics.ColorMatrix mapColors = new android.graphics.ColorMatrix();
        mapColors.setSaturation(0f);
        android.graphics.Paint mapPaint = new android.graphics.Paint();
        mapPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(mapColors));
        mapWebView.setLayerType(View.LAYER_TYPE_HARDWARE, mapPaint);

        WebSettings ws = mapWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadsImagesAutomatically(true);
        mapWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request != null && request.getUrl() != null) {
                    String u = request.getUrl().toString();
                    if (!u.contains("output=embed") && !u.startsWith("data:")) {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl())); return true; }
                        catch (Exception ignored) { }
                    }
                }
                return false;
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                scheduleMapSnapshotCapture(mapWebView, lat, lon);
            }
        });
        mapWebView.setOnTouchListener((v, event) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            return false;
        });
        String mapHtml = "<!DOCTYPE html><html><head>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no'>"
                + "<style>*{margin:0;padding:0;box-sizing:border-box}html,body{width:100%;height:100%;overflow:hidden;background:#0F1724}"
                + "iframe{width:100%;height:100%;border:none;border-radius:12px;display:block}</style></head>"
                + "<body><iframe src='https://maps.google.com/maps?q=" + lat + "," + lon + "&amp;hl=tr&amp;z=16&amp;output=embed' allowfullscreen></iframe></body></html>";
        mapWebView.loadDataWithBaseURL("https://maps.google.com", mapHtml, "text/html", "UTF-8", null);
        locationMapContainer.addView(mapWebView);
        mapWebView.postDelayed(() -> scheduleMapSnapshotCapture(mapWebView, lat, lon), 2800);
    }

    // ==========================================
    // ANA SAYFA (DASHBOARD) KARTLARI & DÜZENLEME
    // ==========================================

    private static final String CARD_BATTERY = "battery";
    private static final String CARD_CONTROLS = "controls";
    private static final String CARD_DRIVE = "drive";
    private static final String CARD_TIRES = "tires";
    private static final String CARD_LOCATION = "location";
    private static final String CARD_CLIMATE = "climate";
    private static final String CARD_12V = "12v";
    private static final String CARD_DIGITAL_KEY = "digital_key";

    private void renderHomeCards() {
        if (homeCardsContainer == null) return;
        homeCardsContainer.removeAllViews();
        abrpHomeStateTv = null;
        abrpHomeStatus = null;
        homeLocationAddressTv = null;
        VehicleTelemetry t = currentTelemetry;
        if (t == null) return;

        View alertBanner = buildSecurityOrWarningBanner(t);
        if (alertBanner != null) {
            homeCardsContainer.addView(alertBanner);
        }

        android.content.res.Configuration config = getResources().getConfiguration();
        int columns = config.screenWidthDp >= 360 && config.fontScale <= 1.25f ? 2 : 1;
        List<List<String>> rows = com.togg.companion.core.HomeCardLayout.rows(
                storage.getHomeCardsOrder(), storage.getHomeCardsVisible(), columns);
        for (List<String> keys : rows) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (int j = 0; j < keys.size(); j++) {
                String key = keys.get(j);
                View card = "odometer".equals(key) ? buildOdometerCompactCard(t) : buildHomeCard(key, t);
                if (card == null) continue;
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                params.bottomMargin = dpToPx(12);
                if (j > 0) params.setMarginStart(dpToPx(6));
                if (j < columns - 1) params.setMarginEnd(dpToPx(6));
                row.addView(card, params);
            }
            if (columns == 2 && keys.size() == 1) {
                View spacer = new View(this);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, 1, 1f);
                sLp.setMarginStart(dpToPx(6));
                row.addView(spacer, sLp);
            }
            homeCardsContainer.addView(row);
        }
    }

    private View buildVisualBatteryHeroCard(VehicleTelemetry t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackgroundResource(R.drawable.card_bg_mint);
        card.setPadding(dpToPx(16), dpToPx(10), dpToPx(16), dpToPx(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dpToPx(12);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> selectTab(TAB_BATTERY));

        BatteryArcGaugeView gauge = new BatteryArcGaugeView(this);
        String chargeText = t.isCharging
                ? com.togg.companion.core.ChargingInfo.statusText(true, t.chargePowerKw)
                : (t.chargeMode != null && !t.chargeMode.isEmpty() ? t.chargeMode : "");
        gauge.setBatteryState(t.batterySocPercent, t.estimatedRangeKm, t.isCharging, chargeText);
        card.addView(gauge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View buildVisualCarCard(VehicleTelemetry t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dpToPx(12), dpToPx(12), dpToPx(12), dpToPx(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dpToPx(12);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setFocusable(true);
        boolean anyOpen = t.isAnyWindowOpen() || t.doorOpenFL || t.doorOpenFR
                || t.doorOpenRL || t.doorOpenRR || t.trunkOpen;
        card.setOnClickListener(v -> selectTab(anyOpen ? TAB_SECURITY : TAB_TIRES));

        VehicleStatusVisualView visual = new VehicleStatusVisualView(this);
        visual.setTelemetry(t);
        card.addView(visual, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dpToPx(8);
        pillRow.setLayoutParams(rowLp);

        TextView tiresPill = new TextView(this);
        tiresPill.setText("Lastikler ›");
        tiresPill.setTextColor(getColor(R.color.accent_togg));
        tiresPill.setTextSize(12f);
        tiresPill.setTypeface(null, Typeface.BOLD);
        tiresPill.setBackgroundResource(R.drawable.badge_pill);
        tiresPill.setPadding(dpToPx(12), dpToPx(6), dpToPx(12), dpToPx(6));
        tiresPill.setClickable(true);
        tiresPill.setFocusable(true);
        tiresPill.setOnClickListener(v -> selectTab(TAB_TIRES));
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p1.setMarginEnd(dpToPx(8));
        pillRow.addView(tiresPill, p1);

        TextView securityPill = new TextView(this);
        securityPill.setText("Kapılar & Anahtar ›");
        securityPill.setTextColor(getColor(anyOpen ? R.color.status_amber : R.color.accent_togg));
        securityPill.setTextSize(12f);
        securityPill.setTypeface(null, Typeface.BOLD);
        securityPill.setBackgroundResource(R.drawable.badge_pill);
        securityPill.setPadding(dpToPx(12), dpToPx(6), dpToPx(12), dpToPx(6));
        securityPill.setClickable(true);
        securityPill.setFocusable(true);
        securityPill.setOnClickListener(v -> selectTab(TAB_SECURITY));
        pillRow.addView(securityPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        card.addView(pillRow);
        return card;
    }

    private View buildCompactLocationCard(VehicleTelemetry t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dpToPx(16), dpToPx(14), dpToPx(16), dpToPx(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dpToPx(12);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> selectTab(TAB_LOCATION));

        TextView caption = new TextView(this);
        caption.setText("SON KONUM");
        caption.setTextColor(getColor(R.color.text_secondary));
        caption.setTextSize(11f);
        caption.setLetterSpacing(0.12f);
        caption.setGravity(Gravity.CENTER);
        caption.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        caption.setPadding(0, 0, 0, dpToPx(6));
        card.addView(caption);

        String addr = (tvParkAddress != null && tvParkAddress.getText() != null && !tvParkAddress.getText().toString().isEmpty())
                ? tvParkAddress.getText().toString()
                : (t.parkAddress != null ? t.parkAddress : storage.getLastAddress());
        if (addr == null || addr.isEmpty() || addr.contains("belirleniyor")) {
            addr = storage.getLastAddress();
        }
        if (addr == null || addr.isEmpty()) {
            addr = "Aracın konumu belirleniyor...";
        }
        TextView addrTv = new TextView(this);
        addrTv.setText(addr);
        addrTv.setTextColor(getColor(R.color.text_primary));
        addrTv.setTextSize(14f);
        addrTv.setTypeface(null, Typeface.BOLD);
        addrTv.setGravity(Gravity.CENTER);
        addrTv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        homeLocationAddressTv = addrTv;
        card.addView(addrTv);

        TextView durTv = new TextView(this);
        durTv.setText(tvParkDuration != null ? tvParkDuration.getText() : "Park süresi hesaplanıyor...");
        durTv.setTextColor(getColor(R.color.status_green));
        durTv.setTextSize(11.5f);
        durTv.setGravity(Gravity.CENTER);
        durTv.setPadding(0, dpToPx(4), 0, 0);
        durTv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(durTv);
        return card;
    }

    private View buildOdometerCompactCard(VehicleTelemetry t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dpToPx(14), dpToPx(18), dpToPx(14), dpToPx(18));
        card.setMinimumHeight(dpToPx(156));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> selectTab(TAB_DRIVE));

        TextView caption = new TextView(this);
        caption.setText("KİLOMETRE");
        caption.setTextColor(getColor(R.color.text_secondary));
        caption.setTextSize(11f);
        caption.setLetterSpacing(0.12f);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, 0, 0, dpToPx(12));
        caption.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(caption);

        boolean hasReading = t != null && t.odometerKm > 0 && !storage.isDemoMode() && !storage.isDemoVin();
        String formattedNum = hasReading
                ? java.text.NumberFormat.getIntegerInstance(new Locale("tr", "TR")).format(t.odometerKm)
                : "—";

        TextView value = new TextView(this);
        value.setText(formattedNum);
        value.setTextColor(getColor(R.color.text_primary));
        value.setTextSize(30f);
        value.setTypeface(null, Typeface.BOLD);
        value.setMaxLines(1);
        value.setGravity(Gravity.CENTER);
        value.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(value);

        TextView unit = new TextView(this);
        unit.setText(hasReading ? "km" : "Veri bekleniyor");
        unit.setTextColor(getColor(hasReading ? R.color.accent_togg : R.color.text_muted));
        unit.setTextSize(hasReading ? 15f : 14f);
        unit.setTypeface(null, hasReading ? Typeface.BOLD : Typeface.NORMAL);
        unit.setPadding(0, dpToPx(4), 0, 0);
        unit.setGravity(Gravity.CENTER);
        unit.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(unit);

        TextView sub = new TextView(this);
        sub.setText("Toplam mesafe");
        sub.setTextColor(getColor(R.color.text_muted));
        sub.setTextSize(12f);
        sub.setPadding(0, dpToPx(4), 0, 0);
        sub.setGravity(Gravity.CENTER);
        sub.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(sub);
        return card;
    }

    private String formatVehicleOdometer(VehicleTelemetry telemetry) {
        if (telemetry == null || telemetry.odometerKm <= 0 || storage.isDemoMode() || storage.isDemoVin()) return "—";
        return java.text.NumberFormat.getIntegerInstance(new Locale("tr", "TR")).format(telemetry.odometerKm) + " km";
    }
    private View buildOdometerCard(VehicleTelemetry telemetry) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dpToPx(18), dpToPx(16), dpToPx(18), dpToPx(16));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dpToPx(12);
        card.setLayoutParams(params);
        TextView title = new TextView(this);
        title.setText(R.string.total_odometer);
        title.setTextSize(12);
        title.setTextColor(getColor(R.color.text_muted));
        title.setGravity(Gravity.CENTER);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(title);
        String reading = formatVehicleOdometer(telemetry);
        TextView value = new TextView(this);
        value.setText(reading);
        value.setTextSize(28);
        value.setTextColor(getColor(R.color.text_primary));
        value.setTypeface(null, Typeface.BOLD);
        value.setGravity(Gravity.CENTER);
        value.setPadding(0, dpToPx(4), 0, 0);
        value.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(value);
        return card;
    }

    private TextView abrpHomeStateTv;
    private TextView abrpHomeStatus;
    private final android.os.Handler abrpUiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable abrpUiTick = new Runnable() {
        @Override public void run() { updateAbrpHomeStatus(); if (directionsPage != null) directionsPage.render(); abrpUiHandler.postDelayed(this, 1000); }
    };
    private void updateAbrpHomeStatus() {
        boolean active = storage.isDriveWatchActiveNow();
        String source = storage.getDriveWatchSource();
        boolean isBt = "bluetooth".equals(source);
        if (abrpHomeStateTv != null) {
            abrpHomeStateTv.setText(active ? "AÇIK" : "KAPALI");
            abrpHomeStateTv.setTextColor(getColor(active
                    ? (isBt ? R.color.accent_togg : R.color.status_green)
                    : R.color.text_secondary));
        }
        if (abrpHomeStatus != null) {
            if (active) {
                abrpHomeStatus.setText(isBt ? "Bluetooth · 1 dk" : "1 dk Bulut Akışı");
                abrpHomeStatus.setTextColor(getColor(isBt ? R.color.accent_togg : R.color.status_green));
            } else {
                abrpHomeStatus.setText("5 dk Park Modu");
                abrpHomeStatus.setTextColor(getColor(R.color.text_muted));
            }
        }
    }
    private View buildAbrpCard(VehicleTelemetry t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dpToPx(16), dpToPx(14), dpToPx(16), dpToPx(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dpToPx(12);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> toggleDriveWatchFromUi());
        abrpHomeStatus = new TextView(this);
        abrpHomeStatus.setTextColor(getColor(R.color.text_secondary));
        abrpHomeStatus.setTextSize(13);
        abrpHomeStatus.setTypeface(null, Typeface.BOLD);
        abrpHomeStatus.setGravity(Gravity.CENTER);
        abrpHomeStatus.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(abrpHomeStatus);
        updateAbrpHomeStatus();
        return card;
    }

    private AlertDialog vehicleRouteDialog;

    private void showSendToGezDialog(String prefill) {
        if (isFinishing() || isDestroyed()) return;
        if (vehicleRouteDialog != null && vehicleRouteDialog.isShowing()) {
            Toast.makeText(this, "Rota aktarım penceresi zaten açık. Önce mevcut işlemi tamamlayın.", Toast.LENGTH_SHORT).show();
            return;
        }
        vehicleRouteDialog = VehicleRouteDialog.show(this, storage, prefill);
    }

    private View buildHomeCard(String key, VehicleTelemetry t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(CARD_BATTERY.equals(key) ? R.drawable.card_bg_mint
                : CARD_DRIVE.equals(key) ? R.drawable.card_bg_blue
                : CARD_12V.equals(key) ? R.drawable.card_bg_lavender : R.drawable.card_bg);
        card.setPadding(dpToPx(14), dpToPx(18), dpToPx(14), dpToPx(18));
        card.setGravity(Gravity.CENTER);
        card.setMinimumHeight(dpToPx(156));
        card.setClickable(true);
        card.setFocusable(true);

        String title = CARD_BATTERY.equals(key) ? "BATARYA" : CARD_12V.equals(key) ? "12V AKÜ"
                : CARD_DRIVE.equals(key) ? "SÜRÜŞ" : CARD_TIRES.equals(key) ? "LASTİKLER"
                : CARD_LOCATION.equals(key) ? "SON KONUM" : "abrp".equals(key) ? "SÜRÜŞ AKTİF"
                : CARD_CONTROLS.equals(key) ? "KONTROLLER" : CARD_CLIMATE.equals(key) ? "KABİN" : "";
        if (!title.isEmpty()) {
            TextView caption = new TextView(this);
            caption.setText(title);
            caption.setTextColor(getColor(CARD_BATTERY.equals(key) ? R.color.accent_togg
                    : CARD_DRIVE.equals(key) ? R.color.accent_blue
                    : CARD_12V.equals(key) ? R.color.accent_purple : R.color.text_secondary));
            caption.setTextSize(11);
            caption.setLetterSpacing(0.12f);
            caption.setGravity(Gravity.CENTER);
            caption.setPadding(0, 0, 0, dpToPx(CARD_TIRES.equals(key) ? 10 : 12));
            caption.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            card.addView(caption);
        }

        switch (key) {
            case CARD_BATTERY: {

                TextView socTv = new TextView(this);
                socTv.setText("%" + t.batterySocPercent);
                socTv.setTextColor(getColor(R.color.text_primary));
                socTv.setTextSize(36);
                socTv.setTypeface(null, Typeface.BOLD);
                socTv.setPadding(0, 0, 0, 0);
                socTv.setGravity(Gravity.CENTER);
                socTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(socTv);

                TextView rangeTv = new TextView(this);
                rangeTv.setText(t.estimatedRangeKm + " km menzil");
                rangeTv.setTextColor(getColor(R.color.accent_togg));
                rangeTv.setTextSize(16);
                rangeTv.setTypeface(null, Typeface.BOLD);
                rangeTv.setPadding(0, dpToPx(4), 0, 0);
                rangeTv.setGravity(Gravity.CENTER);
                rangeTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(rangeTv);

                TextView statusTv = new TextView(this);
                statusTv.setText(t.isCharging ? com.togg.companion.core.ChargingInfo.statusText(true, t.chargePowerKw) : t.chargeMode);
                statusTv.setTextColor(getColor(t.isCharging ? R.color.status_green : R.color.text_muted));
                statusTv.setTextSize(13);
                statusTv.setPadding(0, dpToPx(4), 0, 0);
                statusTv.setGravity(Gravity.CENTER);
                statusTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(statusTv);

                card.setOnClickListener(v -> selectTab(TAB_BATTERY));
                return card;
            }
            case CARD_12V: {

                boolean hasVolts = Double.isFinite(t.lowVoltage12vVolts);
                TextView vTv = new TextView(this);
                vTv.setText(hasVolts ? String.format(Locale.US, "%.1f V", t.lowVoltage12vVolts) : "%" + t.lowVoltage12vPercent);
                vTv.setTextColor(getColor(R.color.text_primary));
                vTv.setTextSize(34);
                vTv.setTypeface(null, Typeface.BOLD);
                vTv.setPadding(0, 0, 0, 0);
                vTv.setGravity(Gravity.CENTER);
                vTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(vTv);

                TextView socTv = new TextView(this);
                socTv.setText(hasVolts ? "%" + t.lowVoltage12vPercent + " Kapasite" : "Voltaj: —");
                socTv.setTextColor(getColor(R.color.accent_purple));
                socTv.setTextSize(16);
                socTv.setTypeface(null, Typeface.BOLD);
                socTv.setPadding(0, dpToPx(4), 0, 0);
                socTv.setGravity(Gravity.CENTER);
                socTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(socTv);

                TextView statusTv = new TextView(this);
                statusTv.setText(t.is12vBatteryLow() ? "⚠︎ Aracı çalıştırın" : "✓ Akü sağlıklı");
                statusTv.setTextColor(getColor(t.is12vBatteryLow() ? R.color.status_red : R.color.status_green));
                statusTv.setTextSize(13);
                statusTv.setPadding(0, dpToPx(4), 0, 0);
                statusTv.setGravity(Gravity.CENTER);
                statusTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(statusTv);

                card.setOnClickListener(v -> selectTab(TAB_AUX_BATTERY));
                return card;
            }
            case CARD_CLIMATE: {

                TextView targetTv = new TextView(this);
                targetTv.setText(String.format(Locale.US, "%.1f°C", currentTargetTemp));
                targetTv.setTextColor(getColor(R.color.text_primary));
                targetTv.setTextSize(34);
                targetTv.setTypeface(null, Typeface.BOLD);
                targetTv.setPadding(0, 0, 0, 0);
                targetTv.setGravity(Gravity.CENTER);
                targetTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(targetTv);

                TextView cabinTv = new TextView(this);
                cabinTv.setText(Double.isFinite(t.cabinTempCelsius)
                        ? String.format(Locale.US, "Kabin: %.1f°C", t.cabinTempCelsius) : "Kabin: —");
                cabinTv.setTextColor(getColor(R.color.accent_togg));
                cabinTv.setTextSize(16);
                cabinTv.setTypeface(null, Typeface.BOLD);
                cabinTv.setPadding(0, dpToPx(4), 0, 0);
                cabinTv.setGravity(Gravity.CENTER);
                cabinTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(cabinTv);

                TextView outdoorTv = new TextView(this);
                String outText = Double.isFinite(t.outdoorTempCelsius)
                        ? String.format(Locale.US, "Dış: %.1f°C", t.outdoorTempCelsius) : "Dış: —";
                outdoorTv.setText((isClimateActive ? "İklim: Açık" : "İklim: Kapalı") + "  •  " + outText);
                outdoorTv.setTextColor(getColor(isClimateActive ? R.color.status_green : R.color.text_muted));
                outdoorTv.setTextSize(12);
                outdoorTv.setPadding(0, dpToPx(4), 0, 0);
                outdoorTv.setGravity(Gravity.CENTER);
                outdoorTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(outdoorTv);

                card.setOnClickListener(v -> selectTab(TAB_CLIMATE));
                return card;
            }
            case CARD_DRIVE: {
                VehicleTelemetry.TripData trip = t.myTrip != null ? t.myTrip : (t.currentTrip != null ? t.currentTrip :
                        new VehicleTelemetry.TripData(0.0, 0, 0.0, 0));
                int h = trip.durationMinutes / 60;
                int m = trip.durationMinutes % 60;
                String durStr = (h > 0) ? String.format(Locale.getDefault(), "%d sa %d dk", h, m) : String.format(Locale.getDefault(), "%d dk", m);

                TextView distTv = new TextView(this);
                distTv.setText(String.format(Locale.getDefault(), "%d km", Math.round(trip.distanceKm)));
                distTv.setTextColor(getColor(R.color.text_primary));
                distTv.setTextSize(32);
                distTv.setTypeface(null, Typeface.BOLD);
                distTv.setGravity(Gravity.CENTER);
                distTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(distTv);

                TextView durTv = new TextView(this);
                durTv.setText(durStr);
                durTv.setTextColor(getColor(R.color.accent_blue));
                durTv.setTextSize(16);
                durTv.setTypeface(null, Typeface.BOLD);
                durTv.setPadding(0, dpToPx(4), 0, 0);
                durTv.setGravity(Gravity.CENTER);
                durTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(durTv);

                TextView statsTv = new TextView(this);
                statsTv.setText(String.format(Locale.US, "%.1f kWh/100 km  •  %d km/s", trip.avgConsumption, trip.avgSpeed));
                statsTv.setTextColor(getColor(R.color.text_secondary));
                statsTv.setTextSize(13);
                statsTv.setPadding(0, dpToPx(4), 0, 0);
                statsTv.setGravity(Gravity.CENTER);
                statsTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(statsTv);

                card.setOnClickListener(v -> selectTab(TAB_DRIVE));
                return card;
            }
            case CARD_CONTROLS: {

                Button lockBtn = new Button(this);
                lockBtn.setText(isDoorLocked ? " Kilit Aç" : " Kilitle");
                lockBtn.setTextColor(getColor(R.color.accent_togg));
                lockBtn.setBackgroundResource(R.drawable.btn_outline);
                lockBtn.setTextSize(11);
                LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(48));
                b1Lp.topMargin = dpToPx(8);
                lockBtn.setLayoutParams(b1Lp);
                lockBtn.setOnClickListener(v -> toggleDoorLock());
                card.addView(lockBtn);

                Button trunkBtn = new Button(this);
                trunkBtn.setText(isTrunkOpen ? "Bagaj Kapat" : " Bagaj Aç");
                trunkBtn.setTextColor(getColor(R.color.accent_togg));
                trunkBtn.setBackgroundResource(R.drawable.btn_outline);
                trunkBtn.setTextSize(11);
                LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(48));
                b2Lp.topMargin = dpToPx(6);
                trunkBtn.setLayoutParams(b2Lp);
                trunkBtn.setOnClickListener(v -> confirmAndToggleTrunk());
                card.addView(trunkBtn);

                return card;
            }
            case "__removed_digital_key_card": {
                LinearLayout headerRow = new LinearLayout(this);
                headerRow.setOrientation(LinearLayout.HORIZONTAL);
                headerRow.setGravity(Gravity.CENTER_VERTICAL);
                headerRow.addView(createIconHeader(""));
                View spacer = new View(this);
                headerRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1.0f));

                DigitalKey dKey = getRelayKey();
                boolean hasKey = dKey != null && dKey.isValid();

                headerRow.addView(createHeaderBadge(hasKey ? "Aktif" : "Anahtar", hasKey ? R.color.status_green : R.color.text_muted));
                card.addView(headerRow);

                TextView keyTitle = new TextView(this);
                keyTitle.setText(hasKey ? "Trumore Anahtar" : "Anahtar Tanımsız");
                keyTitle.setTextColor(getColor(R.color.text_primary));
                keyTitle.setTextSize(16);
                keyTitle.setTypeface(null, Typeface.BOLD);
                keyTitle.setPadding(0, dpToPx(6), 0, 0);
                card.addView(keyTitle);

                TextView keySub = new TextView(this);
                keySub.setText(hasKey ? dKey.getRemainingTimeDisplay() : "Paylaşılan linki açın");
                keySub.setTextColor(getColor(R.color.accent_purple));
                keySub.setTextSize(12);
                keySub.setPadding(0, dpToPx(2), 0, 0);
                card.addView(keySub);

                Button keyBtn = new Button(this);
                keyBtn.setText(hasKey ? " Saate Aktar" : "Anahtar Ekle");
                keyBtn.setTextColor(getColor(R.color.white));
                keyBtn.setBackgroundResource(R.drawable.btn_gradient);
                keyBtn.setTextSize(11);
                LinearLayout.LayoutParams kBp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(36));
                kBp.topMargin = dpToPx(8);
                keyBtn.setLayoutParams(kBp);
                keyBtn.setOnClickListener(v -> {
                    if (hasKey) {
                        WearSyncManager.syncDigitalKey(this, dKey);
                        Toast.makeText(this, "Dijital anahtar saate aktarılıyor... ", Toast.LENGTH_SHORT).show();
                    } else {
                        showManageDigitalKeyDialog();
                    }
                });
                card.addView(keyBtn);

                Button emotorBtn = new Button(this);
                emotorBtn.setText("ϟ e-Motor (Sürüşe Hazır)");
                emotorBtn.setTextColor(getColor(R.color.white));
                emotorBtn.setBackgroundResource(R.drawable.btn_gradient);
                emotorBtn.setTextSize(11);
                LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(36));
                eLp.topMargin = dpToPx(6);
                emotorBtn.setLayoutParams(eLp);
                emotorBtn.setOnClickListener(v -> toggleReadyToDrive());
                card.addView(emotorBtn);

                card.setOnClickListener(v -> selectTab(TAB_SECURITY));
                return card;
            }
            case CARD_TIRES: {
                LinearLayout grid = new LinearLayout(this);
                grid.setOrientation(LinearLayout.VERTICAL);
                grid.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                LinearLayout topRow = new LinearLayout(this);
                topRow.setOrientation(LinearLayout.HORIZONTAL);
                topRow.setGravity(Gravity.CENTER_VERTICAL);
                topRow.addView(makeTireCrosshairCell(t.tirePressureFL, t.getTirePressurePsiFL()),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                View vDivTop = new View(this);
                vDivTop.setBackgroundColor(getColor(R.color.card_stroke));
                topRow.addView(vDivTop, new LinearLayout.LayoutParams(
                        Math.max(1, dpToPx(1)), ViewGroup.LayoutParams.MATCH_PARENT));
                topRow.addView(makeTireCrosshairCell(t.tirePressureFR, t.getTirePressurePsiFR()),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                grid.addView(topRow, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                View hDiv = new View(this);
                hDiv.setBackgroundColor(getColor(R.color.card_stroke));
                LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dpToPx(1)));
                hLp.setMarginStart(dpToPx(4));
                hLp.setMarginEnd(dpToPx(4));
                grid.addView(hDiv, hLp);

                LinearLayout bottomRow = new LinearLayout(this);
                bottomRow.setOrientation(LinearLayout.HORIZONTAL);
                bottomRow.setGravity(Gravity.CENTER_VERTICAL);
                bottomRow.addView(makeTireCrosshairCell(t.tirePressureRL, t.getTirePressurePsiRL()),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                View vDivBottom = new View(this);
                vDivBottom.setBackgroundColor(getColor(R.color.card_stroke));
                bottomRow.addView(vDivBottom, new LinearLayout.LayoutParams(
                        Math.max(1, dpToPx(1)), ViewGroup.LayoutParams.MATCH_PARENT));
                bottomRow.addView(makeTireCrosshairCell(t.tirePressureRR, t.getTirePressurePsiRR()),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                grid.addView(bottomRow, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                card.addView(grid);

                boolean anyLow = t.tirePressureFL < 2.2 || t.tirePressureFR < 2.2
                        || t.tirePressureRL < 2.2 || t.tirePressureRR < 2.2;
                boolean warn = anyLow || !t.tpmsSensorOk;
                TextView statusTv = new TextView(this);
                statusTv.setText(anyLow ? "⚠ Düşük basınç"
                        : (!t.tpmsSensorOk ? "⚠ Sensör uyarısı" : "✓ Sensörler faal"));
                statusTv.setTextColor(getColor(warn ? R.color.status_red : R.color.status_green));
                statusTv.setTextSize(12f);
                statusTv.setGravity(Gravity.CENTER);
                statusTv.setPadding(0, dpToPx(8), 0, 0);
                statusTv.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(statusTv);

                card.setOnClickListener(v -> selectTab(TAB_VEHICLE));
                return card;
            }
            case CARD_LOCATION: {
                String addr = (tvParkAddress != null && tvParkAddress.getText() != null
                        && !tvParkAddress.getText().toString().isEmpty())
                        ? tvParkAddress.getText().toString()
                        : (t.parkAddress != null ? t.parkAddress : storage.getLastAddress());
                if (addr == null || addr.isEmpty() || addr.contains("belirleniyor")) {
                    addr = storage.getLastAddress();
                }
                if (addr == null || addr.isEmpty()) {
                    addr = "Konum bekleniyor";
                }
                TextView addrTv = new TextView(this);
                addrTv.setText(addr);
                addrTv.setTextColor(getColor(R.color.text_primary));
                addrTv.setTextSize(14f);
                addrTv.setTypeface(null, Typeface.BOLD);
                addrTv.setMaxLines(2);
                addrTv.setEllipsize(TextUtils.TruncateAt.END);
                addrTv.setGravity(Gravity.CENTER);
                addrTv.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                homeLocationAddressTv = addrTv;
                card.addView(addrTv);

                TextView durTv = new TextView(this);
                durTv.setText(tvParkDuration != null ? tvParkDuration.getText() : "Park süresi");
                durTv.setTextColor(getColor(R.color.status_green));
                durTv.setTextSize(12f);
                durTv.setGravity(Gravity.CENTER);
                durTv.setPadding(0, dpToPx(6), 0, 0);
                durTv.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(durTv);

                card.setOnClickListener(v -> selectTab(TAB_LOCATION));
                return card;
            }
            case "abrp": {
                abrpHomeStateTv = new TextView(this);
                abrpHomeStateTv.setTextSize(26f);
                abrpHomeStateTv.setTypeface(null, Typeface.BOLD);
                abrpHomeStateTv.setGravity(Gravity.CENTER);
                abrpHomeStateTv.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(abrpHomeStateTv);

                abrpHomeStatus = new TextView(this);
                abrpHomeStatus.setTextSize(12f);
                abrpHomeStatus.setGravity(Gravity.CENTER);
                abrpHomeStatus.setPadding(0, dpToPx(4), 0, 0);
                abrpHomeStatus.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(abrpHomeStatus);

                updateAbrpHomeStatus();
                card.setOnClickListener(v -> toggleDriveWatchFromUi());
                return card;
            }
        }
        return null;
    }

    private TextView makeTireCrosshairCell(double pressureBar, double pressurePsi) {
        TextView cell = new TextView(this);
        cell.setGravity(Gravity.CENTER);
        cell.setSingleLine(true);
        cell.setPadding(dpToPx(4), dpToPx(6), dpToPx(4), dpToPx(6));
        if (!Double.isFinite(pressurePsi) || pressurePsi <= 0) {
            cell.setText("—");
            cell.setTextSize(18f);
            cell.setTypeface(null, Typeface.BOLD);
            cell.setTextColor(getColor(R.color.text_muted));
            return cell;
        }
        boolean isLow = pressureBar > 0 && pressureBar < 2.2;
        String numStr = String.valueOf(Math.round(pressurePsi));
        String full = numStr + " psi";
        SpannableString span = new SpannableString(full);
        span.setSpan(new StyleSpan(Typeface.BOLD), 0, numStr.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new ForegroundColorSpan(getColor(isLow ? R.color.status_red : R.color.text_primary)),
                0, numStr.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new RelativeSizeSpan(0.68f), numStr.length(), full.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new ForegroundColorSpan(getColor(isLow ? R.color.status_red : R.color.text_secondary)),
                numStr.length(), full.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        cell.setTextSize(19f);
        cell.setText(span);
        return cell;
    }

    private View buildLocationCard(VehicleTelemetry t) {
        LinearLayout card = new LinearLayout(this);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dpToPx(14);
        card.setLayoutParams(params);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dpToPx(16), dpToPx(16), dpToPx(16), dpToPx(16));

        TextView addrTv = new TextView(this);
        String addr = (tvParkAddress != null && tvParkAddress.getText() != null && !tvParkAddress.getText().toString().isEmpty())
                ? tvParkAddress.getText().toString()
                : (t.parkAddress != null ? t.parkAddress : storage.getLastAddress());
        if (addr == null || addr.isEmpty() || addr.contains("belirleniyor")) {
            addr = storage.getLastAddress();
        }
        if (addr == null || addr.isEmpty()) {
            addr = "Aracın konumu belirleniyor...";
        }
        addrTv.setText(addr);
        addrTv.setTextColor(getColor(R.color.text_primary));
        addrTv.setTextSize(14);
        addrTv.setTypeface(null, Typeface.BOLD);
        addrTv.setPadding(0, dpToPx(6), 0, dpToPx(2));
        addrTv.setGravity(Gravity.CENTER);
        addrTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        homeLocationAddressTv = addrTv;
        card.addView(addrTv);

        TextView durTv = new TextView(this);
        durTv.setText(tvParkDuration != null ? tvParkDuration.getText() : "Park süresi hesaplanıyor...");
        durTv.setTextColor(getColor(R.color.status_green));
        durTv.setTextSize(11);
        durTv.setPadding(0, 0, 0, dpToPx(6));
        durTv.setGravity(Gravity.CENTER);
        durTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(durTv);

        // In-App Embedded Google Maps WebView
        double lat = hasUsableCoordinates(t.latitude, t.longitude) ? t.latitude : storage.getLastLat();
        double lon = hasUsableCoordinates(t.latitude, t.longitude) ? t.longitude : storage.getLastLon();
        boolean hasLocation = hasUsableCoordinates(lat, lon);
        if (hasLocation) {
        WebView mapWebView = new WebView(this);
        LinearLayout.LayoutParams mapLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(190));
        mapLp.topMargin = dpToPx(4);
        mapLp.bottomMargin = dpToPx(10);
        mapWebView.setLayoutParams(mapLp);
        mapWebView.setBackgroundResource(R.drawable.bg_map_frame);
        mapWebView.setClipToOutline(true);
        android.graphics.ColorMatrix mapColors = new android.graphics.ColorMatrix();
        mapColors.setSaturation(0f);
        android.graphics.Paint mapPaint = new android.graphics.Paint();
        mapPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(mapColors));
        mapWebView.setLayerType(View.LAYER_TYPE_HARDWARE, mapPaint);

        WebSettings ws = mapWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowContentAccess(true);
        ws.setLoadsImagesAutomatically(true);

        mapWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request != null && request.getUrl() != null) {
                    return handleExternalMapUrl(request.getUrl());
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url != null) {
                    return handleExternalMapUrl(Uri.parse(url));
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                scheduleMapSnapshotCapture(mapWebView, lat, lon);
            }

            private boolean handleExternalMapUrl(Uri uri) {
                String u = uri.toString();
                if (!u.contains("output=embed") && !u.startsWith("data:")) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                        startActivity(intent);
                        return true;
                    } catch (Exception ignored) {}
                }
                return false;
            }
        });

        mapWebView.setOnTouchListener((v, event) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            return false;
        });

        String mapHtml = "<!DOCTYPE html><html><head>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no'>"
                + "<style>"
                + "* { margin: 0; padding: 0; box-sizing: border-box; }"
                + "html, body { width: 100%; height: 100%; overflow: hidden; background-color: #0F1724; font-family: -apple-system, sans-serif; }"
                + ".map-wrap { width: 100%; height: 100%; position: relative; }"
                + "iframe { width: 100%; height: 100%; border: none; border-radius: 12px; display: block; }"
                + ".map-loader { position: absolute; top: 50%; left: 50%; transform: translate(-50%, -50%); color: #00C2D6; font-size: 13px; font-weight: bold; pointer-events: none; }"
                + "</style>"
                + "</head><body>"
                + "<div class='map-wrap'>"
                + "<div class='map-loader' id='loader'> Harita Yükleniyor...</div>"
                + "<iframe src='https://maps.google.com/maps?q=" + lat + "," + lon + "&amp;hl=tr&amp;z=16&amp;output=embed' allowfullscreen onload=\"var el=document.getElementById('loader');if(el)el.style.display='none';\"></iframe>"
                + "</div></body></html>";

        mapWebView.loadDataWithBaseURL("https://maps.google.com", mapHtml, "text/html", "UTF-8", null);
        card.addView(mapWebView);
        mapWebView.postDelayed(() -> scheduleMapSnapshotCapture(mapWebView, lat, lon), 2800);
        } else {
            TextView noLocation = new TextView(this);
            noLocation.setText("Araç konumu mevcut değil");
            noLocation.setTextColor(getColor(R.color.text_muted));
            noLocation.setGravity(Gravity.CENTER);
            noLocation.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(120)));
            card.addView(noLocation);
        }

        Button navBtn = new Button(this);
        navBtn.setText("Haritada Aracıma Yürü / Navigasyon");
        navBtn.setTextColor(getColor(R.color.white));
        navBtn.setBackgroundResource(R.drawable.btn_gradient);
        navBtn.setTextSize(12);
        navBtn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(40)));
        navBtn.setOnClickListener(v -> openNavigationToCar());
        card.addView(navBtn);

        return card;
    }

    private void scheduleMapSnapshotCapture(final WebView view, double lat, double lon) {
        if (view == null || isFinishing() || isDestroyed() || !view.isShown() || !view.isAttachedToWindow()) return;
        String vin = storage.getVin();
        view.postVisualStateCallback(System.nanoTime(), new WebView.VisualStateCallback() {
            @Override public void onComplete(long requestId) {
                if (isFinishing() || isDestroyed() || !view.isShown() || !view.isAttachedToWindow()
                        || view.getWidth() <= 0 || view.getHeight() <= 0 || !vin.equals(storage.getVin())) return;
                int width = Math.min(640, view.getWidth());
                float scale = (float) width / view.getWidth();
                Bitmap bitmap = Bitmap.createBitmap(width, Math.max(1, Math.round(view.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                try {
                    Canvas canvas = new Canvas(bitmap); canvas.scale(scale, scale);
                    // Draw this map alone. Never copy pixels from the Activity window.
                    view.draw(canvas);
                } catch (Exception error) { bitmap.recycle(); AppLog.event(MainActivity.this, "MAP", "CAPTURE_FAILED"); return; }
                android.content.Context app = getApplicationContext();
                new Thread(() -> {
                    try {
                        com.togg.companion.widget.WidgetMapSnapshotStore.save(app, bitmap, vin, lat, lon);
                        ToggAppWidgetProvider.updateAllWidgets(app);
                    } catch (Exception error) { AppLog.event(app, "MAP", "CACHE_SAVE_FAILED"); }
                    finally { bitmap.recycle(); }
                }, "WidgetMapSnapshot").start();
            }
        });
    }

    private TextView createIconHeader(String emoji) {
        TextView tv = new TextView(this);
        tv.setText(emoji);
        tv.setTextSize(22);
        tv.setPadding(0, 0, dpToPx(4), 0);
        return tv;
    }

    private TextView createHeaderBadge(String badgeText, int colorResId) {
        TextView tv = new TextView(this);
        tv.setText(badgeText);
        tv.setTextColor(getColor(colorResId));
        tv.setTextSize(10);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setBackgroundResource(R.drawable.badge_pill);
        tv.setPadding(dpToPx(8), dpToPx(3), dpToPx(8), dpToPx(3));
        return tv;
    }

    private View buildTireSubBox(String label, double psi, int temp, boolean isLow) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundResource(isLow ? R.drawable.tire_subcard_low : R.drawable.tire_subcard_bg);
        box.setPadding(dpToPx(6), dpToPx(4), dpToPx(6), dpToPx(4));
        box.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView posTv = new TextView(this);
        posTv.setText(label);
        posTv.setSingleLine(true);
        posTv.setGravity(Gravity.CENTER);
        posTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        posTv.setTextSize(10);
        posTv.setTextColor(getColor(isLow ? R.color.status_red : R.color.text_muted));
        box.addView(posTv);

        TextView valTv = new TextView(this);
        valTv.setText((isLow ? "! " : "") + String.format(Locale.US, "%.1f", psi));
        box.setContentDescription(label + ": " + psi + " PSI" + (isLow ? ", düşük basınç" : ""));
        valTv.setTextSize(15);
        valTv.setTypeface(null, Typeface.BOLD);
        valTv.setTextColor(getColor(isLow ? R.color.status_red : R.color.text_primary));
        valTv.setGravity(Gravity.CENTER);
        valTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(valTv);

        TextView tempTv = new TextView(this);
        tempTv.setText(VehicleTelemetry.hasKnownTireTemp(temp) ? temp + "°C" : "—");
        tempTv.setTextSize(10);
        tempTv.setTextColor(getColor(R.color.text_muted));
        tempTv.setGravity(Gravity.CENTER);
        tempTv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(tempTv);

        return box;
    }

    private TextView createCardTitle(String titleText) {
        TextView tv = new TextView(this);
        tv.setText(titleText);
        tv.setTextColor(getColor(R.color.accent_togg));
        tv.setTextSize(13);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    static class CardItem {
        final String key;
        final String title;
        boolean visible;

        CardItem(String key, String title, boolean visible) {
            this.key = key;
            this.title = title;
            this.visible = visible;
        }
    }

    private void showCustomizeHomeDialog() {
        if (isFinishing() || isDestroyed()) return;

        String orderStr = storage.getHomeCardsOrder();
        String visibleStr = storage.getHomeCardsVisible();
        List<String> orderKeys = new ArrayList<>(Arrays.asList(orderStr.split(",")));
        Set<String> visibleSet = new HashSet<>(Arrays.asList(visibleStr.split(",")));

        List<CardItem> items = new ArrayList<>();
        for (String k : orderKeys) {
            String key = k.trim();
            if (CARD_CONTROLS.equals(key)) continue;
            String name = getCardDisplayName(key);
            if (name != null) {
                items.add(new CardItem(key, name, visibleSet.contains(key)));
            }
        }
        String[] allKeys = com.togg.companion.core.HomeCardLayout.DEFAULT_ORDER.split(",");
        for (String ak : allKeys) {
            boolean exists = false;
            for (CardItem it : items) {
                if (it.key.equals(ak)) { exists = true; break; }
            }
            if (!exists) {
                items.add(new CardItem(ak, getCardDisplayName(ak), true));
            }
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(" Ana Sayfayı Özelleştir");

        ScrollView scrollView = new ScrollView(this);
        LinearLayout listLayout = new LinearLayout(this);
        listLayout.setOrientation(LinearLayout.VERTICAL);
        listLayout.setPadding(dpToPx(18), dpToPx(12), dpToPx(18), dpToPx(12));
        scrollView.addView(listLayout);

        Runnable refreshList = new Runnable() {
            @Override
            public void run() {
                listLayout.removeAllViews();

                TextView desc = new TextView(MainActivity.this);
                desc.setText("Ana sayfada görünmesini istediğiniz kartları seçin ve ▲ ▼ butonlarıyla sırasını belirleyin:");
                desc.setTextColor(getColor(R.color.text_secondary));
                desc.setTextSize(12);
                desc.setPadding(0, 0, 0, dpToPx(10));
                listLayout.addView(desc);

                for (int i = 0; i < items.size(); i++) {
                    final int index = i;
                    final CardItem item = items.get(i);

                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    row.setPadding(0, dpToPx(4), 0, dpToPx(4));

                    CheckBox cb = new CheckBox(MainActivity.this);
                    cb.setChecked(item.visible);
                    cb.setOnCheckedChangeListener((btn, isChecked) -> item.visible = isChecked);
                    row.addView(cb);

                    TextView label = new TextView(MainActivity.this);
                    label.setText(item.title);
                    label.setTextColor(getColor(R.color.text_primary));
                    label.setTextSize(13);
                    LinearLayout.LayoutParams lParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
                    label.setLayoutParams(lParams);
                    row.addView(label);

                    Button btnUp = new Button(MainActivity.this);
                    btnUp.setText("▲");
                    btnUp.setTextSize(12);
                    btnUp.setAllCaps(false);
                    btnUp.setPadding(0, 0, 0, 0);
                    btnUp.setBackgroundResource(R.drawable.btn_outline);
                    btnUp.setTextColor(getColor(R.color.accent_togg));
                    btnUp.setEnabled(index > 0);
                    btnUp.setAlpha(index > 0 ? 1f : 0.35f);
                    LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(dpToPx(42), dpToPx(38));
                    upLp.setMarginEnd(dpToPx(6));
                    btnUp.setLayoutParams(upLp);
                    btnUp.setOnClickListener(v -> {
                        if (index > 0) {
                            CardItem prev = items.remove(index - 1);
                            items.add(index, prev);
                            run();
                        }
                    });
                    row.addView(btnUp);

                    Button btnDown = new Button(MainActivity.this);
                    btnDown.setText("▼");
                    btnDown.setTextSize(12);
                    btnDown.setAllCaps(false);
                    btnDown.setPadding(0, 0, 0, 0);
                    btnDown.setBackgroundResource(R.drawable.btn_outline);
                    btnDown.setTextColor(getColor(R.color.accent_togg));
                    btnDown.setEnabled(index < items.size() - 1);
                    btnDown.setAlpha(index < items.size() - 1 ? 1f : 0.35f);
                    btnDown.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(42), dpToPx(38)));
                    btnDown.setOnClickListener(v -> {
                        if (index < items.size() - 1) {
                            CardItem next = items.remove(index + 1);
                            items.add(index, next);
                            run();
                        }
                    });
                    row.addView(btnDown);

                    listLayout.addView(row);
                }
            }
        };

        refreshList.run();
        builder.setView(scrollView);

        builder.setPositiveButton("Kaydet", (dialog, which) -> {
            StringBuilder orderSb = new StringBuilder();
            StringBuilder visSb = new StringBuilder();
            for (CardItem it : items) {
                if (orderSb.length() > 0) orderSb.append(",");
                orderSb.append(it.key);
                if (it.visible) {
                    if (visSb.length() > 0) visSb.append(",");
                    visSb.append(it.key);
                }
            }
            storage.setHomeCards(orderSb.toString(), visSb.toString());
            renderHomeCards();
            Toast.makeText(MainActivity.this, "Ana sayfa yerleşimi kaydedildi.", Toast.LENGTH_SHORT).show();
        });

        builder.setNeutralButton("Varsayılan", (dialog, which) -> {
            storage.setHomeCards(
                    com.togg.companion.core.HomeCardLayout.DEFAULT_ORDER,
                    com.togg.companion.core.HomeCardLayout.DEFAULT_VISIBLE);
            renderHomeCards();
            Toast.makeText(MainActivity.this, "Varsayılan yerleşime sıfırlandı.", Toast.LENGTH_SHORT).show();
        });

        builder.setNegativeButton("İptal", null);
        builder.show();
    }

    private String getCardDisplayName(String key) {
        switch (key) {
            case "odometer": return "Toplam Kilometre";
            case "abrp": return "Sürüş Aktif";
            case CARD_BATTERY: return "Yüksek Voltaj Batarya";
            case CARD_DRIVE: return "Sürüş & Yolculuk";
            case CARD_TIRES: return "Araç & Lastik Durumu";
            case CARD_LOCATION: return "Son Park Yeri & Konum";
            case CARD_12V: return "12V Alçak Gerilim Aküsü";
            case CARD_CLIMATE: return "Kabin & İklimlendirme";
            default: return null;
        }
    }

    private static final int REQ_TOGG_LOGIN = 101;
    private static final int REQ_BACKEND_TOGG_LOGIN = 5101;
    private static final int REQ_PICK_INVOICE_JSON = 5201;
    private static final int MAX_INVOICE_IMPORT_BYTES = 256 * 1024;

    private void launchToggLogin() {
        Intent intent = new Intent(this, ToggLoginActivity.class);
        startActivityForResult(intent, REQ_TOGG_LOGIN);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_TOGG_LOGIN && resultCode == RESULT_OK) {
            if (storage.isDemoVin()) {
                showVinInputDialog("Togg ID Girişi Başarılı! ");
            } else {
                Toast.makeText(this, "Togg ID ile canlı veriler senkronize ediliyor...", Toast.LENGTH_SHORT).show();
                refreshTelemetry();
            }
        } else if (requestCode == REQ_BACKEND_TOGG_LOGIN && resultCode == RESULT_OK && data != null) {
            String refreshToken = data.getStringExtra(ToggLoginActivity.RESULT_EXTRA_REFRESH_TOKEN);
            if (refreshToken == null || refreshToken.trim().isEmpty()) {
                Toast.makeText(this, "Togg ID oturum anahtarı alınamadı.", Toast.LENGTH_LONG).show();
                return;
            }
            String vin = pendingProvisionVin.isEmpty() ? storage.getVin() : pendingProvisionVin;
            Toast.makeText(this, "Bulut araç bağlantısı doğrulanıyor...", Toast.LENGTH_SHORT).show();
            tripBackendClient.saveLiveVehicleConfig(vin, storage.getOwnerId(), refreshToken,
                    new TripBackendApiClient.ConfigActionCallback() {
                        @Override public void onSuccess(String maskedVin) {
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                String msg = maskedVin.isEmpty()
                                        ? "Bulut yolculuk kaydı etkinleştirildi."
                                        : "Bulut kaydı etkinleştirildi (" + maskedVin + ")";
                                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                                if (driveCloudSectionsController != null) {
                                    driveCloudSectionsController.onSettingsChanged();
                                }
                                if (directionsPage != null) directionsPage.render();
                            });
                        }
                        @Override public void onError(String message) {
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                String clean = AppLog.userMessage(MainActivity.this, "TRIPS_CONFIG", message,
                                        "Araç bağlantısı doğrulanamadı.");
                                Toast.makeText(MainActivity.this, clean, Toast.LENGTH_LONG).show();
                            });
                        }
                    });
        } else if (requestCode == REQ_PICK_INVOICE_JSON && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            importInvoiceJsonFromUri(data.getData());
        }
    }

    private void showVinInputDialog(String headerMessage) {
        if (isFinishing() || isDestroyed()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(" Aracınızın Şasi Numarası (VIN)");

        StringBuilder msg = new StringBuilder();
        if (headerMessage != null && !headerMessage.isEmpty()) {
            msg.append(headerMessage).append("\n\n");
        }
        msg.append("Togg ID hesabınız bağlı. Canlı araç verilerinize (şarj, menzil, lastik vb.) ulaşmak için lütfen Trumore uygulamasındaki 'Akıllı Cihazım' sekmesinde veya ruhsatınızda yer alan 17 haneli şasi numaranızı (NL1...) giriniz:");
        builder.setMessage(msg.toString());

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dpToPx(20), dpToPx(8), dpToPx(20), dpToPx(8));

        final EditText etVinInput = new EditText(this);
        etVinInput.setHint("Örn: NL1CFB0P800100522");
        String currentVin = storage.getVin();
        if (storage.isDemoVin()) {
            etVinInput.setText("NL1");
        } else {
            etVinInput.setText(currentVin);
        }
        etVinInput.setSelection(etVinInput.getText().length());
        etVinInput.setAllCaps(true);
        etVinInput.setSingleLine(true);
        etVinInput.setTextSize(16);
        layout.addView(etVinInput);

        builder.setView(layout);
        builder.setPositiveButton("Kaydet ve Bağlan", null);
        builder.setNegativeButton("Daha Sonra", null);
        AlertDialog dialog = builder.create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String newVin = etVinInput.getText().toString().trim().toUpperCase(Locale.ROOT);
            if (!newVin.matches("[A-HJ-NPR-Z0-9]{17}") || SecureTokenStorage.DEMO_VIN.equalsIgnoreCase(newVin)) {
                etVinInput.setError("17 haneli geçerli bir şasi numarası (VIN) giriniz.");
                Toast.makeText(this, "Lütfen geçerli bir 17 haneli şasi numarası (VIN) giriniz.", Toast.LENGTH_LONG).show();
                return;
            }
            String oldVin = storage.getVin();
            if (!newVin.equalsIgnoreCase(oldVin)) {
                hasLiveClimateReadback = false;
                lastClimateUpdateElapsedMs = 0L;
            }
            storage.setVin(newVin);
            storage.setDemoMode(false);
            ToggAppWidgetProvider.updateAllWidgets(this);
            Toast.makeText(this, "Şasi numarası kaydedildi: " + newVin, Toast.LENGTH_SHORT).show();
            dialog.dismiss();
            refreshTelemetry();
        });
    }

    private void showSettingsDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        builder.setView(dialogView);
        AlertDialog dialogInstance = builder.create();

        TextView tvAuthStatus = dialogView.findViewById(R.id.tv_auth_status);
        Button btnToggLogin = dialogView.findViewById(R.id.btn_togg_login);
        Button btnToggLogout = dialogView.findViewById(R.id.btn_togg_logout);
        EditText etVehicleName = dialogView.findViewById(R.id.et_vehicle_name);
        EditText etPlate = dialogView.findViewById(R.id.et_plate);
        EditText etVin = dialogView.findViewById(R.id.et_vin);
        TextView keyStatus = dialogView.findViewById(R.id.tv_settings_key_status);
        Button manageKey = dialogView.findViewById(R.id.btn_settings_manage_key);
        Button syncKey = dialogView.findViewById(R.id.btn_settings_sync_key);
        Button carBtBtn = dialogView.findViewById(R.id.btn_settings_car_bluetooth);
        Button cloudSetupBtn = dialogView.findViewById(R.id.btn_settings_cloud_setup);
        Button abrpConfigBtn = dialogView.findViewById(R.id.btn_settings_abrp_config);
        Button costTariffBtn = dialogView.findViewById(R.id.btn_settings_cost_tariff);
        Button addInvoiceBtn = dialogView.findViewById(R.id.btn_settings_add_invoice);
        Button importInvoicesBtn = dialogView.findViewById(R.id.btn_settings_import_invoices);
        RadioGroup themeGroup = dialogView.findViewById(R.id.rg_app_theme);
        Button customizeCards = dialogView.findViewById(R.id.btn_settings_customize_cards);
        Button customizeQuickActions = dialogView.findViewById(R.id.btn_settings_customize_quick_actions);
        dialogView.findViewById(R.id.btn_settings_logs).setOnClickListener(v -> AppLog.share(this));
        dialogView.findViewById(R.id.btn_settings_odometer_export).setOnClickListener(v -> {
            dialogInstance.dismiss(); startActivity(new Intent(this, OdometerExportActivity.class));
        });
        if (carBtBtn != null) {
            carBtBtn.setOnClickListener(v -> {
                dialogInstance.dismiss();
                DirectionsPage.showCarBluetoothPickerDialog(this, storage, () -> {
                    updateAbrpHomeStatus();
                    if (directionsPage != null) directionsPage.render();
                });
            });
        }
        if (cloudSetupBtn != null) {
            cloudSetupBtn.setOnClickListener(v -> {
                dialogInstance.dismiss();
                showCloudBackendSetupDialog();
            });
        }
        if (abrpConfigBtn != null) {
            abrpConfigBtn.setOnClickListener(v -> {
                dialogInstance.dismiss();
                DirectionsPage.showAbrpSettingsDialog(this, storage, tripBackendClient, () -> {
                    if (directionsPage != null) directionsPage.render();
                    if (driveCloudSectionsController != null) driveCloudSectionsController.onSettingsChanged();
                });
            });
        }
        if (costTariffBtn != null) {
            costTariffBtn.setOnClickListener(v -> {
                dialogInstance.dismiss();
                openCostTariffSettingsFromSettings();
            });
        }
        if (addInvoiceBtn != null) {
            addInvoiceBtn.setOnClickListener(v -> {
                dialogInstance.dismiss();
                if (!storage.hasTripBackendConfig()) {
                    Toast.makeText(this, "Önce Bulut Sunucu ve Yolculuk Kurulumunu tamamlayın.", Toast.LENGTH_LONG).show();
                    return;
                }
                DriveCloudSectionsController.showInvoiceFormDialog(this, tripBackendClient, null, "add", () -> {
                    if (driveCloudSectionsController != null) driveCloudSectionsController.refreshCostsSection();
                });
            });
        }
        if (importInvoicesBtn != null) {
            importInvoicesBtn.setOnClickListener(v -> {
                dialogInstance.dismiss();
                if (!storage.hasTripBackendConfig()) {
                    Toast.makeText(this, "Önce Bulut Sunucu ve Yolculuk Kurulumunu tamamlayın.", Toast.LENGTH_LONG).show();
                    return;
                }
                launchInvoiceJsonPicker();
            });
        }
        View openTrumoreBtn = dialogView.findViewById(R.id.btn_settings_open_trumore);
        if (openTrumoreBtn != null) {
            openTrumoreBtn.setOnClickListener(v -> {
                dialogInstance.dismiss();
                if (!TrumoreBridge.openSmartDevice(this)) {
                    Toast.makeText(this, "Trumore uygulaması bulunamadı", Toast.LENGTH_SHORT).show();
                }
            });
        }
        if (customizeCards != null) customizeCards.setOnClickListener(v -> { dialogInstance.dismiss(); showCustomizeHomeDialog(); });
        if (customizeQuickActions != null) customizeQuickActions.setOnClickListener(v -> { dialogInstance.dismiss(); showQuickActionsEditorDialog(); });
        DigitalKey savedKey = new DigitalKeyManager(this).getActiveKey();
        if (keyStatus != null) keyStatus.setText("Yakınlık Anahtarı: " + (bleManager.isCommandReady() ? "Hazır" : "Kurulum veya bağlantı bekleniyor")
                + (savedKey != null ? "\nDavet kaydı: " + (savedKey.isValid() ? savedKey.getRemainingTimeDisplay() : "Aktivasyon bekliyor") : ""));
        if (manageKey != null) manageKey.setOnClickListener(v -> { dialogInstance.dismiss(); showManageDigitalKeyDialog(); });
        if (syncKey != null) syncKey.setOnClickListener(v -> {
            DigitalKey key = getRelayKey();
            if (key != null && key.isValid()) { WearSyncManager.syncDigitalKey(this, key); Toast.makeText(this, "Dijital anahtar saate aktarılıyor.", Toast.LENGTH_SHORT).show(); }
            else Toast.makeText(this, "Önce Smart Access oturumunu yetkilendirin.", Toast.LENGTH_SHORT).show();
        });
        if (themeGroup != null) {
            String theme = storage.getAppTheme();
            themeGroup.check("light".equals(theme) ? R.id.rb_theme_light : "dark".equals(theme) ? R.id.rb_theme_dark : R.id.rb_theme_system);
            themeGroup.setOnCheckedChangeListener((group, checkedId) -> {
                storage.setAppTheme(checkedId == R.id.rb_theme_light ? "light" : checkedId == R.id.rb_theme_dark ? "dark" : "system");
                dialogInstance.dismiss(); recreate();
            });
        }

        boolean hasAuth = storage.hasValidToken();
        if (tvAuthStatus != null) {
            if (hasAuth) {
                tvAuthStatus.setText("Togg ID bağlı");
                tvAuthStatus.setTextColor(getColor(R.color.status_green));
                if (btnToggLogin != null) btnToggLogin.setText("Togg ID Oturumunu Yenile");
                if (btnToggLogout != null) btnToggLogout.setVisibility(View.VISIBLE);
            } else {
                tvAuthStatus.setText("Togg ID bağlı değil");
                tvAuthStatus.setTextColor(getColor(R.color.status_amber));
                if (btnToggLogin != null) btnToggLogin.setText("Togg ID ile Giriş Yap");
                if (btnToggLogout != null) btnToggLogout.setVisibility(View.GONE);
            }
        }

        if (btnToggLogin != null) {
            btnToggLogin.setOnClickListener(v -> {
                dialogInstance.dismiss();
                launchToggLogin();
            });
        }

        if (btnToggLogout != null) {
            btnToggLogout.setOnClickListener(v -> {
                // Cloud ABRP and trip polling use an isolated server session; local logout leaves cloud intact.
                storage.clearTokens();
                storage.setDemoMode(true);
                hasLiveClimateReadback = false;
                lastClimateUpdateElapsedMs = 0L;
                Toast.makeText(this, "Togg ID oturumu kapatıldı.", Toast.LENGTH_SHORT).show();
                dialogInstance.dismiss();
                refreshTelemetry();
            });
        }

        if (etVehicleName != null) etVehicleName.setText(storage.getVehicleName());
        etPlate.setText(storage.getPlate());
        etVin.setText(storage.getVin());
        dialogInstance.setButton(AlertDialog.BUTTON_POSITIVE, getString(R.string.btn_save), (dialog, which) -> {});
        dialogInstance.setButton(AlertDialog.BUTTON_NEGATIVE, getString(R.string.btn_cancel), (dialog, which) -> dialog.dismiss());
        dialogInstance.show();
        dialogInstance.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String plateValue = etPlate.getText().toString().trim();
            String vinValue = etVin.getText().toString().trim().toUpperCase(Locale.ROOT);
            if (!vinValue.matches("[A-HJ-NPR-Z0-9]{17}")) {
                etVin.setError("17 haneli geçerli bir VIN giriniz.");
                Toast.makeText(this, "Lütfen 17 haneli geçerli bir şasi numarası (VIN) giriniz.", Toast.LENGTH_LONG).show();
                return;
            }
            if (storage.hasValidToken() && SecureTokenStorage.DEMO_VIN.equalsIgnoreCase(vinValue)) {
                etVin.setError("Kendi aracınızın VIN numarasını giriniz.");
                Toast.makeText(this, "Canlı oturumda demo VIN kaydedilemez.", Toast.LENGTH_LONG).show();
                return;
            }
            if (!vinValue.equalsIgnoreCase(storage.getVin())) {
                hasLiveClimateReadback = false;
                lastClimateUpdateElapsedMs = 0L;
            }
            if (etVehicleName != null) {
                String nameValue = etVehicleName.getText().toString().trim();
                if (nameValue.isEmpty()) nameValue = "Togg T10F Fastback";
                storage.setVehicleName(nameValue);
                if (tvVehicleTitle != null) tvVehicleTitle.setText(nameValue);
            }
            storage.setPlate(plateValue);
            storage.setVin(vinValue);
            storage.setDemoMode(!storage.hasValidToken());
            if (!storage.isDemoMode() && bleManager.isDemoConnected()) bleManager.disconnect();
            ToggAppWidgetProvider.updateAllWidgets(this);
            dialogInstance.dismiss();
            refreshTelemetry();
        });
    }

    private void showCloudBackendSetupDialog() {
        if (isFinishing() || isDestroyed()) return;
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackgroundColor(getColor(R.color.card_bg));
        form.setPadding(dpToPx(20), dpToPx(16), dpToPx(20), dpToPx(12));
        scroll.addView(form);

        final EditText etUrl = makeSettingsInput(form, "Sunucu Adresi",
                storage.getTripBackendUrl().isEmpty()
                        ? SecureTokenStorage.DEFAULT_TRIP_BACKEND_URL
                        : storage.getTripBackendUrl(),
                "https://...workers.dev",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText etToken = makeSettingsInput(form, "API Anahtarı",
                storage.getTripBackendToken(),
                "Sunucu erişim anahtarı",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText etVin = makeSettingsInput(form, "Araç Şasi Numarası (VIN)",
                storage.isDemoVin() ? "" : storage.getVin(),
                "NL1...",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Bulut Sunucu ve Yolculuk Kurulumu")
                .setView(scroll)
                .setPositiveButton("Kaydet", null)
                .setNegativeButton(R.string.btn_cancel, null)
                .create();

        Button btnRelink = new Button(this);
        btnRelink.setText("Togg ID ile Bağla / Yenile");
        btnRelink.setAllCaps(false);
        btnRelink.setTextSize(13f);
        btnRelink.setTypeface(null, Typeface.BOLD);
        btnRelink.setTextColor(getColor(R.color.white));
        btnRelink.setBackgroundResource(R.drawable.btn_gradient);
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(44));
        rlLp.topMargin = dpToPx(4);
        form.addView(btnRelink, rlLp);
        btnRelink.setOnClickListener(v -> {
            if (!saveCloudServerFields(etUrl, etToken)) return;
            String vin = etVin.getText().toString().trim().toUpperCase(Locale.ROOT);
            if (!vin.matches("[A-HJ-NPR-Z0-9]{17}") || SecureTokenStorage.DEMO_VIN.equalsIgnoreCase(vin)) {
                etVin.setError("17 haneli geçerli VIN girin.");
                Toast.makeText(this, "17 haneli geçerli bir şasi numarası (VIN) girin.", Toast.LENGTH_LONG).show();
                return;
            }
            if (storage.isDemoVin()) storage.setVin(vin);
            pendingProvisionVin = vin;
            dialog.dismiss();
            startActivityForResult(new Intent(this, ToggLoginActivity.class)
                    .putExtra(ToggLoginActivity.EXTRA_BACKEND_POLLER_ACCOUNT, true), REQ_BACKEND_TOGG_LOGIN);
        });

        if (storage.hasTripBackendConfig()) {
            Button btnClear = new Button(this);
            btnClear.setText("Bulut Araç Bağlantısını Kaldır");
            btnClear.setAllCaps(false);
            btnClear.setTextSize(12.5f);
            btnClear.setTextColor(getColor(R.color.status_red));
            btnClear.setBackgroundResource(R.drawable.btn_outline);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(42));
            cLp.topMargin = dpToPx(8);
            form.addView(btnClear, cLp);
            btnClear.setOnClickListener(v -> {
                dialog.dismiss();
                tripBackendClient.clearLiveVehicleConfig(new TripBackendApiClient.ConfigActionCallback() {
                    @Override public void onSuccess(String maskedVin) {
                        runOnUiThread(() -> {
                            Toast.makeText(MainActivity.this, "Bulut araç bağlantısı kaldırıldı.", Toast.LENGTH_SHORT).show();
                            if (driveCloudSectionsController != null) driveCloudSectionsController.onSettingsChanged();
                        });
                    }
                    @Override public void onError(String message) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
                    }
                });
            });
        }

        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!saveCloudServerFields(etUrl, etToken)) return;
            Toast.makeText(this, "Sunucu ayarları kaydedildi.", Toast.LENGTH_SHORT).show();
            if (driveCloudSectionsController != null) driveCloudSectionsController.onSettingsChanged();
            if (directionsPage != null) directionsPage.render();
            dialog.dismiss();
        });
    }

    private boolean saveCloudServerFields(EditText etUrl, EditText etToken) {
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

    private EditText makeSettingsInput(LinearLayout parent, String label, String value, String hint, int inputType) {
        TextView lbl = new TextView(this);
        lbl.setText(label);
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
        et.setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dpToPx(4);
        lp.bottomMargin = dpToPx(10);
        parent.addView(et, lp);
        return et;
    }

    private void openCostTariffSettingsFromSettings() {
        if (!storage.hasTripBackendConfig()) {
            Toast.makeText(this, "Önce Bulut Sunucu ve Yolculuk Kurulumunu tamamlayın.", Toast.LENGTH_LONG).show();
            return;
        }
        CostOverviewRecord.CostSettings cached = driveCloudSectionsController != null
                ? driveCloudSectionsController.getCachedCostSettings() : null;
        if (cached != null) {
            DriveCloudSectionsController.showCostSettingsDialog(this, tripBackendClient, cached, () -> {
                if (driveCloudSectionsController != null) driveCloudSectionsController.refreshCostsSection();
            });
            return;
        }
        tripBackendClient.fetchCostOverview(30, new TripBackendApiClient.CostOverviewCallback() {
            @Override public void onSuccess(CostOverviewRecord overview) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    DriveCloudSectionsController.showCostSettingsDialog(MainActivity.this, tripBackendClient,
                            overview.settings, () -> {
                                if (driveCloudSectionsController != null) driveCloudSectionsController.refreshCostsSection();
                            });
                });
            }
            @Override public void onError(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    DriveCloudSectionsController.showCostSettingsDialog(MainActivity.this, tripBackendClient,
                            null, () -> {
                                if (driveCloudSectionsController != null) driveCloudSectionsController.refreshCostsSection();
                            });
                });
            }
        });
    }

    private void launchInvoiceJsonPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain"});
        startActivityForResult(intent, REQ_PICK_INVOICE_JSON);
    }

    private void importInvoiceJsonFromUri(Uri uri) {
        Toast.makeText(this, "JSON yükleniyor...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IllegalStateException("Dosya açılamadı.");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > MAX_INVOICE_IMPORT_BYTES) {
                        throw new IllegalArgumentException("JSON dosyası 256 KB sınırını aşıyor.");
                    }
                    out.write(buf, 0, n);
                }
                String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
                tripBackendClient.uploadInvoiceJson(json, new TripBackendApiClient.InvoiceImportCallback() {
                    @Override public void onSuccess(CostOverviewRecord.InvoiceImportResult result) {
                        runOnUiThread(() -> {
                            String msg = String.format(new Locale("tr", "TR"),
                                    "İçe aktarıldı: %d yeni, %d güncellenen, %d km çapası.",
                                    result.inserted, result.updated, result.anchorsUpserted);
                            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                            if (driveCloudSectionsController != null) driveCloudSectionsController.refreshCostsSection();
                        });
                    }
                    @Override public void onError(String message) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
                    }
                });
            } catch (Exception err) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, err.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "togg-invoice-read-settings").start();
    }

    private void showAbrpSettingsDialog() {
        DirectionsPage.showAbrpSettingsDialog(this, storage, tripBackendClient, () -> {
            if (directionsPage != null) directionsPage.render();
            if (driveCloudSectionsController != null) driveCloudSectionsController.onSettingsChanged();
        });
    }

    private void applyThemeBeforeContent() {
        setTheme(R.style.Theme_ToggCompanion_Dark);
    }

    private String formatSyncTime(long millis) {
        if (millis <= 0) return "--:--";
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        return sdf.format(new Date(millis));
    }

    private String formatTrumoreSyncTime(long millis) {
        if (millis <= 0) return "--:--";
        return new SimpleDateFormat("d MMMM yyyy - HH:mm", new Locale("tr", "TR")).format(new Date(millis));
    }

    private void showEditVehicleNameDialog() {
        if (isFinishing() || isDestroyed()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(" Araç İsmini Düzenle");
        builder.setMessage("Ana sayfada görüntülenecek araç model veya isminizi giriniz:");

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dpToPx(20), dpToPx(8), dpToPx(20), dpToPx(8));

        final EditText etName = new EditText(this);
        etName.setHint("Örn: Togg T10F Fastback");
        etName.setText(storage.getVehicleName());
        etName.setSelection(etName.getText().length());
        etName.setSingleLine(true);
        etName.setTextSize(16);
        layout.addView(etName);

        builder.setView(layout);
        builder.setPositiveButton("Kaydet", (dialog, which) -> {
            String newName = etName.getText().toString().trim();
            if (newName.isEmpty()) newName = "Togg T10F Fastback";
            storage.setVehicleName(newName);
            ToggAppWidgetProvider.updateAllWidgets(this);
            if (tvVehicleTitle != null) tvVehicleTitle.setText(newName);
            Toast.makeText(this, "Araç ismi güncellendi: " + newName, Toast.LENGTH_SHORT).show();
        });
        builder.setNeutralButton("Varsayılana Sıfırla", (dialog, which) -> {
            storage.setVehicleName("Togg T10F Fastback");
            ToggAppWidgetProvider.updateAllWidgets(this);
            if (tvVehicleTitle != null) tvVehicleTitle.setText("Togg T10F Fastback");
            Toast.makeText(this, "Araç ismi varsayılana sıfırlandı", Toast.LENGTH_SHORT).show();
        });
        builder.setNegativeButton("İptal", null);
        builder.show();
    }

    private static String formatWheelPressureAndTemp(double psi, int tempCelsius) {
        String psiPart = String.format(Locale.US, "%.1f psi", psi);
        return VehicleTelemetry.hasKnownTireTemp(tempCelsius)
                ? psiPart + " • " + tempCelsius + "°C"
                : psiPart + " • —";
    }

    private void updateSecurityTelemetryUi(VehicleTelemetry t, boolean isDemo) {
        if (t == null) return;
        boolean hasBle = t.hasBleWindowTelemetry || (bleManager != null && bleManager.getSmartAccessStatus() != null);
        if (!hasBle && !isDemo) {
            if (tvSecFrontDoors != null) {
                tvSecFrontDoors.setVisibility(View.VISIBLE);
                tvSecFrontDoors.setText("Kapı ve cam detayı yakınlık bağlantısı ile görüntülenir.");
                tvSecFrontDoors.setTextColor(getColor(R.color.text_secondary));
            }
            if (tvSecRearDoors != null) tvSecRearDoors.setVisibility(View.GONE);
            if (tvSecApertures != null) tvSecApertures.setVisibility(View.GONE);
            if (tvSecWindows != null) tvSecWindows.setVisibility(View.GONE);
            if (tvSecBleCapabilities != null) tvSecBleCapabilities.setVisibility(View.GONE);
        } else {
            if (tvSecFrontDoors != null) {
                tvSecFrontDoors.setVisibility(View.VISIBLE);
                tvSecFrontDoors.setText("Ön Kapılar: "
                        + (t.doorOpenFL ? "Açık" : "Kapalı") + " / " + (t.doorOpenFR ? "Açık" : "Kapalı"));
                tvSecFrontDoors.setTextColor(getColor((t.doorOpenFL || t.doorOpenFR) ? R.color.status_amber : R.color.text_primary));
            }
            if (tvSecRearDoors != null) {
                tvSecRearDoors.setVisibility(View.VISIBLE);
                tvSecRearDoors.setText("Arka Kapılar: "
                        + (t.doorOpenRL ? "Açık" : "Kapalı") + " / " + (t.doorOpenRR ? "Açık" : "Kapalı"));
                tvSecRearDoors.setTextColor(getColor((t.doorOpenRL || t.doorOpenRR) ? R.color.status_amber : R.color.text_primary));
            }
            if (tvSecApertures != null) {
                tvSecApertures.setVisibility(View.VISIBLE);
                tvSecApertures.setText("Bagaj: " + (t.trunkOpen ? "Açık" : "Kapalı"));
                tvSecApertures.setTextColor(getColor(t.trunkOpen ? R.color.status_amber : R.color.text_primary));
            }
            if (tvSecWindows != null) {
                tvSecWindows.setVisibility(View.VISIBLE);
                tvSecWindows.setText("Camlar: " + t.getOpenWindowsSummary());
                int winColor = t.isAnyWindowOpen() ? R.color.status_amber
                        : t.hasBleWindowTelemetry ? R.color.status_green : R.color.text_secondary;
                tvSecWindows.setTextColor(getColor(winColor));
            }
            if (tvSecBleCapabilities != null) {
                if (t.hasBleWindowTelemetry) {
                    tvSecBleCapabilities.setVisibility(View.VISIBLE);
                    String range = t.bleInRange ? "Menzilde" : "Menzil Dışı";
                    String power = t.blePowerState.isEmpty() ? "—" : t.blePowerState;
                    String gates = "Başlatma: " + (t.bleCanStart ? "Hazır" : "Yok")
                            + " · Bagaj: " + (t.bleCanTrunkOpen ? "Uygun" : "Dışında")
                            + " · Cam: " + (t.bleCanWindowControl ? "Uygun" : "Dışında");
                    tvSecBleCapabilities.setText("Yakınlık: " + range + " · Güç: " + power + "\n" + gates);
                    tvSecBleCapabilities.setTextColor(getColor(R.color.text_primary));
                } else {
                    tvSecBleCapabilities.setVisibility(View.GONE);
                }
            }
        }
        if (tvSecVehicleWarnings != null) {
            List<String> warnings = new ArrayList<>();
            if (t.brakeWarning) warnings.add("Fren Uyarısı!");
            if (t.engineWarning) warnings.add("Motor Uyarısı!");
            if (t.cpdDetected) warnings.add("Kabin Çocuk Varlığı (CPD) Algılandı!");
            if (!t.tpmsSensorOk) warnings.add("TPMS Sensör Hatası");

            List<String> meta = new ArrayList<>();
            if (!t.vehicleModel.isEmpty()) meta.add(t.vehicleModel);
            if (!t.vehicleYear.isEmpty()) meta.add(t.vehicleYear);
            if (!t.vehicleColor.isEmpty()) meta.add(t.vehicleColor);
            if (!t.firmwareVersion.isEmpty()) meta.add("Sürüm: " + t.firmwareVersion);

            if (warnings.isEmpty() && meta.isEmpty()) {
                tvSecVehicleWarnings.setVisibility(View.GONE);
            } else if (warnings.isEmpty()) {
                tvSecVehicleWarnings.setVisibility(View.VISIBLE);
                tvSecVehicleWarnings.setText("Araç uyarısı yok · " + String.join(" / ", meta));
                tvSecVehicleWarnings.setTextColor(getColor(R.color.text_secondary));
            } else {
                tvSecVehicleWarnings.setVisibility(View.VISIBLE);
                String metaText = meta.isEmpty() ? "" : "\n" + String.join(" / ", meta);
                tvSecVehicleWarnings.setText("⚠ " + String.join(", ", warnings) + metaText);
                tvSecVehicleWarnings.setTextColor(getColor(R.color.status_red));
            }
        }
    }

    private View buildSecurityOrWarningBanner(VehicleTelemetry t) {
        List<String> alerts = new ArrayList<>();
        if (t.isAnyWindowOpen()) alerts.add(t.getOpenWindowsSummary());
        if (t.hasBleWindowTelemetry) {
            List<String> openDoors = new ArrayList<>();
            if (t.doorOpenFL) openDoors.add("Sol Ön Kapı");
            if (t.doorOpenFR) openDoors.add("Sağ Ön Kapı");
            if (t.doorOpenRL) openDoors.add("Sol Arka Kapı");
            if (t.doorOpenRR) openDoors.add("Sağ Arka Kapı");
            if (t.trunkOpen) openDoors.add("Bagaj");
            if (!openDoors.isEmpty()) alerts.add(String.join(", ", openDoors) + " Açık!");
        }
        if (t.cpdDetected) alerts.add("Kabin Çocuk Varlığı (CPD) Algılandı!");
        if (t.brakeWarning) alerts.add("Fren Sistemi Uyarısı!");
        if (t.engineWarning) alerts.add("Motor / Güç Aktarma Uyarısı!");
        if (alerts.isEmpty()) return null;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dpToPx(16), dpToPx(14), dpToPx(16), dpToPx(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dpToPx(12);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> selectTab(TAB_SECURITY));

        TextView title = new TextView(this);
        title.setText("⚠ Araç Güvenlik / Sensör Bildirimi");
        title.setTextColor(getColor((t.brakeWarning || t.engineWarning || t.cpdDetected)
                ? R.color.status_red : R.color.status_amber));
        title.setTextSize(13);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title);

        TextView body = new TextView(this);
        body.setText(String.join("\n", alerts));
        body.setTextColor(getColor(R.color.text_primary));
        body.setTextSize(12.5f);
        body.setPadding(0, dpToPx(4), 0, 0);
        card.addView(body);
        return card;
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }

    private int dpToPx(float dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onPause() {
        DriveWatchSyncJobService.removeListener(driveWatchUiListener);
        ToggAppWidgetProvider.updateAllWidgets(this);
        abrpUiHandler.removeCallbacks(abrpUiTick);
        super.onPause();
    }

    private void updateBackNavigationCallback() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (homeBackCallback == null) {
            homeBackCallback = () -> selectTab(TAB_HOME);
        }
        if (selectedTabIndex != TAB_HOME && !homeBackCallbackRegistered) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, homeBackCallback);
            homeBackCallbackRegistered = true;
        } else if (selectedTabIndex == TAB_HOME && homeBackCallbackRegistered) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(homeBackCallback);
            homeBackCallbackRegistered = false;
        }
    }

    @Override
    @android.annotation.SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (selectedTabIndex != TAB_HOME) {
            selectTab(TAB_HOME);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onStop() {
        if (!isChangingConfigurations() && bleManager != null) {
            bleManager.releaseIfUnauthenticated();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && homeBackCallbackRegistered && homeBackCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(homeBackCallback);
            homeBackCallbackRegistered = false;
        }
        if (directionsPage != null) directionsPage.close();
        if (smartAccessSetupDialog != null) smartAccessSetupDialog.dismiss();
        if (isFinishing() && !isChangingConfigurations() && bleManager != null && !bleManager.isCommandReady()) {
            bleManager.disconnect();
        }
        bleManager.removeListener(bleListener);
        bleManager.removeTelemetryListener(bleTelemetryListener);
        bleManager.removeAccessListener(accessListener);
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }
}
