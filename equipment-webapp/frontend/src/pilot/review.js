import { confidenceOf, thresholdOf } from '../components/recognitionConfidence.js';
import { datasetFor, documentsFor, deviceKey } from './catalog.js';

const clean = value => String(value ?? '').trim();

function locate(docs, [id, revision, location] = []) {
  for (const doc of docs) {
    const file = doc.files.find(f => f.id === id);
    const version = file?.versions.find(v => v.rev === revision);
    const excerpt = version?.excerpts[location];
    if (excerpt) return { docId: doc.id, docName: doc.name, fileId: id, fileName: file.name, revision, location, excerpt };
  }
  return null;
}

export function reviewRows(device, data = datasetFor(device)) {
  if (!data) return [];
  const docs = documentsFor(device);
  const { features, template = [], recognition } = data;
  return features.map(f => {
    const { technologyFeatureCode: code, fkTechnologyFeatureId: id } = f;
    const definition = template.find(t => t.fkDeviceClassId === device.fkDeviceClassId &&
      t.fkTechnologyFeatureId === id && t.technologyFeatureCode === code);
    const unit = f.meteringUnitName || definition?.meteringUnitName || '';
    const original = clean(f.parameterValue);
    const detected = clean(recognition.fields[code]);
    const score = recognition.fieldConfidence?.[code] ?? null;
    const evidence = locate(docs, recognition.evidence?.[code]);
    const hold = !evidence ? '缺少证据' : !unit ? '单位待查' : '';
    return {
      key: JSON.stringify([id, code]), code, id, name: f.technologyFeatureName, original, detected,
      unit, unitCode: definition?.meteringUnit, evidence, hold, score,
      confidence: confidenceOf(score, thresholdOf(recognition)),
      diff: !detected ? '未识别' : !original ? '待补' : original === detected ? '一致' : '差异',
      numeric: f.numeric, precision: f.decimalDigit, length: f.length,
    };
  });
}

export function validationError(row, value) {
  if (row.hold) return '';
  const text = clean(value);
  if (!text) return '请填写确认值';
  if (text.length > row.length) return '超出字段长度';
  if (row.numeric && !/^(?:0|[1-9]\d*)(?:\.\d+)?$/.test(text)) return '请输入非负数';
  if (row.precision != null && (text.split('.')[1]?.length ?? 0) > row.precision)
    return row.precision === 0 ? '请输入整数' : '最多 ' + row.precision + ' 位小数';
  return '';
}

export function initialDraft(rows) {
  return Object.fromEntries(rows.map(r => [r.key, {
    value: r.hold ? '' : r.detected || r.original, confirmed: false,
  }]));
}

export function updateField(draft, row, change) {
  const current = draft[row.key];
  const field = 'value' in change
    ? { value: row.hold ? '' : change.value, confirmed: false }
    : { ...current, confirmed: !!change.confirmed && !validationError(row, current.value) };
  return { ...draft, [row.key]: field };
}

export function isReviewed(row, draft) {
  const field = draft[row.key];
  return field?.confirmed === true && !validationError(row, field.value);
}

export const storageKey = d => 'dmda:pilot:v1:' + deviceKey(d);

// 浏览器中已打开的旧页面不能覆盖另一页刚刚保存的核对记录。
export function persistReview(storage, key, previous, next) {
  if (storage.getItem(key) !== previous) throw new Error('记录已在其他页面更新，请刷新后重新核对。');
  const raw = JSON.stringify(next);
  storage.setItem(key, raw);
  return raw;
}

export function restore(device, rows, raw) {
  const stored = raw ? JSON.parse(raw) : {};
  let draft = initialDraft(rows);
  if (stored.deviceKey === deviceKey(device) && stored.basis === JSON.stringify(rows)) {
    for (const row of rows) {
      const field = stored.draft?.[row.key];
      if (typeof field?.value !== 'string') continue;
      draft = updateField(draft, row, { value: field.value });
      if (field.confirmed === true) draft = updateField(draft, row, { confirmed: true });
    }
  }
  return {
    basis: JSON.stringify(rows), deviceKey: deviceKey(device), draft,
    records: stored.deviceKey === deviceKey(device) && Array.isArray(stored.records) ? stored.records : [],
  };
}

function snapshotFields(rows, draft) {
  return rows.map(row => ({
    ...row, confirmedValue: row.hold ? null : clean(draft[row.key].value),
    disposition: row.hold || '已核对',
  }));
}

export function matchesLastRecord(rows, state) {
  return rows.every(r => isReviewed(r, state.draft)) &&
    JSON.stringify(state.records[0]?.fields) === JSON.stringify(snapshotFields(rows, state.draft));
}

export function submit(device, state) {
  const rows = reviewRows(device);
  if (state.deviceKey !== deviceKey(device) || state.basis !== JSON.stringify(rows))
    throw new Error('设备或资料版本已变更，请重新核对');
  if (!rows.length || !rows.every(r => isReviewed(r, state.draft))) throw new Error('请逐项完成核对');
  const fields = snapshotFields(rows, state.draft);
  const snapshot = {
    source: device.source, platformId: device.id, equipmentCode: device.deviceCode,
    equipmentName: device.deviceName, tagNumber: device.deviceTagNo, savedAt: new Date().toISOString(), fields,
  };
  return { ...state, records: [snapshot, ...state.records] };
}
