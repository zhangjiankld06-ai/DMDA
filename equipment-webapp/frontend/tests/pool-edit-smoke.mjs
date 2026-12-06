// 数据池「直接修改 + 问题红字」的浏览器冒烟测试（Edge headless + CDP）
//
// 安全说明：改单元格 / 校验 / 入库都是写数据库的操作。本测试用 CDP 请求拦截把这些写请求
// 截下来并回假响应，页面流程完整走一遍，但**不会向数据库写入任何数据**。
// 读接口（行、问题明细、批次）同样使用 CDP 假响应，不依赖真实 8080。
//
// 用法：node frontend/tests/pool-edit-smoke.mjs（只需隔离前端服务）
import assert from 'node:assert/strict';
import { withPage, wait } from './helpers/edge.mjs';

const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5183/';
const RED = 'rgb(207, 19, 34)';
const tplCode = 'YWJC-JX-02';
const fields = ['设备位号', '设备名称', '设备编码', '专业', '运行状态', '检修日期', '检修内容', '检修人员', '备注'];
const problemRow = {
  id: 201, batchId: 2, batchNo: 'IMP-MOCK-002', rowNo: 2, checkStatus: 'error', issueCount: 1,
  data: {
    设备位号: 'P-201', 设备名称: '原油泵', 设备编码: 'EQ-P-201', 专业: '动设备', 运行状态: '在用',
    检修日期: '2026-12-01', 检修内容: '检查机封', 检修人员: '专家一', 备注: '回归样例',
  },
};
const importedRow = {
  ...problemRow, id: 101, batchId: 1, batchNo: 'IMP-MOCK-001', rowNo: 1,
  checkStatus: 'passed', issueCount: 0,
};
const all = [
  { id: 2, batchNo: 'IMP-MOCK-002', templateCode: tplCode, fileName: '问题.xlsx', totalRows: 1, problemCount: 1, status: 'validated' },
  { id: 1, batchNo: 'IMP-MOCK-001', templateCode: tplCode, fileName: '已入库.xlsx', totalRows: 1, problemCount: 0, status: 'imported' },
];
const rowsByBatch = {
  2: { fields, content: [problemRow], total: 1, totalElements: 1, totalPages: 1 },
  1: { fields, content: [importedRow], total: 1, totalElements: 1, totalPages: 1 },
};
const issuesByBatch = {
  2: {
    content: [{
      id: 901, batchId: 2, rowNo: 2, fieldName: '设备位号', severity: '错误',
      message: '设备位号不符合规则', currentValue: 'P-201', suggestedValue: null, status: 'OPEN',
    }],
    total: 1, totalElements: 1, totalPages: 1,
  },
  1: { content: [], total: 0, totalElements: 0, totalPages: 1 },
};
const templateRows = { fields, content: [problemRow, importedRow], total: 2, totalElements: 2, totalPages: 1 };
const mine = all.filter(b => b.templateCode === tplCode);
const batch = mine.find(b => b.problemCount > 0);
assert.ok(batch, `${tplCode} 下应有一个带问题的批次才能测红字`);

let captured;

