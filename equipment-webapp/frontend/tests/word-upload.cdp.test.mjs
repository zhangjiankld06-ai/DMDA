// 真实 Chrome CDP 回归：静态托管生产构建，拦截全部 /api，不访问真实后端/数据库/LLM。
// 用法：先 npm run build，再 node --test frontend/tests/word-upload.cdp.test.mjs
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

async function waitFor(check, description, timeout = 8000) {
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
      .filter((node) => node.offsetParent !== null && node.textContent.trim() === ${JSON.stringify(text)}).at(-1);
    if (!el) return false;
    el.click();
    return true;
  })()`);
  assert.equal(clicked, true, `找不到可点击元素：${text}`);
}

async function uploadFile(cdp, file) {
  const { root } = await cdp.send('DOM.getDocument', { depth: -1 });
  const { nodeId } = await cdp.send('DOM.querySelector', { nodeId: root.nodeId, selector: '.ant-modal input[type=file]' });
  assert.ok(nodeId, '上传弹窗中应存在文件输入框');
  await cdp.send('DOM.setFileInputFiles', { nodeId, files: [file] });
}

test('Word 进入识别确认链，TXT 仍归档，识别面板展示 Word', { timeout: 40000 }, async () => {
  assert.ok(existsSync(path.join(frontendDir, 'dist/index.html')), '请先执行生产构建');
  assert.ok(existsSync(chrome), '未找到 Chrome，可通过 CHROME_BIN 指定');
  const temp = await fs.mkdtemp(path.join(os.tmpdir(), 'word-upload-cdp-'));
  const server = await serveDist();
  const address = server.address();
  const origin = `http://127.0.0.1:${address.port}`;
  const browser = spawn(chrome, [
    '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
    '--disable-extensions', '--disable-background-networking', '--disable-breakpad', '--disable-crash-reporter', '--remote-debugging-port=0',
    `--user-data-dir=${path.join(temp, 'profile')}`, 'about:blank',
  ], { stdio: 'ignore' });
  let cdp;
  const requests = [];
  let uploadCount = 0;

  const json = async (requestId, data) => cdp.send('Fetch.fulfillRequest', {
    requestId,
    responseCode: 200,
    responseHeaders: [{ name: 'Content-Type', value: 'application/json; charset=utf-8' }],
    body: Buffer.from(JSON.stringify(data)).toString('base64'),
  });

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
      requests.push({ method: request.method, path: url.pathname });
      if (request.method === 'POST' && url.pathname === '/api/ledger/attachments/upload') {
        uploadCount += 1;
        const word = uploadCount === 1;
        await json(requestId, {
          id: word ? 901 : 902, fileName: word ? 'pump-ledger.docx' : 'notes.txt',
          kind: word ? 'word' : 'other', ext: word ? 'docx' : 'txt', duplicated: false,
          note: word ? 'Word 已归档' : '文件已归档',
        });
      } else if (request.method === 'POST' && url.pathname === '/api/ledger/recognitions/901') {
        await json(requestId, {
          id: 701, fileName: 'pump-ledger.docx', engine: 'text', matched: false,
          confidence: 0.5, fields: { 设备编码: 'P-101' }, rows: [], rawText: '真实 Word 正文',
          proposal: { code: 'TMP-WORD', name: 'Word 台账', fields: [{ name: '设备编码', dataType: 'code' }] },
        });
      } else if (request.method === 'GET' && url.pathname === '/api/ledger/attachments') {
        await json(requestId, [{ id: 901, fileName: 'pump-ledger.docx', kind: 'word', ext: 'docx', createdAt: '2026-12-09 15:00:00' }]);
      } else if (request.method === 'GET') {
        await json(requestId, []);
      } else {
        await json(requestId, {});
      }
    });
    await cdp.send('Fetch.enable', { patterns: [{ urlPattern: `${origin}/api/*`, requestStage: 'Request' }] });
    await cdp.send('Page.navigate', { url: origin });
    await waitFor(() => evaluate(cdp, `document.body.innerText.includes('设备智能中枢')`), '应用渲染');

    await clickText(cdp, '.ant-menu-item, .ant-menu-title-content', '数据池');
    await waitFor(() => evaluate(cdp, `[...document.querySelectorAll('button')].some((b) => b.textContent.includes('资料上传'))`), '资料上传按钮');
    await clickText(cdp, 'button', '资料上传');
    const wordFile = path.join(temp, 'pump-ledger.docx');
    await fs.writeFile(wordFile, Buffer.from([0x50, 0x4b, 3, 4, 20, 0, 0, 0]));
    await uploadFile(cdp, wordFile);

    await waitFor(() => requests.some((r) => r.method === 'POST' && r.path === '/api/ledger/recognitions/901'),
      'Word 上传后调用 recognize；实际请求：' + JSON.stringify(requests));
    await waitFor(() => evaluate(cdp, `document.body.innerText.includes('待建模板')`), 'Word 识别结果');

    const textFile = path.join(temp, 'notes.txt');
    await fs.writeFile(textFile, 'plain text');
    await uploadFile(cdp, textFile);
    await waitFor(() => evaluate(cdp, `document.body.innerText.includes('notes.txt') && document.body.innerText.includes('已归档到附件库')`), 'TXT 归档结果');
    assert.equal(requests.some((r) => r.path === '/api/ledger/recognitions/902'), false, 'TXT 不应进入识别');
    assert.equal(requests.some((r) => r.path.includes('/confirm')), false, '未匹配结果不应写确认批次');

    await evaluate(cdp, `document.querySelector('.ant-modal-close')?.click()`);
    await clickText(cdp, '.ant-menu-item, .ant-menu-title-content', '识别与抽取');
    await clickText(cdp, '.ant-tabs-tab', '智能识别（图片/PDF/Word）');
    await waitFor(() => evaluate(cdp, `document.body.innerText.includes('pump-ledger.docx')`), '识别面板 Word 附件');
    const panelText = await evaluate(cdp, `document.body.innerText`);
    assert.match(panelText, /Word/);
  } finally {
    if (cdp) cdp.close();
    browser.kill();
    if (browser.exitCode === null) await new Promise((resolve) => browser.once('exit', resolve));
    await new Promise((resolve) => server.close(resolve));
    await fs.rm(temp, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  }
});
