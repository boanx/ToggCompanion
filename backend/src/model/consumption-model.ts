export const CONSUMPTION_MODEL_VERSION = 'ridge-hvac-v1.1';
export const MIN_CALIBRATION_TRIPS = 8;
const AERO_ONSET_KMH = 55;
const AERO_PRIOR_SLOPE = 2.45; // kWh/100km per 1000*(km/h)^2 above 55 km/h

export interface ModelTripFeatures {
  id: string;
  distanceKm: number;
  durationMinutes: number;
  actualConsumptionKwhPer100Km: number;
  routeBearingDeg: number | null;
  heatingDemandMeanC: number;
  coolingDemandMeanC: number;
  hvacAutoRatio: number;
  fanSpeedTimeWeighted: number | null;
  hasFanSpeedCoverage: boolean;
  warmupCooldownDeltaC: number | null;
}

export interface ConsumptionPrediction {
  expectedConsumptionKwhPer100Km: number;
  residualKwhPer100Km: number;
  modelVersion: string;
  calibrationTripCount: number;
  usedRouteDirection: boolean;
  usedFanSpeed: boolean;
  usedCabinWarmup: boolean;
}

interface FeatureConfig {
  useBearing: boolean;
  useFanSpeed: boolean;
  useCabinWarmup: boolean;
}

/**
 * Pure expected-consumption regression model (separate from EfficiencyScorer).
 *
 * ML & domain guarantees:
 * - Never subtracts invented HVAC kWh from actual consumption.
 * - Strict featurization ordering: feature means and standard deviations are fit ONLY on the
 *   training set, never touching the evaluation/target trip.
 * - Throws if the target trip is accidentally included in `trainingTrips`.
 */
export function predictExpectedConsumption(
  target: ModelTripFeatures,
  trainingTrips: ModelTripFeatures[]
): ConsumptionPrediction | null {
  if (trainingTrips.some((t) => t.id === target.id)) {
    throw new Error(`Data leakage detected: evaluation trip ${target.id} is present in trainingTrips`);
  }
  if (trainingTrips.length < MIN_CALIBRATION_TRIPS) {
    return null;
  }

  const config = selectOptionalFeatureConfig(target, trainingTrips);
  const effectiveTrain = filterCompatibleTrainingTrips(trainingTrips, config);
  if (effectiveTrain.length < MIN_CALIBRATION_TRIPS) {
    // Fall back to core features if optional feature subset had too few historical trips
    config.useBearing = false;
    config.useFanSpeed = false;
    config.useCabinWarmup = false;
  }

  const finalTrain = filterCompatibleTrainingTrips(trainingTrips, config);
  if (finalTrain.length < MIN_CALIBRATION_TRIPS) {
    return null;
  }

  const fitted = fitStandardizedRidgeModel(finalTrain, config);
  const rawPred = predictWithFittedModel(target, fitted);
  const expected = Number(Math.max(10.0, Math.min(46.0, rawPred)).toFixed(2));
  const residual = Number((target.actualConsumptionKwhPer100Km - expected).toFixed(3));

  return {
    expectedConsumptionKwhPer100Km: expected,
    residualKwhPer100Km: residual,
    modelVersion: CONSUMPTION_MODEL_VERSION,
    calibrationTripCount: finalTrain.length,
    usedRouteDirection: config.useBearing,
    usedFanSpeed: config.useFanSpeed,
    usedCabinWarmup: config.useCabinWarmup,
  };
}

/**
 * Computes strictly out-of-sample historical residuals via Leave-One-Out Cross-Validation (LOOCV)
 * on the historical training trips (excluding any current evaluation trip).
 */
