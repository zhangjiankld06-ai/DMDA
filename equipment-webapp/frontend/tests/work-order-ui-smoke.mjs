// 工单全流程：独立 Vite 加载当前源码，真实 Edge 点击，全部 API 由 CDP mock。
import assert from 'node:assert/strict';
import react from '@vitejs/plugin-react';
import { createServer } from 'vite';
import { fileURLToPath } from 'node:url';
import { withPage } from './helpers/edge.mjs';

const frontendDir = fileURLToPath(new URL('..', import.meta.url));
const vite = await createServer({
  root: frontendDir,
  configFile: false,
  plugins: [react()],
  logLevel: 'error',
  // 不继承项目中的 8080 代理；即使拦截失效也不会访问真实后端。
  server: { host: '127.0.0.1', port: 0 },
});

try {
  await vite.listen();
  const origin = `http://127.0.0.1:${vite.httpServer.address().port}`;
  const orders = [];
  const actionRequests = [];
  const pendingActions = new Map();
  const confirmations = [];
  const requests = [];
  const unhandledApi = [];
  const recoveries = [];
  let actionSequence = 0;
  let failNextAction = true;
  let unknownNextCreate = false;
  let recoverResolved = false;

  const addOrder = (id, device, status, title, commandId) => {
    const order = {
      sourceSystem: 'SIMULATED', externalWorkOrderId: id, deviceExternalCode: device,
      title, description: '检查机械密封', workType: 'REPAIR', professional: 'MECHANICAL',
      plannedStart: '2026-12-12T08:00:00', plannedEnd: '2026-12-12T10:00:00', attachments: [],
      standardStatus: status, remoteStatus: status, observedAt: '2026-12-11T12:00:00',
      commandId, correlationId: `COR-${id}`, createdAt: '2026-12-11T11:00:00',
    };
    const index = orders.findIndex((item) => item.externalWorkOrderId === id);
    if (index >= 0) orders[index] = order;
    else orders.unshift(order);
    return order;
  };
  addOrder('SIM-000099', 'P-999', 'CLOSED', '历史工单', 'cmd-history');

  const resultFor = (order, commandId) => ({
    commandId, externalWorkOrderId: order.externalWorkOrderId,
    standardStatus: order.standardStatus, remoteStatus: order.remoteStatus,
    observedAt: order.observedAt, correlationId: order.correlationId,
  });

  await withPage(async (page) => {
    page.onRequest(async ({ url, method, body, fulfill }) => {
      if (!url.includes('/api/')) return false;
      const parsed = new URL(url);
      const path = parsed.pathname;
      const payload = body ? JSON.parse(body) : null;
      requests.push({ method, path, payload, query: Object.fromEntries(parsed.searchParams) });

      if (method === 'GET' && path === '/api/ledger/dashboard') {
        await fulfill({ equipmentCount: 0, batchCount: 0, totalRows: 0, problemCount: 0, recentBatches: [] });
        return true;
      }
      if (method === 'GET' && [
        '/api/ledger/drafts', '/api/ledger/templates', '/api/ledger/batches',
        '/api/ledger/packages', '/api/ledger/attachments',
      ].includes(path)) {
        await fulfill([]);
        return true;
      }
      if (method === 'GET' && path === '/api/work-orders') {
        const device = parsed.searchParams.get('deviceExternalCode');
        const status = parsed.searchParams.get('standardStatus');
        await fulfill(orders.filter((order) => (!device || order.deviceExternalCode === device)
          && (!status || order.standardStatus === status)));
        return true;
      }
      const detail = path.match(/^\/api\/work-orders\/([^/]+)$/);
      if (method === 'GET' && detail) {
        const order = orders.find((item) => item.externalWorkOrderId === detail[1]);
        await fulfill(order || { message: '工单不存在' }, order ? 200 : 404);
        return true;
      }
      const sync = path.match(/^\/api\/work-orders\/([^/]+)\/sync$/);
      if (method === 'POST' && sync) {
        const order = orders.find((item) => item.externalWorkOrderId === sync[1]);
        await fulfill(order || { message: '工单不存在' }, order ? 200 : 404);
        return true;
      }
      const action = path.match(/^\/api\/work-orders\/actions\/(work_order\.[a-z]+)$/);
      if (method === 'POST' && action) {
        actionRequests.push({ tool: action[1], payload });
        if (failNextAction) {
          failNextAction = false;
          await fulfill({ message: '未知智能体工具：work_order.unknown' }, 400);
          return true;
        }
        const sequence = ++actionSequence;
        const id = `action-${sequence}`;
        const commandId = `cmd-${sequence}`;
        const args = { ...payload.args, commandId };
        const pending = {
          id, sessionId: payload.sessionId, tool: action[1], args,
          summary: `模拟操作摘要：${JSON.stringify(args)}`,
          expiresAt: '2026-12-11T13:00:00',
        };
        pendingActions.set(id, pending);
        await fulfill(pending);
        return true;
      }
      if (method === 'POST' && path === '/api/agent/actions/confirm') {
        const actionId = payload.actionId;
        const pending = pendingActions.get(actionId);
        assert.ok(pending, `confirm 前必须存在 pending：${actionId}`);
        const tool = pending.tool;
        confirmations.push({ actionId, tool, payload });
        const commandId = pending.args.commandId;
        if (tool === 'work_order.create' && unknownNextCreate) {
          unknownNextCreate = false;
          await fulfill({ actionId, tool, status: 'FAILURE', result: '工具执行失败：Simulated timeout (UNKNOWN)' });
          return true;
        }
        let id = pending.args.externalWorkOrderId;
        if (tool === 'work_order.create') id = 'SIM-000001';
        const current = orders.find((item) => item.externalWorkOrderId === id);
        const nextStatus = {
          'work_order.create': 'CREATED', 'work_order.accept': 'ACCEPTED',
          'work_order.progress': 'IN_PROGRESS', 'work_order.complete': 'COMPLETED',
          'work_order.close': 'CLOSED',
        }[tool];
        const order = addOrder(id, current?.deviceExternalCode || pending.args.deviceExternalCode,
          nextStatus, current?.title || pending.args.title, commandId);
        await fulfill({ actionId, tool, status: 'SUCCESS', result: JSON.stringify(resultFor(order, commandId)) });
        return true;
      }
      const recover = path.match(/^\/api\/work-orders\/commands\/([^/]+)\/recover$/);
      if (method === 'POST' && recover) {
        recoveries.push(recover[1]);
        if (!recoverResolved) {
          await fulfill({ commandId: recover[1], status: 'UNKNOWN', message: '工单结果仍待核查' }, 202);
          return true;
        }
        const order = addOrder('SIM-000002', 'P-102', 'CREATED', '超时核查工单', recover[1]);
        await fulfill(resultFor(order, recover[1]));
        return true;
      }

      unhandledApi.push({ method, path });
      await fulfill({ message: `未mock接口：${method} ${path}` }, 500);
      return true;
    });

    const evaluate = page.evaluate;
    const bodyText = () => evaluate('document.body.innerText');
    const until = async (check, label) => {
      for (let index = 0; index < 80; index += 1) {
        if (await check()) return;
        await page.wait(100);
      }
      throw new Error(`${label}；${(await bodyText()).slice(-5000)}`);
    };
    const click = async (selector, text, scope = '') => {
      const clicked = await evaluate(`(() => {
        const root = ${scope ? `document.querySelector(${JSON.stringify(scope)})` : 'document'};
        const el = [...(root?.querySelectorAll(${JSON.stringify(selector)}) || [])]
          .filter((node) => node.offsetParent !== null)
          .find((node) => node.textContent.replace(/\\s/g, '') === ${JSON.stringify(text)});
        if (!el) return false;
        el.click();
        return true;
      })()`);
      assert.equal(clicked, true, `找不到可点击元素：${scope} ${text}`);
    };
    const setField = async (label, value) => {
      const changed = await evaluate(`(() => {
        const input = [...document.querySelectorAll('input, textarea')].find((el) =>
          el.getAttribute('aria-label') === ${JSON.stringify(label)} && el.offsetParent !== null);
        if (!input) return false;
        const prototype = input.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
        Object.getOwnPropertyDescriptor(prototype, 'value').set.call(input, ${JSON.stringify(value)});
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.dispatchEvent(new Event('change', { bubbles: true }));
        return true;
      })()`);
      assert.equal(changed, true, `找不到输入框：${label}`);
    };
    const openDetail = async (id) => {
      const opened = await evaluate(`(() => {
        const row = [...document.querySelectorAll('.work-order-page .ant-table-row')]
          .find((el) => el.innerText.includes(${JSON.stringify(id)}));
        const button = [...(row?.querySelectorAll('button') || [])].find((el) => el.textContent.trim() === '详情');
        button?.click();
        return !!button;
      })()`);
      assert.equal(opened, true, `应能打开 ${id} 详情`);
      await until(() => evaluate(`document.querySelector('.ant-drawer')?.innerText.includes(${JSON.stringify(id)})`), '详情 Drawer');
    };
    const startAction = async (button, tool, fields) => {
      const confirmCount = confirmations.length;
      await click('button', button, '.ant-drawer');
      for (const [label, value] of Object.entries(fields)) await setField(label, value);
      await click('button', '提交待确认', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
      await until(() => evaluate(`document.querySelector('.work-order-pending')?.dataset.tool === ${JSON.stringify(tool)}`), `${tool} pending`);
      assert.equal(confirmations.length, confirmCount, `${tool} 获取 pending 时不得直接确认`);
      assert.match(await evaluate(`document.querySelector('.work-order-pending').innerText`), /commandId/);
    };
    const confirmAction = async (label = '确认执行') => {
      await click('button', label, '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
      await until(() => evaluate(`!document.querySelector('.work-order-pending')`), `${label} 完成`);
    };
    const createFields = (device = 'P-101', title = '检修原油泵') => ({
      设备编码: device, 工单标题: title, 作业内容: '检查机械密封', 工单类型: 'REPAIR', 专业: 'MECHANICAL',
    });

    await page.send('Page.navigate', { url: origin });
    await until(() => evaluate(`document.body.innerText.includes('设备智能中枢')`), '应用渲染');
    await click('.ant-menu-item, .ant-menu-title-content', '工单控制');
    await until(() => evaluate(`!!document.querySelector('.work-order-page')`), '工单控制页');
    assert.equal(await evaluate(`document.querySelector('.page-title').textContent`), '工单控制');
    assert.match(await bodyText(), /模拟适配器/);
    assert.match(await bodyText(), /SIM-000099/);

    // 列表真实查询：设备和状态参数进入 GET，重置后恢复列表。
    await setField('设备编码筛选', 'P-999');
    await evaluate(`document.querySelector('.work-order-query .ant-select-selector').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))`);
    await click('.ant-select-item-option', '已关闭');
    await click('button', '查询', '.work-order-query');
    await until(() => evaluate(`document.querySelector('.work-order-page .ant-table-row')?.innerText.includes('SIM-000099')`), '筛选列表');
    const listQueries = requests.filter((item) => item.method === 'GET' && item.path === '/api/work-orders');
    assert.ok(listQueries.length >= 2);
    assert.deepEqual(listQueries.at(-1).query, { deviceExternalCode: 'P-999', standardStatus: 'CLOSED' });
    await click('button', '重置', '.work-order-query');

    // action 的 400 错误必须可见，且不能产生 confirm。
    await click('button', '创建工单', '.work-order-page');
    for (const [label, value] of Object.entries(createFields())) await setField(label, value);
    await click('button', '提交待确认', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
    await until(async () => (await bodyText()).includes('未知智能体工具：work_order.unknown'), 'action 错误可见');
    assert.equal(confirmations.length, 0);
    await click('button', '取消', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');

    // 创建先 pending、后 confirm，只有确认后才出现模拟工单号。
    await click('button', '创建工单', '.work-order-page');
    for (const [label, value] of Object.entries(createFields())) await setField(label, value);
    await click('button', '提交待确认', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
    await until(() => evaluate(`document.querySelector('.work-order-pending')?.dataset.tool === 'work_order.create'`), '创建 pending');
    assert.equal(await evaluate(`document.querySelector('.work-order-page').innerText.includes('SIM-000001')`), false);
    assert.equal(confirmations.length, 0);
    await confirmAction();
    await until(() => evaluate(`document.querySelector('.work-order-page').innerText.includes('SIM-000001')`), '创建后显示 SIM-000001');
    assert.equal(confirmations.length, 1);

    // Drawer 中有状态 Steps、时间线和本次会话命令历史。
    await openDetail('SIM-000001');
    assert.equal(await evaluate(`document.querySelectorAll('.ant-drawer .ant-steps-item').length`), 5);
    assert.match(await evaluate(`document.querySelector('.ant-drawer').innerText`), /状态时间线/);
    assert.match(await evaluate(`document.querySelector('.ant-drawer').innerText`), /命令历史（本次会话）/);

    await startAction('接收工单', 'work_order.accept', { 接收人: 'expert-01', 接收备注: '已派工' });
    await confirmAction();
    await until(() => evaluate(`document.querySelector('.ant-drawer')?.innerText.includes('ACCEPTED')`), '接收后状态');

    await startAction('反馈进度', 'work_order.progress', { 执行反馈: '已完成检查' });
    await confirmAction();
    await until(() => evaluate(`document.querySelector('.ant-drawer')?.innerText.includes('IN_PROGRESS')`), '反馈后状态');

    await startAction('完工', 'work_order.complete', { 完工结果: '检修完成', 验收备注: '验收通过' });
    await confirmAction();
    await until(() => evaluate(`document.querySelector('.ant-drawer')?.innerText.includes('COMPLETED')`), '完工后状态');

    // 关闭已经拿到 pending，但完整工单号不符时绝不能提交 confirm。
    await startAction('关闭工单', 'work_order.close', { 关闭说明: '已完成归档' });
    const beforeWrongClose = confirmations.length;
    await setField('关闭工单号核对', 'SIM-WRONG');
    await click('button', '确认关闭', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
    await until(async () => (await bodyText()).includes('工单号不一致，未提交确认'), '关闭号不符提示');
    assert.equal(confirmations.length, beforeWrongClose, '关闭工单号不符不得提交');
    await setField('关闭工单号核对', 'SIM-000001');
    await confirmAction('确认关闭');
    await until(() => evaluate(`document.querySelector('.ant-drawer')?.innerText.includes('CLOSED')`), '关闭后状态');

    const beforeSync = confirmations.length;
    await click('button', '同步状态', '.ant-drawer');
    await until(async () => (await bodyText()).includes('状态同步成功：SIM-000001'), '状态同步');
    assert.equal(confirmations.length, beforeSync, '同步是只读操作，不得走 confirm');
    await evaluate(`document.querySelector('.ant-drawer-close').click()`);

    // 第二次创建模拟超时：UNKNOWN 显示待核查；202 不是成功，200 才关联结果。
    unknownNextCreate = true;
    await click('button', '创建工单', '.work-order-page');
    for (const [label, value] of Object.entries(createFields('P-102', '超时核查工单'))) await setField(label, value);
    await click('button', '提交待确认', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
    await until(() => evaluate(`document.querySelector('.work-order-pending')?.dataset.tool === 'work_order.create'`), 'UNKNOWN 创建 pending');
    await confirmAction();
    await until(async () => (await bodyText()).includes('结果待核查'), 'UNKNOWN 结果待核查');
    assert.equal((await bodyText()).includes('创建工单成功：SIM-000002'), false);
    assert.equal(await evaluate(`document.querySelector('.work-order-page').innerText.includes('SIM-000002')`), false);

    await click('button', '恢复核查（只读）', '.work-order-page');
    await until(() => recoveries.length === 1, '第一次恢复核查');
    await until(async () => (await bodyText()).includes('结果仍待核查'), '202 仍待核查');
    assert.equal((await bodyText()).includes('恢复核查完成'), false, '202 不得当作成功');
    recoverResolved = true;
    await click('button', '恢复核查（只读）', '.work-order-page');
    await until(async () => (await bodyText()).includes('恢复核查完成：SIM-000002'), '恢复核查关联结果');

    // 无删除/作废入口；浏览器不能提供 commandId，confirm 只能提交会话和 actionId。
    const forbiddenButtons = await evaluate(`[...document.querySelectorAll('button')].map((b) => b.textContent.trim()).filter((t) => t.includes('删除') || t.includes('作废'))`);
    assert.deepEqual(forbiddenButtons, []);
    const transitionContracts = {
      'work_order.accept': { remoteStatus: 'CREATED', parameters: ['assignee', 'comment'] },
      'work_order.progress': { remoteStatus: 'ACCEPTED', parameters: ['feedback', 'progressPercent'] },
      'work_order.complete': { remoteStatus: 'IN_PROGRESS', parameters: ['acceptanceComment', 'actualFinish', 'result'] },
      'work_order.close': { remoteStatus: 'COMPLETED', parameters: ['closeComment'] },
    };
    for (const item of actionRequests) {
      assert.deepEqual(Object.keys(item.payload).sort(), ['args', 'sessionId']);
      assert.equal(Object.hasOwn(item.payload.args, 'commandId'), false, 'commandId 必须由服务端生成');
      if (item.tool === 'work_order.create') {
        assert.deepEqual(Object.keys(item.payload.args).sort(), [
          'attachments', 'description', 'deviceExternalCode', 'plannedEnd',
          'plannedStart', 'professional', 'title', 'workType',
        ]);
        continue;
      }
      const contract = transitionContracts[item.tool];
      assert.ok(contract, `只允许 Controller 已注册的写工具：${item.tool}`);
      assert.equal(item.payload.args.externalWorkOrderId, 'SIM-000001');
      assert.equal(item.payload.args.expectedRemoteStatus, contract.remoteStatus);
      assert.deepEqual(Object.keys(item.payload.args.parameters).sort(), contract.parameters);
    }
    for (const item of confirmations) {
      assert.deepEqual(Object.keys(item.payload).sort(), ['actionId', 'sessionId']);
      assert.ok(actionRequests.some((actionItem) => actionItem.payload.sessionId === item.payload.sessionId
        && actionItem.tool === item.tool), 'confirm 前必须有同会话同工具 action');
    }
    assert.deepEqual(confirmations.map((item) => item.tool), [
      'work_order.create', 'work_order.accept', 'work_order.progress',
      'work_order.complete', 'work_order.close', 'work_order.create',
    ]);
    assert.equal(requests.filter((item) => item.method === 'POST' && item.path === '/api/agent/actions/confirm').length, 6);
    assert.equal(requests.some((item) => ['PUT', 'PATCH', 'DELETE'].includes(item.method)), false);
    assert.deepEqual(unhandledApi, [], '所有 API 必须由 CDP 接管，真实 API/DB 写入为 0');
    assert.deepEqual(page.errors.filter(Boolean), []);
    console.log('Work order CDP passed: query/detail/create/accept/progress/complete/close/sync/recover; pending first; close ID guard; 202 unresolved; no delete; real writes 0.');
  }, { url: 'about:blank', port: 9336 });
} finally {
  await vite.close();
}
