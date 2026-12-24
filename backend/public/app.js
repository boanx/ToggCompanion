const SESSION_TOKEN_KEY = 'togg_trip_api_token';

const authPanel = document.getElementById('auth-panel');
const authForm = document.getElementById('auth-form');
const tokenInput = document.getElementById('api-token-input');
const authError = document.getElementById('auth-error');
const dashboardPanel = document.getElementById('dashboard-panel');
const headerActions = document.getElementById('header-actions');
const providerBadge = document.getElementById('provider-badge');
const btnDriveWatch = document.getElementById('btn-drive-watch');
const btnRefresh = document.getElementById('btn-refresh');
const btnLogout = document.getElementById('btn-logout');

const tripCountBadge = document.getElementById('trip-count-badge');
const pollerSummary = document.getElementById('poller-summary');
const tripListEl = document.getElementById('trip-list');
const vehicleStrip = document.getElementById('vehicle-strip');
const vehicleSyncPill = document.getElementById('vehicle-sync-pill');
const vehicleStripGrid = document.getElementById('vehicle-strip-grid');

const detailEmpty = document.getElementById('detail-empty');
const detailContent = document.getElementById('detail-content');

let activeToken = sessionStorage.getItem(SESSION_TOKEN_KEY) || '';
let cachedTrips = [];
let selectedTripId = null;
let currentWatchActive = false;

function fmtNum(val, digits = 1) {
  if (val === null || val === undefined || !Number.isFinite(Number(val))) return '—';
  return Number(val).toFixed(digits).replace('.', ',');
}

function fmtDateTr(ms) {
  if (!ms || !Number.isFinite(Number(ms))) return '—';
  return new Intl.DateTimeFormat('tr-TR', {
    day: '2-digit',
    month: 'long',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  }).format(new Date(Number(ms)));
}

function fmtDurationTr(minutes) {
  if (!Number.isFinite(Number(minutes))) return '—';
  const rounded = Math.max(1, Math.round(Number(minutes)));
  const h = Math.floor(rounded / 60);
  const m = rounded % 60;
  return h > 0 ? `${h} sa ${m} dk` : `${m} dk`;
}

async function apiGet(path) {
  const res = await fetch(path, {
    method: 'GET',
    headers: {
      accept: 'application/json',
      authorization: `Bearer ${activeToken}`,
    },
  });
  let payload = null;
  try {
    payload = await res.json();
  } catch {
    payload = null;
  }
  if (res.status === 401) {
    clearSession('Oturum reddedildi: API erişim anahtarını kontrol edin.');
    throw new Error('UNAUTHORIZED');
  }
  if (!res.ok) {
    throw new Error((payload && payload.error) || `Sunucu hatası (HTTP ${res.status})`);
  }
  return payload;
}

async function apiPost(path, body) {
  const res = await fetch(path, {
    method: 'POST',
    headers: {
      accept: 'application/json',
      'content-type': 'application/json; charset=utf-8',
      authorization: `Bearer ${activeToken}`,
    },
    body: JSON.stringify(body),
  });
  let payload = null;
  try {
    payload = await res.json();
  } catch {
    payload = null;
  }
  if (res.status === 401) {
    clearSession('Oturum reddedildi: API erişim anahtarını kontrol edin.');
    throw new Error('UNAUTHORIZED');
  }
  if (!res.ok) {
    throw new Error((payload && payload.error) || `Sunucu hatası (HTTP ${res.status})`);
  }
  return payload;
}

function clearSession(errorMsg = '') {
  activeToken = '';
  sessionStorage.removeItem(SESSION_TOKEN_KEY);
  dashboardPanel.classList.add('hidden');
  headerActions.classList.add('hidden');
  if (vehicleStrip) vehicleStrip.classList.add('hidden');
  authPanel.classList.remove('hidden');
  if (errorMsg) {
    authError.textContent = errorMsg;
    authError.classList.remove('hidden');
  } else {
    authError.classList.add('hidden');
  }
}

