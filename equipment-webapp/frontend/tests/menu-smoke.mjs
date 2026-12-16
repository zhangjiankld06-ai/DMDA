// 菜单与数据池回归：全部 API 均由 CDP 接管，不依赖 8080，也不会写真实数据库。
import assert from 'node:assert/strict';
import { withPage, shotDir } from './helpers/edge.mjs';

const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5183/';
const MENU_KEYS = [
  'pool', 'extract', 'master', 'verify', 'archive', 'stdlib', 'rules', 'logs',
  'know', 'equipment-overview', 'equipment-archives', 'analysis', 'review-tasks', 'flow', 'cockpit', 'work-orders',
];
const MODULE_LABELS = ['智能台账', '知识中心', '设备全景', '设备档案', '异常处置', '审核任务', '智能体工作台'];
const LEDGER_KEYS = new Set(['pool', 'extract', 'master', 'verify', 'archive', 'stdlib', 'rules', 'logs']);
const PAGE_TITLES = {
  flow: '流程总览', cockpit: '总览驾驶舱', pool: '数据池', extract: '识别与抽取',
  master: '设备主数据', verify: '补齐与确认', archive: '入库与追溯', stdlib: '字段标准库',
  rules: '规则库', know: '知识中心', logs: '运行日志', 'equipment-overview': '设备全景', 'equipment-archives': '设备档案',
  analysis: '异常处置', 'review-tasks': '审核任务', 'work-orders': '工单控制',
};
const PAGE_MARKERS = {
  flow: `document.body.innerText.includes('台账生成链路')`,
  cockpit: `document.body.innerText.includes('最近批次')`,
  pool: `!!document.querySelector('.app-content .ant-select')`,
  extract: `document.body.innerText.includes('批次解析结果')`,
  master: `document.body.innerText.includes('设备总数')`,
  verify: `document.body.innerText.includes('补齐与确认 · 选择模板')`,
  archive: `document.body.innerText.includes('入库与追溯 · 选择模板')`,
  stdlib: `document.body.innerText.includes('模板信息')`,
  rules: `document.body.innerText.includes('当前模板')`,
  know: `!!document.querySelector('.knowledge-center')`,
  logs: `document.body.innerText.includes('批次运行轨迹')`,
  'equipment-archives': `!!document.querySelector('.equipment-archives')`,
  'equipment-overview': `!!document.querySelector('.equipment-overview-id input')`,
  analysis: `!!document.querySelector('.analysis-page')`,
  'review-tasks': `!!document.querySelector('.review-tasks-page')`,
  'work-orders': `!!document.querySelector('.work-order-page') && document.body.innerText.includes('模拟适配器')`,
};

