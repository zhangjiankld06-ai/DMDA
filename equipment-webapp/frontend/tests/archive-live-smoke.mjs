// 仅对 ArchivePreview 的本机隔离库执行。真实 Java 接口，禁止切换 URL。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

const origin = 'http://127.0.0.1:18161';
const initial = await (await fetch(origin + '/api/archives/1')).json();
assert.equal(initial.device.source, 'P1_DEMO');
assert.equal(initial.device.code, '00001231');

await withPage(async page => {
  const { evaluate, wait } = page;
  const until = async expression => {
    for (let n = 0; n < 70; n++) {
      if (await evaluate(expression)) return;
      await wait(125);
    }
    throw new Error(expression + ' / ' + await evaluate('document.body.innerText.slice(-700)'));
  };
  const click = async selector => {
    await evaluate('document.querySelector(' + JSON.stringify(selector) + ').click()');
    await wait(120);
  };
  const tab = async title => {
    await evaluate(`[...document.querySelectorAll('[role=tab]')].find(t=>t.textContent.includes('${title}')).click()`);
    await wait(350);
  };
  await page.send('Page.navigate', { url: origin + '/#equipment-archives' });
  await until('document.querySelectorAll(".equipment-archives .ant-table-row").length === 4');
  await click('.equipment-archives .ant-table-row button');
  await until('!!document.querySelector("[aria-label=额定流量确认值]")');
  assert.equal(await evaluate('document.querySelector("[aria-label=电机功率确认值]").value'), '37');
  await wait(400);
  await page.screenshot('archive-integrated.png');
  await click('.ant-tabs-tabpane-active .ant-table-row button');
  await until('document.body.innerText.includes("额定流量 240")');
  await click('.ant-modal-close');
  await tab('档案目录');
  await until('document.body.innerText.includes("配套电机清单")');
  await tab('维修履历');
  await until('document.body.innerText.includes("WB-001")');
  await tab('设备 BOM');
  await until('document.body.innerText.includes("000017")');
  await tab('技术参数');
  for (const name of ['额定流量','额定扬程','电机功率','额定转速']) {
    assert.ok(await evaluate('document.querySelector(".ant-tabs-tabpane-active .ant-btn-primary").disabled'));
    await click('[aria-label="' + name + '核对"]');
  }
  await click('.ant-tabs-tabpane-active .ant-btn-primary');
  await until('document.body.innerText.includes("核对单已保存至 DMDA") && document.body.innerText.includes("archive-reviewer")');
  const latest = await (await fetch(origin + '/api/archives/1')).json();
  assert.equal(latest.reviews[0].number, (initial.reviews[0]?.number || 0) + 1);
  assert.equal(latest.reviews[0].fields[0].field.evidence.revision, 'V2');
  assert.equal(latest.fields[1].original, '30');
  assert.deepEqual(page.errors, []);
  console.log('Archive UI + Java + H2 passed');
}, { url: 'about:blank', port: 9466 });
