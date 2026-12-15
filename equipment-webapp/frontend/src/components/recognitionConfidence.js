const DEFAULT_CONFIDENCE_THRESHOLD = 0.8;

export function thresholdOf(result) {
  const value = Number(result?.lowConfidenceThreshold);
  return Number.isFinite(value) && value >= 0 && value <= 1 ? value : DEFAULT_CONFIDENCE_THRESHOLD;
}

export function confidenceOf(value, threshold) {
  const numeric = (typeof value === 'number' || (typeof value === 'string' && value.trim() !== ''))
    ? Number(value) : NaN;
  if (!Number.isFinite(numeric) || numeric < 0 || numeric > 1) {
    return { state: 'unknown', percent: '未评估', needsReview: true, label: '未评估 · 需核对' };
  }
  const percent = `${Math.round(numeric * 100)}%`;
  if (numeric < threshold) {
    return { state: 'low', percent, needsReview: true, label: '低置信 · 需核对' };
  }
  return { state: 'high', percent, needsReview: false, label: '' };
}
