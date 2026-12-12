// 异常处置、审核任务与通用 pending action：所有 API 均由 CDP 接管，不依赖真实 8080、数据库或 LLM。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5183/';

await withPage(async (page) => {
  const writes = [];
  const reads = [];
  const rejectedWrites = [];
  const actionConfirmRequests = [];
  const actionCancelRequests = [];
  const actionExpiresAt = new Date(Date.now() + 60 * 60 * 1000).toISOString();
  let failNextComplete900 = true;
  const evidence = [
    {
      citationId: 'DOCUMENT-71', documentId: 12, pageNo: 8,
      excerpt: '原文：停机后检查联轴器对中与基础螺栓。', caseSummary: null,
      score: 3, version: 2, sourceType: 'DOCUMENT', sourceStatus: 'DOCUMENT', sourceMessage: null,
    },
    {
      citationId: 'CASE-23', documentId: 12, pageNo: 8,
      excerpt: '原文：历史上发现联轴器不对中，重新对中后恢复。',
      caseSummary: '历史案例摘要：泵振动升高，检查联轴器并重新对中。',
      score: 2, version: 2, sourceType: 'CASE', sourceStatus: 'DOCUMENT', sourceMessage: null,
      title: 'P-101 历史振动处置案例',
    },
  ];
  const anomaly = (id, description) => ({
    id, eventNo: `ANOM-${id}`, equipmentId: 7, description, source: 'MANUAL',
    status: 'REGISTERED', createdBy: 'expert-01',
    createdAt: '2026-12-06T10:00:00', updatedAt: '2026-12-06T10:00:00',
  });
  const report = (id, anomalyId, status) => ({
    id, anomalyId, summary: status === 'COMPLETED' ? '依据已发布资料，建议安排停机检查。' : null,
    evidenceJson: status === 'COMPLETED' ? JSON.stringify(evidence) : '[]',
    confidenceNote: status === 'COMPLETED' ? '基于本次已发布证据生成，仍需专业人员审核' : '未生成故障诊断',
    modelVersion: status === 'COMPLETED' ? 'deepseek-test-v1' : null,
    status, failureReason: status === 'MODEL_OUTPUT_REJECTED' ? '引用未通过校验' : null,
    createdAt: '2026-12-06T10:01:00', updatedAt: '2026-12-06T10:01:00',
  });
  const advice = (id, version, reviewStatus, content) => ({
    id, analysisId: 51, content, riskNote: '需专业人员现场确认，不得直接作为正式工单。',
    citationsJson: JSON.stringify(evidence),
    ruleCheckJson: JSON.stringify({ status: 'PASSED', reviewRequired: true, checks: ['AUTHORIZED_PUBLISHED_EVIDENCE'] }),
    version, reviewStatus, createdAt: '2026-12-06T10:02:00', updatedAt: '2026-12-06T10:02:00',
  });
  const anomalies = {
    501: anomaly(501, 'P-101 振动升高'),
    601: anomaly(601, '无资料设备出现异常'),
    602: anomaly(602, '模型降级时振动升高'),
  };
  const analyses = {
    501: { status: 'REGISTERED', anomaly: anomalies[501], report: null, advice: null, evidence: [], cases: [] },
    601: { status: 'REGISTERED', anomaly: anomalies[601], report: null, advice: null, evidence: [], cases: [] },
    602: { status: 'REGISTERED', anomaly: anomalies[602], report: null, advice: null, evidence: [], cases: [] },
  };
  let drafts = [
    {
      id: 900, adviceId: 503, adviceVersion: 3, draftType: 'REPAIR_ADVICE',
      contentJson: JSON.stringify({ anomalyId: 501, eventNo: 'ANOM-501', equipmentId: 7, content: '第三版建议' }),
      status: 'DRAFT', externalReference: null, idempotencyKey: 'advice:503:version:3', lastError: null,
      executionResult: null, createdBy: 'expert-01', createdAt: '2026-12-06T10:05:00',
      updatedAt: '2026-12-06T10:05:00', completedAt: null,
    },
    {
      id: 901, adviceId: 504, adviceVersion: 1, draftType: 'REPAIR_ADVICE',
      contentJson: JSON.stringify({ anomalyId: 501, eventNo: 'ANOM-501', equipmentId: 7, content: '审核任务页既有内部草稿' }),
      status: 'DRAFT', externalReference: null, idempotencyKey: 'advice:504:version:1', lastError: '上次执行反馈失败',
      executionResult: null, createdBy: 'expert-01', createdAt: '2026-12-06T09:00:00',
      updatedAt: '2026-12-06T09:00:00', completedAt: null,
    },
  ];
  const draftVersionKeys = drafts.map(item => `${item.adviceId}:${item.adviceVersion}`);
  assert.equal(new Set(draftVersionKeys).size, drafts.length, '草稿 mock 必须遵守 adviceId+adviceVersion 唯一键');
  const tasks = [
    {
      id: 703, targetType: 'REPAIR_ADVICE', targetId: 503, reviewerId: 'expert-01', status: 'ACCEPTED',
      comment: '同意按第三版执行', version: 3, createdAt: '2026-12-06T10:03:00', updatedAt: '2026-12-06T10:04:00',
      equipmentId: 7, createdBy: 'expert-01',
    },
    {
      id: 702, targetType: 'REPAIR_ADVICE', targetId: 502, reviewerId: 'expert-01', status: 'REJECTED',
      comment: '第二版不符合现场', version: 2, createdAt: '2026-12-06T10:02:00', updatedAt: '2026-12-06T10:03:00',
      equipmentId: 7, createdBy: 'expert-01',
    },
  ];

  page.onRequest(async ({ url, method, body, fulfill }) => {
    if (!url.includes('/api/')) return false;
    const parsed = new URL(url);
    const p = parsed.pathname;
    if (['POST', 'PUT', 'PATCH', 'DELETE'].includes(method)) writes.push({ path: p, method, body });
    else reads.push({ path: p, method });

    let response = [];
    let httpStatus = 200;
    if (p === '/api/ledger/drafts' && method === 'GET') response = [];
    else if (p === '/api/analysis/anomalies' && method === 'POST') {
      const request = JSON.parse(body);
      const id = request.description.includes('无资料') ? 601 : request.description.includes('模型降级') ? 602 : 501;
      response = { ...anomalies[id], description: request.description };
      anomalies[id] = response;
      analyses[id] = { status: 'REGISTERED', anomaly: response, report: null, advice: null, evidence: [], cases: [] };
    } else if (/^\/api\/analysis\/anomalies\/\d+$/.test(p) && method === 'GET') {
      response = analyses[Number(p.split('/')[4])] || { message: '异常事件不存在' };
    } else if (/^\/api\/analysis\/anomalies\/\d+\/evidence$/.test(p) && method === 'GET') {
      response = analyses[Number(p.split('/')[4])]?.evidence || [];
    } else if (p === '/api/analysis/anomalies/501/analyze' && method === 'POST') {
      const value = advice(501, 1, 'PENDING_REVIEW', '第一版：检查联轴器和基础螺栓。');
      analyses[501] = {
        status: 'COMPLETED', report: report(51, 501, 'COMPLETED'), advice: value,
        evidence, cases: evidence.filter(item => item.sourceType === 'CASE'), message: null,
      };
      response = analyses[501];
    } else if (p === '/api/analysis/anomalies/601/analyze' && method === 'POST') {
      const value = report(611, 601, 'INSUFFICIENT_EVIDENCE');
      value.summary = '依据不足，请补充已发布的设备资料或历史案例';
      value.confidenceNote = '没有已发布知识证据，未调用模型且未生成诊断或建议';
      analyses[601] = { status: value.status, report: value, advice: null, evidence: [], cases: [], message: null };
      response = analyses[601];
    } else if (p === '/api/analysis/anomalies/602/analyze' && method === 'POST') {
      const value = report(612, 602, 'CASE_SEARCH_ONLY');
      value.summary = '请专业人员结合现场情况判断';
      value.confidenceNote = '模型不可用，仅展示已发布历史案例，不断言当前故障';
      const cases = evidence.filter(item => item.sourceType === 'CASE');
      analyses[602] = { status: value.status, report: value, advice: null, evidence: cases, cases, message: value.summary };
      response = analyses[602];
    } else if (p === '/api/review/advice/501/revise' && method === 'POST') {
      const request = JSON.parse(body);
      const value = advice(502, 2, 'PENDING_REVIEW', request.content);
      analyses[501] = { ...analyses[501], advice: value };
      response = value;
    } else if (p === '/api/review/advice/502/reject' && method === 'POST') {
      const value = { ...analyses[501].advice, reviewStatus: 'REJECTED' };
      analyses[501] = { ...analyses[501], advice: value };
      response = value;
    } else if (p === '/api/review/advice/502/revise' && method === 'POST') {
      const request = JSON.parse(body);
      const value = advice(503, 3, 'PENDING_REVIEW', request.content);
      analyses[501] = { ...analyses[501], advice: value };
      response = value;
    } else if (p === '/api/review/advice/503/accept' && method === 'POST') {
      const value = { ...analyses[501].advice, reviewStatus: 'ACCEPTED' };
      analyses[501] = { ...analyses[501], advice: value };
      response = value;
    } else if (p === '/api/review/advice/503/draft' && method === 'POST') {
      response = drafts.find(item => item.id === 900);
    } else if (p === '/api/review/drafts/900/complete' && method === 'POST') {
      if (failNextComplete900) {
        failNextComplete900 = false;
        response = { message: '执行反馈保存失败' };
        httpStatus = 500;
      } else {
        const request = JSON.parse(body);
        const current = drafts.find(item => item.id === 900);
        const completed = {
          ...current, status: 'COMPLETED', executionResult: request.executionResult,
          completedAt: '2026-12-06T10:08:00', updatedAt: '2026-12-06T10:08:00', lastError: null,
        };
        drafts = drafts.map(item => item.id === 900 ? completed : item);
        response = completed;
      }
    } else if (p === '/api/review/tasks' && method === 'GET') response = tasks;
    else if (p === '/api/review/drafts' && method === 'GET') response = drafts;
    else if (p === '/api/review/advice/503' && method === 'GET') {
      response = { advice: analyses[501].advice, anomaly: anomalies[501], report: analyses[501].report };
    } else if (p === '/api/review/drafts/901/complete' && method === 'POST') {
      const request = JSON.parse(body);
      const current = drafts.find(item => item.id === 901);
      const completed = {
        ...current, status: 'COMPLETED', executionResult: request.executionResult,
        completedAt: '2026-12-06T10:10:00', updatedAt: '2026-12-06T10:10:00', lastError: null,
      };
      drafts = drafts.map(item => item.id === 901 ? completed : item);
      response = completed;
    } else if (p === '/api/agent/chat' && method === 'POST') {
      const request = JSON.parse(body);
      const common = { sessionId: 'agent-session', currentBatchId: 1, currentTemplateCode: 'T-1', pendingProposal: null };
      if (request.message === '校验最新批次') {
        response = {
          ...common, reply: '写操作已暂存，请确认。', toolCalls: [{ name: 'validate_batch', args: { batchId: 1 }, result: '等待确认' }],
          pendingAction: {
            id: 'action-1', sessionId: 'agent-session', tool: 'validate_batch', args: { batchId: 1 },
            summary: '执行批次规则校验并保存问题明细；参数：{"batchId":1}', expiresAt: actionExpiresAt,
          },
        };
      } else if (request.message === '后续只读查询') {
        response = {
          ...common, reply: '后续只读查询完成，没有新的待确认操作。',
          toolCalls: [{ name: 'list_issues', args: { batchId: 1 }, result: '只读结果' }],
        };
      } else if (request.message === '修正数据') {
        response = {
          ...common, reply: '字段修正已暂存。', toolCalls: [],
          pendingAction: {
            id: 'action-2', sessionId: 'agent-session', tool: 'fix_row',
            args: { batchId: 1, rowNo: 15, field: '位号', value: 'P-102' },
            summary: '修正并保存数据池行字段', expiresAt: actionExpiresAt,
          },
        };
      } else {
        response = {
          ...common, reply: '模板方案与通用操作分别等待确认。', toolCalls: [],
          pendingProposal: {
            proposalId: 'proposal-1', templateCode: 'T-1', changeCount: 1,
            changes: [{ target: '设备编码', property: 'required', before: false, after: true }],
          },
          pendingAction: {
            id: 'action-3', sessionId: 'agent-session', tool: 'promote_batch', args: { batchId: 1 },
            summary: '将批次数据正式写入台账', expiresAt: actionExpiresAt,
          },
        };
      }
    } else if (p === '/api/agent/actions/confirm' && method === 'POST') {
      const request = JSON.parse(body || '{}');
      actionConfirmRequests.push(request);
      if (request.sessionId !== 'agent-session' || request.actionId !== 'action-1') {
        response = { message: '待确认操作不属于当前会话或用户' };
        httpStatus = 403;
      } else {
        assert.deepEqual(request, { sessionId: 'agent-session', actionId: 'action-1' });
        response = { actionId: 'action-1', tool: 'validate_batch', status: 'SUCCESS', result: '{"issues":0}' };
      }
    } else if (p === '/api/agent/actions/cancel' && method === 'POST') {
      const request = JSON.parse(body || '{}');
      actionCancelRequests.push(request);
      if (request.sessionId !== 'agent-session' || request.actionId !== 'action-2') {
        response = { message: '待确认操作不属于当前会话或用户' };
        httpStatus = 403;
      } else {
        assert.deepEqual(request, { sessionId: 'agent-session', actionId: 'action-2' });
        response = { actionId: 'action-2', status: 'CANCELLED' };
      }
    } else if (p === '/api/agent/proposals/confirm' && method === 'POST') {
      assert.deepEqual(JSON.parse(body || '{}'), { sessionId: 'agent-session', proposalId: 'proposal-1' });
      response = { templateCode: 'T-1', changeCount: 1 };
    } else if (p === '/api/agent/session' && method === 'POST') response = { sessionId: 'new-agent-session' };
    else if (['POST', 'PUT', 'PATCH', 'DELETE'].includes(method)) {
      rejectedWrites.push({ path: p, method, body });
      response = { message: `未声明的写请求已被拦截：${method} ${p}` };
      httpStatus = 418;
    }
    await fulfill(response, httpStatus);
    return true;
  });

  const until = async (expression, label, tries = 80) => {
    for (let i = 0; i < tries; i += 1) {
      if (await page.evaluate(expression)) return;
      await page.wait(150);
    }
    throw new Error(`${label}；${await page.evaluate('document.body.innerText.slice(-7000)')}`);
  };
  const setValue = async (selector, value) => {
    await page.evaluate(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)});
      if (!el) throw new Error('找不到输入控件：' + ${JSON.stringify(selector)});
      el.focus();
      el.select();
    })()`);
    await page.send('Input.insertText', { text: String(value) });
  };
  const clickButton = async (text, scope = 'document') => {
    await page.evaluate(`(() => {
      const root = ${scope};
      const button = [...root.querySelectorAll('button')].find(b => b.textContent.replaceAll(' ', '') === ${JSON.stringify(text)});
      if (!button) throw new Error('找不到按钮：' + ${JSON.stringify(text)} + '；可见按钮：' + [...root.querySelectorAll('button')].map(b => b.textContent).join('|'));
      button.click();
    })()`);
  };
  const openMenu = async (key) => {
    await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-${key}"]').click()`);
    await page.wait(250);
  };
  const sendAgent = async (text) => {
    await setValue('.input-row textarea', text);
    await page.evaluate(`document.querySelector('.input-row button').click()`);
  };

  await page.send('Page.navigate', { url: pageUrl });
  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length === 15`, '应保留既有菜单并包含异常处置、审核任务和工单控制');

  await openMenu('analysis');
  await until(`!!document.querySelector('.analysis-page')`, '异常处置页未加载');
  await setValue('.anomaly-equipment-id input', 7);
  await setValue('.anomaly-description textarea', 'P-101 振动升高');
  assert.equal(writes.length, 0, '登记前不得发出任何写请求');
  await clickButton('登记异常');
  await until(`document.querySelector('.analysis-page')?.textContent.includes('ANOM-501')`, '异常登记结果未展示');
  assert.equal(writes.filter(item => item.path === '/api/analysis/anomalies').length, 1);
  await clickButton('刷新证据');
  await page.wait(300);
  assert.ok(reads.some(item => item.path === '/api/analysis/anomalies/501/evidence'), '未读取异常证据');

  await clickButton('生成分析与建议');
  await until(`document.querySelector('.advice-review-card')?.textContent.includes('第一版')`, '建议正文未展示');
  assert.ok(await page.evaluate(`document.querySelector('.analysis-evidence').innerText.includes('DOCUMENT-71')`));
  assert.ok(await page.evaluate(`document.querySelector('.analysis-cases').innerText.includes('P-101 历史振动处置案例')`));
  assert.ok(await page.evaluate(`document.querySelector('.advice-review-card').innerText.includes('CASE-23')`));
  assert.ok(await page.evaluate(`document.querySelector('.analysis-report').innerText.includes('deepseek-test-v1')`));
  await page.screenshot('analysis-evidence-advice.png');

  await clickButton('修改建议');
  await setValue('.advice-revision-input', '第二版：仅检查联轴器。');
  await clickButton('提交修订');
  await until(`document.querySelector('.advice-review-card')?.textContent.includes('第二版')`, '修订版本未展示');
  assert.ok(await page.evaluate(`document.querySelector('.advice-review-card').innerText.includes('v2')`));
  await setValue('.advice-review-comment', '第二版不符合现场');
  await clickButton('驳回建议');
  await until(`document.querySelector('.advice-review-card')?.textContent.includes('REJECTED')`, '驳回状态未展示');
  await clickButton('修改建议');
  await setValue('.advice-revision-input', '第三版：停机检查联轴器并完成重新对中。');
  await clickButton('提交修订');
  await until(`document.querySelector('.advice-review-card')?.textContent.includes('第三版')`, '驳回后的新版本未展示');
  assert.ok(await page.evaluate(`document.querySelector('.advice-review-card').innerText.includes('v3')`));
  await setValue('.advice-review-comment', '同意按第三版执行');
  await clickButton('采纳建议');
  await until(`document.querySelector('.advice-review-card')?.textContent.includes('ACCEPTED')`, '采纳状态未展示');
  assert.equal(writes.some(item => item.path.endsWith('/draft')), false, '采纳不得自动生成草稿');

  await clickButton('生成内部草稿');
  await until(`document.querySelector('.business-draft-card')?.textContent.includes('advice:503:version:3')`, '内部草稿未展示');
  await setValue('.business-draft-card .draft-execution-input', '已停机检查并完成联轴器重新对中。');
  await clickButton('记录执行反馈');
  await until(`document.querySelector('.advice-review-error')?.textContent.includes('执行反馈保存失败')`, '执行反馈错误未展示');
  await clickButton('记录执行反馈');
  await until(`document.querySelector('.business-draft-card')?.textContent.includes('COMPLETED')`, '执行反馈完成状态未展示');
  assert.ok(await page.evaluate(`document.querySelector('.business-draft-card').innerText.includes('已停机检查并完成联轴器重新对中')`));

  // 无证据与模型降级只展示依据和案例，不能出现可审核的“诊断建议”。
  await setValue('.anomaly-description textarea', '无资料设备出现异常');
  await clickButton('登记异常');
  await until(`document.querySelector('.analysis-page')?.textContent.includes('ANOM-601')`, '无证据异常未登记');
  await clickButton('生成分析与建议');
  await until(`document.querySelector('.analysis-degraded')?.textContent.includes('依据不足')`, '无证据降级未明确展示');
  assert.equal(await page.evaluate(`!!document.querySelector('.advice-review-card')`), false, '无证据不得展示建议审核卡');
  await setValue('.anomaly-description textarea', '模型降级时振动升高');
  await clickButton('登记异常');
  await until(`document.querySelector('.analysis-page')?.textContent.includes('ANOM-602')`, '降级异常未登记');
  await clickButton('生成分析与建议');
  await until(`document.querySelector('.analysis-degraded')?.textContent.includes('仅展示已发布历史案例')`, '模型降级说明未展示');
  assert.ok(await page.evaluate(`document.querySelector('.analysis-cases').innerText.includes('历史案例摘要')`));
  assert.equal(await page.evaluate(`!!document.querySelector('.advice-review-card')`), false, '案例检索降级不得包装成诊断建议');

  // 审核任务从服务端重载建议、任务、草稿与错误，不只依赖上一页内存。
  await openMenu('review-tasks');
  await until(`document.querySelector('.review-task-table')?.textContent.includes('703')`, '审核任务未加载');
  assert.ok(await page.evaluate(`document.querySelector('.review-task-table').innerText.includes('v3')`));
  assert.ok(await page.evaluate(`document.querySelector('.review-draft-list').innerText.includes('上次执行反馈失败')`));
  await setValue('.draft-execution-901', '审核任务页补录：现场执行完成。');
  await clickButton('保存执行反馈', `document.querySelector('.review-draft-901')`);
  await until(`document.querySelector('.review-draft-901')?.textContent.includes('COMPLETED')`, '审核任务页执行反馈未完成');
  await page.evaluate(`(() => {
    const row = [...document.querySelectorAll('.review-task-table tbody tr')].find(row => row.textContent.includes('703'));
    [...row.querySelectorAll('button')].find(button => button.textContent.includes('查看建议')).click();
  })()`);
  await until(`document.querySelector('.review-task-detail .advice-review-card')?.textContent.includes('第三版')`, '审核任务建议详情未加载');
  assert.ok(await page.evaluate(`document.querySelector('.review-task-detail').innerText.includes('DOCUMENT-71')`));
  await page.screenshot('review-tasks-drafts.png');

  // 通用 pendingAction 只展示时不执行；确认、取消及重复操作均有可见状态。
  await sendAgent('校验最新批次');
  await until(`document.querySelector('.pending-action-card')?.textContent.includes('action-1')`, '通用待确认操作未展示');
  assert.ok(await page.evaluate(`document.querySelector('.pending-action-card').innerText.includes(${JSON.stringify(actionExpiresAt)})`));
  assert.ok(await page.evaluate(`document.querySelector('.pending-action-card').innerText.includes('batchId')`));
  assert.equal(writes.some(item => item.path === '/api/agent/actions/confirm'), false, '确认前不得调用通用执行入口');
  assert.equal(writes.some(item => item.path.includes('/validate')), false, '确认前不得直接执行批次校验');
  await sendAgent('后续只读查询');
  await until(`document.body.innerText.includes('后续只读查询完成，没有新的待确认操作')`, '后续对话未返回');
  await until(`document.querySelector('.pending-action-card')?.textContent.includes('action-1')`, '后续无 pendingAction 的响应不得清空尚未确认卡片');
  assert.equal(actionConfirmRequests.length, 0, '后续只读对话不得隐式确认保留的 action');
  await clickButton('确认执行', `document.querySelector('.pending-action-card')`);
  await until(`document.querySelector('.agent-action-status')?.textContent.includes('SUCCESS')`, '通用操作成功状态未展示');
  assert.equal(writes.filter(item => item.path === '/api/agent/actions/confirm').length, 1);
  await clickButton('确认执行', `document.querySelector('.pending-action-card')`);
  await until(`document.querySelector('.pending-action-error')?.textContent.includes('不能重复确认')`, '重复确认状态不可见');
  assert.equal(writes.filter(item => item.path === '/api/agent/actions/confirm').length, 1, '重复确认不得再次执行');
  await clickButton('取消操作', `document.querySelector('.pending-action-card')`);
  await until(`document.querySelector('.pending-action-error')?.textContent.includes('不能取消')`, '已执行操作的取消状态不可见');

  await sendAgent('修正数据');
  await until(`document.querySelector('.pending-action-card')?.textContent.includes('action-2')`, '第二个通用操作未展示');
  await clickButton('取消操作', `document.querySelector('.pending-action-card')`);
  await until(`document.querySelector('.agent-action-status')?.textContent.includes('CANCELLED')`, '通用操作取消状态未展示');
  assert.equal(writes.filter(item => item.path === '/api/agent/actions/cancel').length, 1);
  await clickButton('取消操作', `document.querySelector('.pending-action-card')`);
  await until(`document.querySelector('.pending-action-error')?.textContent.includes('不能重复取消')`, '重复取消状态不可见');
  assert.equal(writes.filter(item => item.path === '/api/agent/actions/cancel').length, 1);

  // 模板 proposal 与通用 action 同屏时仍各走各的 ID 和接口，不能互认。
  await sendAgent('模板与批次');
  await until(`document.querySelector('.pending-action-card')?.textContent.includes('action-3') && !!document.querySelector('.template-proposal')`, '两类待确认卡片未分别展示');
  await page.send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 560, deviceScaleFactor: 1, mobile: false });
  await page.wait(300);
  const footerLayout = await page.evaluate(`(() => {
    const footer = document.querySelector('.agent-footer');
    const style = getComputedStyle(footer);
    const rect = footer.getBoundingClientRect();
    return {
      maxHeight: style.maxHeight, overflowY: style.overflowY,
      clientHeight: footer.clientHeight, scrollHeight: footer.scrollHeight,
      bottom: rect.bottom, viewportHeight: innerHeight,
    };
  })()`);
  assert.notEqual(footerLayout.maxHeight, 'none', '双卡片时 footer 必须有合理最大高度');
  assert.ok(['auto', 'scroll'].includes(footerLayout.overflowY), 'footer 必须支持纵向滚动');
  assert.ok(footerLayout.scrollHeight > footerLayout.clientHeight, '560px 矮屏双卡片应产生可滚动内容');
  assert.ok(footerLayout.bottom <= footerLayout.viewportHeight + 1, 'footer 不得超出矮屏视口');
  const buttonReachability = await page.evaluate(`(() => {
    const footer = document.querySelector('.agent-footer');
    const check = (selector, text) => {
      const root = document.querySelector(selector);
      const button = [...root.querySelectorAll('button')].find(item => item.textContent.replaceAll(' ', '') === text);
      button.scrollIntoView({ block: 'nearest' });
      const rect = button.getBoundingClientRect();
      const visible = footer.getBoundingClientRect();
      return rect.top >= visible.top - 1 && rect.bottom <= visible.bottom + 1 && rect.bottom <= innerHeight + 1;
    };
    return {
      action: check('.pending-action-card', '确认执行'),
      proposal: check('.template-proposal', '确认修改'),
    };
  })()`);
  assert.deepEqual(buttonReachability, { action: true, proposal: true }, '两类确认按钮在矮屏滚动后都必须可达');
  await page.screenshot('agent-dual-actions-560.png');
  const beforeTemplateConfirm = writes.filter(item => item.path === '/api/agent/actions/confirm').length;
  await clickButton('确认修改', `document.querySelector('.template-proposal')`);
  await until(`document.body.innerText.includes('已完成模板 T-1 的修改')`, '模板方案未通过原接口确认');
  assert.equal(writes.filter(item => item.path === '/api/agent/actions/confirm').length, beforeTemplateConfirm, '模板确认不得消费通用 action');
  assert.ok(await page.evaluate(`document.querySelector('.pending-action-card').innerText.includes('action-3')`), '模板确认不得清除通用操作');
  assert.equal(writes.some(item => item.path.includes('/promote') && !item.path.startsWith('/api/agent/')), false, '不得绕过确认直接入库');
  assert.deepEqual(actionConfirmRequests, [{ sessionId: 'agent-session', actionId: 'action-1' }], '通用确认只能提交服务端原 action');
  assert.deepEqual(actionCancelRequests, [{ sessionId: 'agent-session', actionId: 'action-2' }], '通用取消只能提交服务端原 action');
  assert.equal(actionConfirmRequests.some(item => item.actionId === 'proposal-1'), false, '模板 proposal ID 不得提交到通用 action');
  assert.equal(actionCancelRequests.some(item => item.actionId === 'proposal-1'), false, '模板 proposal ID 不得用于通用取消');

  const businessWrites = writes.filter(item => item.path.startsWith('/api/analysis/') || item.path.startsWith('/api/review/'));
  const allowedBusinessWrites = new Set([
    'POST /api/analysis/anomalies', 'POST /api/analysis/anomalies/501/analyze',
    'POST /api/analysis/anomalies/601/analyze', 'POST /api/analysis/anomalies/602/analyze',
    'POST /api/review/advice/501/revise', 'POST /api/review/advice/502/reject',
    'POST /api/review/advice/502/revise', 'POST /api/review/advice/503/accept',
    'POST /api/review/advice/503/draft', 'POST /api/review/drafts/900/complete',
    'POST /api/review/drafts/901/complete',
  ]);
  assert.ok(businessWrites.every(item => allowedBusinessWrites.has(`${item.method} ${item.path}`)),
    `业务写请求必须属于当前异常、建议或内部草稿：${JSON.stringify(businessWrites)}`);
  assert.equal(writes.some(item => item.path.includes('external') || item.path.includes('work-order')), false, '不得写外部系统或正式工单');
  assert.equal(rejectedWrites.length, 0, `不应依赖未声明的写请求：${JSON.stringify(rejectedWrites)}`);
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  console.log(`Analysis/review UI passed: full versioned review loop, insufficient-evidence and case-only degradation, server draft feedback, ${businessWrites.length} intercepted business writes.`);
  console.log(`Agent pending actions passed: confirm/cancel/repeat states and template isolation; CDP intercepted ${writes.length} total writes, no real DB/LLM/8080.`);
}, { url: 'about:blank', port: 9238 });