async function loadTrips() {
  const data = await apiGet('/api/v1/trips?limit=60');
  cachedTrips = Array.isArray(data.trips) ? data.trips : [];
  const st = data.status || {};

  authPanel.classList.add('hidden');
  dashboardPanel.classList.remove('hidden');
  headerActions.classList.remove('hidden');

  providerBadge.textContent =
    st.providerKind === 'live' ? 'Kaynak: Canlı' : 'Kaynak: Sentetik Doğrulama';
  tripCountBadge.textContent = `${cachedTrips.length} kayıt`;

  const watch = st.driveWatch || null;
  currentWatchActive = Boolean(watch && watch.active);
  if (btnDriveWatch) {
    btnDriveWatch.textContent = currentWatchActive ? 'Sürüş Aktif · 1 dk' : 'Sürüş Aktif';
    btnDriveWatch.classList.toggle('btn-primary', currentWatchActive);
    btnDriveWatch.classList.toggle('btn-outline', !currentWatchActive);
  }

  let stateTr = 'Beklemede';
  if (st.drivingState === 'DRIVING') {
    stateTr = 'Sürüşte (1 dk örnekleme)';
  } else if (currentWatchActive) {
    stateTr =
      watch.source === 'bluetooth'
        ? 'Sürüş Aktif · Bluetooth (1 dk örnekleme)'
        : 'Sürüş Aktif · Hazır (1 dk örnekleme)';
  } else if (st.latestVehicle && st.latestVehicle.isCharging === true) {
    stateTr = 'Şarjda (1 dk örnekleme)';
  } else if (st.drivingState === 'PARKED') {
    stateTr = 'Park Halinde (5 dk örnekleme)';
  }
  const lastMeas = st.lastVehicleMeasuredAtMs ? fmtDateTr(st.lastVehicleMeasuredAtMs) : '—';
  const missingSecrets = Array.isArray(st.missingSecrets) ? st.missingSecrets : [];

  if (st.providerKind === 'live' && st.liveSecretsConfigured === false) {
    pollerSummary.textContent = 'Canlı araç bağlantısı bekleniyor';
  } else if (st.lastErrorCode === 'TOGG_AUTH_EXPIRED') {
    pollerSummary.textContent = `Oturum yenileme gerekli · Son ölçüm: ${lastMeas}`;
  } else if (st.lastErrorCode === 'TOGG_VIN_PERMISSION_DENIED') {
    pollerSummary.textContent = `Şasi (VIN) yetkisi reddedildi · Son ölçüm: ${lastMeas}`;
  } else if (st.lastErrorCode === 'TOGG_VEHICLE_NOT_FOUND') {
    pollerSummary.textContent = `Şasi (VIN) hesapta bulunamadı · Son ölçüm: ${lastMeas}`;
  } else {
    const vinPart = st.maskedVin ? ` · ${st.maskedVin}` : '';
    pollerSummary.textContent = `Örnekleme: ${stateTr}${vinPart} · Son araç ölçümü: ${lastMeas}`;
  }

  renderVehicleStrip(st);
  renderTripList();

  if (cachedTrips.length > 0) {
    const targetId =
      selectedTripId && cachedTrips.some((t) => t.id === selectedTripId)
        ? selectedTripId
        : cachedTrips[0].id;
    await selectTrip(targetId);
  } else {
    detailContent.classList.add('hidden');
    detailEmpty.classList.remove('hidden');
    if (st.providerKind === 'live' && st.liveSecretsConfigured === false) {
      detailEmpty.textContent =
        'Canlı araç bağlantısını TOGG Asistan uygulamasındaki Bulut Yolculuk Kaydı ekranından etkinleştirin.';
    } else if (st.providerKind === 'live') {
      detailEmpty.textContent =
        'Canlı araç bağlantısı etkin. İlk sürüş veya park özeti geldiğinde kayıtlar burada otomatik görünür.';
    } else {
      detailEmpty.textContent = 'Henüz kaydedilmiş yolculuk bulunmuyor.';
    }
  }
}

