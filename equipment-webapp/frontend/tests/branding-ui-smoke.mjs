// 品牌标题回归：浏览器标签必须使用平台名称，不带具体企业名称。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5183/';

await withPage(async (page) => {
  await page.send('Page.navigate', { url: pageUrl });
  for (let i = 0; i < 30; i += 1) {
    if (await page.evaluate(`document.title === '设备智能中枢'`)) break;
    await page.wait(100);
  }
  const title = await page.evaluate('document.title');
  assert.equal(title, '设备智能中枢', '浏览器标签应显示平台名称');
  assert.equal(title.includes('大庆炼化'), false, '浏览器标签不得包含大庆炼化');
  console.log(`Branding UI passed: browser title=${title}`);
});