await withPage(async (page) => {
  const { evaluate, send } = page;

  // 点击元素；找不到时抛出带选择器的错误，方便定位是哪一步
  const click = (expr, label) => evaluate(`(() => {
    const el = ${expr};
    if (!el) throw new Error('找不到要点击的元素：' + ${JSON.stringify(label || expr.slice(0, 80))});
    el.click();
    return true;
  })()`);
  // 等到表达式为真（最多 maxMs 毫秒）；超时抛错并带上页面现状，便于定位
  const until = async (expr, label, maxMs = 8000) => {
    for (let i = 0; i < maxMs / 200; i++) {
      if (await evaluate(`!!(${expr})`)) return;
      await wait(200);
    }
    const state = await evaluate(`({
      title: document.querySelector('.page-title')?.textContent,
      chips: [...document.querySelectorAll('.pool-chip')].map(c => c.textContent),
      rows: document.querySelectorAll('.app-content .ant-table-tbody tr.ant-table-row').length,
    })`);
    throw new Error(`等待超时：${label}；页面现状 ${JSON.stringify(state)}；浏览器异常 ${JSON.stringify(page.errors)}`);
  };
  const press = key => send('Input.dispatchKeyEvent', {
    type: 'keyDown', key, code: key, windowsVirtualKeyCode: key === 'Enter' ? 13 : 27,
  });

  // 所有读写 API 都由 CDP 接管；问题明细可按需延迟（用来测"整行先红"）。
  const writes = [];
  const unexpectedWrites = [];
  let delayIssuesMs = 0;
  page.onRequest(async ({ url, method, body, fulfill }) => {
    if (!url.includes('/api/')) return false;
    const p = new URL(url).pathname;
    if (/\/api\/ledger\/rows\/\d+\/field/.test(p) && method === 'PUT') {
      writes.push({ kind: 'field', url, body: JSON.parse(body || '{}') });
      return (await fulfill({ ok: true }), true);
    }
    if ((/\/validate$/.test(p) || /\/validate-all$/.test(p)) && method === 'POST') {
      writes.push({ kind: 'validate', url });
      return (await fulfill({ totalRows: batch.totalRows, problemCount: 0, error: 0, warning: 0 }), true);
    }
    if (/\/promote/.test(p) && method === 'POST') {
      writes.push({ kind: 'promote', url });
      return (await fulfill({ inserted: 0, updated: 0 }), true);
    }
    if (['POST', 'PUT', 'PATCH', 'DELETE'].includes(method)) {
      unexpectedWrites.push({ method, path: p });
      return (await fulfill({ message: '未声明写请求已拦截' }, 418), true);
    }

    const batchMatch = p.match(/^\/api\/ledger\/batches\/(\d+)(?:\/(rows|issues))?$/);
    let response = [];
    if (p === '/api/ledger/batches') response = all;
    else if (batchMatch && !batchMatch[2]) response = all.find(item => item.id === Number(batchMatch[1])) || null;
    else if (batchMatch?.[2] === 'rows') response = rowsByBatch[Number(batchMatch[1])];
    else if (batchMatch?.[2] === 'issues') {
      if (delayIssuesMs > 0) await wait(delayIssuesMs);
      response = issuesByBatch[Number(batchMatch[1])];
    } else if (p === '/api/ledger/templates') {
      response = [{ templateCode: tplCode, templateName: '检维修记录模板', category: '检维修' }];
    } else if (p === '/api/ledger/template-data') {
      response = [{ templateCode: tplCode, templateName: '检维修记录模板', category: '检维修', rowCount: 2, batchCount: 2, issueCount: 1 }];
    } else if (p === `/api/ledger/templates/${tplCode}/rows`) response = templateRows;
    else if (p === `/api/ledger/templates/${tplCode}/issues-all`) response = { content: [], total: 0, totalPages: 1 };
    else if (p === '/api/ledger/rule-pack') {
      response = {
        templateCode: tplCode, templateName: '检维修记录模板', category: '检维修', dictTotal: 0,
        fields: fields.map((name, index) => ({
          id: index + 1, name, nameNorm: name, dataType: 'text', required: false, maxLength: 100, dictValues: 0,
        })),
        relations: [], conditions: [], specials: [], globals: { trim_text: true },
      };
    } else if (p === '/api/ledger/ref-domains') response = { statuses: [], specialties: [] };
    else if (p === '/api/ledger/dicts') response = { values: [], items: [] };
    else if (p === '/api/ledger/dashboard') response = { equipmentCount: 2, batchCount: 2, totalRows: 2, problemCount: 1, recentBatches: all };
    await fulfill(response);
    return true;
  });

  await send('Page.navigate', { url: pageUrl });

  for (let i = 0; i < 40; i++) {
    if (await evaluate(`document.querySelectorAll('.app-sider .ant-menu-item').length`) >= 11) break;
    await wait(250);
  }
  await wait(800);
  await click(`document.querySelector('.app-sider [data-menu-id$="-pool"]')`, '侧栏-数据池');
  await wait(600);

  // 选模板 → 选中有问题的批次
  const search = async text => {
    await evaluate(`(() => {
      const s = document.querySelector('.app-content .ant-select');
      s.querySelector('.ant-select-selector').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
      s.querySelector('input').focus();
      return true;
    })()`);
    await send('Input.insertText', { text });
    await wait(500);
  };
  await search(tplCode.toLowerCase().slice(0, 4));
  await click(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].find(o => o.textContent.includes('${tplCode}'))`, '下拉里的模板');
  await wait(1000);
  await until(`[...document.querySelectorAll('.pool-chip')].some(c => c.textContent.includes('${batch.batchNo}'))`, '批次标签出现');
  await click(`[...document.querySelectorAll('.pool-chip')].find(c => c.textContent.includes('${batch.batchNo}'))`, `批次标签 ${batch.batchNo}`);
  await until(`document.querySelectorAll('.app-content .ant-table-tbody tr.ant-table-row').length > 0`, '批次数据出现');
  await wait(1500);

  // 期望值来自与 CDP 响应相同的显式测试夹具。
  const rows = rowsByBatch[batch.id];
  const issues = issuesByBatch[batch.id];
  const pageRows = rows.content;
  const pageRowNos = new Set(pageRows.map(r => r.rowNo));
  const first8 = fields.slice(0, 8);
  // 收起状态下红字单元格 = 当前页里"前 8 个字段中出问题的 (行, 字段)" 对数
  const pairs = new Set();
  const byRow = {};
  issues.content.forEach(i => {
    if (!pageRowNos.has(i.rowNo)) return;
    if (first8.includes(i.fieldName)) pairs.add(`${i.rowNo}|${i.fieldName}`);
    (byRow[i.rowNo] = byRow[i.rowNo] || new Set()).add(i.fieldName);
  });
  const errorRow = pageRows.find(r => (r.issueCount || 0) > 0 && byRow[r.rowNo]);
  assert.ok(errorRow, '当前页应有一个有问题的行');

  // 1. 收起状态：出问题的单元格红字，通过的单元格不红
  const collapsed = await evaluate(`({
    problem: document.querySelectorAll('.app-content .ant-table-tbody .pool-problem').length,
    rowError: document.querySelectorAll('.app-content .ant-table-tbody tr.pool-row-error').length,
    color: (() => { const el = document.querySelector('.app-content .ant-table-tbody .pool-problem'); return el ? getComputedStyle(el).color : ''; })(),
  })`);
  assert.equal(collapsed.problem, pairs.size, '收起时红字单元格应等于前 8 列中有问题的 (行,字段) 数');
  assert.equal(collapsed.rowError, 0, '问题明细取回后不应再有整行红（改为单元格红）');
  if (pairs.size > 0) assert.equal(collapsed.color, RED, '收起时有问题的单元格字体应为红色');
  await page.screenshot('pool-edit-collapsed.png');

  // 2. 展开状态：只有出问题的字段红，其余字段不红
  const rowIdx = pageRows.findIndex(r => r.id === errorRow.id);
  await click(`document.querySelectorAll('.app-content .ant-table-tbody tr.ant-table-row')[${rowIdx}].querySelector('.ant-table-row-expand-icon')`, '展开按钮');
  await wait(700);
  const expanded = await evaluate(`(() => {
    const items = [...document.querySelectorAll('.app-content .ant-descriptions-item')];
    const bad = items.filter(it => it.querySelector('.pool-problem'));
    const good = items.filter(it => !it.querySelector('.pool-problem') && !it.querySelector('.pool-empty'));
    return {
      problemLabels: bad.map(it => it.querySelector('.ant-descriptions-item-label').textContent.trim()),
      color: bad.length ? getComputedStyle(bad[0].querySelector('.pool-problem')).color : '',
      okColor: good.length ? getComputedStyle(good[0].querySelector('.pool-edit')).color : '',
    };
  })()`);
  const expectedLabels = [...byRow[errorRow.rowNo]];
  assert.deepEqual(expanded.problemLabels.sort(), expectedLabels.sort(), '展开时应恰好是出问题的字段红');
  assert.equal(expanded.color, RED, '展开时有问题的字段字体应为红色');
  assert.notEqual(expanded.okColor, RED, '展开时没问题的字段不应该是红色');
  await page.screenshot('pool-edit-expanded.png');

  // 展开区里按字段名取到那个单元格的文本节点
  const cell = (field) => `(() => {
    const items = [...document.querySelectorAll('.app-content .ant-descriptions-item')];
    const it = items.find(x => x.querySelector('.ant-descriptions-item-label').textContent.trim() === ${JSON.stringify(field)});
    return it.querySelector('.pool-edit');
  })()`;

  // 3. 进入编辑后按 Esc：值不变，且没有发保存请求
  const okField = fields.find(f => !byRow[errorRow.rowNo]?.has(f) && (errorRow.data[f] || '') !== '') || fields[0];
  const before = (await evaluate(`${cell(okField)}.textContent`)).trim();
  await click(cell(okField), `单元格 ${okField}`);
  await wait(300);
  assert.equal(await evaluate(`document.activeElement.tagName === 'INPUT' && !!document.activeElement.closest('.pool-expanded')`), true, '点击单元格应进入编辑');
  await send('Input.insertText', { text: 'ZZZ_测试' });
  await press('Escape');
  await wait(300);
  assert.equal((await evaluate(`${cell(okField)}.textContent`)).trim(), before, 'Esc 后值应不变');
  assert.equal(writes.filter(w => w.kind === 'field').length, 0, 'Esc 取消不应发保存请求');

  // 4. 修改并保存（保存请求已被拦截，不落库）：单元格显示新值，请求体正确
  await click(cell(okField), `单元格 ${okField}`);
  await wait(300);
  await send('Input.insertText', { text: 'ZZZ_测试' });
  await press('Enter');
  await wait(800);
  const afterEnter = await evaluate(`({
    editing: !!document.querySelector('.app-content .pool-expanded input, .app-content .pool-expanded textarea'),
    active: document.activeElement.tagName,
    value: document.activeElement.value,
    text: ${cell(okField)}?.textContent,
  })`);
  const saved = writes.filter(w => w.kind === 'field');
  assert.equal(saved.length, 1, `回车应触发一次保存请求；回车后状态 ${JSON.stringify(afterEnter)}`);
  assert.ok(saved[0].url.includes(`/rows/${errorRow.id}/field`), '应保存到正确的数据行');
  assert.equal(saved[0].body.fieldName, okField, '应保存正确的字段');
  assert.equal(saved[0].body.value, before + 'ZZZ_测试', '应保存输入后的完整值');
  assert.equal((await evaluate(`${cell(okField)}.textContent`)).trim(), before + 'ZZZ_测试', '保存后单元格应显示新值');

  // 5. 已入库的批次只读
  const imported = mine.find(b => b.status === 'imported');
  let readOnlyChecked = false;
  if (imported) {
    await click(`[...document.querySelectorAll('.pool-chip')].find(c => c.textContent.includes('${imported.batchNo}'))`, '已入库批次标签');
    await wait(1200);
    assert.equal(await evaluate(`document.querySelectorAll('.app-content .ant-table-tbody .pool-edit-readonly').length > 0`), true, '已入库批次的单元格应只读');
    readOnlyChecked = true;
  }

  // 6. 问题明细还没回来时：有问题的整行先红（先切到"全部批次"，再切回来触发重新加载）
  await click(`document.querySelector('.app-content .pool-chip')`, '全部批次标签');
  await wait(1500);
  delayIssuesMs = 1500;
  await click(`[...document.querySelectorAll('.pool-chip')].find(c => c.textContent.includes('${batch.batchNo}'))`, `批次标签 ${batch.batchNo}`);
  await wait(700);   // 行数据已到、问题明细还在等
  const early = await evaluate(`(() => {
    const tr = document.querySelector('.app-content .ant-table-tbody tr.pool-row-error');
    return {
      rows: document.querySelectorAll('.app-content .ant-table-tbody tr.ant-table-row').length,
      red: document.querySelectorAll('.app-content .ant-table-tbody tr.pool-row-error').length,
      color: tr ? getComputedStyle(tr.querySelector('td:nth-child(3)')).color : '',
    };
  })()`);
  assert.ok(early.rows > 0, '行数据应已显示');
  assert.ok(early.red > 0, '问题明细未返回时有问题的整行应变红');
  assert.equal(early.color, RED, '整行红的字体颜色应为红色');
  await page.screenshot('pool-edit-early-red.png');
  await wait(2200);
  assert.equal(await evaluate(`document.querySelectorAll('.app-content .ant-table-tbody tr.pool-row-error').length`), 0, '问题明细返回后应改为单元格红');
  delayIssuesMs = 0;

  // 7. 「重新校验」：发校验请求（已拦截）并重新加载
  const n0 = writes.filter(w => w.kind === 'validate').length;
  await click(`[...document.querySelectorAll('.ant-card-extra button')].find(b => b.textContent.replace(/\\s/g, '') === '重新校验')`, '重新校验按钮');
  await wait(1800);
  assert.equal(writes.filter(w => w.kind === 'validate').length, n0 + 1, '点重新校验应发一次校验请求');
  assert.ok(writes.filter(w => w.kind === 'validate').every(w => w.url.includes(`/batches/${batch.id}/validate`)), '单批次应校验该批次');

  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  assert.equal(writes.filter(w => w.kind === 'promote').length, 0, '测试不应触发入库');
  assert.deepEqual(unexpectedWrites, [], '不应产生未声明的写请求');
  captured = { writes: writes.length, pairs: pairs.size, expanded: expanded.problemLabels, readOnlyChecked };
}, { url: 'about:blank', port: 9227 });

console.log(`Pool edit smoke passed: collapsed ${captured.pairs} red cell(s); expanded red field(s) [${captured.expanded.join(', ')}]; Esc cancels; Enter saves (all ${captured.writes} writes intercepted, 0 hit DB); early whole-row red; re-validate; imported read-only ${captured.readOnlyChecked ? 'checked' : '(no imported batch, skipped)'}.`);
