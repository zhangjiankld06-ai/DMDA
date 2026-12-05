// 正式前端冒烟测试（Edge headless + CDP）：针对运行中的 Vite 开发服务器
// 只验证界面结构，不上传任何文件，不往数据库写数据。
// 用法：node frontend/tests/menu-smoke.mjs  （需 5173 开发服务器 + 8080 后端在运行）
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = path.dirname(fileURLToPath(import.meta.url));
const shotDir = path.join(dir, 'screenshots');
const edge = String.raw`C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe`;
const port = 9224;
const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5173/';
const browser = spawn(edge, [
  '--headless=new', '--disable-gpu', '--hide-scrollbars', '--remote-allow-origins=*',
  `--remote-debugging-port=${port}`, `--user-data-dir=${path.join(dir, '.edge-profile')}`,
  '--window-size=1440,1000', 'about:blank',
], { stdio: 'ignore' });
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
let ws;
try {
  let version;
  for (let i = 0; i < 40; i++) {
    try { version = await (await fetch(`http://127.0.0.1:${port}/json/version`)).json(); break; }
    catch { await wait(150); }
  }
  assert.ok(version, 'Edge调试端口应启动');
  const target = await (await fetch(`http://127.0.0.1:${port}/json/new?${encodeURIComponent(pageUrl)}`, { method: 'PUT' })).json();
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject; });
  let seq = 0;
  const pending = new Map();
  const errors = [];
  ws.onmessage = event => {
    const msg = JSON.parse(event.data);
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id); pending.delete(msg.id);
      if (msg.error) reject(new Error(msg.error.message)); else resolve(msg.result);
    }
    if (msg.method === 'Runtime.exceptionThrown') errors.push(msg.params.exceptionDetails.text);
  };
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++seq; pending.set(id, { resolve, reject }); ws.send(JSON.stringify({ id, method, params }));
  });
  const evaluate = async expression => {
    const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description || result.exceptionDetails.text);
    return result.result.value;
  };
  const screenshot = async name => {
    mkdirSync(shotDir, { recursive: true });
    const shot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
    writeFileSync(path.join(shotDir, name), Buffer.from(shot.data, 'base64'));
  };
  // antd 菜单 id 形如 "uuid-64838-1-pool"，前缀每次启动随机，只取最后一段作为页面 key
  const menuKeys = () => evaluate(
    `[...document.querySelectorAll('.app-sider .ant-menu-item')].map(i => i.dataset.menuId.split('-').pop())`);

  await send('Runtime.enable'); await send('Page.enable');
  for (let i = 0; i < 40; i++) {
    if (await evaluate(`document.querySelectorAll('.app-sider .ant-menu-item').length`) >= 11) break;
    await wait(250);
  }
  await wait(800);

  // 1. 侧栏：11 项、没有"资料上传"、数据池在识别与抽取上方
  const keys = await menuKeys();
  assert.equal(keys.length, 11, '侧栏应为 11 个菜单');
  assert.ok(!keys.includes('upload'), '侧栏不应再有"资料上传"');
  assert.equal(keys.slice(0, 4).join(','), 'flow,cockpit,pool,extract');
  assert.ok(keys.indexOf('pool') < keys.indexOf('extract'), '数据池应在识别与抽取上方');
  assert.equal(await evaluate(`document.body.innerText.includes('资料上传')`), false, '初始页面不应出现"资料上传"');

  // 2. 数据池右上角有「资料上传」按钮
  await evaluate(`document.querySelector('.app-sider [data-menu-id$="-pool"]').click()`);
  await wait(600);
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池');
  const btnSel = `.ant-card-head .ant-card-extra button`;
  assert.equal(await evaluate(`document.querySelector('${btnSel}').textContent.trim()`), '资料上传', '数据池右上角应有资料上传按钮');
  await screenshot('pool.png');

  // 3. 点击后打开上传弹窗，且页面仍停留在数据池
  await evaluate(`document.querySelector('${btnSel}').click()`);
  await wait(800);
  assert.equal(await evaluate(
    `!!document.querySelector('.ant-modal-wrap:not([style*="display: none"]) .ant-modal-title')`), true, '应打开弹窗');
  assert.equal(await evaluate(
    `document.querySelector('.ant-modal-title').textContent.trim()`), '资料上传');
  assert.equal(await evaluate(
    `!!document.querySelector('.ant-modal .ant-upload-drag')`), true, '弹窗内应有上传拖拽区');
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池', '打开弹窗后仍在数据池');
  await screenshot('pool-upload-modal.png');

  // 4. 关闭弹窗
  await evaluate(`document.querySelector('.ant-modal-close').click()`);
  await wait(600);
  assert.equal(await evaluate(
    `getComputedStyle(document.querySelector('.ant-modal-wrap')).display`), 'none', '弹窗应已关闭');
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池', '关闭弹窗后仍在数据池');

  // ===== 数据池：模板模糊搜索 → 批次标签 → 点批次切换数据 =====
  // 期望值直接问后端（只读接口），不写死批次号，数据库变了测试照样成立
  const api = async p => (await fetch(`http://127.0.0.1:8080/api/ledger/${p}`)).json();
  const all = await api('batches');
  assert.ok(all.length >= 2, '后端应至少有 2 个批次');
  // 找一个批次最多的模板来做验证；并找一个不属于该模板的关键词用于"搜不到"
  const byTpl = {};
  all.forEach(b => { (byTpl[b.templateCode] = byTpl[b.templateCode] || []).push(b); });
  const tplCode = Object.keys(byTpl).sort((a, b) => byTpl[b].length - byTpl[a].length)[0];
  const mine = byTpl[tplCode];                                  // 接口按 id 倒序：mine[0] 是最新批次
  const ov = (await api('template-data')).find(x => x.templateCode === tplCode);

  // 5a. 未选模板：只有搜索框和空状态
  assert.equal(await evaluate(`!!document.querySelector('.app-content .ant-select')`), true, '数据池应有模板搜索框');
  assert.equal(await evaluate(`document.querySelectorAll('.pool-chip').length`), 0, '未选模板时不应有批次标签');

  // 5b. 模糊搜索：输入编码前缀（小写）能搜到，乱码搜不到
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

  // 5c. 选中模板后出批次标签：全部批次 + 该模板每个批次，默认选中最新批次
  await search(tplCode.toLowerCase().slice(0, 4));
  await evaluate(
    `[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].find(o => o.textContent.includes('${tplCode}')).click()`);
  await wait(1200);
  const chipTexts = () => evaluate(`[...document.querySelectorAll('.pool-chip')].map(c => c.textContent)`);
  const chips = await chipTexts();
  assert.equal(chips.length, mine.length + 1, `应有「全部批次」+ ${mine.length} 个批次标签`);
  mine.forEach(b => assert.ok(chips.some(t => t.includes(b.batchNo)), `缺少批次 ${b.batchNo}`));
  const checkedChip = await evaluate(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent || '(没有选中项)'`);
  assert.ok(checkedChip.includes(mine[0].batchNo),
    `默认应选中最新批次 ${mine[0].batchNo}，实际选中：${checkedChip}；全部标签：${chips.join(' / ')}`);
  // 数据表格所在卡片的标题（形如「数据池 · IMP-xxx（共 N 行）」）
  const tableTitle = () => evaluate(
    `[...document.querySelectorAll('.ant-card-head-title')].map(e => e.textContent).find(t => t.includes('（共 ')) || ''`);
  const titleNow = await tableTitle();
  assert.ok(titleNow.includes(mine[0].batchNo), `表格标题应是最新批次号 ${mine[0].batchNo}，实际：${titleNow || '(未找到标题)'}`);
  assert.ok(titleNow.includes(`共 ${mine[0].totalRows} 行`), `表格标题应显示该批次行数，实际：${titleNow}`);
  await screenshot('pool-batches.png');

  // 5d. 点另一个批次 → 表格换成该批次的数据，且不再有"批次"列
  const other = mine[1];
  await evaluate(`[...document.querySelectorAll('.pool-chip')].find(c => c.textContent.includes('${other.batchNo}')).click()`);
  await wait(1200);
  assert.ok((await tableTitle()).includes(other.batchNo), `点批次标签后标题应为 ${other.batchNo}`);
  assert.ok((await tableTitle()).includes(`共 ${other.totalRows} 行`), '标题行数应为所选批次的行数');
  if (other.totalRows > 0) {
    assert.equal(await evaluate(
      `[...document.querySelectorAll('.ant-tag')].some(t => t.textContent.trim() === '当前批次 #' + ${other.id})`), true, '页头应显示当前批次');
  }
  assert.equal(await evaluate(
    `[...document.querySelectorAll('.app-content .ant-table-thead th')].some(th => th.textContent.trim() === '批次')`), false, '单批次视图不应有批次列');
  assert.equal(await evaluate(`document.querySelectorAll('.app-content .ant-table-tbody tr.ant-table-row').length`), Math.min(other.totalRows, 20), '表格行数应为该批次行数');
  const exportHref = await evaluate(`(() => {
    const a = [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra a')]
      .find(x => x.textContent.includes('导出标准化 Excel'));
    return a?.getAttribute('href') || '';
  })()`);
  assert.ok(exportHref.endsWith(`/api/ledger/batches/${other.id}/standardized.xlsx`),
    `单批次应有标准化 Excel 下载地址，实际：${exportHref}`);

  // 5e. 点「全部批次」→ 合并视图：行数为模板总行数，且有"批次"列
  await evaluate(`document.querySelector('.pool-chip').click()`);
  await wait(1500);
  assert.ok((await tableTitle()).includes('全部批次'), '应回到全部批次视图');
  assert.ok((await tableTitle()).includes(`共 ${ov.rowCount} 行`), '全部批次行数应等于模板总行数');
  assert.equal(await evaluate(
    `[...document.querySelectorAll('.app-content .ant-table-thead th')].some(th => th.textContent.trim() === '批次')`), true, '合并视图应有批次列');
  assert.equal(await evaluate(`(() => {
    const b = [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra button')]
      .find(x => x.textContent.includes('导出标准化 Excel'));
    return !!b?.disabled;
  })()`), true, '全部批次视图应禁用导出并提示先选具体批次');
  await screenshot('pool-all-batches.png');

  // 5. 驾驶舱"去数据池上传"跳到数据池
  await evaluate(`document.querySelector('.app-sider [data-menu-id$="-cockpit"]').click()`);
  await wait(600);
  await evaluate(`[...document.querySelectorAll('.ant-card-extra a')].find(a => a.textContent.includes('去数据池上传')).click()`);
  await wait(600);
  assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '数据池');

  assert.deepEqual(errors.filter(e => e), [], '浏览器不应有未捕获异常');
  console.log('Frontend smoke passed: 11 menus (no upload item), pool above extract, upload button at pool top-right opens modal, cockpit link goes to pool.');
  console.log(`Pool passed: fuzzy search -> ${tplCode} with ${mine.length} batch chips, default newest, chip click switches data, "all batches" merges ${ov.rowCount} rows.`);
  console.log('Screenshots:', shotDir);
} finally {
  try { ws?.close(); } catch { /* ignore */ }
  browser.kill();
}