export function computeOutOfSampleResiduals(historicalTrips: ModelTripFeatures[]): number[] {
  if (historicalTrips.length < MIN_CALIBRATION_TRIPS) {
    return [];
  }
  const residuals: number[] = [];
  for (let i = 0; i < historicalTrips.length; i++) {
    const heldOut = historicalTrips[i];
    const foldTrain = historicalTrips.filter((_, idx) => idx !== i);
    const config = selectOptionalFeatureConfig(heldOut, foldTrain, MIN_CALIBRATION_TRIPS - 1);
    let usableTrain = filterCompatibleTrainingTrips(foldTrain, config);
    if (usableTrain.length < MIN_CALIBRATION_TRIPS - 1) {
      config.useBearing = false;
      config.useFanSpeed = false;
      config.useCabinWarmup = false;
      usableTrain = foldTrain;
    }
    const fitted = fitStandardizedRidgeModel(usableTrain, config);
    const pred = Math.max(10.0, Math.min(46.0, predictWithFittedModel(heldOut, fitted)));
    residuals.push(Number((heldOut.actualConsumptionKwhPer100Km - pred).toFixed(4)));
  }
  return residuals;
}

function selectOptionalFeatureConfig(
  target: ModelTripFeatures,
  trainingTrips: ModelTripFeatures[],
  minCount = MIN_CALIBRATION_TRIPS
): FeatureConfig {
  const withBearing = trainingTrips.filter((t) => t.routeBearingDeg !== null).length;
  const withFan = trainingTrips.filter(
    (t) => t.hasFanSpeedCoverage && t.fanSpeedTimeWeighted !== null
  ).length;
  const withCabin = trainingTrips.filter((t) => t.warmupCooldownDeltaC !== null).length;

  return {
    useBearing: target.routeBearingDeg !== null && withBearing >= minCount,
    useFanSpeed:
      target.hasFanSpeedCoverage &&
      target.fanSpeedTimeWeighted !== null &&
      withFan >= minCount,
    useCabinWarmup: target.warmupCooldownDeltaC !== null && withCabin >= minCount,
  };
}

function filterCompatibleTrainingTrips(
  trips: ModelTripFeatures[],
  config: FeatureConfig
): ModelTripFeatures[] {
  return trips.filter((t) => {
    if (config.useBearing && t.routeBearingDeg === null) return false;
    if (config.useFanSpeed && (!t.hasFanSpeedCoverage || t.fanSpeedTimeWeighted === null)) {
      return false;
    }
    if (config.useCabinWarmup && t.warmupCooldownDeltaC === null) return false;
    return true;
  });
}

function extractRawFeatureVector(trip: ModelTripFeatures, config: FeatureConfig): number[] {
  const dist = Math.max(1.5, trip.distanceKm);
  const hours = Math.max(0.03, trip.durationMinutes / 60);
  const avgSpeed = Math.min(180, dist / hours);
  const urbanSpeed = Math.min(AERO_ONSET_KMH, avgSpeed);
  const highSpeedAero = Math.pow(Math.max(0, avgSpeed - AERO_ONSET_KMH), 2) / 1000;
  const speedForAux = Math.max(18, Math.min(110, avgSpeed));
  const heatingPer100Km = trip.heatingDemandMeanC * (40 / speedForAux);
  const coolingPer100Km = trip.coolingDemandMeanC * (40 / speedForAux);

  const vec: number[] = [
    1 / dist,
    urbanSpeed,
    highSpeedAero,
    heatingPer100Km,
    coolingPer100Km,
    trip.hvacAutoRatio,
  ];

  if (config.useBearing) {
    const localWeight = 1 / (1 + dist / 45);
    const rad = ((trip.routeBearingDeg ?? 0) * Math.PI) / 180;
    vec.push(Math.sin(rad) * localWeight, Math.cos(rad) * localWeight);
  }
  if (config.useFanSpeed) {
    // Manual blower intensity alongside separate Auto ratio
    vec.push((1 - trip.hvacAutoRatio) * (trip.fanSpeedTimeWeighted ?? 0));
  }
  if (config.useCabinWarmup) {
    // Initial cabin pull-down thermal gap amortized over trip distance
    vec.push((trip.warmupCooldownDeltaC ?? 0) / Math.max(2.0, dist));
  }
  return vec;
}

export interface FeatureConfig {
  useBearing: boolean;
  useFanSpeed: boolean;
  useCabinWarmup: boolean;
}

export interface FittedRidgeModel {
  config: FeatureConfig;
  means: number[];
  stds: number[];
  weights: number[]; // length = 1 + numFeatures (index 0 is intercept)
  trainingTripCount: number;
}

