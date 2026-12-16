// 仅运行在单独的 R01 内存演示服务，不对旧档案服务发请求。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

const origin = 'http://127.0.0.1:18162';
const archives = await (await fetch(origin + '/api/archives')).json();
assert.equal(archives.items[0].source, 'P1_DEMO');
assert.equal(archives.items[0].equipmentId, '101');

await withPage(async page => {
  const { evaluate, wait, screenshot } = page;
  const blocked = [], reads = [];
  let failNext = false;
  let delayNext = false;
  page.onRequest(async ({ url, method, fail }) => {
    const target = new URL(url);
    if (method !== 'GET' || (target.protocol.startsWith('http') && target.origin !== origin)) {
      blocked.push(method + ' ' + target.pathname);
      await fail();
      return true;
    }
    if (target.pathname.startsWith('/api/')) reads.push(target.pathname + target.search);
    if (target.pathname.endsWith('-preview')) {
      if (failNext) {
        failNext = false;
        await fail('TimedOut');
        return true;
      }
      if (delayNext) {
        delayNext = false;
        await wait(850);
      }
    }
    // 所有成功结果均来自真实 Java，未模拟响应。
    return false;
  });

  const until = async (condition, message) => {
    for (let i = 0; i < 80; i++) {
      if (await evaluate(condition)) return;
      await wait(100);
    }
    throw Error(message + ' ' + await evaluate('document.body.innerText.slice(-800)'));
  };
  const click = async selector => {
    await until('!!document.querySelector(' + JSON.stringify(selector) + ')', selector);
    await evaluate('document.querySelector(' + JSON.stringify(selector) + ').click()');
    await wait(100);
  };
  const has = async text => until('document.body.innerText.includes(' + JSON.stringify(text) + ')', text);
  const body = () => evaluate('document.body.innerText');
  await page.send('Page.navigate', { url: origin + '/#equipment-archives' });
  await until('document.querySelectorAll(".equipment-archives .ant-table-row").length === 4', '四台授权设备');
  const open = id => click('.equipment-archives tr[data-row-key="' + id + '"] button');
  const back = () => click('[aria-label="返回设备列表"]');
  await open(1);
  await has('T_EFF');
  assert.equal(await evaluate('document.querySelectorAll(".ledger-preview .ant-table-row").length'), 5);
  assert.match(await body(), /32/);
  assert.match(await body(), /37/);
  assert.match(await body(), /未评估/);
  assert.doesNotMatch(await body(), /保存核对单|999/);
  await wait(300);
  await screenshot('r01-a1-ledger.png');
  await click('.ledger-preview tr[data-row-key="T_P"] button');
  await has('配套电机清单.xlsx');
  await has('电机!D8');
  await wait(350);
  await screenshot('r01-a1-evidence.png');
  await click('.ant-modal-close');
  await back();
  await open(2);
  await has('180');
  await has('缺少证据');
  assert.doesNotMatch(await body(), /电机!D8|第 2 页|00001231/);
  await wait(300);
  await screenshot('r01-a1-second.png');
  await back();
  await open(3);
  await has('没有适用的台账模板');
  await back();
  failNext = true;
  await open(1);
  await has('重试');
  await click('.preview-retry');
  await has('T_EFF');
  await back();
  delayNext = true;
  await open(1);
  await until('!!document.querySelector(".preview-loading")', '等待识别数据');
  await back();
  await open(2);
  await has('180');
  await wait(1000);
  assert.doesNotMatch(await body(), /电机!D8|00001231/);
  assert.ok(reads.includes('/api/archives/1/ledger-preview'));
  console.log('A1 passed: read-only, template, version, empty, timeout/retry and late response');
  assert.deepEqual(blocked, []);
  assert.deepEqual(page.errors, []);
  console.log('GET only:', reads.join(', '));
}, { url: 'about:blank', port: 9467 });
