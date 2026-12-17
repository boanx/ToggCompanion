import type {
  ResidualDistributionSummary,
  ScoreWithheldReason,
  ScoringMethod,
} from '../types.ts';

export const MIN_NORMAL_RESIDUALS = 10;
export const MIN_EMPIRICAL_RESIDUALS = 12;

export interface EfficiencyScoreEvaluation {
  score: number | null;
  scoringMethod: ScoringMethod | null;
  withheldReason: ScoreWithheldReason | null;
  distribution: ResidualDistributionSummary;
}

/**
 * Standalone efficiency scoring engine (completely decoupled from ExpectedConsumptionModel).
 *
 * Converts `residual = actualKwhPer100Km - expectedKwhPer100Km` into a 0..100 score where:
 * - `50` means "as expected" (`residual == 0`).
 * - `> 50` means better efficiency (consumed less energy than expected, `residual < 0`).
 * - `< 50` means worse efficiency (consumed more energy than expected, `residual > 0`).
 *
 * Uses `NORMAL_CDF` ONLY when historical out-of-sample residuals pass sample-size, skewness,
 * excess-kurtosis, symmetry, and Jarque-Bera normality checks; otherwise falls back to
 * zero-anchored `EMPIRICAL_PERCENTILE` once at least `MIN_EMPIRICAL_RESIDUALS` exist.
 */
export function scoreTripEfficiency(
  actualKwhPer100Km: number,
  expectedKwhPer100Km: number,
  outOfSampleResiduals: number[]
): EfficiencyScoreEvaluation {
  const distribution = analyzeResidualDistribution(outOfSampleResiduals);
  const residual = actualKwhPer100Km - expectedKwhPer100Km;

  if (distribution.supportedMethod === null) {
    return {
      score: null,
      scoringMethod: null,
      withheldReason: 'INSUFFICIENT_CALIBRATION',
      distribution,
    };
  }

  if (distribution.supportedMethod === 'NORMAL_CDF' && distribution.stdDevResidual !== null) {
    // Anchor at 0 ("as expected" => z = 0 => Phi(0) = 0.5 => score = 50).
    const zEfficiency = -residual / distribution.stdDevResidual;
    const cdf = standardNormalCdf(zEfficiency);
    const score = clampScore(Math.round(cdf * 100));
    return {
      score,
      scoringMethod: 'NORMAL_CDF',
      withheldReason: null,
      distribution,
    };
  }

  // Empirical percentiles anchored at residual = 0 -> 50 ("as expected")
  const score = computeZeroAnchoredEmpiricalScore(residual, distribution.residuals);
  return {
    score,
    scoringMethod: 'EMPIRICAL_PERCENTILE',
    withheldReason: null,
    distribution,
  };
}

