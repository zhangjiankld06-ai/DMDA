const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const htmlPath = path.join(__dirname, '..', '智能台账原型.html');

function loadCore() {
  const html = fs.readFileSync(htmlPath, 'utf8');
  const match = html.match(/<script id="prototype-core">([\s\S]*?)<\/script>/);
  assert.ok(match, '原型应包含可独立验证的业务状态脚本');
  const context = { console };
  vm.createContext(context);
  vm.runInContext(match[1], context);
  return context.PrototypeCore;
}

function repairedState(core) {
  let state = core.createInitialState();
  state = core.fixField(state, 2, '工单编码', 'WO-2026-002');
  state = core.fixField(state, 5, '设备编码', '7100-LY02-P-005');
  return core.validateBatch(state, 39);
}

test('图片识别结果保留22条工单并产生4个可定位问题', () => {
  const core = loadCore();
  const state = core.createInitialState();
  const batch = state.batches.find(item => item.id === 39);
  assert.equal(batch.totalRows, 22);
  assert.equal(batch.fieldCount, 11);
  assert.equal(state.rows.length, 22 + 50 + 30);
  assert.equal(state.issues.filter(item => item.batchId === 39).length, 4);
  assert.equal(state.issues.filter(item => item.batchId === 39 && item.severity === '错误').length, 2);
  assert.equal(state.issues.filter(item => item.batchId === 39 && item.severity === '警告').length, 2);
  assert.equal(state.issues.filter(item => item.batchId === 37).length, 3);
  assert.ok(state.issues.every(item => item.rowNo && item.fieldName));
});

test('数据池可按模板模糊搜索并按批次切换数据', () => {
  const core = loadCore();
  const state = core.createInitialState();
  const templates = state.templates.filter(item => (item.code + item.name + item.category).includes('设备主数据'));
  assert.equal(templates.map(item => item.code).join(','), 'SBZSJ-02');
  const deviceBatches = state.batches.filter(item => item.templateCode === 'SBZSJ-02');
  assert.equal(deviceBatches.map(item => item.id + ':' + item.totalRows).join(','), '38:50,37:30');
  assert.equal(deviceBatches[0].columns.join(','), '序号,设备编码,设备名称,设备位号,功能位置编码,规格型号,设备状态');
  assert.equal(state.rows.filter(row => row.batchId === 38).length, 50);
  assert.equal(new Set(state.rows.map(row => row.id)).size, state.rows.length);
});

test('重新校验只重算目标批次的问题，已入库批次保持已入库', () => {
  const core = loadCore();
  let state = core.createInitialState();
  state = core.validateBatch(state, 37);
  assert.equal(state.issues.filter(item => item.batchId === 39).length, 4);
  assert.equal(state.batches.find(item => item.id === 38).status, 'imported');
  const row = state.rows.find(item => item.batchId === 37 && item.data['设备编码'] === '');
  state = core.fixField(state, row.id, '设备编码', '7100-LY02-P-900');
  state = core.validateBatch(state, 37);
  assert.equal(state.issues.filter(item => item.batchId === 37 && item.severity === '错误').length, 1);
  assert.equal(state.issues.filter(item => item.batchId === 39).length, 4);
});

test('采纳陌生Excel草案会创建模板和新的38行批次', () => {
  const core = loadCore();
  const state = core.adoptDraft(core.createInitialState(), 1);
  assert.equal(state.drafts[0].status, 'adopted');
  assert.ok(state.templates.some(item => item.code === 'TMP-ERP-01'));
  const batch = state.batches.find(item => item.id === 40);
  assert.equal(batch.templateCode, 'TMP-ERP-01');
  assert.equal(batch.totalRows, 38);
  assert.equal(batch.status, 'parsed');
  assert.equal(batch.headers.every(header => !/^[A-Z_]+$/.test(header)), true);
});

test('字段修正只改变目标单元格，复验后错误清零且警告保留', () => {
  const core = loadCore();
  const initial = core.createInitialState();
  const before = JSON.stringify(initial.rows.find(row => row.id === 3));
  let state = core.fixField(initial, 2, '工单编码', 'WO-2026-002');
  assert.equal(JSON.stringify(state.rows.find(row => row.id === 3)), before);
  state = core.fixField(state, 5, '设备编码', '7100-LY02-P-005');
  state = core.validateBatch(state, 39);
  assert.equal(state.issues.filter(item => item.batchId === 39 && item.severity === '错误').length, 0);
  assert.equal(state.issues.filter(item => item.batchId === 39 && item.severity === '警告').length, 2);
  assert.equal(state.issues.filter(item => item.batchId === 39).length, 2);
  assert.equal(state.rows.find(row => row.id === 2).data['工单编码'], 'WO-2026-002');
});

test('有错误时禁止演示入库，复验通过后生成字段级追溯日志', () => {
  const core = loadCore();
  const initial = core.createInitialState();
  assert.throws(() => core.promoteBatch(initial, 39), /错误/);
  const state = core.promoteBatch(repairedState(core), 39);
  assert.equal(state.batches.find(item => item.id === 39).status, 'imported');
  assert.equal(state.importLogs.length, 1);
  assert.equal(state.importLogs[0].batchId, 39);
  assert.equal(state.importLogs[0].written, 22);
  assert.equal(state.importLogs[0].target, 'tpl_tmp_wo_01');
});

test('上传进度按真实文件字节百分比和处理阶段组合展示', () => {
  const core = loadCore();
  assert.equal(core.uploadLabel({ file: '工单截图.png', phase: '图片识别', uploadPct: 100 }), '工单截图.png · 图片识别');
  assert.equal(core.uploadLabel({ file: '设备台账.xlsx', phase: '上传', uploadPct: 46 }), '设备台账.xlsx · 上传 46%');
});
