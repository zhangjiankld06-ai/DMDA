// 上传结果展示测试：真实操作上传控件，但 POST /ledger/upload 由 CDP 拦截，绝不写正式库。
import assert from 'node:assert/strict';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { withPage } from './helpers/edge.mjs';

const dir = path.dirname(fileURLToPath(import.meta.url));
const fixture = path.resolve(dir, '../../testdata/设备主数据_ERP导出格式_无法匹配模板.xlsx');

await withPage(async (page) => {
  let uploadCalls = 0;
  let uploaded = false;
  page.onRequest(async ({ url, method, fulfill }) => {
    if (method === 'POST' && url.includes('/api/ledger/upload')) {
      uploadCalls += 1;
      uploaded = true;
      await fulfill({
        batchId: 777001,
        batchNo: 'IMP-MOCK-STANDARDIZE',
        fileName: 'mock.xlsx',
        templateCode: 'T-MOCK',
        templateName: '标准化界面测试',
        totalRows: 1,
        matchedFields: 6,
        fieldCount: 6,
        dictCount: 2,
        headerRowIndex: 1,
        standardizedCount: 5,
        standardizedRows: 1,
        standardizeByRule: { fullwidth: 1, trim: 1, date: 1, number: 2 },
        autoValidated: true,
        problemCount: 1,
        error: 1,
        warning: 0,
      });
      return true;
    }
    if (method === 'GET' && url.includes('/api/')) {
      const p = new URL(url).pathname;
      let body = [];
      if (p === '/api/ledger/templates') {
        body = [{ templateCode: 'T-MOCK', templateName: '标准化界面测试', category: '测试' }];
      } else if (p === '/api/ledger/batches') {
        body = uploaded ? [{ id: 777001, batchNo: 'IMP-MOCK-STANDARDIZE', templateCode: 'T-MOCK', totalRows: 1, problemCount: 1, status: 'validated', fileName: 'mock.xlsx' }] : [];
      } else if (p === '/api/ledger/template-data') {
        body = uploaded ? [{ templateCode: 'T-MOCK', rowCount: 1, batchCount: 1, issueCount: 1 }] : [];
      } else if (p === '/api/ledger/templates/T-MOCK/rows') {
        body = { fields: ['设备编码'], content: uploaded ? [{ id: 9001, batchId: 777001, batchNo: 'IMP-MOCK-STANDARDIZE', rowNo: 2, issueCount: 1, checkStatus: 'error', data: { 设备编码: '12345' } }] : [], total: uploaded ? 1 : 0 };
      } else if (p === '/api/ledger/batches/777001/rows') {
        body = { content: [{ id: 9001, batchId: 777001, rowNo: 2, issueCount: 1, checkStatus: 'error', data: { 设备编码: '12345' } }], total: 1 };
      } else if (p === '/api/ledger/batches/777001/issues') {
        body = { content: [{ batchId: 777001, rowNo: 2, fieldName: '设备编码', severity: '错误', message: '业务错误仍需人工处理' }], totalElements: 1 };
      }
      await fulfill(body);
      return true;
    }
    return false;
  });

  const until = async (expression, label, tries = 60) => {
    for (let i = 0; i < tries; i += 1) {
      if (await page.evaluate(expression)) return;
      await page.wait(200);
    }
    throw new Error(`${label}；页面文本：${await page.evaluate('document.body.innerText.slice(-5000)')}`);
  };

  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 11`, '菜单未加载');
  await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-pool"]').click()`);
  await until(`document.querySelector('.page-title')?.textContent === '数据池'`, '数据池未打开');
  await page.evaluate(`(() => {
    [...document.querySelectorAll('.ant-card-head .ant-card-extra button')]
      .find(b => b.textContent.trim() === '资料上传').click();
    return true;
  })()`);
  await until(`!!document.querySelector('.ant-modal input[type="file"]')`, '上传弹窗未打开');

  const doc = await page.send('DOM.getDocument', { depth: 0 });
  const input = await page.send('DOM.querySelector', {
    nodeId: doc.root.nodeId,
    selector: '.ant-modal input[type="file"]',
  });
  assert.ok(input.nodeId, '应找到真实文件输入框');
  await page.send('DOM.setFileInputFiles', { nodeId: input.nodeId, files: [fixture] });

  await until(`document.body.innerText.includes('IMP-MOCK-STANDARDIZE')`, '上传结果未显示');
  await until(`document.body.innerText.includes('修正 5 处 / 1 行')`, '未显示自动标准化统计');
  assert.equal(await page.evaluate(`document.body.innerText.includes('1 个问题（错误 1，警告 0）')`), true,
    '应显示自动校验问题数和级别');
  assert.equal(await page.evaluate(`document.body.innerText.includes('自动修正 5 处 / 1 行 · 自动校验 1 个问题')`), true,
    '多文件结果表也应显示标准化摘要');
  assert.equal(await page.evaluate(`document.body.innerText.includes('所有自动修正均已留痕')`), true,
    '应明确提示自动修正可追溯');
  assert.equal(await page.evaluate(`document.body.innerText.includes('线下改完后重新上传')`), true,
    '应明确说明线下修改后的回传路径');
  assert.equal(await page.evaluate(`[...document.querySelectorAll('.ant-modal button')]
    .some(b => b.textContent.includes('去数据池修改 / 导出'))`), true, '应提供去数据池修改/导出的入口');
  assert.equal(uploadCalls, 1, '只应调用一次被拦截的上传接口');
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  await page.evaluate(`(() => {
    const alert = [...document.querySelectorAll('.ant-modal .ant-alert')]
      .find(e => e.textContent.includes('IMP-MOCK-STANDARDIZE'));
    alert?.scrollIntoView({ block: 'center' });
    return true;
  })()`);
  await page.wait(250);
  await page.screenshot('standardization-upload-result.png');

  await page.evaluate(`[...document.querySelectorAll('.ant-modal button')]
    .find(b => b.textContent.includes('去数据池修改 / 导出')).click()`);
  await until(`document.querySelector('.app-content .ant-select-selection-item')?.textContent.includes('T-MOCK')`,
    '上传后未自动切换到新批次所属模板');
  await until(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-STANDARDIZE')`,
    '上传后未自动选中新批次');
  await page.screenshot('standardization-pool-linked.png');
  console.log('Standardization UI passed: upload summary, trace/re-upload guidance, and automatic template + batch navigation; real upload was intercepted.');
}, { port: 9230 });