function appendVehicleChip(labelText, valueNodeOrText) {
  const chip = document.createElement('div');
  chip.className = 'vehicle-chip';
  const lbl = document.createElement('span');
  lbl.className = 'metric-label';
  lbl.textContent = labelText;
  chip.appendChild(lbl);

  if (typeof valueNodeOrText === 'string') {
    const val = document.createElement('strong');
    val.textContent = valueNodeOrText;
    chip.appendChild(val);
  } else {
    chip.appendChild(valueNodeOrText);
  }
  vehicleStripGrid.appendChild(chip);
}

function renderVehicleStrip(st) {
  if (!vehicleStrip || !vehicleSyncPill || !vehicleStripGrid) return;
  const v = st.latestVehicle;
  vehicleStripGrid.innerHTML = '';

  if (!v) {
    vehicleStrip.classList.add('hidden');
    return;
  }

  vehicleStrip.classList.remove('hidden');
  const stateLabel =
    v.drivingState === 'DRIVING'
      ? 'Sürüşte'
      : v.drivingState === 'PARKED'
        ? 'Park Halinde'
        : 'Bilinmiyor';
  vehicleSyncPill.textContent = `${stateLabel} · ${fmtDateTr(v.vehicleMeasuredAtMs)}`;

  appendVehicleChip('Batarya', v.batterySoc !== null ? `%${fmtNum(v.batterySoc, 1)}` : '—');
  appendVehicleChip(
    'Tahmini Menzil',
    v.estimatedRangeKm !== null ? `${fmtNum(v.estimatedRangeKm, 0)} km` : '—'
  );

  let chargeText = '—';
  if (v.isCharging === true) {
    chargeText =
      v.chargePowerKw !== null ? `Şarjda (${fmtNum(v.chargePowerKw, 1)} kW)` : 'Şarjda';
  } else if (v.isCharging === false) {
    chargeText = 'Beklemede';
  }
  appendVehicleChip('Şarj Durumu', chargeText);
  appendVehicleChip('12V Akü', v.lowVoltageSoc !== null ? `%${fmtNum(v.lowVoltageSoc, 0)}` : '—');
  appendVehicleChip(
    'Kilit',
    v.isLocked === true ? 'Kilitli' : v.isLocked === false ? 'Açık' : '—'
  );
  appendVehicleChip(
    'Odometre',
    v.odometerKm !== null ? `${fmtNum(v.odometerKm, 0)} km` : '—'
  );
  const outPart = v.outsideTempC !== null ? `${fmtNum(v.outsideTempC, 1)}°C` : '—';
  const cabPart = v.cabinTempC !== null ? `${fmtNum(v.cabinTempC, 1)}°C` : '—';
  appendVehicleChip('Dış / Kabin', `${outPart} / ${cabPart}`);

  if (v.latitude !== null && v.longitude !== null) {
    const link = document.createElement('a');
    link.href = `https://www.google.com/maps?q=${encodeURIComponent(`${v.latitude},${v.longitude}`)}`;
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
    link.textContent = `Haritada Aç (${fmtNum(v.latitude, 4)}, ${fmtNum(v.longitude, 4)})`;
    appendVehicleChip('Konum', link);
  } else {
    appendVehicleChip('Konum', '—');
  }

  if (st.abrp && (st.abrp.enabled || st.abrp.hasToken)) {
    const abrpText = st.abrp.enabled
      ? st.abrp.lastSentAtMs
        ? `Aktif · ${fmtDateTr(st.abrp.lastSentAtMs)}`
        : 'Aktif'
      : 'Kapalı';
    appendVehicleChip('ABRP Bulut', abrpText);
  }
}

function scoreCssClass(score) {
  if (score === null || score === undefined) return 'score-muted';
  if (score >= 58) return 'score-good';
  if (score >= 43) return 'score-neutral';
  return 'score-warn';
}

