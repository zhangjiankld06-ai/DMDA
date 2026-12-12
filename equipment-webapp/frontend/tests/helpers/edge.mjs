// Edge headless + CDP 的最小测试工具（无第三方依赖）
// 用法：
//   import { withPage } from './helpers/edge.mjs';
//   await withPage(async (page) => { ... }, { url: 'http://127.0.0.1:5173/', port: 9227 });
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
export const shotDir = path.join(here, '..', 'screenshots');
const edge = String.raw`C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe`;

export const wait = ms => new Promise(resolve => setTimeout(resolve, ms));

/**
 * 打开一个 Edge 页面，把 page 交给 fn 使用；无论成败最后都关闭浏览器。
 * page.evaluate(expr)   在页面里执行表达式并返回值（可 await Promise）
 * page.send(method, p)  原始 CDP 调用
 * page.wait(ms)
 * page.screenshot(name) 截图到 frontend/tests/screenshots/
 * page.errors           未捕获异常列表
 * page.onRequest(fn)    注册请求拦截器：fn({url, method, fulfill, continue}) ，返回 true 表示已接管该请求
 */
export async function withPage(fn, { url = process.env.APP_URL || 'http://127.0.0.1:5173/', port = 9224 } = {}) {
  const profile = path.join(here, '..', '.edge-profile');
  const browser = spawn(edge, [
    '--headless=new', '--disable-gpu', '--hide-scrollbars', '--remote-allow-origins=*',
    `--remote-debugging-port=${port}`, `--user-data-dir=${profile}`,
    '--window-size=1440,1000', 'about:blank',
  ], { stdio: 'ignore' });
  const handlers = [];
  let ws;
  try {
    let version;
    for (let i = 0; i < 40; i++) {
      try { version = await (await fetch(`http://127.0.0.1:${port}/json/version`)).json(); break; }
      catch { await wait(150); }
    }
    if (!version) throw new Error('Edge 调试端口未启动');
    const target = await (await fetch(`http://127.0.0.1:${port}/json/new?${encodeURIComponent(url)}`, { method: 'PUT' })).json();
    ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject; });
    let seq = 0;
    const pending = new Map();
    const errors = [];
    const send = (method, params = {}) => new Promise((resolve, reject) => {
      const id = ++seq; pending.set(id, { resolve, reject }); ws.send(JSON.stringify({ id, method, params }));
    });
    ws.onmessage = async event => {
      const msg = JSON.parse(event.data);
      if (msg.id && pending.has(msg.id)) {
        const { resolve, reject } = pending.get(msg.id); pending.delete(msg.id);
        if (msg.error) reject(new Error(msg.error.message)); else resolve(msg.result);
        return;
      }
      if (msg.method === 'Runtime.exceptionThrown') errors.push(msg.params.exceptionDetails.exception?.description || msg.params.exceptionDetails.text);
      if (msg.method === 'Fetch.requestPaused') {
        const { requestId, request } = msg.params;
        const taken = await (async () => {
          for (const h of handlers) {
            const done = await h({
              url: request.url,
              method: request.method,
              body: request.postData,
              fulfill: (json, status = 200) => send('Fetch.fulfillRequest', {
                requestId, responseCode: status,
                responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
                body: Buffer.from(JSON.stringify(json)).toString('base64'),
              }),
              fail: (errorReason = 'Failed') => send('Fetch.failRequest', { requestId, errorReason }),
              cont: () => send('Fetch.continueRequest', { requestId }),
            });
            if (done) return true;
          }
          return false;
        })();
        if (!taken) { try { await send('Fetch.continueRequest', { requestId }); } catch { /* 已处理 */ } }
      }
    };
    const evaluate = async expression => {
      const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
      if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description || result.exceptionDetails.text);
      return result.result.value;
    };
    await send('Runtime.enable'); await send('Page.enable');
    // 拦截器在 fn 里才注册，所以一开始就开启请求拦截（未接管的请求原样放行）
    await send('Fetch.enable', { patterns: [{ urlPattern: '*' }] });
    const page = {
      evaluate,
      send,
      wait,
      errors,
      onRequest: h => handlers.push(h),
      screenshot: async name => {
        mkdirSync(shotDir, { recursive: true });
        const shot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
        writeFileSync(path.join(shotDir, name), Buffer.from(shot.data, 'base64'));
      },
    };
    return await fn(page);
  } finally {
    try { ws?.close(); } catch { /* ignore */ }
    browser.kill();
  }
}
