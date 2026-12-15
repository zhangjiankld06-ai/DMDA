import test from 'node:test';
import assert from 'node:assert/strict';
import { categories, devices, documentsFor, searchDevices, historyFor, datasetFor, independentBom } from '../src/pilot/catalog.js';
import { storageKey, isReviewed, restore, reviewRows, submit, updateField, validationError,
  matchesLastRecord, persistReview } from '../src/pilot/review.js';

const [active, retired, sample, pump] = devices;
function completed(d) {
  const rows = reviewRows(d);
  const state = restore(d, rows);
  for (const r of rows) state.draft = updateField(state.draft, r, { confirmed: true });
  return state;
}

test('按名称、编码、位号检索，保留前导零、长 ID 与设备上下文', () => {
  assert.deepEqual(searchDevices(' 循环水泵 '), [active, retired]);
  assert.deepEqual(searchDevices('00001231'), [active]);
  assert.deepEqual(searchDevices('p-101a'), [active, retired]);
  assert.equal(searchDevices('空结果').length, 0);
  assert.equal(active.id.length, 19);
  assert.equal(retired.id.length, 32);
  assert.notEqual(storageKey(active), storageKey(retired));
  assert.notEqual(storageKey(active), storageKey({ ...active, source: 'demo' }));
  assert.equal(submit(active, completed(active)).records[0].equipmentCode, '00001231');
  assert.equal(submit(sample, completed(sample)).records[0].equipmentName, '示例设备');
});

test('同位号仅显式共享通用资料，保留六目录、文档、多附件和版本', () => {
  assert.equal(new Set(categories.map(c => c.id)).size, 6);
  const [spec, manual] = documentsFor(active);
  assert.equal(spec.files.length, 2);
  assert.deepEqual(spec.files[0].versions.map(v => v.rev), ['V1', 'V2']);
  assert.deepEqual(documentsFor(retired).map(d => d.id), [manual.id, 'P1-03']);
  assert.deepEqual(manual.applicable, ['00001231', '00001232']);
  assert.deepEqual(documentsFor({ ...active, source: 'demo' }), []);
  assert.equal(documentsFor(sample)[0].files[0].id, 'FILE_ID_001');
  assert.equal(documentsFor(sample)[0].originalId, 'DEVICE_ID_001');
  assert.deepEqual(documentsFor(pump), []);
});

test('按原件版本核对，其他设备附件或不存在的版本不能做证据', () => {
  const rows = reviewRows(active);
  assert.equal(rows[0].evidence.revision, 'V2');
  assert.match(rows[0].evidence.excerpt, /240/);
  assert.equal(rows[2].evidence.location, '电机!D8');
  const data = structuredClone(datasetFor(active));
  data.recognition.evidence.Q[1] = 'V99';
  assert.equal(reviewRows(active, data)[0].hold, '缺少证据');
  assert.equal(reviewRows(retired, data)[0].evidence, null);
  data.features[0].parameterValue = 0;
  assert.equal(reviewRows(active, data)[0].original, '0');
});

test('低置信和未评估独立核对，编辑仅撤回对应确认，历史不可变', () => {
  const rows = reviewRows(active);
  const [, low, unknown] = rows;
  assert.deepEqual(rows.map(r => r.confidence.state), ['high', 'low', 'unknown', 'high']);
  let state = restore(active, rows);
  for (const row of [rows[0], rows[3], low]) {
    state.draft = updateField(state.draft, row, { confirmed: true });
    assert.throws(() => submit(active, state), /逐项/);
  }
  state.draft = updateField(state.draft, unknown, { confirmed: true });
  state = submit(active, state);
  assert.equal(state.records[0].fields[0].evidence.revision, 'V2');
  state.draft = updateField(state.draft, low, { value: '31' });
  assert.ok(isReviewed(unknown, state.draft));
  assert.ok(!isReviewed(low, state.draft));
  assert.throws(() => submit(active, state), /逐项/);
  assert.equal(state.records[0].fields[1].confirmedValue, '32');
  assert.throws(() => submit(retired, state), /变更/);
  const restored = restore(active, rows, JSON.stringify(state));
  assert.deepEqual(restored.draft, state.draft);
  const other = restore(retired, reviewRows(retired), JSON.stringify(state));
  assert.equal(other.records.length, 0);
  assert.equal(other.draft[rows[0].key].value, '180');
  rows[0].evidence.revision = 'V3';
  const updated = restore(active, rows, JSON.stringify(state));
  assert.ok(!isReviewed(rows[0], updated.draft));
  assert.equal(updated.records[0].fields[0].evidence.revision, 'V2');
});

test('无证据或单位不明只保留待补原因，空表不得提交', () => {
  const result = submit(sample, completed(sample)).records[0];
  assert.deepEqual(result.fields.map(f => f.disposition), ['缺少证据', '单位待查']);
  assert.ok(result.fields.every(f => f.confirmedValue === null));
  assert.equal(result.fields[1].unitCode, 'UNIT_CODE_DEMO');
  assert.throws(() => submit(pump, completed(pump)), /逐项/);
});

test('旧窗口不能覆盖已保存的核对单，原值变化须重新核对', () => {
  const storage = { getItem: key => storage[key] ?? null, setItem: (key, raw) => { storage[key] = raw; } };
  const key = storageKey(active);
  const initial = completed(active);
  const saved = submit(active, initial);
  const raw = persistReview(storage, key, null, saved);
  assert.throws(() => persistReview(storage, key, null, initial), /刷新/);
  assert.equal(storage.getItem(key), raw);
  const rows = reviewRows(active);
  assert.ok(matchesLastRecord(rows, saved));
  rows[0].original = '200';
  assert.ok(!matchesLastRecord(rows, saved));
});

test('空白、非数值及精度越界不能核对，允许数值零', () => {
  const state = completed(active);
  const row = reviewRows(active)[3];
  for (const value of ['', ' ', '3.1', '1e3', 'abc', '1'.repeat(13)]) {
    const draft = updateField(state.draft, row, { value });
    assert.ok(!isReviewed(row, updateField(draft, row, { confirmed: true })));
  }
  assert.equal(validationError(row, '0'), '');
});

test('工单按设备和工单号关联消耗，独立环境 BOM 不混入设备档案', () => {
  assert.deepEqual(historyFor(sample), []);
  const [bill] = historyFor(pump);
  assert.equal(bill.workBillNo, 'WB-DEMO-001');
  assert.equal(bill.parts[0].consumption, 1);
  assert.equal(independentBom.fkDeviceId, null);
  assert.equal(independentBom.components[0].detailList[0].stockAmount, 0);
  assert.ok(!searchDevices(independentBom.deviceCode).length);
});