function statusPillClass(trip) {
  if (trip.efficiencyScore !== null) return 'pill pill-green';
  if (
    trip.scoreWithheldReason === 'INSUFFICIENT_HVAC_DATA' ||
    trip.scoreWithheldReason === 'COARSE_ENERGY_RESOLUTION'
  ) {
    return 'pill pill-amber';
  }
  return 'pill pill-muted';
}

function renderTripList() {
  tripListEl.innerHTML = '';
  for (const t of cachedTrips) {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = `trip-row${t.id === selectedTripId ? ' active' : ''}`;
    btn.setAttribute('role', 'option');
    btn.setAttribute('aria-selected', t.id === selectedTripId ? 'true' : 'false');

    const left = document.createElement('div');
    const title = document.createElement('div');
    title.className = 'trip-row-title';
    title.textContent = fmtDateTr(t.endedMeasuredAtMs);

    const sub = document.createElement('div');
    sub.className = 'trip-row-sub';
    const expText =
      t.expectedConsumptionKwhPer100Km !== null
        ? ` (Beklenen ${fmtNum(t.expectedConsumptionKwhPer100Km, 1)})`
        : '';
    sub.textContent = `${fmtNum(t.distanceKm, 1)} km · ${fmtDurationTr(t.durationMinutes)} · ${fmtNum(t.actualConsumptionKwhPer100Km, 1)} kWh/100 km${expText}`;

    const hvac = document.createElement('div');
    hvac.className = 'trip-row-hvac';
    const outStr = t.outsideTempMeanC !== null ? `Dış ${fmtNum(t.outsideTempMeanC, 1)}°C · ` : '';
    hvac.textContent = `${outStr}${t.dataStatusLabel} · ${t.hvacSummary}`;

    left.append(title, sub, hvac);

    const badge = document.createElement('div');
    badge.className = `trip-score-badge ${scoreCssClass(t.efficiencyScore)}`;
    badge.textContent = t.efficiencyScore !== null ? String(t.efficiencyScore) : '—';

    btn.append(left, badge);
    btn.addEventListener('click', () => selectTrip(t.id));
    tripListEl.appendChild(btn);
  }
}