export function analyzeResidualDistribution(rawResiduals: number[]): ResidualDistributionSummary {
  const residuals = rawResiduals.filter((r) => Number.isFinite(r));
  const n = residuals.length;
  if (n < MIN_NORMAL_RESIDUALS) {
    return {
      supportedMethod: null,
      normalJustified: false,
      sampleCount: n,
      meanResidual: null,
      stdDevResidual: null,
      skewness: null,
      excessKurtosis: null,
      jarqueBera: null,
      residuals,
    };
  }

  const mean = residuals.reduce((acc, v) => acc + v, 0) / n;
  let m2 = 0;
  let m3 = 0;
  let m4 = 0;
  for (const r of residuals) {
    const d = r - mean;
    const d2 = d * d;
    m2 += d2;
    m3 += d2 * d;
    m4 += d2 * d2;
  }

  const sampleVar = m2 / (n - 1);
  // Root-mean-square around 0 for 0-anchored expected residual scale
  const rmsZero = Math.sqrt(residuals.reduce((acc, r) => acc + r * r, 0) / n);
  const stdDev = Math.sqrt(sampleVar);

  if (stdDev <= 0.05 || rmsZero <= 0.05) {
    return {
      supportedMethod: n >= MIN_EMPIRICAL_RESIDUALS ? 'EMPIRICAL_PERCENTILE' : null,
      normalJustified: false,
      sampleCount: n,
      meanResidual: Number(mean.toFixed(4)),
      stdDevResidual: Number(stdDev.toFixed(4)),
      skewness: 0,
      excessKurtosis: 0,
      jarqueBera: 0,
      residuals,
    };
  }

  const popVar = m2 / n;
  const popStd = Math.sqrt(popVar);
  const skewness = m3 / n / Math.pow(popStd, 3);
  const excessKurtosis = m4 / n / (popVar * popVar) - 3.0;
  const jarqueBera = (n / 6) * (skewness * skewness + (excessKurtosis * excessKurtosis) / 4);

  const sorted = [...residuals].sort((a, b) => a - b);
  const median =
    n % 2 === 1 ? sorted[(n - 1) / 2] : 0.5 * (sorted[n / 2 - 1] + sorted[n / 2]);

  const normalJustified =
    n >= MIN_NORMAL_RESIDUALS &&
    Math.abs(skewness) <= 0.85 &&
    Math.abs(excessKurtosis) <= 1.5 &&
    jarqueBera < 4.605 &&
    Math.abs(median) / stdDev <= 0.55;

  const supportedMethod: ScoringMethod | null = normalJustified
    ? 'NORMAL_CDF'
    : n >= MIN_EMPIRICAL_RESIDUALS
      ? 'EMPIRICAL_PERCENTILE'
      : null;

  return {
    supportedMethod,
    normalJustified,
    sampleCount: n,
    meanResidual: Number(mean.toFixed(4)),
    stdDevResidual: Number(rmsZero.toFixed(4)),
    skewness: Number(skewness.toFixed(4)),
    excessKurtosis: Number(excessKurtosis.toFixed(4)),
    jarqueBera: Number(jarqueBera.toFixed(4)),
    residuals,
  };
}

function computeZeroAnchoredEmpiricalScore(residual: number, residuals: number[]): number {
  if (Math.abs(residual) < 1e-6) {
    return 50;
  }
  if (residual < 0) {
    // Better than expected: rank |residual| among magnitudes of efficient (negative) residuals
    const gain = -residual;
    const betterMagnitudes = residuals.filter((r) => r < 0).map((r) => -r);
    if (betterMagnitudes.length === 0) {
      return 95;
    }
    const rank = empiricalRankFraction(gain, betterMagnitudes);
    return clampScore(Math.round(50 + 50 * rank));
  } else {
    // Worse than expected: rank residual among positive residuals
    const worseMagnitudes = residuals.filter((r) => r > 0);
    if (worseMagnitudes.length === 0) {
      return 5;
    }
    const rank = empiricalRankFraction(residual, worseMagnitudes);
    return clampScore(Math.round(50 - 50 * rank));
  }
}

function empiricalRankFraction(value: number, magnitudes: number[]): number {
  let less = 0;
  let equal = 0;
  for (const m of magnitudes) {
    if (m < value - 1e-9) less += 1;
    else if (Math.abs(m - value) <= 1e-9) equal += 1;
  }
  return (less + 0.5 * equal) / magnitudes.length;
}

export function standardNormalCdf(z: number): number {
  if (!Number.isFinite(z)) return 0.5;
  if (z <= -8) return 0;
  if (z >= 8) return 1;
  // Abramowitz & Stegun 7.1.26 error-function approximation (max error < 1.5e-7)
  const sign = z < 0 ? -1 : 1;
  const x = Math.abs(z) / Math.SQRT2;
  const t = 1.0 / (1.0 + 0.3275911 * x);
  const poly =
    (((((1.061405429 * t - 1.453152027) * t + 1.421413741) * t - 0.284496736) * t +
      0.254829592) *
      t) *
    Math.exp(-x * x);
  const erf = 1.0 - poly;
  return 0.5 * (1.0 + sign * erf);
}

function clampScore(value: number): number {
  return Math.max(0, Math.min(100, value));
}
