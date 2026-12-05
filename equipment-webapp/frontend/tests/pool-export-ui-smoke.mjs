// 标准化导出入口测试：全部 API 均为拦截假响应，不依赖或修改正式后端。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

await withPage(async (page) => {
  const issueRequests = [];
  page.onRequest(async ({ url, method, fulfill }) => {
    if (method !== 'GET' || !url.includes('/api/')) return false;
    const p = new URL(url).pathname;
    let body = [];
    if (p === '/api/ledger/templates') {
      body = [{ templateCode: 'T-MOCK', templateName: '导出测试', category: '测试' }];
    } else if (p === '/api/ledger/template-data') {
      body = [{ templateCode: 'T-MOCK', rowCount: 1, batchCount: 1, issueCount: 1 }];
    } else if (p === '/api/ledger/batches') {
      body = [{ id: 101, batchNo: 'IMP-MOCK-101', templateCode: 'T-MOCK', totalRows: 1, problemCount: 1, status: 'validated', fileName: 'mock.xlsx' }];
    } else if (p === '/api/ledger/templates/T-MOCK/rows') {
      body = { fields: ['设备编码', '设备名称'], content: [{ id: 1001, batchId: 101, batchNo: 'IMP-MOCK-101', rowNo: 2, issueCount: 1, checkStatus: 'error', data: { 设备编码: 'EQ-1', 设备名称: '测试泵' } }], total: 1 };
    } else if (p === '/api/ledger/batches/101/rows') {
      body = { content: [{ id: 1001, batchId: 101, rowNo: 2, issueCount: 1, checkStatus: 'error', data: { 设备编码: 'EQ-1', 设备名称: '测试泵' } }], total: 1 };
    } else if (p === '/api/ledger/batches/101/issues') {
      const params = new URL(url).searchParams;
      const n = Number(params.get('page') || 1);
      issueRequests.push({ page: n, rowNos: params.get('rowNos') });
      body = {
        content: n === 1
          ? [{ batchId: 101, rowNo: 2, fieldName: '设备编码', severity: '错误', message: '第一页问题' }]
          : [{ batchId: 101, rowNo: 2, fieldName: '设备名称', severity: '警告', message: '第二页问题' }],
        totalElements: 5001,
        totalPages: 2,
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

  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 11`, '菜单未加载');
  await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-pool"]').click()`);
  await until(`document.querySelector('.page-title')?.textContent === '数据池'`, '数据池未打开');
  await page.evaluate(`document.querySelector('.app-content .ant-select-selector').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))`);
  await until(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].some(o => o.textContent.includes('T-MOCK'))`, '模板选项未加载');
  await page.evaluate(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].find(o => o.textContent.includes('T-MOCK')).click()`);
  await until(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-101')`, '未默认选中单批次');

  const href = await page.evaluate(`(() => {
    const a = [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra a')]
      .find(x => x.textContent.includes('导出标准化 Excel'));
    return a?.getAttribute('href') || '';
  })()`);
  assert.ok(href.endsWith('/api/ledger/batches/101/standardized.xlsx'), `单批次下载地址错误：${href}`);
  assert.equal(await page.evaluate(`document.body.innerText.includes('线下修改，保存后点「导入修改版」回填当前批次')`), true, '应说明线下修改闭环');
  await until(`document.querySelectorAll('.app-content .pool-edit.pool-problem').length > 0`, '问题红字未加载');
  assert.equal(await page.evaluate(`document.querySelectorAll('.app-content .pool-edit.pool-problem').length`), 2,
    '第二页的问题字段也必须合并到当前行，不能只验证发起了翻页请求');
  assert.deepEqual(issueRequests, [
    { page: 1, rowNos: '2' },
    { page: 2, rowNos: '2' },
  ], '问题查询必须限定当前展示行；当前行的问题超过一页时仍须取完');

  await page.evaluate(`document.querySelector('.pool-chip').click()`);
  await until(`[...document.querySelectorAll('.ant-card-head-title')].some(e => e.textContent.includes('全部批次'))`, '未切到全部批次');
  assert.equal(await page.evaluate(`(() => {
    const b = [...document.querySelectorAll('.app-content .ant-card-head .ant-card-extra button')]
      .find(x => x.textContent.includes('导出标准化 Excel'));
    return !!b?.disabled;
  })()`), true, '全部批次应禁用导出');
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  await page.screenshot('pool-standardized-export.png');
  console.log('Pool export UI passed: single batch has the correct standardized.xlsx URL; all-batches view disables export.');
}, { port: 9231 });