async function selectTrip(tripId) {
  selectedTripId = tripId;
  renderTripList();

  const detail = await apiGet(`/api/v1/trips/${encodeURIComponent(tripId)}`);
  const t = detail.trip;
  const dist = detail.distribution;

  detailEmpty.classList.add('hidden');
  detailContent.classList.remove('hidden');

  document.getElementById('detail-date').textContent = fmtDateTr(t.endedMeasuredAtMs);
  const sectorPart = t.routeSector ? ` · Yön: ${t.routeSector} (${fmtNum(t.routeBearingDeg, 0)}°)` : '';
  const betweenPart = t.capturedBetweenPolls ? ' · Park yoklamaları arasında tamamlandı' : '';
  document.getElementById('detail-meta').textContent =
    `Araç ölçüm bitişi · Kayıt alımı: ${fmtDateTr(t.recordedAtMs)}${sectorPart}${betweenPart}`;

  const scoreEl = document.getElementById('detail-score');
  scoreEl.textContent = t.efficiencyScore !== null ? `${t.efficiencyScore} / 100` : '—';

  const statusPill = document.getElementById('detail-status-pill');
  statusPill.className = statusPillClass(t);
  statusPill.textContent = t.dataStatusLabel;

  document.getElementById('detail-duration-distance').textContent =
    `${fmtDurationTr(t.durationMinutes)} · ${fmtNum(t.distanceKm, 1)} km`;
  document.getElementById('detail-speed').textContent =
    t.avgSpeedKmh !== null ? `Ortalama hız: ${fmtNum(t.avgSpeedKmh, 1)} km/s` : 'Ortalama hız: —';

  document.getElementById('detail-actual-cons').textContent =
    `${fmtNum(t.actualConsumptionKwhPer100Km, 1)} kWh/100 km`;

  if (t.expectedConsumptionKwhPer100Km !== null) {
    document.getElementById('detail-expected-cons').textContent =
      `${fmtNum(t.expectedConsumptionKwhPer100Km, 1)} kWh/100 km`;
    const diff = t.residualKwhPer100Km ?? (t.actualConsumptionKwhPer100Km - t.expectedConsumptionKwhPer100Km);
    const sign = diff > 0 ? '+' : '';
    const verdict =
      Math.abs(diff) < 0.05
        ? 'Tam beklenen düzeyde (50 puan)'
        : diff < 0
          ? 'Beklenenden daha verimli'
          : 'Beklenenden yüksek tüketim';
    document.getElementById('detail-residual').textContent =
      `Fark: ${sign}${fmtNum(diff, 2)} kWh/100 km (${verdict})`;
  } else {
    document.getElementById('detail-expected-cons').textContent = '—';
    document.getElementById('detail-residual').textContent = t.dataStatusLabel;
  }

  const outTemp = t.outsideTempMeanC !== null ? `Dış: ${fmtNum(t.outsideTempMeanC, 1)}°C` : 'Dış: —';
  const setTemp = t.setpointMeanC !== null ? ` · Hedef: ${fmtNum(t.setpointMeanC, 1)}°C` : '';
  document.getElementById('detail-temps').textContent = `${outTemp}${setTemp}`;

  const cabStart = t.cabinTempStartC !== null ? `${fmtNum(t.cabinTempStartC, 1)}°C` : '—';
  const cabEnd = t.cabinTempEndC !== null ? `${fmtNum(t.cabinTempEndC, 1)}°C` : '—';
  document.getElementById('detail-cabin-temps').textContent =
    t.cabinTempStartC !== null || t.cabinTempEndC !== null
      ? `Kabin: ${cabStart} → ${cabEnd}`
      : 'Kabin sıcaklığı verisi yok';

  document.getElementById('detail-hvac-summary').textContent = t.hvacSummary;

  const chipsEl = document.getElementById('detail-hvac-segments');
  chipsEl.innerHTML = '';
  if (Array.isArray(t.hvacSegments)) {
    for (const seg of t.hvacSegments) {
      const chip = document.createElement('span');
      chip.className = 'segment-chip';
      chip.textContent = seg.labelTr;
      chipsEl.appendChild(chip);
    }
  }

  const heatPart =
    t.heatingDegreeMinutes !== null ? `Isıtma yükü: ${fmtNum(t.heatingDegreeMinutes, 1)} °C·dk` : 'Isıtma yükü: —';
  const coolPart =
    t.coolingDegreeMinutes !== null ? `Soğutma yükü: ${fmtNum(t.coolingDegreeMinutes, 1)} °C·dk` : 'Soğutma yükü: —';
  const autoPart =
    t.hvacAutoRatio !== null ? `Otomatik oranı: %${Math.round(t.hvacAutoRatio * 100)}` : 'Otomatik oranı: —';
  const fanPart =
    t.fanSpeedTimeWeighted !== null ? `Zaman ağırlıklı fan: ${fmtNum(t.fanSpeedTimeWeighted, 1)}` : 'Fan kademesi: kaynak sağlamıyor';
  document.getElementById('detail-hvac-loads').textContent =
    `${heatPart} · ${coolPart} · ${autoPart} · ${fanPart}`;

  renderDistributionSection(t, dist);

  const withheldText =
    t.scoreWithheldReason === 'INSUFFICIENT_HVAC_DATA'
      ? ' · Gizleme nedeni: Klima verisi yetersiz'
      : t.scoreWithheldReason === 'INSUFFICIENT_CALIBRATION'
        ? ' · Gizleme nedeni: Kalibrasyon sürüyor'
        : t.scoreWithheldReason === 'COARSE_ENERGY_RESOLUTION'
          ? ' · Gizleme nedeni: Kısa sürüş (enerji çözünürlüğü düşük)'
          : '';
  const covRatio =
    t.hvacCoverageRatio && t.hvacCoverageRatio > 0
      ? t.hvacCoverageRatio
      : t.observationCoverageRatio || 0;
  document.getElementById('detail-audit-footer').textContent =
    `Model: ${t.modelVersion} · Gözlem kapsamı: %${Math.round(covRatio * 100)} (${t.observationCount} örnek) · Kalibrasyon kümesi: ${t.calibrationTripCount} yolculuk${withheldText}`;
}

