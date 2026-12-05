import { spawn } from 'node:child_process';
import { writeFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = path.dirname(fileURLToPath(import.meta.url));
const edge = String.raw`C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe`;
const port = 9223;
const pageUrl = 'file:///E:/%E6%B8%B8%E6%88%8F%E5%BC%80%E5%8F%91/equipment-webapp/prototype/%E6%99%BA%E8%83%BD%E5%8F%B0%E8%B4%A6%E5%8E%9F%E5%9E%8B.html';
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
    const shot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
    writeFileSync(path.join(dir, name), Buffer.from(shot.data, 'base64'));
  };
  await send('Runtime.enable'); await send('Page.enable'); await wait(700);
  assert.equal(await evaluate(`document.querySelectorAll('.nav-item').length`), 11);
  assert.equal(await evaluate(`document.querySelectorAll('.nav-item[data-page="upload"]').length`), 0);
  assert.equal(await evaluate(`state.rows.filter(row=>row.batchId===39).length`), 22);
  assert.equal(await evaluate(`[...document.querySelectorAll('.nav-item')].slice(0,4).map(item=>item.dataset.page).join(',')`), 'flow,cockpit,pool,extract');
  await evaluate(`document.querySelector('[data-page="pool"]').click()`);
  assert.equal(await evaluate(`!!document.querySelector('.card-head [data-action="open-upload"]')`), true);
  await evaluate(`document.querySelector('[data-action="open-upload"]').click()`);
  assert.equal(await evaluate(`document.getElementById('modal-mask').classList.contains('open')`), true);
  assert.equal(await evaluate(`ui.page`), 'pool');
  await evaluate(`document.querySelector('[data-action="start-upload"]').click()`);
  await wait(13000);
  assert.equal(await evaluate(`state.uploadResults.length`), 3);
  assert.equal(await evaluate(`ui.upload.running`), false);
  assert.equal(await evaluate(`document.getElementById('modal-mask').classList.contains('open')`), true);
  assert.equal(await evaluate(`document.querySelectorAll('#modal .upload-progress').length`), 1);
  await screenshot('upload-complete.png');
  await evaluate(`document.querySelector('[data-page="verify"]').click()`);
  await evaluate(`document.querySelector('[data-action="view-draft"]').click()`);
  assert.equal(await evaluate(`document.querySelectorAll('.transpose').length`), 2);
  assert.equal(await evaluate(`document.querySelectorAll('.transpose:first-of-type tbody tr').length >= 5`), true);
  await screenshot('draft-modal.png');
  await evaluate(`document.querySelector('[data-action="close-modal"]').click()`);
  await evaluate(`document.querySelector('[data-action="adopt-draft"]').click()`);
  assert.equal(await evaluate(`state.drafts[0].status`), 'adopted');
  assert.equal(await evaluate(`state.batches.some(item => item.id === 40 && item.totalRows === 38)`), true);
  assert.equal(await evaluate(`document.getElementById('modal-mask').classList.contains('open')`), false);
  await evaluate(`document.querySelector('[data-action="verify-tab"][data-value="issues"]').click()`);
  await evaluate(`document.querySelector('[data-action="fix-issue"][data-row="2"]').click()`);
  await evaluate(`document.querySelector('[data-fix-field]').value='WO-2026-002';document.querySelector('[data-action="save-fix"]').click()`);
  await evaluate(`document.querySelector('[data-action="fix-issue"][data-row="5"]').click()`);
  await evaluate(`document.querySelector('[data-fix-field]').value='7100-LY02-P-005';document.querySelector('[data-action="save-fix"]').click()`);
  assert.equal(await evaluate(`errorCount()`), 0);
  assert.equal(await evaluate(`warningCount()`), 2);
  await evaluate(`document.querySelector('[data-action="verify-tab"][data-value="data"]').click()`);
  await evaluate(`document.querySelector('[data-action="promote"]').click()`);
  assert.equal(await evaluate(`state.importLogs.length`), 1);
  assert.equal(await evaluate(`state.importLogs[0].written`), 22);
  assert.equal(await evaluate(`ui.page`), 'archive');
  await screenshot('archive-complete.png');
  await evaluate(`document.querySelector('.nav-item[data-page="pool"]').click()`);
  assert.equal(await evaluate(`ui.poolBatchId`), 39);
  assert.equal(await evaluate(`document.querySelectorAll('#tpl-combo').length`), 1);
  assert.equal(await evaluate(`document.querySelectorAll('.chip').length`), 1);
  assert.equal(await evaluate(`[...document.querySelectorAll('thead th')].slice(0,3).map(th=>th.textContent).join(',')`), '序号,工单编码,工单类型');
  await evaluate(`(()=>{const box=document.getElementById('tpl-input');box.focus();box.value='设备主数据';box.dispatchEvent(new Event('input',{bubbles:true}));})()`);
  assert.equal(await evaluate(`document.querySelectorAll('.combo-option').length`), 2);
  assert.equal(await evaluate(`[...document.querySelectorAll('.combo-option')].map(item=>item.dataset.value).join(',')`), 'SBZSJ-02,TMP-ERP-01');
  assert.equal(await evaluate(`document.querySelectorAll('.combo-option mark').length > 0`), true);
  await screenshot('pool-template-search.png');
  await evaluate(`document.querySelector('[data-action="pick-template"][data-value="SBZSJ-02"]').click()`);
  assert.equal(await evaluate(`ui.poolBatchId`), 38);
  assert.equal(await evaluate(`document.querySelectorAll('.chip').length`), 2);
  assert.equal(await evaluate(`[...document.querySelectorAll('thead th')].slice(0,4).map(th=>th.textContent).join(',')`), '序号,设备编码,设备名称,设备位号');
  assert.equal(await evaluate(`document.querySelectorAll('[data-action="edit-row"]').length`), 0);
  await evaluate(`document.querySelector('[data-action="pool-batch"][data-value="37"]').click()`);
  assert.equal(await evaluate(`ui.poolBatchId`), 37);
  assert.equal(await evaluate(`document.querySelector('.card-body .alert').textContent.includes('2个错误、1个警告')`), true);
  assert.equal(await evaluate(`document.querySelectorAll('[data-action="edit-row"]').length`), 8);
  await evaluate(`(()=>{const box=document.getElementById('tpl-input');box.focus();box.value='阀门台账';box.dispatchEvent(new Event('input',{bubbles:true}));})()`);
  await evaluate(`document.querySelector('[data-action="pick-template"][data-value="TMP-VALVE-01"]').click()`);
  assert.equal(await evaluate(`ui.poolBatchId`), null);
  assert.equal(await evaluate(`document.querySelector('.card-body').textContent.includes('该模板下还没有批次')`), true);
  await evaluate(`document.querySelector('[data-action="validate"]').click()`);
  assert.deepEqual(errors, []);
  console.log('Browser smoke: 11 menus, upload modal from pool, draft modal, adoption, fixes, validation, promote and pool template/batch switching all passed.');
} finally {
  if (ws) ws.close();
  browser.kill('SIGTERM');
}
