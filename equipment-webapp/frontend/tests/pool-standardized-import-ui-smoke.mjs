// 原批次线下修改回填：真实操作文件选择和确认框，所有写请求均由 CDP 拦截，绝不写正式库。
import assert from 'node:assert/strict';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { withPage } from './helpers/edge.mjs';

const dir = path.dirname(fileURLToPath(import.meta.url));
const fixture = path.resolve(dir, '../../testdata/设备主数据_ERP导出格式_无法匹配模板.xlsx');

await withPage(async (page) => {
  let importCalls = 0;
  let uploaded = false;
  const forbiddenWrites = [];
  page.onRequest(async ({ url, method, fulfill }) => {
    const p = new URL(url).pathname;
    if (method === 'POST' && p === '/api/ledger/batches/101/standardized-import') {
      importCalls += 1;
      uploaded = true;
      await fulfill({
        batchId: 101,
        batchNo: 'IMP-MOCK-101',
        totalRows: 1,
        updatedRows: 1,
        changedCells: 2,
        autoValidated: true,
        problemCount: 0,
        error: 0,
        warning: 0,
      });
      return true;
    }
    if (method !== 'GET' && url.includes('/api/')) {
      forbiddenWrites.push({ method, path: p });
      await fulfill({ message: '测试不允许该写请求' }, 400);
      return true;
    }
    if (method !== 'GET' || !url.includes('/api/')) return false;
    let body = [];
    if (p === '/api/ledger/templates') {
      body = [{ templateCode: 'T-MOCK', templateName: '回填测试', category: '测试' }];
    } else if (p === '/api/ledger/template-data') {
      body = [{ templateCode: 'T-MOCK', rowCount: 2, batchCount: 2, issueCount: uploaded ? 0 : 1 }];
    } else if (p === '/api/ledger/batches') {
      body = [
        { id: 101, batchNo: 'IMP-MOCK-101', templateCode: 'T-MOCK', totalRows: 1, problemCount: uploaded ? 0 : 1, status: 'validated', fileName: 'mock.xlsx' },
        { id: 102, batchNo: 'IMP-MOCK-102', templateCode: 'T-MOCK', totalRows: 1, problemCount: 0, status: 'imported', fileName: 'imported.xlsx' },
      ];
    } else if (p === '/api/ledger/templates/T-MOCK/rows') {
      body = { fields: ['设备编码', '设备名称'], content: [], total: 2 };
    } else if (p === '/api/ledger/batches/101/rows' || p === '/api/ledger/batches/102/rows') {
      const imported = p.endsWith('/102/rows');
      body = {
        content: [{
          id: imported ? 1002 : 1001,
          batchId: imported ? 102 : 101,
          batchNo: imported ? 'IMP-MOCK-102' : 'IMP-MOCK-101',
          rowNo: 2,
          issueCount: uploaded || imported ? 0 : 1,
          checkStatus: uploaded || imported ? 'ok' : 'error',
          data: { 设备编码: 'EQ-1', 设备名称: uploaded && !imported ? '线下修改已回填' : '原始名称' },
        }],
        total: 1,
      };
    } else if (p === '/api/ledger/batches/101/issues' || p === '/api/ledger/batches/102/issues') {
      body = {
        content: uploaded || p.endsWith('/102/issues') ? [] : [{ batchId: 101, rowNo: 2, fieldName: '设备名称', severity: '错误', message: '待线下修正' }],
        totalElements: uploaded ? 0 : 1,
        totalPages: 1,
      };
    }
    await fulfill(body);
    return true;
  });

  const until = async (expression, label, tries = 60) => {
    for (let i = 0; i < tries; i += 1) {
      if (await page.evaluate(expression)) return;
      await page.wait(200);
    }
    throw new Error(`${label}；${await page.evaluate('document.body.innerText.slice(-4000)')}`);
  };
  const importButton = `(() => [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra button')]
    .find(x => x.textContent.includes('导入修改版')))()`;

  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 11`, '菜单未加载');
  await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-pool"]').click()`);
  await until(`document.querySelector('.page-title')?.textContent === '数据池'`, '数据池未打开');
  await page.evaluate(`document.querySelector('.app-content .ant-select-selector').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))`);
  await until(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].some(o => o.textContent.includes('T-MOCK'))`, '模板选项未加载');
  await page.evaluate(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].find(o => o.textContent.includes('T-MOCK')).click()`);
  await until(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-101')`, '未默认选中单批次');

  await until(`${importButton} && !${importButton}.disabled`, '单批次应开放导入修改版');
  const positions = await page.evaluate(`(() => {
    const buttons = [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra button, .app-content .ant-card-head .ant-card-extra a')];
    return { importAt: buttons.findIndex(x => x.textContent.includes('导入修改版')), exportAt: buttons.findIndex(x => x.textContent.includes('导出标准化 Excel')) };
  })()`);
  assert.ok(positions.importAt >= 0 && positions.importAt < positions.exportAt, '导入修改版应位于导出按钮之前');
  assert.equal(await page.evaluate(`document.body.innerText.includes('导入修改版')`), true);
  assert.equal(await page.evaluate(`document.body.innerText.includes('回填当前批次')`), true, '应说明线下修改回填原批次');

  const inputExists = await page.evaluate(`!!document.querySelector('.pool-standardized-import input[type="file"]')`);
  assert.equal(inputExists, true, '导入按钮内应有真实文件选择框');
  const doc = await page.send('DOM.getDocument', { depth: 0 });
  const input = await page.send('DOM.querySelector', {
    nodeId: doc.root.nodeId,
    selector: '.pool-standardized-import input[type="file"]',
  });
  await page.send('DOM.setFileInputFiles', { nodeId: input.nodeId, files: [fixture] });
  await until(`document.body.innerText.includes('确认回填当前批次')`, '选择文件后应出现确认框');
  assert.equal(importCalls, 0, '用户确认前不得发送回填请求');
  assert.equal(await page.evaluate(`document.body.innerText.includes('IMP-MOCK-101')`), true);
  assert.equal(await page.evaluate(`document.body.innerText.includes('不会自动入库')`), true);

  await page.evaluate(`[...document.querySelectorAll('.ant-modal-confirm button')]
    .find(b => b.textContent.includes('确认回填')).click()`);
  await until(`document.body.innerText.includes('回填完成：1 行、2 个单元格已更新')`, '未显示回填结果');
  await until(`document.body.innerText.includes('自动校验 0 个问题')`, '未显示自动校验结果');
  await until(`document.querySelector('.ant-message')?.textContent.includes('目标批次 IMP-MOCK-101')`, '结果提示未标明目标批次');
  await until(`document.body.innerText.includes('线下修改已回填')`, '回填后未刷新当前批次数据');
  assert.equal(importCalls, 1, '只应调用一次原批次回填接口');
  assert.equal(forbiddenWrites.length, 0, `不得误走新建批次、入库或其他写接口：${JSON.stringify(forbiddenWrites)}`);
  await page.screenshot('pool-standardized-import-success.png');

  await page.evaluate(`document.querySelector('.pool-chip').click()`);
  await until(`[...document.querySelectorAll('.ant-card-head-title')].some(e => e.textContent.includes('全部批次'))`, '未切到全部批次');
  assert.equal(await page.evaluate(`${importButton}?.disabled`), true, '全部批次应禁用导入修改版');

  await page.evaluate(`[...document.querySelectorAll('.pool-chip')].find(c => c.textContent.includes('IMP-MOCK-102')).click()`);
  await until(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-102')`, '未切到已入库批次');
  assert.equal(await page.evaluate(`${importButton}?.disabled`), true, '已入库批次应禁用导入修改版');
  assert.equal(importCalls, 1, '禁用状态切换不应再次发起回填');
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  console.log('Pool standardized import UI passed: confirmation gates one intercepted same-batch write, refreshes data, and disables all/imported batches.');
}, { port: 9234 });