function renderDistributionSection(trip, dist) {
  const noDataEl = document.getElementById('chart-no-data');
  const chartEl = document.getElementById('chart-container');
  const methodBadge = document.getElementById('chart-method-badge');
  chartEl.innerHTML = '';

  const hasValidScore =
    trip.efficiencyScore !== null &&
    trip.residualKwhPer100Km !== null &&
    dist &&
    Array.isArray(dist.residuals) &&
    dist.supportedMethod !== null;

  if (!hasValidScore) {
    methodBadge.textContent = 'Eğri Çizilmedi';
    chartEl.classList.add('hidden');
    noDataEl.classList.remove('hidden');
    noDataEl.textContent =
      trip.scoreWithheldReason === 'INSUFFICIENT_HVAC_DATA'
        ? 'Klima verisi yetersiz olduğu için bu yolculuğa puan verilmedi ve dağılım eğrisi çizilmedi.'
        : 'Kalibrasyon sürüyor: Yeterli geçmiş yolculuk verisi birikmeden dağılım eğrisi çizilmez.';
    return;
  }

  noDataEl.classList.add('hidden');
  chartEl.classList.remove('hidden');

  // Efficiency delta: positive means MORE efficient (-residual = expected - actual)
  const tripGain = -Number(trip.residualKwhPer100Km);

  if (trip.scoringMethod === 'NORMAL_CDF' && dist.normalJustified && dist.stdDevResidual > 0) {
    methodBadge.textContent = 'Normal Dağılım (Çan Eğrisi · CDF)';
    chartEl.appendChild(buildBellCurveSvg(tripGain, Number(dist.stdDevResidual), trip.efficiencyScore));
  } else {
    methodBadge.textContent = 'Gözlenen Ampirik Dağılım (Yüzdelik)';
    const gains = dist.residuals.map((r) => -Number(r));
    chartEl.appendChild(buildEmpiricalDistributionSvg(tripGain, gains, trip.efficiencyScore));
  }
}

function createSvgEl(tag, attrs = {}) {
  const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [k, v] of Object.entries(attrs)) {
    el.setAttribute(k, String(v));
  }
  return el;
}

