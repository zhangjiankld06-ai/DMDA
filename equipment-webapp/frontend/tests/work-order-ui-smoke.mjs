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
  const detailResponses = [];
  let actionSequence = 0;
  let failNextAction = true;
  let failNextSync = false;
  let failNextConfirmResult = false;
  let failNextConfirmTransport = false;
  let nextConfirmHttpError = null;
  let unknownNextCreate = false;
  let recoverResolved = false;
  let delayedDetailId = null;
  let releaseDelayedDetail = null;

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
  const nextStatusFor = (tool) => ({
    'work_order.create': 'CREATED', 'work_order.accept': 'ACCEPTED',
    'work_order.progress': 'IN_PROGRESS', 'work_order.complete': 'COMPLETED',
    'work_order.close': 'CLOSED',
  })[tool];

  await withPage(async (page) => {
    page.onRequest(async ({ url, method, body, fulfill, fail }) => {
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
        if (delayedDetailId === detail[1]) {
          delayedDetailId = null;
          await new Promise((resolve) => { releaseDelayedDetail = resolve; });
        }
        const order = orders.find((item) => item.externalWorkOrderId === detail[1]);
        detailResponses.push(detail[1]);
        await fulfill(order || { message: '工单不存在' }, order ? 200 : 404);
        return true;
      }
      const sync = path.match(/^\/api\/work-orders\/([^/]+)\/sync$/);
      if (method === 'POST' && sync) {
        if (failNextSync) {
          failNextSync = false;
          await fulfill({ message: '模拟同步失败' }, 500);
          return true;
        }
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
          id, sessionId: payload.sessionId, tool: action[1], args, status: 'PENDING',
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
        if (nextConfirmHttpError) {
          const httpError = nextConfirmHttpError;
          nextConfirmHttpError = null;
          if (httpError.status === 409) pending.status = httpError.body.pendingAction?.status || 'FAILED';
          if (httpError.status === 410) pending.status = 'EXPIRED';
          await fulfill(httpError.body, httpError.status);
          return true;
        }
        if (failNextConfirmTransport) {
          failNextConfirmTransport = false;
          await fail('TimedOut');
          return true;
        }
        if (failNextConfirmResult) {
          failNextConfirmResult = false;
          await fulfill({ actionId, tool, status: 'FAILURE', result: '工具执行失败：模拟接收失败' });
          return true;
        }
        if (tool === 'work_order.create' && unknownNextCreate) {
          unknownNextCreate = false;
          await fulfill({ actionId, tool, status: 'FAILURE', result: '工具执行失败：Simulated timeout (UNKNOWN)' });
          return true;
        }
        let id = pending.args.externalWorkOrderId;
        if (tool === 'work_order.create') id = 'SIM-000001';
        const current = orders.find((item) => item.externalWorkOrderId === id);
        const order = addOrder(id, current?.deviceExternalCode || pending.args.deviceExternalCode,
          nextStatusFor(tool), current?.title || pending.args.title, commandId);
        await fulfill({ actionId, tool, status: 'SUCCESS', result: JSON.stringify(resultFor(order, commandId)) });
        return true;
      }
      if (method === 'POST' && path === '/api/agent/actions/cancel') {
        const pending = pendingActions.get(payload.actionId);
        assert.ok(pending, `取消前必须存在 pending：${payload.actionId}`);
        if (pending.status !== 'PENDING') {
          await fulfill({
            message: '待确认操作已处理或已取消', pendingAction: { status: pending.status },
          }, 409);
          return true;
        }
        pending.status = 'CANCELLED';
        await fulfill({ actionId: payload.actionId, status: 'CANCELLED' });
        return true;
      }
      const recover = path.match(/^\/api\/work-orders\/commands\/([^/]+)\/recover$/);
      if (method === 'POST' && recover) {
        recoveries.push(recover[1]);
        if (!recoverResolved) {
          await fulfill({ commandId: recover[1], status: 'UNKNOWN', message: '工单结果仍待核查' }, 202);
          return true;
        }
        const pending = [...pendingActions.values()]
          .find((item) => item.args.commandId === recover[1]);
        assert.ok(pending, `恢复必须关联服务端 pending：${recover[1]}`);
        const id = pending.tool === 'work_order.create' ? 'SIM-000002' : pending.args.externalWorkOrderId;
        const current = orders.find((item) => item.externalWorkOrderId === id);
        const order = addOrder(id, current?.deviceExternalCode || pending.args.deviceExternalCode,
          nextStatusFor(pending.tool), current?.title || pending.args.title, recover[1]);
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
    const closeDrawer = async () => {
      await evaluate(`document.querySelector('.ant-drawer-close').click()`);
      await until(() => evaluate(`!document.querySelector('.ant-drawer-open')`), 'Drawer 关闭');
    };
    const assertDrawerFeedback = async (type, text, withRecover = false) => {
      await until(() => evaluate(`[...document.querySelectorAll('.ant-drawer-open .ant-alert-${type}')]
        .some((el) => el.innerText.includes(${JSON.stringify(text)}))`), `Drawer ${type} 反馈`);
      await page.wait(100);
      const result = await evaluate(`(() => {
        const drawer = document.querySelector('.ant-drawer-open .ant-drawer-content');
        const alert = [...(drawer?.querySelectorAll('.ant-alert-${type}') || [])]
          .find((el) => el.innerText.includes(${JSON.stringify(text)}));
        const button = ${withRecover} ? [...(alert?.querySelectorAll('button') || [])]
          .find((el) => el.textContent.trim() === '恢复核查（只读）') : null;
        const inspect = (el) => {
          if (!el) return null;
          const rect = el.getBoundingClientRect();
          const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
          return { left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom,
            width: rect.width, height: rect.height, hit: el === hit || el.contains(hit),
            disabled: !!el.disabled || el.getAttribute('aria-disabled') === 'true' };
        };
        const rect = drawer?.getBoundingClientRect();
        return { alert: inspect(alert), button: inspect(button), drawer: rect && {
          left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom,
        }, width: innerWidth, height: innerHeight };
      })()`);
      const entries = [['提示', result.alert]];
      if (withRecover) entries.push(['恢复按钮', result.button]);
      for (const [label, item] of entries) {
        assert.ok(item, `${text} 缺少${label}`);
        assert.ok(item.width > 0 && item.height > 0, `${label}应有尺寸`);
        assert.ok(item.left >= result.drawer.left && item.right <= result.drawer.right
          && item.top >= result.drawer.top && item.bottom <= result.drawer.bottom, `${label}应在 Drawer 内`);
        assert.ok(item.left >= 0 && item.top >= 0 && item.right <= result.width
          && item.bottom <= result.height, `${label}应在视口内：${JSON.stringify(item)}`);
        assert.equal(item.hit, true, `${label}不得被遮挡`);
        if (label === '恢复按钮') assert.equal(item.disabled, false, '恢复按钮不得禁用');
      }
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
    const createPending = async (title) => {
      await click('button', '创建工单', '.work-order-page');
      for (const [label, value] of Object.entries(createFields('P-103', title))) await setField(label, value);
      await click('button', '提交待确认', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
      await until(() => evaluate(`document.querySelector('.work-order-pending')?.dataset.tool === 'work_order.create'`), `${title} pending`);
      return evaluate(`document.querySelector('.work-order-pending').dataset.actionId`);
    };
    const activeModalText = () => evaluate(`document.querySelector('.ant-modal-wrap:not([style*="display: none"]) .ant-modal')?.innerText || ''`);
    const visibleRecoveryCount = () => evaluate(`[...document.querySelectorAll('button')]
      .filter((el) => el.offsetParent !== null && el.textContent.trim() === '恢复核查（只读）').length`);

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

    // A 慢 B 快：关闭 A 后其迟到响应不得覆盖 B，后续操作也只能针对 B。
    delayedDetailId = 'SIM-000099';
    await openDetail('SIM-000099');
    await until(() => releaseDelayedDetail !== null, 'A 详情请求已暂停');
    await closeDrawer();
    await openDetail('SIM-000001');
    await until(() => detailResponses.includes('SIM-000001'), 'B 详情响应');
    await until(() => evaluate(`document.querySelector('.ant-drawer-open .ant-descriptions')?.innerText.includes('P-101')`), 'B 详情渲染');
    releaseDelayedDetail();
    releaseDelayedDetail = null;
    await until(() => detailResponses.includes('SIM-000099'), 'A 迟到响应');
    await page.wait(200);
    const finalDetail = await evaluate(`document.querySelector('.ant-drawer-open').innerText`);
    assert.match(finalDetail, /SIM-000001/);
    assert.match(finalDetail, /P-101/);
    assert.doesNotMatch(finalDetail, /P-999|历史工单/);

    // Drawer 中有状态 Steps、时间线和本次会话命令历史。
    assert.equal(await evaluate(`document.querySelectorAll('.ant-drawer .ant-steps-item').length`), 5);
    assert.match(await evaluate(`document.querySelector('.ant-drawer').innerText`), /状态时间线/);
    assert.match(await evaluate(`document.querySelector('.ant-drawer').innerText`), /命令历史（本次会话）/);

    // Drawer 内业务失败必须显示在 Drawer 可见区域；修正后可重新创建新 pending。
    failNextConfirmResult = true;
    await startAction('接收工单', 'work_order.accept', { 接收人: 'expert-01', 接收备注: '已派工' });
    assert.equal(actionRequests.at(-1).payload.args.externalWorkOrderId, 'SIM-000001', '操作目标必须是当前详情 B');
    await confirmAction();
    await assertDrawerFeedback('error', '接收工单失败');
    await startAction('接收工单', 'work_order.accept', { 接收人: 'expert-01', 接收备注: '已派工' });
    await confirmAction();
    await until(() => evaluate(`[...document.querySelectorAll('.ant-drawer-open .ant-tag')].some((el) => el.textContent.includes('已接收'))`), '接收后状态');

    // confirm 传输超时：清除 pending、禁止同 action 再确认，并在 Drawer 内恢复核查。
    failNextConfirmTransport = true;
    await startAction('反馈进度', 'work_order.progress', { 执行反馈: '已完成检查' });
    const transportActionId = await evaluate(`document.querySelector('.work-order-pending').dataset.actionId`);
    const transportCommandId = pendingActions.get(transportActionId).args.commandId;
    await confirmAction();
    await assertDrawerFeedback('warning', '结果待核查', true);
    assert.match(await evaluate(`document.querySelector('.ant-drawer-open').innerText`), new RegExp(transportCommandId));
    assert.equal(await evaluate(`!!document.querySelector('.work-order-pending')`), false, '传输失败后不得保留伪 PENDING');
    assert.equal(requests.filter((item) => item.path === '/api/agent/actions/confirm'
      && item.payload?.actionId === transportActionId).length, 1, '同一 action 不得重复确认');
    const firstRecoveryCount = recoveries.length;
    await click('button', '恢复核查（只读）', '.ant-drawer-open');
    await until(() => recoveries.length === firstRecoveryCount + 1, '传输失败后的第一次恢复');
    await assertDrawerFeedback('warning', '结果仍待核查，未确认成功', true);
    assert.equal((await bodyText()).includes('恢复核查完成'), false, '202 不得当作成功');
    recoverResolved = true;
    await click('button', '恢复核查（只读）', '.ant-drawer-open');
    await until(() => evaluate(`document.querySelector('.ant-drawer-open')?.innerText.includes('恢复核查完成：SIM-000001')`), 'Drawer 内恢复完成');
    await until(() => evaluate(`[...document.querySelectorAll('.ant-drawer-open .ant-tag')].some((el) => el.textContent.includes('执行中'))`), '恢复后状态');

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
    failNextSync = true;
    await click('button', '同步状态', '.ant-drawer-open');
    await assertDrawerFeedback('error', '状态同步失败：模拟同步失败');
    await click('button', '同步状态', '.ant-drawer-open');
    await until(() => evaluate(`document.querySelector('.ant-drawer-open')?.innerText.includes('状态同步成功：SIM-000001')`), 'Drawer 内状态同步成功');
    assert.equal(confirmations.length, beforeSync, '同步是只读操作，不得走 confirm');
    await closeDrawer();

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

    recoverResolved = false;
    const pageRecoveryCount = recoveries.length;
    await click('button', '恢复核查（只读）', '.work-order-page');
    await until(() => recoveries.length === pageRecoveryCount + 1, '页面级第一次恢复核查');
    await until(async () => (await bodyText()).includes('结果仍待核查'), '202 仍待核查');
    assert.equal((await bodyText()).includes('恢复核查完成'), false, '202 不得当作成功');
    recoverResolved = true;
    await click('button', '恢复核查（只读）', '.work-order-page');
    await until(async () => (await bodyText()).includes('恢复核查完成：SIM-000002'), '恢复核查关联结果');

    // 410 是明确过期：展示服务端语义、清除 pending，并允许重新发起，不进入恢复。
    const expiredActionId = await createPending('过期工单');
    nextConfirmHttpError = { status: 410, body: { message: '待确认操作已过期' } };
    await confirmAction();
    await until(() => evaluate(`document.querySelector('.work-order-page').innerText.includes('HTTP 410')`), '410 明确错误');
    const expiredText = await evaluate(`document.querySelector('.work-order-page').innerText`);
    assert.match(expiredText, /待确认操作已过期/);
    assert.doesNotMatch(expiredText, /可能已执行|结果待核查/);
    assert.equal(await visibleRecoveryCount(), 0);
    assert.equal(await evaluate(`!!document.querySelector('.work-order-pending')`), false);

    // 403 即使响应含 UNKNOWN 字段也不是 409 恢复契约，必须展示权限语义。
    const forbiddenActionId = await createPending('权限拒绝工单');
    assert.notEqual(forbiddenActionId, expiredActionId, '410 后应能创建新 pending');
    nextConfirmHttpError = {
      status: 403,
      body: { message: '无权限确认工单', pendingAction: { status: 'UNKNOWN' } },
    };
    await click('button', '确认执行', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
    await until(async () => (await activeModalText()).includes('无权限确认工单'), '403 服务端语义');
    const forbiddenText = await activeModalText();
    assert.match(forbiddenText, /HTTP 403/);
    assert.doesNotMatch(forbiddenText, /可能已执行|结果待核查/);
    assert.equal(await visibleRecoveryCount(), 0);
    assert.equal(await evaluate(`document.querySelector('.work-order-pending')?.dataset.actionId`), forbiddenActionId);
    await click('button', '取消操作', '.ant-modal-wrap:not([style*="display: none"]) .ant-modal');
    await until(() => evaluate(`!document.querySelector('.work-order-pending')`), '403 后取消本地 pending');
    assert.equal(requests.filter((item) => item.path === '/api/agent/actions/cancel'
      && item.payload?.actionId === forbiddenActionId).length, 1, 'PENDING 的 403 操作仍应可正常取消');

    // 普通 409 是明确冲突；本地直接收尾，无需也不可能再取消终止态 pending。
    const conflictActionId = await createPending('明确冲突工单');
    nextConfirmHttpError = {
      status: 409,
      body: { message: '待确认操作已处理或已取消', pendingAction: { status: 'FAILED' } },
    };
    await confirmAction();
    await until(() => evaluate(`document.querySelector('.work-order-page').innerText.includes('HTTP 409')`), '409 页面明确冲突');
    await until(() => evaluate(`!document.querySelector('.ant-modal-wrap:not([style*="display: none"]) .ant-modal')`), '409 后确认 Modal 自动关闭');
    const conflictText = await evaluate(`document.querySelector('.work-order-page').innerText`);
    assert.match(conflictText, /待确认操作已处理或已取消/);
    assert.doesNotMatch(conflictText, /可能已执行|结果待核查/);
    assert.equal(await visibleRecoveryCount(), 0);
    assert.equal(await evaluate(`!!document.querySelector('.work-order-pending')`), false);
    assert.equal(requests.filter((item) => item.path === '/api/agent/actions/cancel'
      && item.payload?.actionId === conflictActionId).length, 0, '普通 409 后无需调用取消');

    const conflictUnknownActionId = await createPending('冲突待核查工单');
    assert.notEqual(conflictUnknownActionId, conflictActionId, '普通 409 后应可直接重新发起');
    const conflictUnknownCommandId = pendingActions.get(conflictUnknownActionId).args.commandId;
    nextConfirmHttpError = {
      status: 409,
      body: { message: '服务端命令结果仍未知', pendingAction: { status: 'UNKNOWN' } },
    };
    await confirmAction();
    await until(() => evaluate(`document.querySelector('.work-order-page').innerText.includes('服务端命令结果仍未知')`), '409 UNKNOWN 服务端语义');
    const conflictUnknownText = await evaluate(`document.querySelector('.work-order-page').innerText`);
    assert.match(conflictUnknownText, /结果待核查/);
    assert.match(conflictUnknownText, new RegExp(conflictUnknownCommandId));
    assert.doesNotMatch(conflictUnknownText, /确认请求无响应/);
    assert.equal(await visibleRecoveryCount(), 1);
    recoverResolved = false;
    const conflictRecoveryCount = recoveries.length;
    await click('button', '恢复核查（只读）', '.work-order-page');
    await until(() => recoveries.length === conflictRecoveryCount + 1, '409 UNKNOWN 恢复');
    await until(async () => (await bodyText()).includes('结果仍待核查'), '409 UNKNOWN 首次恢复仍为 202');
    recoverResolved = true;
    await click('button', '恢复核查（只读）', '.work-order-page');
    await until(async () => (await bodyText()).includes('恢复核查完成：SIM-000002'), '409 UNKNOWN 恢复完成');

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
      'work_order.create', 'work_order.accept', 'work_order.accept', 'work_order.progress',
      'work_order.complete', 'work_order.close', 'work_order.create',
      'work_order.create', 'work_order.create', 'work_order.create', 'work_order.create',
    ]);
    assert.equal(requests.filter((item) => item.method === 'POST' && item.path === '/api/agent/actions/confirm').length, 11);
    assert.equal(requests.some((item) => ['PUT', 'PATCH', 'DELETE'].includes(item.method)), false);
    assert.deepEqual(unhandledApi, [], '所有 API 必须由 CDP 接管，真实 API/DB 写入为 0');
    assert.deepEqual(page.errors.filter(Boolean), []);
    console.log('Work order CDP passed: full flow; network-only UNKNOWN; HTTP 403 cancel; ordinary 409 local close without cancel and direct restart; 410 restart; 409 UNKNOWN recovery; Drawer/detail guards; real writes 0.');
  }, { url: 'about:blank', port: 9336 });
} finally {
  await vite.close();
}
