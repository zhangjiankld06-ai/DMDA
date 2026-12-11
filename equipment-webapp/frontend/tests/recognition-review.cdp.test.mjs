// 低置信人工核对：真实 Chrome + CDP，静态托管生产构建并拦截全部 API，不访问真实服务。
import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const frontendDir = fileURLToPath(new URL('..', import.meta.url));
const chrome = process.env.CHROME_BIN || 'C:/Program Files/Google/Chrome/Application/chrome.exe';

class Cdp {
  constructor(url) {
    this.ws = new WebSocket(url);
    this.nextId = 0;
    this.pending = new Map();
    this.listeners = new Map();
  }

  async open() {
    await new Promise((resolve, reject) => {
      this.ws.addEventListener('open', resolve, { once: true });
      this.ws.addEventListener('error', reject, { once: true });
    });
    this.ws.addEventListener('message', (event) => {
      const message = JSON.parse(event.data);
      if (message.id) {
        const pending = this.pending.get(message.id);
        if (!pending) return;
        this.pending.delete(message.id);
        if (message.error) pending.reject(new Error(JSON.stringify(message.error)));
        else pending.resolve(message.result);
        return;
      }
      for (const listener of this.listeners.get(message.method) || []) listener(message.params);
    });
  }

  send(method, params = {}) {
    const id = ++this.nextId;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  on(method, listener) {
    const listeners = this.listeners.get(method) || [];
    listeners.push(listener);
    this.listeners.set(method, listeners);
  }

  close() {
    this.ws.close();
  }
}

function serveDist() {
  const dist = path.join(frontendDir, 'dist');
  const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml' };
  const server = http.createServer(async (req, res) => {
    try {
      const pathname = decodeURIComponent(new URL(req.url, 'http://localhost').pathname);
      let file = path.resolve(dist, '.' + pathname);
      if (!file.startsWith(path.resolve(dist))) throw new Error('bad path');
      if (!existsSync(file) || (await fs.stat(file)).isDirectory()) file = path.join(dist, 'index.html');
      res.writeHead(200, { 'Content-Type': types[path.extname(file)] || 'application/octet-stream' });
      res.end(await fs.readFile(file));
    } catch {
      res.writeHead(404).end();
    }
  });
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve(server)));
}