function buildBellCurveSvg(tripGain, sigma, score) {
  const width = 620;
  const height = 210;
  const padL = 40;
  const padR = 40;
  const baseY = 168;
  const plotH = 128;
  const maxSpan = Math.max(3.2 * sigma, Math.abs(tripGain) * 1.18, 0.5);

  const xOf = (val) => padL + ((val + maxSpan) / (2 * maxSpan)) * (width - padL - padR);
  const pdf0 = 1 / (sigma * Math.sqrt(2 * Math.PI));
  const yOf = (val) => {
    const z = val / sigma;
    const d = Math.exp(-0.5 * z * z) / (sigma * Math.sqrt(2 * Math.PI));
    return baseY - (d / pdf0) * plotH;
  };

  const svg = createSvgEl('svg', {
    viewBox: `0 0 ${width} ${height}`,
    role: 'img',
    'aria-label': 'Normal dağılım çan eğrisi üzerinde seçili yolculuk konumu',
  });

  // Shaded area up to tripGain
  const steps = 90;
  let areaD = `M ${xOf(-maxSpan).toFixed(1)} ${baseY}`;
  const clampedTrip = Math.max(-maxSpan, Math.min(maxSpan, tripGain));
  for (let i = 0; i <= steps; i++) {
    const v = -maxSpan + ((clampedTrip + maxSpan) * i) / steps;
    areaD += ` L ${xOf(v).toFixed(1)} ${yOf(v).toFixed(1)}`;
  }
  areaD += ` L ${xOf(clampedTrip).toFixed(1)} ${baseY} Z`;
  svg.appendChild(
    createSvgEl('path', {
      d: areaD,
      fill: 'rgba(0, 194, 214, 0.18)',
    })
  );

  // Full bell curve path
  let curveD = '';
  for (let i = 0; i <= 120; i++) {
    const v = -maxSpan + (2 * maxSpan * i) / 120;
    curveD += `${i === 0 ? 'M' : 'L'} ${xOf(v).toFixed(1)} ${yOf(v).toFixed(1)} `;
  }
  svg.appendChild(
    createSvgEl('path', {
      d: curveD.trim(),
      fill: 'none',
      stroke: '#3e91ff',
      'stroke-width': '2.4',
    })
  );

  // Baseline & center "Beklenen (50)" line
  svg.appendChild(
    createSvgEl('line', {
      x1: padL,
      y1: baseY,
      x2: width - padR,
      y2: baseY,
      stroke: 'rgba(139,155,176,0.4)',
      'stroke-width': '1',
    })
  );
  const centerX = xOf(0);
  svg.appendChild(
    createSvgEl('line', {
      x1: centerX,
      y1: 22,
      x2: centerX,
      y2: baseY,
      stroke: 'rgba(203,213,225,0.45)',
      'stroke-dasharray': '4 4',
      'stroke-width': '1.2',
    })
  );

  const centerLbl = createSvgEl('text', {
    x: centerX,
    y: 190,
    fill: '#8b9bb0',
    'font-size': '11',
    'text-anchor': 'middle',
  });
  centerLbl.textContent = 'Beklenen (50 Puan)';
  svg.appendChild(centerLbl);

  const leftLbl = createSvgEl('text', {
    x: padL,
    y: 190,
    fill: '#8b9bb0',
    'font-size': '10.5',
    'text-anchor': 'start',
  });
  leftLbl.textContent = '← Yüksek Tüketim';
  svg.appendChild(leftLbl);

  const rightLbl = createSvgEl('text', {
    x: width - padR,
    y: 190,
    fill: '#8b9bb0',
    'font-size': '10.5',
    'text-anchor': 'end',
  });
  rightLbl.textContent = 'Daha Verimli →';
  svg.appendChild(rightLbl);

  // Selected trip marker on bell curve
  const markerX = xOf(clampedTrip);
  const markerY = yOf(clampedTrip);
  svg.appendChild(
    createSvgEl('line', {
      x1: markerX,
      y1: markerY,
      x2: markerX,
      y2: baseY,
      stroke: '#00c2d6',
      'stroke-width': '2.2',
    })
  );
  svg.appendChild(
    createSvgEl('circle', {
      cx: markerX,
      cy: markerY,
      r: '6',
      fill: '#00c2d6',
      stroke: '#060a10',
      'stroke-width': '2',
    })
  );

  const pinLbl = createSvgEl('text', {
    x: Math.max(padL + 48, Math.min(width - padR - 48, markerX)),
    y: Math.max(16, markerY - 12),
    fill: '#00c2d6',
    'font-size': '11.5',
    'font-weight': '700',
    'text-anchor': 'middle',
  });
  pinLbl.textContent = `Seçili Yolculuk (${score} Puan)`;
  svg.appendChild(pinLbl);

  return svg;
}

