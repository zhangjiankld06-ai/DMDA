import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { withPage } from './helpers/edge.mjs';
import { devices } from '../src/pilot/catalog.js';
import { storageKey } from '../src/pilot/review.js';

test('离线档案试点：消歧、查证、编辑、保存和刷新', { timeout: 30000 }, async () => {
  const file = new URL('../dist/pilot-offline.html', import.meta.url);
  assert.ok(existsSync(file), '请先执行 npm run build:pilot');
  await withPage(async page => {
    const requests = [];
    page.onRequest(async ({ url, fail }) => {
      if (!/^https?:/.test(url)) return false;
      requests.push(url);
      await fail();
      return true;
    });
    const evaluate = page.evaluate;
    const ready = async () => {
      for (let n = 0; n < 80; n++) {
        if (await evaluate('!!document.querySelector(".primary")')) return;
        await page.wait(60);
      }
      assert.fail('未渲染核对页：' + page.errors.join(' '));
    };
    const click = async selector => {
      await evaluate('document.querySelector(' + JSON.stringify(selector) + ').click()');
      await page.wait(50);
    };
    const input = async (selector, value) => {
      await evaluate(`(() => {
        const el = document.querySelector(${JSON.stringify(selector)});
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(el,${JSON.stringify(value)});
        el.dispatchEvent(new Event('input',{bubbles:true}));
      })()`);
      await page.wait(60);
    };
    const text = () => evaluate('document.body.innerText');
    const blocked = () => evaluate('document.querySelector(".primary").disabled');
    await page.send('Page.navigate', { url: file.href });
    await page.wait(200);
    await ready();
    // 只初始化项目独立的 .edge-profile 下的试点测试键。
    await evaluate(JSON.stringify(devices.map(storageKey)) + '.forEach(k => localStorage.removeItem(k))');
    await page.send('Page.reload');
    await page.wait(200);
    await ready();
    await page.screenshot('pilot.png');
    assert.ok(await blocked());
    await input('[type=search]', 'P-101A');
    assert.equal(await evaluate('document.querySelectorAll(".device").length'), 2);
    assert.equal(await evaluate('!!document.querySelector("table")'), false);
    await click('.device');
    await click('.link');
    assert.match(await text(), /240 m³\/h/);
    await click('dialog button');
    const buttons = 'tbody tr:nth-child';
    for (const n of [1, 2, 4]) await click(buttons + '(' + n + ') button[aria-pressed]');
    assert.ok(await blocked());
    await click(buttons + '(3) button[aria-pressed]');
    assert.equal(await blocked(), false);
    await input('[aria-label="额定扬程确认值"]', '31');
    assert.ok(await blocked());
    assert.equal(await evaluate('document.querySelectorAll(".done").length'), 3);
    await click('[aria-label="额定扬程核对"]');
    await click('.primary');
    assert.match(await text(), /已保存到本机浏览器/);
    await click('.device:last-child');
    assert.match(await text(), /缺少证据/);
    assert.equal(await evaluate('document.querySelector("td input").value'), '180');
    await click('nav button:nth-child(2)');
    assert.doesNotMatch(await text(), /配套电机清单/);
    await page.send('Page.reload');
    await page.wait(250);
    await ready();
    await click('.intro button');
    assert.match(await text(), /31 m/);
    assert.match(await text(), /V2/);
    await click('dialog button');
    await click('nav button:nth-child(2)');
    assert.match(await text(), /配套电机清单/);
    await click('.device:last-child');
    await click('nav button:nth-child(3)');
    assert.match(await text(), /WB-DEMO-001/);
    await click('header button');
    assert.match(await text(), /未挂接到任何设备/);
    assert.deepEqual(requests, []);
    assert.deepEqual(page.errors, []);
  }, { url: 'about:blank', port: 9456 });
});