async function waitFor(check, description, timeout = 10000) {
  const started = Date.now();
  while (Date.now() - started < timeout) {
    const value = await check();
    if (value) return value;
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  throw new Error('等待超时：' + description);
}

async function evaluate(cdp, expression) {
  const result = await cdp.send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (result.exceptionDetails) throw new Error(JSON.stringify(result.exceptionDetails));
  return result.result.value;
}

async function clickText(cdp, selector, text) {
  const clicked = await evaluate(cdp, `(() => {
    const el = [...document.querySelectorAll(${JSON.stringify(selector)})]
      .filter((node) => node.offsetParent !== null && node.textContent.replace(/\\s/g, '') === ${JSON.stringify(text)}).at(-1);
    if (!el) return false;
    el.click();
    return true;
  })()`);
  assert.equal(clicked, true, `找不到可点击元素：${text}`);
}

async function setInput(cdp, ariaLabel, value) {
  const changed = await evaluate(cdp, `(() => {
    const input = [...document.querySelectorAll('input')].find((el) => el.getAttribute('aria-label') === ${JSON.stringify(ariaLabel)} && el.offsetParent !== null);
    if (!input) return false;
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(input, ${JSON.stringify(value)});
    input.dispatchEvent(new Event('input', { bubbles: true }));
    return true;
  })()`);
  assert.equal(changed, true, `找不到输入框：${ariaLabel}`);
}

const history = [
  { id: 101, fileName: 'single.png', matched: true, templateCode: 'SBZSJ-02', confidence: 0.96, status: 'pending', createdAt: '2026-12-11 10:01:00' },
  { id: 102, fileName: 'rows.png', matched: true, templateCode: 'SBZSJ-02', confidence: 0.91, status: 'pending', createdAt: '2026-12-11 10:02:00' },
  { id: 103, fileName: 'confirmed.png', matched: true, templateCode: 'SBZSJ-02', confidence: 0.96, status: 'confirmed', createdAt: '2026-12-11 10:03:00' },
  { id: 104, fileName: 'failed.pdf', matched: false, templateCode: null, confidence: null, status: 'failed', createdAt: '2026-12-11 10:04:00' },
  { id: 105, fileName: 'high.png', matched: true, templateCode: 'SBZSJ-02', confidence: 0.99, status: 'pending', createdAt: '2026-12-11 10:05:00' },
];

const details = {
  101: {
    ...history[0], engine: 'vision', fields: { 设备名称: '泵', 设备编码: 'P-1', 安装位置: '泵房' }, rows: [],
    fieldConfidence: { 设备名称: 0.95, 设备编码: 0.4 }, rowConfidences: [], lowConfidenceThreshold: 0.8,
    lowConfidenceFields: [{ field: '设备编码' }], unevaluatedFields: [{ field: '安装位置' }], missingRequired: [], review: null,
  },
  102: {
    ...history[1], engine: 'vision', fields: { 设备名称: '原油泵', 设备编码: 'P-101' },
    rows: [{ 设备名称: '原油泵', 设备编码: 'P-101' }, { 设备名称: '备用泵', 设备编码: 'P-102' }],
    fieldConfidence: {}, rowConfidences: [{ 设备名称: 0.9 }, { 设备名称: 0.3, 设备编码: 0.92 }], lowConfidenceThreshold: 0.8,
    lowConfidenceFields: [{ rowIndex: 1, field: '设备名称' }],
    unevaluatedFields: [{ rowIndex: 0, field: '设备编码' }], missingRequired: [], review: null,
  },
  103: {
    ...history[2], engine: 'vision', fields: { 设备名称: '泵', 设备编码: 'P-1' }, rows: [],
    fieldConfidence: { 设备名称: 0.95, 设备编码: 0.4 }, rowConfidences: [], lowConfidenceThreshold: 0.8,
    lowConfidenceFields: [{ field: '设备编码' }], unevaluatedFields: [], missingRequired: [],
    review: {
      originalFields: { 设备名称: '泵', 设备编码: 'P-1' }, finalFields: { 设备名称: '原油泵', 设备编码: 'P-101' },
      originalRows: [], finalRows: [],
      changes: [
        { path: 'fields.设备名称', before: '泵', after: '原油泵' },
        { path: 'fields.设备编码', before: 'P-1', after: 'P-101' },
      ],
      lowConfidenceFields: [{ field: '设备编码' }], unevaluatedFields: [], lowConfidenceAcknowledged: true,
      reviewedBy: 'expert-01', reviewedAt: '2026-12-11T10:06:00',
    },
  },
  104: {
    ...history[3], engine: 'vision', reason: '模型响应格式非法，识别失败', fields: {}, rows: [], fieldConfidence: {}, rowConfidences: [],
    lowConfidenceThreshold: 0.8, lowConfidenceFields: [], unevaluatedFields: [], missingRequired: [], review: null,
  },
  105: {
    ...history[4], engine: 'vision', fields: { 设备名称: '原油泵', 设备编码: 'P-105' }, rows: [],
    fieldConfidence: { 设备名称: 0.99, 设备编码: 0.98 }, rowConfidences: [], lowConfidenceThreshold: 0.8,
    lowConfidenceFields: [], unevaluatedFields: [], missingRequired: [], review: null,
  },
  901: {
    id: 901, fileName: 'pending.png', engine: 'vision', matched: true, templateCode: 'SBZSJ-02', confidence: 0.9,
    status: 'pending', fields: { 设备名称: '泵', 设备编码: 'P-901' }, rows: [], fieldConfidence: { 设备名称: 0.4 },
    rowConfidences: [], lowConfidenceThreshold: 0.8, lowConfidenceFields: [{ field: '设备名称' }],
    unevaluatedFields: [{ field: '设备编码' }], missingRequired: [], review: null,
  },
};

test('识别字段人工核对、确认 envelope、历史快照与上传待核对全链路', { timeout: 90000 }, async () => {
  assert.ok(existsSync(path.join(frontendDir, 'dist/index.html')), '请先执行生产构建');
  assert.ok(existsSync(chrome), '未找到 Chrome，可通过 CHROME_BIN 指定');
  const temp = await fs.mkdtemp(path.join(os.tmpdir(), 'recognition-review-cdp-'));
  const server = await serveDist();
  const origin = `http://127.0.0.1:${server.address().port}`;
  const browser = spawn(chrome, [
    '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
    '--disable-extensions', '--disable-background-networking', '--disable-breakpad', '--disable-crash-reporter', '--remote-debugging-port=0',
    `--user-data-dir=${path.join(temp, 'profile')}`, 'about:blank',
  ], { stdio: 'ignore' });
  let cdp;
  const requests = [];
  const confirmations = [];

  const json = async (requestId, data, status = 200) => cdp.send('Fetch.fulfillRequest', {
    requestId,
    responseCode: status,
    responseHeaders: [{ name: 'Content-Type', value: 'application/json; charset=utf-8' }],
    body: Buffer.from(JSON.stringify(data)).toString('base64'),
  });
  const bodyText = () => evaluate(cdp, 'document.body.innerText');
  const openRecognition = async (id, fileName) => {
    await evaluate(cdp, `(() => {
      const row = [...document.querySelectorAll('.ant-table-row')].find((el) => el.cells[0]?.textContent.trim() === '${id}');
      row?.querySelector('a')?.click();
    })()`);
    await waitFor(async () => (await bodyText()).includes(`识别结果：${fileName}`), `打开识别 ${id}`);
  };
  const confirmCurrent = async (id) => {
    await clickText(cdp, 'button', '确认并生成批次');
    await clickText(cdp, '.ant-popconfirm button', '确认');
    await waitFor(() => confirmations.some((item) => item.id === id), `识别 ${id} 确认请求`);
  };

  try {
    const portFile = path.join(temp, 'profile', 'DevToolsActivePort');
    await waitFor(() => existsSync(portFile), 'Chrome DevTools 端口');
    const [port] = (await fs.readFile(portFile, 'utf8')).split('\n');
    const target = await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, { method: 'PUT' }).then((r) => r.json());
    cdp = new Cdp(target.webSocketDebuggerUrl);
    await cdp.open();
    await Promise.all([cdp.send('Page.enable'), cdp.send('Runtime.enable'), cdp.send('DOM.enable')]);
    cdp.on('Fetch.requestPaused', async ({ requestId, request }) => {
      const url = new URL(request.url);
      const item = { method: request.method, path: url.pathname, body: request.postData || null };
      requests.push(item);
      const detailMatch = request.method === 'GET' && url.pathname.match(/^\/api\/ledger\/recognitions\/(\d+)$/);
      const confirmMatch = request.method === 'POST' && url.pathname.match(/^\/api\/ledger\/recognitions\/(\d+)\/confirm$/);
      if (confirmMatch) {
        const id = Number(confirmMatch[1]);
        confirmations.push({ id, body: JSON.parse(request.postData || 'null') });
        await json(requestId, { batchId: 800 + id, batchNo: `REC-MOCK-${id}`, totalRows: id === 102 ? 2 : 1 });
      } else if (detailMatch) {
        await json(requestId, details[Number(detailMatch[1])]);
      } else if (request.method === 'GET' && url.pathname === '/api/ledger/recognitions') {
        await json(requestId, history);
      } else if (request.method === 'POST' && url.pathname === '/api/ledger/attachments/upload') {
        await json(requestId, { id: 901, fileName: 'pending.png', kind: 'image', ext: 'png', duplicated: false, note: '图片已归档' });
      } else if (request.method === 'POST' && url.pathname === '/api/ledger/recognitions/901') {
        await json(requestId, details[901]);
      } else if (request.method === 'GET' && url.pathname === '/api/ledger/attachments') {
        await json(requestId, []);
      } else if (request.method === 'GET' && url.pathname === '/api/ledger/batches') {
        await json(requestId, []);
      } else if (request.method === 'GET') {
        await json(requestId, []);
      } else {
        await json(requestId, {});
      }
    });
    await cdp.send('Fetch.enable', { patterns: [{ urlPattern: `${origin}/api/*`, requestStage: 'Request' }] });
    await cdp.send('Page.navigate', { url: origin });
    await waitFor(async () => (await bodyText()).includes('设备智能中枢'), '应用渲染');
    await clickText(cdp, '.ant-menu-item, .ant-menu-title-content', '识别与抽取');
    await waitFor(() => evaluate(cdp, `document.querySelector('.ant-tabs-tab-active')?.textContent.includes('台账解析')`), '直接访问默认台账解析');
    await clickText(cdp, '.ant-tabs-tab', '智能识别（图片/PDF/Word）');
    await waitFor(async () => (await bodyText()).includes('识别历史（5）'), '识别历史');

    // 单行：逐字段百分比、低置信/未评估高亮与汇总，未 ack 时按钮和请求都被阻断。
    await openRecognition(101, 'single.png');
    await waitFor(async () => (await bodyText()).includes('低置信 1 个'), '单行低置信汇总');
    let text = await bodyText();
    assert.match(text, /未评估 1 个/);
    assert.match(text, /95%/);
    assert.match(text, /40%/);
    assert.match(text, /已核对全部低置信及未评估字段/);
    const confidenceStates = await evaluate(cdp, `(() => Object.fromEntries(['设备编码', '安装位置'].map((name) => {
      const input = [...document.querySelectorAll('input')].find((el) => el.getAttribute('aria-label') === '识别字段 ' + name);
      const box = input?.closest('[data-confidence-state]');
      return [name, { state: box?.dataset.confidenceState, background: box ? getComputedStyle(box).backgroundColor : '', text: box?.innerText || '' }];
    })))()`);
    assert.equal(confidenceStates.设备编码.state, 'low');
    assert.equal(confidenceStates.设备编码.background, 'rgb(255, 247, 230)');
    assert.match(confidenceStates.设备编码.text, /低置信/);
    assert.equal(confidenceStates.安装位置.state, 'unknown');
    assert.match(confidenceStates.安装位置.text, /未评估/);
    assert.match(confidenceStates.安装位置.text, /需核对/);
    assert.equal(await evaluate(cdp, `[...document.querySelectorAll('button')].find((b) => b.textContent.trim() === '确认并生成批次').disabled`), true);
    await evaluate(cdp, `[...document.querySelectorAll('button')].find((b) => b.textContent.trim() === '确认并生成批次').click()`);
    assert.equal(confirmations.length, 0, '未 ack 不得发送确认请求');
    await setInput(cdp, '识别字段 设备名称', '原油泵');
    await setInput(cdp, '识别字段 设备编码', 'P-101');
    await evaluate(cdp, `[...document.querySelectorAll('.ant-checkbox-wrapper')].find((el) => el.textContent.includes('已核对全部低置信及未评估字段')).querySelector('input').click()`);
    await confirmCurrent(101);
    assert.deepEqual(confirmations[0], {
      id: 101,
      body: {
        fields: { 设备名称: '原油泵', 设备编码: 'P-101', 安装位置: '泵房' },
        lowConfidenceAcknowledged: true,
      },
    });

    // 多行：rowConfidences 逐格定位，确认体必须携带用户编辑后的完整 rows。
    await openRecognition(102, 'rows.png');
    await waitFor(async () => (await bodyText()).includes('低置信 1 个'), '多行低置信汇总');
    text = await bodyText();
    assert.match(text, /未评估 1 个/);
    const multiStates = await evaluate(cdp, `(() => Object.fromEntries([['第1行 设备编码'], ['第2行 设备名称'], ['第2行 设备编码']].map(([label]) => {
      const input = [...document.querySelectorAll('input')].find((el) => el.getAttribute('aria-label') === label);
      const box = input?.closest('[data-confidence-state]');
      return [label, { state: box?.dataset.confidenceState, background: box ? getComputedStyle(box).backgroundColor : '', text: box?.innerText || '' }];
    })))()`);
    assert.equal(multiStates['第1行 设备编码'].state, 'unknown');
    assert.equal(multiStates['第2行 设备名称'].state, 'low');
    assert.equal(multiStates['第2行 设备名称'].background, 'rgb(255, 247, 230)');
    assert.match(multiStates['第2行 设备名称'].text, /30%/);
    assert.equal(multiStates['第2行 设备编码'].state, 'high');
    await setInput(cdp, '第1行 设备编码', 'P-101A');
    await setInput(cdp, '第2行 设备名称', '备用泵改');
    await setInput(cdp, '第2行 设备编码', 'P-102B');
    await evaluate(cdp, `[...document.querySelectorAll('.ant-checkbox-wrapper')].find((el) => el.textContent.includes('已核对全部低置信及未评估字段')).querySelector('input').click()`);
    await confirmCurrent(102);
    assert.deepEqual(confirmations[1], {
      id: 102,
      body: {
        rows: [
          { 设备名称: '原油泵', 设备编码: 'P-101A' },
          { 设备名称: '备用泵改', 设备编码: 'P-102B' },
        ],
        lowConfidenceAcknowledged: true,
      },
    });

    // 全部高置信时不显示 ack，但仍必须使用新 envelope。
    await openRecognition(105, 'high.png');
    assert.equal(await evaluate(cdp, `document.body.innerText.includes('已核对全部低置信及未评估字段')`), false);
    await confirmCurrent(105);
    assert.deepEqual(confirmations[2], {
      id: 105,
      body: { fields: { 设备名称: '原油泵', 设备编码: 'P-105' }, lowConfidenceAcknowledged: false },
    });

    // confirmed 重开保留原置信度并展示 review；failed 明确显示失败。
    await openRecognition(103, 'confirmed.png');
    text = await bodyText();
    assert.match(text, /人工核对快照/);
    assert.match(text, /fields\.设备名称/);
    assert.match(text, /expert-01/);
    assert.match(text, /2026-12-11T10:06:00/);
    assert.match(text, /原油泵/);
    assert.match(text, /40%/);
    assert.equal(await evaluate(cdp, `[...document.querySelectorAll('.ant-card')].some((card) => card.innerText.includes('识别结果：confirmed.png') && card.innerText.includes('确认并生成批次'))`), false);
    await openRecognition(104, 'failed.pdf');
    text = await bodyText();
    assert.match(text, /识别失败/);
    assert.match(text, /模型响应格式非法/);
    assert.equal(await evaluate(cdp, `[...document.querySelectorAll('.ant-table-row')].find((el) => el.cells[0]?.textContent.trim() === '104')?.innerText.includes('失败')`), true);

    // 上传识别成功只进入待人工核对，不自动 confirm/validate，也不伪造批次。
    await clickText(cdp, '.ant-menu-item, .ant-menu-title-content', '数据池');
    await waitFor(() => evaluate(cdp, `[...document.querySelectorAll('button')].some((b) => b.textContent.includes('资料上传'))`), '资料上传按钮');
    await clickText(cdp, 'button', '资料上传');
    const uploadStart = requests.length;
    const image = path.join(temp, 'pending.png');
    await fs.writeFile(image, Buffer.from([0x89, 0x50, 0x4e, 0x47]));
    const { root } = await cdp.send('DOM.getDocument', { depth: -1 });
    const { nodeId } = await cdp.send('DOM.querySelector', { nodeId: root.nodeId, selector: '.ant-modal input[type=file]' });
    assert.ok(nodeId, '上传弹窗中应存在文件输入框');
    await cdp.send('DOM.setFileInputFiles', { nodeId, files: [image] });
    await waitFor(async () => (await bodyText()).includes('待人工核对'), '上传待人工核对结果');
    text = await bodyText();
    assert.match(text, /低置信 1 个/);
    assert.match(text, /未评估 1 个/);
    assert.match(text, /到识别与抽取人工核对后生成批次/);
    const uploadRequests = requests.slice(uploadStart);
    assert.equal(uploadRequests.filter((r) => r.path.endsWith('/confirm')).length, 0, '上传后不得自动确认识别');
    assert.equal(uploadRequests.filter((r) => r.path.endsWith('/validate')).length, 0, '上传后不得自动校验虚构批次');
    assert.equal(uploadRequests.some((r) => r.method === 'POST' && r.path === '/api/ledger/recognitions/901'), true, 'Word/图片/PDF 仍须走识别路由');
    assert.equal(text.includes('REC-MOCK-901'), false, '不得展示虚构批次号');
    assert.equal(text.includes('当前批次 #1701'), false, '不得通过 onUploaded 选择虚构批次');
    await clickText(cdp, 'button', '去核对');
    await waitFor(() => evaluate(cdp, `document.querySelector('.page-title')?.textContent === '识别与抽取'`), '去核对跳转');
    await waitFor(() => evaluate(cdp, `document.querySelector('.ant-tabs-tab-active')?.textContent.includes('智能识别（图片/PDF/Word）')
      && [...document.querySelectorAll('.ant-card-head-title')].some((el) => el.textContent.includes('识别结果：pending.png'))
      && [...document.querySelectorAll('input')].some((el) => el.getAttribute('aria-label') === '识别字段 设备名称' && el.value === '泵')`),
    '去核对必须激活智能识别并打开上传记录详情');
    assert.equal(await evaluate(cdp, `document.querySelector('.ant-tabs-tab-active')?.textContent.trim()`), '智能识别（图片/PDF/Word）');
    assert.equal(await evaluate(cdp, `[...document.querySelectorAll('.ant-card-head-title')].some((el) => el.textContent.trim() === '识别结果：pending.png')`), true);
    assert.equal(requests.filter((r) => r.method === 'GET' && r.path === '/api/ledger/recognitions/901').length, 1, '聚焦记录只应自动打开一次');
    assert.deepEqual(confirmations.map((item) => item.id), [101, 102, 105], '只允许三次人工确认写请求');
  } finally {
    if (cdp) cdp.close();
    browser.kill();
    if (browser.exitCode === null) await new Promise((resolve) => browser.once('exit', resolve));
    await new Promise((resolve) => server.close(resolve));
    await fs.rm(temp, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  }
});