function buildEmpiricalDistributionSvg(tripGain, historicalGains, score) {
  const width = 620;
  const height = 210;
  const padL = 40;
  const padR = 40;
  const baseY = 165;
  const plotH = 115;

  const allVals = [...historicalGains, tripGain, 0];
  const maxAbs = Math.max(0.5, ...allVals.map((v) => Math.abs(v))) * 1.15;
  const minV = -maxAbs;
  const maxV = maxAbs;
  const binCount = 9;
  const binWidth = (maxV - minV) / binCount;
  const bins = new Array(binCount).fill(0);

  for (const g of historicalGains) {
    const idx = Math.min(binCount - 1, Math.max(0, Math.floor((g - minV) / binWidth)));
    bins[idx] += 1;
  }
  const maxCount = Math.max(1, ...bins);
  const xOf = (val) => padL + ((val - minV) / (maxV - minV)) * (width - padL - padR);

  const svg = createSvgEl('svg', {
    viewBox: `0 0 ${width} ${height}`,
    role: 'img',
    'aria-label': 'Gözlenen ampirik verimlilik dağılımı ve seçili yolculuk',
  });

  // Histogram bars of observed historical residuals (NO Gaussian curve!)
  const plotW = width - padL - padR;
  const barW = plotW / binCount - 4;
  for (let i = 0; i < binCount; i++) {
    const count = bins[i];
    if (count === 0) continue;
    const h = (count / maxCount) * plotH;
    const bx = padL + i * (plotW / binCount) + 2;
    const by = baseY - h;
    svg.appendChild(
      createSvgEl('rect', {
        x: bx.toFixed(1),
        y: by.toFixed(1),
        width: Math.max(6, barW).toFixed(1),
        height: h.toFixed(1),
        rx: '4',
        fill: 'rgba(62, 145, 255, 0.35)',
        stroke: 'rgba(62, 145, 255, 0.7)',
      })
    );
  }

  svg.appendChild(
    createSvgEl('line', {
      x1: padL,
      y1: baseY,
      x2: width - padR,
      y2: baseY,
      stroke: 'rgba(139,155,176,0.45)',
    })
  );

  // Zero "as expected" reference
  const zeroX = xOf(0);
  svg.appendChild(
    createSvgEl('line', {
      x1: zeroX,
      y1: 24,
      x2: zeroX,
      y2: baseY,
      stroke: 'rgba(203,213,225,0.45)',
      'stroke-dasharray': '4 4',
    })
  );

  const centerLbl = createSvgEl('text', {
    x: zeroX,
    y: 190,
    fill: '#8b9bb0',
    'font-size': '11',
    'text-anchor': 'middle',
  });
  centerLbl.textContent = 'Beklenen (50 Puan)';
  svg.appendChild(centerLbl);

  // Selected trip marker line
  const tx = xOf(Math.max(minV, Math.min(maxV, tripGain)));
  svg.appendChild(
    createSvgEl('line', {
      x1: tx,
      y1: 26,
      x2: tx,
      y2: baseY,
      stroke: '#00c2d6',
      'stroke-width': '2.6',
    })
  );
  svg.appendChild(
    createSvgEl('circle', {
      cx: tx,
      cy: 30,
      r: '5.5',
      fill: '#00c2d6',
    })
  );

  const pinLbl = createSvgEl('text', {
    x: Math.max(padL + 52, Math.min(width - padR - 52, tx)),
    y: 17,
    fill: '#00c2d6',
    'font-size': '11.5',
    'font-weight': '700',
    'text-anchor': 'middle',
  });
  pinLbl.textContent = `Seçili Yolculuk (${score} Puan)`;
  svg.appendChild(pinLbl);

  return svg;
}

authForm.addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const entered = tokenInput.value.trim();
  if (!entered) return;
  activeToken = entered;
  sessionStorage.setItem(SESSION_TOKEN_KEY, activeToken);
  authError.classList.add('hidden');
  try {
    await loadTrips();
    tokenInput.value = '';
  } catch (err) {
    if (err.message !== 'UNAUTHORIZED') {
      clearSession(err.message);
    }
  }
});

if (btnDriveWatch) {
  btnDriveWatch.addEventListener('click', async () => {
    btnDriveWatch.disabled = true;
    try {
      await apiPost('/api/v1/drive-watch', {
        active: !currentWatchActive,
        source: 'manual',
      });
      await loadTrips();
    } catch (err) {
      if (err.message !== 'UNAUTHORIZED') alert(err.message);
    } finally {
      btnDriveWatch.disabled = false;
    }
  });
}

btnRefresh.addEventListener('click', () => {
  loadTrips().catch((err) => {
    if (err.message !== 'UNAUTHORIZED') alert(err.message);
  });
});

btnLogout.addEventListener('click', () => clearSession());

if (activeToken) {
  loadTrips().catch(() => {});
}
