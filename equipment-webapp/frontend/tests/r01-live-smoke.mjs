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
  await click('.app-sider [data-menu-id$="-know"]');
  const event = id => click('[data-event="' + id + '"]');
  const equipment = id => click('[data-equipment="' + id + '"]');
  const enter = async (selector, value) => {
    await evaluate(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)});
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(el, ${JSON.stringify(value)});
      el.dispatchEvent(new Event('input', { bubbles: true }));
    })()`);
  };
  await has('复测异响消失');
  assert.match(await body(), /000017/);
  assert.doesNotMatch(await body(), /DENY_|NO_EVENT|二线复查|审核发布/);
  await wait(300);
  await screenshot('r01-b1-complete.png');
  const checkSources = async expected => {
    assert.equal(await evaluate('document.querySelectorAll(".record-source").length'), expected.length);
    for (const [i, path] of expected.entries()) {
      await evaluate('document.querySelectorAll(".record-source")[' + i + '].click()');
      await has(path);
      const sourceText = await evaluate('document.querySelector(".ant-modal").innerText');
      assert.match(sourceText, /原始摘录/);
      assert.match(sourceText, /版本/);
      if (path === 'fields.confirmedCause' && sourceText.includes('R-01')) {
        assert.match(sourceText, /第 3 页/);
        assert.match(sourceText, /密封圈磨损/);
        await wait(350);
        await screenshot('r01-b1-report.png');
      }
      if (path === 'fields.usage[0]') {
        assert.match(sourceText, /WB-00/);
        assert.doesNotMatch(sourceText, /页码/);
        if (sourceText.includes('W-01')) {
          await wait(350);
          await screenshot('r01-b1-parts.png');
        }
      }
      await click('.ant-modal-close');
      await until('!document.querySelector(".ant-modal")', '关闭来源');
    }
  };
  await checkSources(['fields.phenomenon', 'fields.confirmedCause', 'fields.executed',
    'fields.acceptance', 'fields.usage[0]']);
  await event('EV-02');
  await has('来源冲突');
  assert.match(await body(), /材料老化/);
  assert.match(await body(), /安装偏差/);
  assert.match(await body(), /未提供/);
  assert.equal(await evaluate('document.querySelector(".event-facts td strong").innerText'), '0');
  assert.doesNotMatch(await body(), /密封圈|复测异响消失|R-01|DENY_/);
  await wait(350);
  await screenshot('r01-b1-conflict.png');
  await checkSources(['fields.phenomenon', 'fields.confirmedCause', 'fields.confirmedCause',
    'fields.executed', 'fields.usage[0]']);
  await event('EV-03');
  await has('巡检读数波动');
  assert.doesNotMatch(await body(), /建议复测|仪表问题|安装偏差|材料老化|R-03/);
  assert.equal((await body()).match(/暂无明确记录/g)?.length, 3);
  await wait(300);
  await screenshot('r01-b1-missing.png');
  await checkSources(['fields.phenomenon']);
  delayNext = true;
  await event('EV-02');
  await until('!!document.querySelector(".preview-loading")', '等待事件读取');
  assert.doesNotMatch(await body(), /巡检读数波动/);
  await event('EV-01');
  await has('复测异响消失');
  await wait(1000);
  assert.doesNotMatch(await body(), /材料老化|安装偏差/);
  await equipment(102);
  await has('二线复查');
  assert.doesNotMatch(await body(), /密封圈|R-01|D-01|W-01/);
  await checkSources(['fields.executed']);
  await event('EV-03');
  await has('没有可见记录');
  await event('EV-01');
  await has('二线复查');
  await enter('.knowledge-equipment-id input', '105');
  await has('没有查看该设备');
  assert.doesNotMatch(await body(), /二线复查|DENY_|密封圈|W-04/);
  await wait(300);
  await screenshot('r01-b1-forbidden.png');
  failNext = true;
  await equipment(101);
  await has('读取失败');
  await click('.preview-retry');
  await has('复测异响消失');
  await enter('input[aria-label="事件号"]', 'unknown');
  await has('没有可见记录');
  await enter('input[aria-label="事件号"]', '');
  await has('请填写有效');
  await click('.app-sider [data-menu-id$="-equipment-archives"]');
  await until('location.hash === "#equipment-archives"', '档案直达地址');
  await page.send('Page.navigate', { url: origin + '/#knowledge-preview' });
  await has('复测异响消失');
  await page.send('Page.reload', { ignoreCache: true });
  await until('document.querySelector(".event-facts")?.innerText.includes("复测异响消失")', '知识中心直达地址');
  await wait(400);
  await has('复测异响消失');
  assert.ok(reads.includes('/api/knowledge/extraction-preview?equipmentId=101&eventId=EV-01'));
  assert.ok(reads.every(url => url.startsWith('/api/archives') || url.startsWith('/api/knowledge/extraction-preview?')));
  console.log('B1 passed: 12 citations, conflict, missing, zero, isolation, 403, 404, timeout/retry and late response');
  assert.deepEqual(blocked, []);
  assert.deepEqual(page.errors, []);
  console.log('GET only:', reads.join(', '));
}, { url: 'about:blank', port: 9467 });
