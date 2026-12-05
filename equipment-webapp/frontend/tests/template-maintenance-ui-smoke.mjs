// 当前模板双入口维护：全部 API 均为拦截假响应，不连接或修改正式后端。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

await withPage(async (page) => {
  const maintenanceWrites = [];
  const chatRequests = [];
  const confirmRequests = [];
  const contextRequests = [];
  let chatSequence = 0;
  let delayNextChat = false;
  let releaseDelayedChat = null;

  const pack = {
    templateCode: 'T-1', templateName: '模板一', category: '测试',
    fields: [{
      id: 11, fieldId: 11, fieldUid: 'uid-11', name: '设备编码', nameNorm: '设备编码',
      dataType: 'text', required: false, maxLength: 30, regex: '', dictValues: 1,
      ruleDescription: '原规则', fieldDescription: '原说明',
    }],
    dictTotal: 1, relations: [], conditions: [], specials: [], globals: { trim_text: true },
  };
  const templates = [
    { templateCode: 'T-1', templateName: '模板一', category: '测试' },
    { templateCode: 'T-2', templateName: '模板二', category: '测试' },
  ];
  const proposal = () => ({
    proposalId: `p-${++chatSequence}`, templateCode: 'T-1', status: 'pending', changeCount: 1,
    changes: [{ type: 'field', target: '设备编码', property: 'required', before: false, after: true }],
  });

  page.onRequest(async ({ url, method, body, fulfill }) => {
    if (!url.includes('/api/')) return false;
    const p = new URL(url).pathname;
    let response = [];
    if (p === '/api/ledger/templates' && method === 'GET') {
      response = templates;
    } else if (p === '/api/ledger/template-data') {
      response = templates.map((t) => ({ ...t, rowCount: 0, batchCount: 0, issueCount: 0 }));
    } else if (p === '/api/ledger/batches') {
      response = [];
    } else if (p === '/api/ledger/rule-pack') {
      response = { ...pack, templateCode: new URL(url).searchParams.get('templateCode') };
    } else if (p === '/api/ledger/dicts') {
      response = { values: ['A'], items: [{ id: 21, fieldName: '设备编码', value: 'A' }] };
    } else if (p.endsWith('/maintenance/rules')) {
      response = { relations: [], conditions: [], specials: [] };
    } else if (p.endsWith('/maintenance') && method === 'PUT') {
      maintenanceWrites.push(JSON.parse(body));
      response = { templateCode: 'T-1', changeCount: 1, audited: true, changes: [] };
    } else if (p === '/api/agent/chat') {
      const request = JSON.parse(body);
      chatRequests.push(request);
      if (delayNextChat) {
        delayNextChat = false;
        await new Promise((resolve) => { releaseDelayedChat = resolve; });
      }
      const pending = proposal();
      response = {
        sessionId: 's1', currentTemplateCode: request.templateCode,
        reply: '我的理解：将设备编码设为必填。请确认后我再修改。',
        toolCalls: [], pendingProposal: pending,
      };
    } else if (p === '/api/agent/proposals/confirm') {
      confirmRequests.push(JSON.parse(body));
      response = { templateCode: 'T-1', changeCount: 1, audited: true, changes: [] };
    } else if (p === '/api/agent/proposals/cancel') {
      response = { cancelled: true, proposalId: 'p-cancel' };
    } else if (p === '/api/agent/template-context') {
      contextRequests.push(JSON.parse(body));
      response = { sessionId: 's1', currentTemplateCode: 'T-2' };
    } else if (p === '/api/agent/session') {
      response = { sessionId: 's-new' };
    } else if (p.includes('/rows')) {
      response = { fields: ['设备编码'], content: [], total: 0 };
    }
    await fulfill(response);
    return true;
  });

  const until = async (expression, label, tries = 70) => {
    for (let i = 0; i < tries; i += 1) {
      if (await page.evaluate(expression)) return;
      await page.wait(200);
    }
    throw new Error(`${label}；${await page.evaluate('document.body.innerText.slice(-5000)')}`);
  };
  const clickTemplate = async (code) => {
    await page.evaluate(`document.querySelector('.app-content .ant-select-selector').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))`);
    await until(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].some(o => o.textContent.includes('${code}'))`, `${code} 选项未加载`);
    await page.evaluate(`[...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option')].find(o => o.textContent.includes('${code}')).click()`);
  };

  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 11`, '菜单未加载');
  await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-pool"]').click()`);
  await until(`document.querySelector('.page-title')?.textContent === '数据池'`, '数据池未打开');
  await clickTemplate('T-1');
  await until(`[...document.querySelectorAll('.app-content button')].some(b => b.textContent.includes('维护当前模板'))`, '缺少维护当前模板入口');

  await page.evaluate(`[...document.querySelectorAll('.app-content button')].find(b => b.textContent.includes('维护当前模板')).click()`);
  await until(`document.querySelector('.ant-drawer-open')?.textContent.includes('设备编码')`, '模板维护抽屉未加载字段');
  assert.equal(await page.evaluate(`document.querySelector('.ant-drawer-open')?.textContent.includes('删除字段')`), false, '本入口不得删除字段');
  await page.evaluate(`[...document.querySelectorAll('.ant-drawer-open .ant-table-tbody a')].find(a => a.textContent.includes('编辑')).click()`);
  await until(`document.querySelector('.template-field-modal')?.textContent.includes('编辑字段：设备编码')`, '字段编辑弹窗未打开');
  assert.equal(await page.evaluate(`(() => {
    const labels = [...document.querySelectorAll('.template-field-modal .ant-form-item-label label')];
    const item = labels.find(l => l.textContent === '字段名')?.closest('.ant-form-item');
    return !!item?.querySelector('input')?.disabled;
  })()`), true, '字段名必须只读');
  await page.evaluate(`document.querySelector('.template-field-modal .ant-checkbox-wrapper').click()`);
  await page.evaluate(`[...document.querySelectorAll('.template-field-modal button')].find(b => b.textContent.includes('保存字段')).click()`);
  await until(`document.querySelectorAll('.ant-modal-open').length === 0`, '字段弹窗未关闭');
  assert.equal(maintenanceWrites.length, 1, '数据池保存应调用统一维护接口');
  assert.equal('source' in maintenanceWrites[0], false, '浏览器不得指定写入来源，后端固定记为 pool');
  assert.deepEqual(maintenanceWrites[0].changes, [{ type: 'field', fieldId: 11, required: true }], '字段名不应回传，fieldId 必须保留');

  const chatCountBefore = maintenanceWrites.length;
  await page.evaluate(`(() => {
    const el = document.querySelector('.agent-footer textarea');
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set.call(el, '把设备编码设为必填');
    el.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await page.evaluate(`document.querySelector('.agent-footer .input-row button').click()`);
  await until(`document.querySelector('.template-proposal')?.textContent.includes('设备编码')`, '智能体未显示服务端差异方案');
  assert.equal(chatRequests.at(-1).templateCode, 'T-1', '智能体请求必须携带当前模板');
  assert.equal(maintenanceWrites.length, chatCountBefore, '智能体生成方案时不得直接写模板');
  assert.equal(await page.evaluate(`document.querySelector('.template-proposal')?.textContent.includes('false')`), true, '差异应显示修改前值');
  assert.equal(await page.evaluate(`document.querySelector('.template-proposal')?.textContent.includes('true')`), true, '差异应显示修改后值');

  await page.evaluate(`[...document.querySelectorAll('.template-proposal button')].find(b => b.textContent.includes('确认修改')).click()`);
  await until(`document.querySelectorAll('.template-proposal').length === 0`, '确认后应清除待确认方案');
  assert.equal(confirmRequests.length, 1);
  assert.deepEqual(Object.keys(confirmRequests[0]).sort(), ['proposalId', 'sessionId'], '确认接口不得接收前端差异正文');
  assert.equal(maintenanceWrites.length, chatCountBefore, '浏览器确认只能调用智能体确认接口，由后端执行统一写入');

  // 旧模板响应故意延迟到切换之后才返回，不能把旧 proposal 回填到新模板。
  delayNextChat = true;
  await page.evaluate(`(() => {
    const el = document.querySelector('.agent-footer textarea');
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set.call(el, '再把设备编码设为必填');
    el.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await page.evaluate(`document.querySelector('.agent-footer .input-row button').click()`);
  for (let i = 0; i < 50 && !releaseDelayedChat; i += 1) await page.wait(100);
  assert.ok(releaseDelayedChat, '延迟聊天请求未发出');
  await clickTemplate('T-2');
  releaseDelayedChat();
  await until(`document.querySelector('.agent-sub')?.textContent.includes('T-2')`, '智能体未同步新模板');
  await page.wait(500);
  assert.equal(await page.evaluate(`document.querySelectorAll('.template-proposal').length`), 0, '切换模板后不得回填旧模板的延迟方案');
  assert.equal(contextRequests.at(-1)?.templateCode, 'T-2', '切换模板应通知后端作废旧上下文方案');
  await until(`document.querySelectorAll('.ant-drawer-open').length === 0`, '切换模板后维护抽屉应关闭');
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  await page.screenshot('template-maintenance-agent.png');
  console.log('Template maintenance UI passed: pool drawer uses whitelisted field patches; agent previews then confirms server-side proposals; template context follows selection.');
}, { port: 9232 });
