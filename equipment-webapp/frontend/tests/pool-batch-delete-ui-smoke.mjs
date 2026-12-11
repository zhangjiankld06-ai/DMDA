// 数据池批次删除：全部 API 由 CDP 接管，DELETE 校验确认体，绝不连接或修改真实数据库。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5173/';

await withPage(async (page) => {
  const deleted = new Set();
  const deleteRequests = [];
  const otherWrites = [];
  const metaRequests = { batches: 0, overview: 0 };
  let rejectImportedDelete = true;
  let delayNextDelete = false;
  const fixtures = [
    { id: 101, batchNo: 'IMP-MOCK-101', templateCode: 'T-MOCK', totalRows: 11, problemCount: 1, status: 'validated', fileName: 'current.xlsx' },
    { id: 102, batchNo: 'IMP-MOCK-102', templateCode: 'T-MOCK', totalRows: 22, problemCount: 0, status: 'validated', fileName: 'unselected.xlsx' },
    { id: 103, batchNo: 'IMP-MOCK-103', templateCode: 'T-MOCK', totalRows: 33, problemCount: 2, status: 'imported', fileName: 'imported.xlsx' },
  ];

  page.onRequest(async ({ url, method, body, fulfill }) => {
    if (!url.includes('/api/')) return false;
    const p = new URL(url).pathname;
    const deleteMatch = method === 'DELETE' && p.match(/^\/api\/ledger\/batches\/(\d+)$/);
    if (deleteMatch) {
      const id = Number(deleteMatch[1]);
      const batch = fixtures.find((item) => item.id === id);
      let payload;
      try { payload = JSON.parse(body || 'null'); } catch { payload = null; }
      const valid = batch && payload && Object.keys(payload).sort().join(',') === 'batchNo,confirm'
        && payload.batchNo === batch.batchNo && payload.confirm === true;
      if (!valid) {
        await fulfill({ message: 'DELETE 必须携带匹配 batchNo 和 confirm:true' }, 400);
        return true;
      }
      deleteRequests.push({ id, payload });
      if (id === 103 && rejectImportedDelete) {
        rejectImportedDelete = false;
        await fulfill({ message: 'Mock 400：批次号不匹配' }, 400);
        return true;
      }
      if (delayNextDelete) {
        delayNextDelete = false;
        await new Promise((resolve) => setTimeout(resolve, 800));
      }
      deleted.add(id);
      await fulfill({
        batchId: id,
        batchNo: batch.batchNo,
        batchStatus: batch.status,
        deletedStagingIssues: 2,
        deletedStagingRows: batch.totalRows,
        deletedImportLogs: 3,
        deletedImportBatches: 1,
        resetRecognitionResults: 1,
        resetPackageFiles: 1,
        resetAgentSessions: 1,
      });
      return true;
    }
    if (method !== 'GET') {
      otherWrites.push({ method, path: p, body });
      await fulfill({ message: '测试不允许其他写请求' }, 400);
      return true;
    }

    let response = [];
    if (p === '/api/ledger/templates') {
      response = [{ templateCode: 'T-MOCK', templateName: '删除测试', category: '测试' }];
    } else if (p === '/api/ledger/template-data') {
      metaRequests.overview += 1;
      const active = fixtures.filter((item) => !deleted.has(item.id));
      response = [{ templateCode: 'T-MOCK', rowCount: active.reduce((sum, item) => sum + item.totalRows, 0), batchCount: active.length, issueCount: 0 }];
    } else if (p === '/api/ledger/batches') {
      metaRequests.batches += 1;
      response = fixtures.filter((item) => !deleted.has(item.id));
    } else if (p === '/api/ledger/templates/T-MOCK/rows') {
      response = { fields: ['设备编码', '设备名称'], content: [], total: 0 };
    } else if (/^\/api\/ledger\/batches\/\d+\/rows$/.test(p)) {
      response = { content: [], totalElements: 0, totalPages: 0, number: 0 };
    } else if (/^\/api\/ledger\/batches\/\d+\/issues$/.test(p)) {
      response = { content: [], totalElements: 0, totalPages: 0, number: 0 };
    }
    await fulfill(response);
    return true;
  });

  const until = async (expression, label, tries = 60) => {
    for (let i = 0; i < tries; i += 1) {
      if (await page.evaluate(expression)) return;
      await page.wait(200);
    }
    throw new Error(`${label}；${await page.evaluate('document.body.innerText.slice(-4000)')}`);
  };
  const chip = (batchNo) => `[...document.querySelectorAll('.pool-chip')].find(c => c.textContent.includes('${batchNo}'))`;
  const deleteButton = (batchNo) => `document.querySelector('.pool-batch-delete[aria-label="删除批次 ${batchNo}"]')`;
  const confirmDelete = `(() => {
    const modals = [...document.querySelectorAll('.ant-modal-confirm')];
    const modal = modals[modals.length - 1];
    const button = [...modal.querySelectorAll('button')].find(b => b.textContent.includes('确认删除'));
    button.click();
    button.click();
  })()`;

  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 11`, '菜单未加载');
  await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-pool"]').click()`);
  await until(`document.querySelector('.page-title')?.textContent === '数据池'`, '数据池未打开');
  await page.evaluate(`document.querySelector('.app-content .ant-select-selector').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))`);
  await until(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].some(o => o.textContent.includes('T-MOCK'))`, '模板选项未加载');
  await page.evaluate(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].find(o => o.textContent.includes('T-MOCK')).click()`);
  await until(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-101')`, '未默认选中当前批次');
  await until(`!!${deleteButton('IMP-MOCK-102')}`, '具体批次缺少删除入口', 10);

  assert.equal(await page.evaluate(`document.querySelectorAll('.pool-batch-delete').length`), 3, '每个具体批次都应有删除入口');
  assert.equal(await page.evaluate(`(() => {
    const all = ${chip('全部批次')};
    return !!all?.querySelector('.pool-batch-delete');
  })()`), false, '全部批次不得显示删除图标');

  await page.evaluate(`(() => {
    const first = ${deleteButton('IMP-MOCK-102')};
    const other = ${deleteButton('IMP-MOCK-103')};
    first.click();
    first.click();
    other.click();
  })()`);
  await until(`document.body.innerText.includes('确认删除批次？')`, '未打开删除确认框');
  assert.equal(await page.evaluate(`document.querySelectorAll('.ant-modal-confirm').length`), 1,
    '入口连击相同或不同批次只能打开一个确认框');
  const cancelDialog = await page.evaluate(`document.querySelector('.ant-modal-confirm')?.innerText || ''`);
  assert.match(cancelDialog, /IMP-MOCK-102/);
  assert.match(cancelDialog, /unselected\.xlsx/);
  assert.match(cancelDialog, /22/);
  assert.match(cancelDialog, /已校验/);
  assert.equal(await page.evaluate(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-101')`), true,
    '点击删除图标不得切换批次');
  await page.evaluate(`[...document.querySelectorAll('.ant-modal-confirm button')].find(b => b.textContent.replace(/\\s/g, '') === '取消').click()`);
  await until(`!document.querySelector('.ant-modal-confirm')`, '取消后确认框未关闭');
  assert.equal(deleteRequests.length, 0, '取消删除不得发送请求');

  const batchesBeforeSuccess = metaRequests.batches;
  const overviewBeforeSuccess = metaRequests.overview;
  await page.evaluate(`${deleteButton('IMP-MOCK-102')}.click()`);
  await until(`document.body.innerText.includes('确认删除批次？')`, '未选中批次确认框未打开');
  delayNextDelete = true;
  await page.evaluate(confirmDelete);
  await until(`document.querySelectorAll('.ant-modal-confirm').length === 1`, '延迟 DELETE 期间确认框数量异常');
  await page.wait(150);
  assert.equal(deleteRequests.length, 1, '延迟 DELETE 应已发出且不能重复');
  await page.evaluate(`${deleteButton('IMP-MOCK-103')}.click()`);
  await until(`document.querySelector('.ant-message')?.textContent.includes('已有批次删除操作正在进行')`, '删除期间点击另一批次缺少可见阻止提示');
  assert.equal(await page.evaluate(`document.querySelectorAll('.ant-modal-confirm').length`), 1,
    'A 删除期间点击 B 不得产生第二个确认框');
  assert.equal(deleteRequests.length, 1, 'A 删除期间点击 B 不得产生第二个 DELETE 请求');
  await until(`document.querySelector('.ant-message')?.textContent.includes('批次 IMP-MOCK-102 已删除')`, '删除成功提示不可见');
  assert.equal(deleteRequests.length, 1, '重复点击确认只能发送一次 DELETE');
  assert.deepEqual(deleteRequests[0], { id: 102, payload: { batchNo: 'IMP-MOCK-102', confirm: true } });
  await until(`!${chip('IMP-MOCK-102')}`, '删除后批次列表未刷新');
  assert.ok(metaRequests.batches > batchesBeforeSuccess, '删除后必须刷新批次列表');
  assert.ok(metaRequests.overview > overviewBeforeSuccess, '删除后必须刷新统计');
  assert.equal(await page.evaluate(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-101')`), true,
    '删除未选中批次必须保持当前选择');

  await page.evaluate(`${deleteButton('IMP-MOCK-103')}.click()`);
  await until(`document.body.innerText.includes('确认删除批次？')`, '400 场景确认框未打开');
  await page.evaluate(confirmDelete);
  await until(`document.querySelector('.ant-message')?.textContent.includes('删除失败：Mock 400：批次号不匹配')`, '400 错误未可见');
  assert.equal(deleteRequests.length, 2, '400 请求应被测试服务端拦截并记录');
  assert.equal(await page.evaluate(`!!${chip('IMP-MOCK-103')}`), true, '400 后不得移除批次');
  assert.equal(await page.evaluate(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-101')`), true,
    '400 后必须保持当前选择');

  await page.evaluate(`${chip('IMP-MOCK-103')}.click()`);
  await until(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('IMP-MOCK-103')`, '未选中已入库批次');
  await page.evaluate(`${deleteButton('IMP-MOCK-103')}.click()`);
  await until(`document.body.innerText.includes('确认删除批次？')`, '已入库确认框未打开');
  const importedDialog = await page.evaluate(`document.querySelector('.ant-modal-confirm')?.innerText || ''`);
  assert.match(importedDialog, /IMP-MOCK-103/);
  assert.match(importedDialog, /imported\.xlsx/);
  assert.match(importedDialog, /33/);
  assert.match(importedDialog, /已入库/);
  assert.match(importedDialog, /删除不回滚正式设备\/专表数据，但删除暂存、问题和批次留痕/);
  assert.equal(await page.evaluate(`(() => {
    const modal = document.querySelector('.ant-modal-confirm');
    const warning = [...modal.querySelectorAll('div')].find(d => d.children.length === 0 && d.textContent.includes('删除不回滚正式设备/专表数据'));
    return warning ? getComputedStyle(warning).color : '';
  })()`), 'rgb(255, 77, 79)', '已入库额外提示必须为红字');
  await page.evaluate(confirmDelete);
  await until(`document.querySelector('.ant-message')?.textContent.includes('批次 IMP-MOCK-103 已删除')`, '已入库批次删除成功提示不可见');
  await until(`document.querySelector('.pool-chip.ant-tag-checkable-checked')?.textContent.includes('全部批次')`, '删除当前批次后必须回到全部批次');
  await until(`!${chip('IMP-MOCK-103')}`, '已入库批次删除后仍在列表');
  assert.equal(deleteRequests.length, 3, '已入库批次只应发送一次成功 DELETE');
  assert.deepEqual(deleteRequests.map((request) => request.payload), [
    { batchNo: 'IMP-MOCK-102', confirm: true },
    { batchNo: 'IMP-MOCK-103', confirm: true },
    { batchNo: 'IMP-MOCK-103', confirm: true },
  ]);
  assert.equal(await page.evaluate(`(() => {
    const all = ${chip('全部批次')};
    return !!all?.querySelector('.pool-batch-delete');
  })()`), false, '删除后全部批次仍不得有删除图标');
  assert.deepEqual(otherWrites, [], `不得发送其他写请求：${JSON.stringify(otherWrites)}`);
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  console.log('Pool batch delete UI passed: 3 intercepted DELETE requests (2 success + 1 HTTP 400), no other writes; rapid entry clicks create one modal, delayed DELETE blocks another modal/request, cancellation/failure/success release the guard, selection and imported warning verified.');
}, { url: pageUrl, port: 9239 });