export interface WeeklyFittedModelsSnapshot {
  modelVersion: string;
  baseTripCount: number;
  variants: Record<string, FittedRidgeModel>;
}

function configKey(config: FeatureConfig): string {
  return `${config.useBearing ? 1 : 0}${config.useFanSpeed ? 1 : 0}${config.useCabinWarmup ? 1 : 0}`;
}

/**
 * Fits all viable feature-subset Ridge regression models against a frozen weekly training set
 * (Monday 06:00 Europe/Istanbul).
 */
export function fitWeeklyConsumptionModels(
  trainingTrips: ModelTripFeatures[]
): WeeklyFittedModelsSnapshot | null {
  if (trainingTrips.length < MIN_CALIBRATION_TRIPS) {
    return null;
  }
  const variants: Record<string, FittedRidgeModel> = {};
  for (const useBearing of [false, true]) {
    for (const useFanSpeed of [false, true]) {
      for (const useCabinWarmup of [false, true]) {
        const config: FeatureConfig = { useBearing, useFanSpeed, useCabinWarmup };
        const subset = filterCompatibleTrainingTrips(trainingTrips, config);
        if (subset.length < MIN_CALIBRATION_TRIPS) continue;
        const fitted = fitStandardizedRidgeModel(subset, config);
        variants[configKey(config)] = fitted;
      }
    }
  }
  if (!variants['000']) {
    return null;
  }
  return {
    modelVersion: CONSUMPTION_MODEL_VERSION,
    baseTripCount: trainingTrips.length,
    variants,
  };
}

/**
 * Predicts expected consumption using a frozen weekly model snapshot.
 */
export function predictWithWeeklyModels(
  target: ModelTripFeatures,
  snapshot: WeeklyFittedModelsSnapshot
): ConsumptionPrediction | null {
  if (!snapshot || !snapshot.variants) return null;
  const targetCanBearing = target.routeBearingDeg !== null;
  const targetCanFan = target.hasFanSpeedCoverage && target.fanSpeedTimeWeighted !== null;
  const targetCanCabin = target.warmupCooldownDeltaC !== null;

  const candidates: FeatureConfig[] = [
    { useBearing: targetCanBearing, useFanSpeed: targetCanFan, useCabinWarmup: targetCanCabin },
    { useBearing: targetCanBearing, useFanSpeed: targetCanFan, useCabinWarmup: false },
    { useBearing: targetCanBearing, useFanSpeed: false, useCabinWarmup: targetCanCabin },
    { useBearing: false, useFanSpeed: targetCanFan, useCabinWarmup: targetCanCabin },
    { useBearing: targetCanBearing, useFanSpeed: false, useCabinWarmup: false },
    { useBearing: false, useFanSpeed: targetCanFan, useCabinWarmup: false },
    { useBearing: false, useFanSpeed: false, useCabinWarmup: targetCanCabin },
    { useBearing: false, useFanSpeed: false, useCabinWarmup: false },
  ];

  let chosen: FittedRidgeModel | null = null;
  for (const cfg of candidates) {
    const model = snapshot.variants[configKey(cfg)];
    if (model) {
      chosen = model;
      break;
    }
  }
  if (!chosen) return null;

  const rawPred = predictWithFittedModel(target, chosen);
  const expected = Number(Math.max(10.0, Math.min(46.0, rawPred)).toFixed(2));
  const residual = Number((target.actualConsumptionKwhPer100Km - expected).toFixed(3));

  return {
    expectedConsumptionKwhPer100Km: expected,
    residualKwhPer100Km: residual,
    modelVersion: snapshot.modelVersion || CONSUMPTION_MODEL_VERSION,
    calibrationTripCount: chosen.trainingTripCount || snapshot.baseTripCount,
    usedRouteDirection: chosen.config.useBearing,
    usedFanSpeed: chosen.config.useFanSpeed,
    usedCabinWarmup: chosen.config.useCabinWarmup,
  };
}