await withPage(async (page) => {
  const writes = [];
  const templates = [
    { templateCode: 'T-1001', templateName: '设备台账模板', category: '设备' },
    { templateCode: 'T-2001', templateName: '检修记录模板', category: '检修' },
  ];
  const batches = [
    { id: 3, batchNo: 'IMP-20261206-003', templateCode: 'T-2001', fileName: '维修.xlsx', totalRows: 1, problemCount: 0, status: 'parsed' },
    { id: 2, batchNo: 'IMP-20261206-002', templateCode: 'T-1001', fileName: '设备二.xlsx', totalRows: 2, problemCount: 0, status: 'validated' },
    { id: 1, batchNo: 'IMP-20261206-001', templateCode: 'T-1001', fileName: '设备一.xlsx', totalRows: 1, problemCount: 0, status: 'validated' },
  ];
  const overviews = [
    { templateCode: 'T-1001', templateName: '设备台账模板', category: '设备', rowCount: 3, batchCount: 2, issueCount: 0 },
    { templateCode: 'T-2001', templateName: '检修记录模板', category: '检修', rowCount: 1, batchCount: 1, issueCount: 0 },
  ];
  const fields = ['设备编码', '设备名称'];
  const rulePack = {
    templateCode: 'T-1001', templateName: '设备台账模板', category: '设备', dictTotal: 0,
    fields: [
      { id: 1, name: '设备编码', nameNorm: '设备编码', dataType: 'text', required: true, maxLength: 30, dictValues: 0 },
      { id: 2, name: '设备名称', nameNorm: '设备名称', dataType: 'text', required: false, maxLength: 100, dictValues: 0 },
    ],
    relations: [], conditions: [], specials: [], globals: { trim_text: true },
  };
  const rows = [
    { id: 201, batchId: 2, batchNo: batches[1].batchNo, rowNo: 1, checkStatus: 'passed', issueCount: 0, data: { 设备编码: 'P-201', 设备名称: '原油泵一' } },
    { id: 202, batchId: 2, batchNo: batches[1].batchNo, rowNo: 2, checkStatus: 'passed', issueCount: 0, data: { 设备编码: 'P-202', 设备名称: '原油泵二' } },
    { id: 101, batchId: 1, batchNo: batches[2].batchNo, rowNo: 1, checkStatus: 'passed', issueCount: 0, data: { 设备编码: 'P-101', 设备名称: '原油泵' } },
  ];
  const pageOf = (content, total, url) => {
    const params = new URL(url).searchParams;
    const current = Math.max(1, Number(params.get('page') || 1));
    const size = Math.max(1, Number(params.get('size') || 20));
    return { fields, content: content.slice((current - 1) * size, current * size), total, totalPages: Math.max(1, Math.ceil(total / size)) };
  };

  page.onRequest(async ({ url, method, body, fulfill }) => {
    if (!url.includes('/api/')) return false;
    const p = new URL(url).pathname;
    if (['POST', 'PUT', 'PATCH', 'DELETE'].includes(method)) {
      writes.push({ path: p, method, body });
      await fulfill(p === '/api/agent/session' ? { sessionId: 'menu-smoke' } : {});
      return true;
    }

    let response = [];
    if (p === '/api/ledger/templates') response = templates;
    else if (p === '/api/ledger/template-data') response = overviews;
    else if (p === '/api/ledger/batches') response = batches;
    else if (p === '/api/ledger/rule-pack') response = { ...rulePack, templateCode: new URL(url).searchParams.get('templateCode') };
    else if (p === '/api/ledger/ref-domains') response = { statuses: [], specialties: [] };
    else if (p === '/api/ledger/dicts') response = { values: [], items: [] };
    else if (p === '/api/ledger/templates/T-1001/rows') response = pageOf(rows, rows.length, url);
    else if (p === '/api/ledger/templates/T-2001/rows') response = pageOf([], 0, url);
    else if (p === '/api/ledger/templates/T-1001/issues-all') response = { content: [], total: 0, totalPages: 1 };
    else if (/^\/api\/ledger\/batches\/\d+\/rows$/.test(p)) {
      const batchId = Number(p.split('/')[4]);
      const content = rows.filter(row => row.batchId === batchId);
      response = pageOf(content, content.length, url);
    } else if (/^\/api\/ledger\/batches\/\d+\/issues$/.test(p)) {
      response = { content: [], total: 0, totalPages: 1 };
    } else if (/^\/api\/ledger\/batches\/\d+$/.test(p)) {
      response = batches.find(batch => batch.id === Number(p.split('/')[4])) || null;
    } else if (p === '/api/ledger/dashboard') {
      response = { equipmentCount: 3, batchCount: 3, totalRows: 4, problemCount: 0, recentBatches: batches };
    } else if (p === '/api/ledger/drafts') response = [];
    else if (p === '/api/ledger/attachments') response = [];
    else if (p === '/api/ledger/attachments/stats') response = {};
    else if (p === '/api/ledger/packages') response = [];
    else if (p === '/api/ledger/recognitions') response = [];
    else if (p === '/api/ledger/logs') response = [];
    else if (p === '/api/ledger/reset/preview') response = { items: [], totalRows: 0, keep: {} };
    else if (p === '/api/equipments') {
      response = { content: [{ id: 101, equipmentCode: 'P-101', equipmentName: '原油泵' }], totalElements: 1, number: 0, size: 20 };
    } else if (p === '/api/equipments/options') response = { specialties: ['动设备'], statuses: ['运行'], grades: ['A'] };
    else if (p === '/api/equipments/stats') response = { total: 1, specialCount: 0, highRiskPumpCount: 1 };
    else if (p === '/api/knowledge/documents' || p === '/api/knowledge/cases') response = [];
    await fulfill(response);
    return true;
  });

  const evaluate = page.evaluate;
  const wait = page.wait;
  const send = page.send;
  const screenshot = page.screenshot;
  const menuKeys = () => evaluate(
    `[...document.querySelectorAll('.app-sider .ant-menu-item')].map(i => ${JSON.stringify(MENU_KEYS)}.find(k => i.dataset.menuId.endsWith('-' + k)))`);
  const topLevelLabels = () => evaluate(
    `[...document.querySelector('.app-sider .ant-menu-root').children]
      .filter(el => el.classList.contains('ant-menu-item') || el.classList.contains('ant-menu-submenu'))
      .map(el => el.querySelector(':scope > .ant-menu-submenu-title, :scope > .ant-menu-title-content')?.textContent.trim() || el.textContent.trim())`);
  const isModuleOpen = label => evaluate(`(() => {
    const title = [...document.querySelectorAll('.app-sider .ant-menu-submenu-title')]
      .find(el => el.textContent.trim() === ${JSON.stringify(label)});
    return title?.parentElement.classList.contains('ant-menu-submenu-open') || false;
  })()`);
  const setModuleOpen = async (label, expected) => {
    if (await isModuleOpen(label) !== expected) {
      await evaluate(`[...document.querySelectorAll('.app-sider .ant-menu-submenu-title')]
        .find(el => el.textContent.trim() === ${JSON.stringify(label)}).click()`);
    }
    await until(`(() => {
      const title = [...document.querySelectorAll('.app-sider .ant-menu-submenu-title')]
        .find(el => el.textContent.trim() === ${JSON.stringify(label)});
      return !!title && title.parentElement.classList.contains('ant-menu-submenu-open') === ${expected};
    })()`, `${label}应${expected ? '展开' : '折叠'}`);
  };
  const until = async (expression, label) => {
    for (let i = 0; i < 60; i += 1) {
      if (await evaluate(expression)) return;
      await wait(200);
    }
    throw new Error(`${label}；${await evaluate('document.body.innerText.slice(-4000)')}`);
  };

  await page.send('Page.navigate', { url: pageUrl });
  for (let i = 0; i < 40; i++) {
    if (await evaluate(`document.querySelectorAll('.app-sider .ant-menu-item').length`) >= 16) break;
    await wait(250);
  }
  await wait(800);

  // 1. 七个一级模块符合平台结构，16 个页面作为子页面完整保留。
  assert.deepEqual(await topLevelLabels(), MODULE_LABELS, '侧栏应显示七个平台一级模块');
  assert.equal(await evaluate(`document.querySelector('.logo-title').textContent`), '设备智能中枢');
  assert.equal(await evaluate(`document.querySelector('.logo-sub').textContent`), '设备完整性');
  const keys = await menuKeys();
  assert.deepEqual(keys, MENU_KEYS, '两个子模块默认展开，16 个页面入口应全部可达');
  assert.ok(!keys.includes('upload'), '侧栏不应再有"资料上传"');
  assert.equal(keys.slice(0, 4).join(','), 'pool,extract,master,verify');
  assert.ok(keys.indexOf('pool') < keys.indexOf('extract'), '数据池应在识别与抽取上方');
  assert.equal(await evaluate(`document.body.innerText.includes('资料上传')`), false, '初始页面不应出现"资料上传"');

  // 2. 折叠两个子模块，再按需展开并逐页打开全部 16 个真实页面。
  await setModuleOpen('智能台账', false);
  await setModuleOpen('智能体工作台', false);
  const opened = [];
  for (const key of MENU_KEYS) {
    const parent = LEDGER_KEYS.has(key) ? '智能台账' : ['flow', 'cockpit', 'work-orders'].includes(key) ? '智能体工作台' : null;
    if (parent) await setModuleOpen(parent, true);
    await evaluate(`document.querySelector('.app-sider [data-menu-id$="-${key}"]').click()`);
    await until(`document.querySelector('.page-title')?.textContent === ${JSON.stringify(PAGE_TITLES[key])}`, `${key} 页标题未加载`);
    await until(PAGE_MARKERS[key], `${key} 页面内容未加载`);
    assert.equal(await evaluate(`document.querySelector('.app-content').innerText.includes('页面渲染出错')`), false, `${key} 页面进入错误边界`);
    opened.push(key);
  }
  assert.deepEqual(opened, MENU_KEYS, '折叠展开后仍必须进入全部 16 个页面');

  // 清除逐页浏览产生的批次上下文，再独立验证上传弹窗和数据池交互。
  await page.send('Page.navigate', { url: pageUrl });
  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length === 16`, '重新加载后菜单未就绪');
  await wait(500);

  // 3. 新设备全景入口稳定，不触发任何写请求。
  await evaluate(`document.querySelector('.app-sider [data-menu-id$="-equipment-overview"]').click()`);
  await wait(400);
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '设备全景');
  assert.equal(await evaluate(`!!document.querySelector('.equipment-overview-id input')`), true, '设备全景应有设备 ID 查询入口');

  // 3. 数据池右上角有「资料上传」按钮。
  await evaluate(`document.querySelector('.app-sider [data-menu-id$="-pool"]').click()`);
  await wait(600);
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池');
  const btnSel = `.ant-card-head .ant-card-extra button`;
  assert.equal(await evaluate(`document.querySelector('${btnSel}').textContent.trim()`), '资料上传', '数据池右上角应有资料上传按钮');
  await screenshot('pool.png');

  // 4. 打开上传弹窗后仍停留在数据池。
  await evaluate(`document.querySelector('${btnSel}').click()`);
  await wait(800);
  assert.equal(await evaluate(
    `!!document.querySelector('.ant-modal-wrap:not([style*="display: none"]) .ant-modal-title')`), true, '应打开弹窗');
  assert.equal(await evaluate(`document.querySelector('.ant-modal-title').textContent.trim()`), '资料上传');
  assert.equal(await evaluate(`!!document.querySelector('.ant-modal .ant-upload-drag')`), true, '弹窗内应有上传拖拽区');
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池', '打开弹窗后仍在数据池');
  await screenshot('pool-upload-modal.png');

  // 5. 关闭弹窗。
  await evaluate(`document.querySelector('.ant-modal-close').click()`);
  await wait(600);
  assert.equal(await evaluate(`getComputedStyle(document.querySelector('.ant-modal-wrap')).display`), 'none', '弹窗应已关闭');
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池', '关闭弹窗后仍在数据池');

  // 6. 保留原数据池模糊搜索、批次切换和合并视图断言。
  const all = batches;
  const byTpl = {};
  all.forEach(b => { (byTpl[b.templateCode] = byTpl[b.templateCode] || []).push(b); });
  const tplCode = Object.keys(byTpl).sort((a, b) => byTpl[b].length - byTpl[a].length)[0];
  const mine = byTpl[tplCode];
  const ov = overviews.find(x => x.templateCode === tplCode);
  assert.equal(await evaluate(`!!document.querySelector('.app-content .ant-select')`), true, '数据池应有模板搜索框');
  assert.equal(await evaluate(`document.querySelectorAll('.pool-chip').length`), 0, '未选模板时不应有批次标签');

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
  const openOptions = () => evaluate(
    `[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].map(o => o.textContent)`);
  await search(tplCode.toLowerCase().slice(0, 4));
  let opts = await openOptions();
  assert.ok(opts.some(t => t.includes(tplCode)), `按编码前缀应搜到 ${tplCode}`);
  await send('Input.insertText', { text: '不存在的模板xyz' });
  await wait(500);
  opts = await openOptions();
  assert.equal(opts.length, 0, '乱码不应搜到模板');
  assert.equal(await evaluate(
    `[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-empty')].map(e => e.textContent).join('')`),
    '没有匹配的模板', '应显示未匹配提示');
  await send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  await wait(300);

  await search(tplCode.toLowerCase().slice(0, 4));
  await evaluate(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].find(o => o.textContent.includes('${tplCode}')).click()`);
  await wait(1200);
  const chipTexts = () => evaluate(`[...document.querySelectorAll('.pool-chip')].map(c => c.textContent)`);
  const chips = await chipTexts();
  assert.equal(chips.length, mine.length + 1, `应有「全部批次」+ ${mine.length} 个批次标签`);
  mine.forEach(b => assert.ok(chips.some(t => t.includes(b.batchNo)), `缺少批次 ${b.batchNo}`));
  const checkedChip = await evaluate(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent || '(没有选中项)'`);
  assert.ok(checkedChip.includes(mine[0].batchNo), `默认应选中最新批次 ${mine[0].batchNo}`);
  const tableTitle = () => evaluate(`[...document.querySelectorAll('.ant-card-head-title')].map(e => e.textContent).find(t => t.includes('（共 ')) || ''`);
  assert.ok((await tableTitle()).includes(mine[0].batchNo));
  assert.ok((await tableTitle()).includes(`共 ${mine[0].totalRows} 行`));
  await screenshot('pool-batches.png');

  const other = mine[1];
  await evaluate(`[...document.querySelectorAll('.pool-chip')].find(c => c.textContent.includes('${other.batchNo}')).click()`);
  await wait(1200);
  assert.ok((await tableTitle()).includes(other.batchNo));
  assert.ok((await tableTitle()).includes(`共 ${other.totalRows} 行`));
  assert.equal(await evaluate(`[...document.querySelectorAll('.ant-tag')].some(t => t.textContent.trim() === '当前批次 #' + ${other.id})`), true, '页头应显示当前批次');
  assert.equal(await evaluate(`[...document.querySelectorAll('.app-content .ant-table-thead th')].some(th => th.textContent.trim() === '批次')`), false, '单批次视图不应有批次列');
  assert.equal(await evaluate(`document.querySelectorAll('.app-content .ant-table-tbody tr.ant-table-row').length`), Math.min(other.totalRows, 20));
  const exportHref = await evaluate(`(() => {
    const a = [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra a')].find(x => x.textContent.includes('导出标准化 Excel'));
    return a?.getAttribute('href') || '';
  })()`);
  assert.ok(exportHref.endsWith(`/api/ledger/batches/${other.id}/standardized.xlsx`));

  await evaluate(`document.querySelector('.pool-chip').click()`);
  await wait(1500);
  assert.ok((await tableTitle()).includes('全部批次'));
  assert.ok((await tableTitle()).includes(`共 ${ov.rowCount} 行`));
  assert.equal(await evaluate(`[...document.querySelectorAll('.app-content .ant-table-thead th')].some(th => th.textContent.trim() === '批次')`), true, '合并视图应有批次列');
  assert.equal(await evaluate(`(() => {
    const b = [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra button')].find(x => x.textContent.includes('导出标准化 Excel'));
    return !!b?.disabled;
  })()`), true, '全部批次视图应禁用导出');
  await screenshot('pool-all-batches.png');

  // 7. 驾驶舱链接仍跳到数据池。
  await evaluate(`document.querySelector('.app-sider [data-menu-id$="-cockpit"]').click()`);
  await wait(600);
  await evaluate(`[...document.querySelectorAll('.ant-card-extra a')].find(a => a.textContent.includes('去数据池上传')).click()`);
  await wait(600);
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池');

  assert.deepEqual(writes, [], '菜单回归不应产生任何写请求');
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  console.log(`Frontend smoke passed: seven platform modules collapse/expand correctly; ${opened.length} pages opened individually; brand updated to 设备智能中枢.`);
  console.log(`Pool passed: fuzzy search -> ${tplCode}, default newest, batch switching and all-batches merge (${ov.rowCount} rows).`);
  console.log('Screenshots:', shotDir);
}, { url: 'about:blank', port: 9224 });