function fitStandardizedRidgeModel(
  trainTrips: ModelTripFeatures[],
  config: FeatureConfig,
  lambda = 1.75
): FittedRidgeModel {
  const rawX = trainTrips.map((t) => extractRawFeatureVector(t, config));
  const y = trainTrips.map((t) => t.actualConsumptionKwhPer100Km);
  const n = rawX.length;
  const p = rawX[0].length;
  const coreMinStds = [0.08, 10.0, 0.75, 3.0, 3.0, 0.25];

  const means = new Array<number>(p).fill(0);
  const stds = new Array<number>(p).fill(1);

  for (let j = 0; j < p; j++) {
    let sum = 0;
    for (let i = 0; i < n; i++) sum += rawX[i][j];
    means[j] = sum / n;

    let sq = 0;
    for (let i = 0; i < n; i++) {
      const d = rawX[i][j] - means[j];
      sq += d * d;
    }
    const sd = Math.sqrt(sq / Math.max(1, n - 1));
    const minStd = j < coreMinStds.length ? coreMinStds[j] : 0.25;
    stds[j] = Math.max(minStd, sd);
  }

  // Design matrix Z with leading 1.0 intercept column
  const dim = p + 1;
  const a: number[][] = Array.from({ length: dim }, () => new Array<number>(dim).fill(0));
  const b = new Array<number>(dim).fill(0);

  for (let i = 0; i < n; i++) {
    const z = new Array<number>(dim);
    z[0] = 1.0;
    for (let j = 0; j < p; j++) {
      z[j + 1] = (rawX[i][j] - means[j]) / stds[j];
    }
    for (let r = 0; r < dim; r++) {
      b[r] += z[r] * y[i];
      for (let c = r; c < dim; c++) {
        a[r][c] += z[r] * z[c];
      }
    }
  }

  const aeroLambda = 8.0;
  const wPrior3 = AERO_PRIOR_SLOPE * stds[2];

  for (let r = 0; r < dim; r++) {
    for (let c = 0; c < r; c++) {
      a[r][c] = a[c][r];
    }
    if (r === 3) {
      // Bayesian prior toward physical aerodynamic drag slope above 55 km/h
      a[r][r] += aeroLambda;
      b[r] += aeroLambda * wPrior3;
    } else if (r >= 1) {
      a[r][r] += lambda; // Do not penalize intercept
    }
  }

  const weights = solveLinearSystem(a, b);
  // Physical sign guard on aerodynamic drag term (zero-mean z[2] preserves intercept mean)
  const minAeroW = 1.8 * stds[2];
  const maxAeroW = 4.5 * stds[2];
  weights[3] = Number.isFinite(weights[3])
    ? Math.max(minAeroW, Math.min(maxAeroW, weights[3]))
    : wPrior3;

  return { config, means, stds, weights, trainingTripCount: n };
}

function predictWithFittedModel(target: ModelTripFeatures, model: FittedRidgeModel): number {
  const x = extractRawFeatureVector(target, model.config);
  let sum = model.weights[0];
  for (let j = 0; j < x.length; j++) {
    const z = (x[j] - model.means[j]) / model.stds[j];
    sum += model.weights[j + 1] * z;
  }
  return sum;
}

function solveLinearSystem(matrix: number[][], rhs: number[]): number[] {
  const n = rhs.length;
  const m = matrix.map((row, i) => [...row, rhs[i]]);

  for (let col = 0; col < n; col++) {
    let pivotRow = col;
    let maxVal = Math.abs(m[col][col]);
    for (let row = col + 1; row < n; row++) {
      const v = Math.abs(m[row][col]);
      if (v > maxVal) {
        maxVal = v;
        pivotRow = row;
      }
    }
    if (maxVal < 1e-10) {
      continue;
    }
    if (pivotRow !== col) {
      const tmp = m[col];
      m[col] = m[pivotRow];
      m[pivotRow] = tmp;
    }
    const pivot = m[col][col];
    for (let j = col; j <= n; j++) {
      m[col][j] /= pivot;
    }
    for (let row = 0; row < n; row++) {
      if (row === col) continue;
      const factor = m[row][col];
      if (Math.abs(factor) < 1e-12) continue;
      for (let j = col; j <= n; j++) {
        m[row][j] -= factor * m[col][j];
      }
    }
  }

  return m.map((row) => (Number.isFinite(row[n]) ? row[n] : 0));
}
