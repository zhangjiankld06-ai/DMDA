// 设备全景与知识中心浏览器冒烟：全部 API 均由 CDP 接管，写请求绝不进入真实后端。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5173/';

await withPage(async (page) => {
  const writes = [];
  const searches = [];
  const documents = [];
  const cases = [];
  const overview = {
    equipment: {
      id: 101,
      equipmentCode: 'EQ-P-101',
      equipmentName: '原油泵 P-101',
      specialty: '动设备',
      tagNumber: 'P-101',
      grade: 'A',
      status: '运行',
    },
    externalMappings: [
      { id: 1, sourceSystem: 'ERP', externalEquipmentCode: 'ERP-000101', mappingMetadataJson: '{"plant":"D1"}', enabled: true },
      { id: 2, sourceSystem: 'DCS', externalEquipmentCode: 'DCS-P101', mappingMetadataJson: null, enabled: false },
    ],
  };
  const publishedCitations = [
    {
      citationId: 71, documentId: 12, pageNo: 8,
      excerpt: '转子不对中时，应停机检查联轴器与基础螺栓。',
      score: 3, version: 2, sourceType: 'DOCUMENT',
    },
    {
      citationId: 22, documentId: null, pageNo: null,
      excerpt: '泵振动升高，检查联轴器后复测振动，运行恢复正常。',
      score: 2, version: null, sourceType: 'CASE',
      sourceStatus: 'NO_DOCUMENT_SOURCE', sourceMessage: '无文档来源',
      title: '已发布：泵振动处置',
    },
  ];

  page.onRequest(async ({ url, method, body, fulfill }) => {
    if (!url.includes('/api/')) return false;
    const parsed = new URL(url);
    const p = parsed.pathname;
    const isWrite = ['POST', 'PUT', 'PATCH', 'DELETE'].includes(method);
    if (isWrite) writes.push({ path: p, method, body });
    let response = [];

    if (p === '/api/ledger/drafts' && method === 'GET') {
      response = [];
    } else if (p === '/api/agent/session' && method === 'POST') {
      response = { sessionId: 'knowledge-ui-test' };
    } else if (p === '/api/platform/equipment/101/overview' && method === 'GET') {
      response = overview;
    } else if (p === '/api/knowledge/cases/search' && method === 'GET') {
      searches.push({ equipmentId: parsed.searchParams.get('equipmentId'), query: parsed.searchParams.get('query'), limit: parsed.searchParams.get('limit') });
      response = publishedCitations;
    } else if (p === '/api/ledger/attachments/upload' && method === 'POST') {
      response = { id: 901, fileName: '泵检修记录.txt', kind: 'other', duplicated: false };
    } else if (p === '/api/knowledge/documents' && method === 'POST') {
      const request = JSON.parse(body);
      const value = {
        id: 31, attachmentId: request.attachmentId, equipmentId: request.equipmentId,
        docType: request.docType || null, title: request.title, version: 1,
        source: 'ATTACHMENT', applicableScope: null, permissionScope: 'EXPERT',
        reviewStatus: 'PENDING', reviewerId: null, reviewedAt: null,
        parseStatus: 'PARSED', parseError: null, createdBy: 'test-expert',
        createdAt: '2026-12-06T10:00:00', updatedAt: '2026-12-06T10:00:00',
      };
      documents.push(value);
      response = value;
    } else if (p === '/api/knowledge/documents/31/review' && method === 'POST') {
      documents[0] = { ...documents[0], reviewStatus: 'REVIEWED', reviewerId: 'test-reviewer', reviewedAt: '2026-12-06T10:01:00' };
      response = documents[0];
    } else if (p === '/api/knowledge/documents/31/publish' && method === 'POST') {
      documents[0] = { ...documents[0], reviewStatus: 'PUBLISHED', updatedAt: '2026-12-06T10:02:00' };
      response = documents[0];
    } else if (p === '/api/knowledge/documents/31/citations' && method === 'GET') {
      response = [{ citationId: 311, documentId: 31, pageNo: 3, excerpt: '检修后盘车灵活，密封无泄漏。', score: 0, version: 1, sourceType: 'DOCUMENT' }];
    } else if (p === '/api/knowledge/cases' && method === 'POST') {
      const request = JSON.parse(body);
      const value = {
        id: 41, equipmentType: request.equipmentType, equipmentId: request.equipmentId,
        title: request.title, symptom: request.symptom, faultPart: request.faultPart || null,
        cause: request.cause || null, inspectionProcess: request.inspectionProcess || null,
        action: request.action || null, repairResult: request.repairResult || null,
        permissionScope: 'EXPERT', sourceDocumentId: request.sourceDocumentId || null,
        sourcePageNo: request.sourcePageNo || null, sourceVersion: null,
        sourceAnomalyId: null, sourceDraftId: null, reviewStatus: 'PENDING',
        reviewerId: null, reviewedAt: null, createdBy: 'test-expert',
        createdAt: '2026-12-06T10:03:00', updatedAt: '2026-12-06T10:03:00',
      };
      cases.push(value);
      response = value;
    } else if (p === '/api/knowledge/cases/41/review' && method === 'POST') {
      cases[0] = { ...cases[0], reviewStatus: 'PUBLISHED', reviewerId: 'test-reviewer', reviewedAt: '2026-12-06T10:04:00' };
      response = cases[0];
    }

    // 包括未知写接口在内，所有请求都在这里返回假响应，绝不 cont 到 8080。
    await fulfill(response);
    return true;
  });

  const until = async (expression, label, tries = 70) => {
    for (let i = 0; i < tries; i += 1) {
      if (await page.evaluate(expression)) return;
      await page.wait(150);
    }
    throw new Error(`${label}；${await page.evaluate('document.body.innerText.slice(-5000)')}`);
  };
  const setValue = async (selector, value) => {
    await page.evaluate(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)});
      if (!el) throw new Error('找不到输入控件：' + ${JSON.stringify(selector)});
      const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, ${JSON.stringify(String(value))});
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
    })()`);
  };
  const clickButton = async (text, scope = 'document') => {
    await page.evaluate(`(() => {
      const root = ${scope};
      const button = [...root.querySelectorAll('button')].find(b => b.textContent.trim() === ${JSON.stringify(text)});
      if (!button) throw new Error('找不到按钮：' + ${JSON.stringify(text)});
      button.click();
    })()`);
  };
  const openMenu = async (key) => {
    await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-${key}"]').click()`);
    await page.wait(250);
  };

  await page.send('Page.navigate', { url: pageUrl });
  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 11`, '菜单未加载');

  // 设备全景只展示受限 DTO 中的主对象和外部编码映射。
  await openMenu('equipment-overview');
  await until(`document.querySelector('.page-title')?.textContent === '设备全景'`, '设备全景入口不存在');
  await setValue('.equipment-overview-id input', 101);
  await clickButton('查询设备');
  await until(`document.querySelector('.equipment-overview')?.textContent.includes('原油泵 P-101')`, '设备主对象未展示');
  const overviewText = await page.evaluate(`document.querySelector('.equipment-overview').innerText`);
  assert.ok(overviewText.includes('EQ-P-101'));
  assert.ok(overviewText.includes('ERP-000101'));
  assert.ok(overviewText.includes('DCS-P101'));
  assert.ok(overviewText.includes('停用'));
  assert.equal(overviewText.includes('companyCode'), false, '不得展示受限 DTO 之外的主数据字段');
  await page.screenshot('equipment-overview-wide.png');

  // 新增案例只提交业务正文和来源字段，响应默认待审核。
  await openMenu('know');
  await until(`document.querySelector('.page-title')?.textContent === '知识中心'`, '知识中心未打开');
  await setValue('.knowledge-equipment-id input', 101);
  await clickButton('新增案例');
  await until(`!!document.querySelector('.knowledge-case-editor')`, '案例编辑器未打开');
  assert.ok(await page.evaluate(`document.querySelector('.knowledge-case-editor').innerText.includes('待审核')`));
  await setValue('#case_title', '待审核：机封泄漏');
  await setValue('#case_equipmentType', '离心泵');
  await setValue('#case_symptom', '机封处出现滴漏');
  assert.ok(await page.evaluate(`document.querySelector('.knowledge-case-editor').innerText.includes('无文档来源')`));
  await clickButton('提交待审核案例', `document.querySelector('.knowledge-case-editor')`);
  await until(`document.querySelector('.knowledge-case-table')?.textContent.includes('待审核：机封泄漏')`, '新案例未进入案例列表');
  const createCase = writes.find(w => w.path === '/api/knowledge/cases');
  assert.ok(createCase, '应调用案例新增接口');
  const casePayload = JSON.parse(createCase.body);
  assert.equal(casePayload.equipmentId, 101);
  assert.equal(casePayload.title, '待审核：机封泄漏');
  assert.equal(casePayload.sourceDocumentId, null);
  assert.equal(casePayload.sourcePageNo, null);
  assert.equal('reviewStatus' in casePayload, false, '浏览器不得指定审核状态');
  assert.equal('reviewerId' in casePayload, false, '浏览器不得指定审核人');
  assert.equal('sourceVersion' in casePayload, false, '浏览器不得指定来源版本');

  // 检索结果由后端保证已发布；无文档来源的案例必须明确标识。
  await setValue('.knowledge-query-input', '振动');
  await clickButton('检索已发布知识');
  await until(`document.querySelectorAll('.ant-drawer-open .citation-item').length === 2`, '检索引用抽屉未显示两条结果');
  assert.deepEqual(searches.at(-1), { equipmentId: '101', query: '振动', limit: '10' });
  const citationText = await page.evaluate(`document.querySelector('.ant-drawer-open').innerText`);
  assert.ok(citationText.includes('第 8 页'));
  assert.ok(citationText.includes('版本 v2'));
  assert.ok(citationText.includes('无文档来源'));
  assert.ok(citationText.includes('依据原文'));
  await page.evaluate(`document.querySelector('.ant-drawer-open .ant-drawer-close').click()`);
  await until(`document.querySelectorAll('.ant-drawer-open').length === 0`, '引用抽屉未关闭');
  const caseListText = await page.evaluate(`document.querySelector('.knowledge-case-table').innerText`);
  assert.ok(caseListText.includes('待审核'), '案例列表应保留待审核状态');
  assert.ok(caseListText.includes('已发布：泵振动处置'), '检索到的已发布案例应进入案例列表');

  // 案例审核就是发布，必须先出现明确确认，确认前不得发审核写请求。
  await page.evaluate(`(() => {
    const row = [...document.querySelectorAll('.knowledge-case-table tbody tr')].find(r => r.textContent.includes('待审核：机封泄漏'));
    [...row.querySelectorAll('button')].find(b => b.textContent.includes('审核并发布')).click();
  })()`);
  await until(`[...document.querySelectorAll('.ant-popconfirm')].some(p => p.textContent.includes('审核通过后将立即发布'))`, '案例审核确认不明确');
  assert.equal(writes.filter(w => w.path === '/api/knowledge/cases/41/review').length, 0, '确认前不得审核案例');
  await clickButton('确认审核并发布', `document.querySelector('.ant-popconfirm:not(.ant-popover-hidden)')`);
  await until(`(() => {
    const row = [...document.querySelectorAll('.knowledge-case-table tbody tr')].find(r => r.textContent.includes('待审核：机封泄漏'));
    return row?.textContent.includes('已发布');
  })()`, '案例审核后未发布');

  // 文档先复用附件上传，再登记知识；不调用识别，不修改原附件。
  await clickButton('上传登记文档');
  await until(`!!document.querySelector('.knowledge-document-modal')`, '文档登记弹窗未打开');
  await setValue('#document_title', 'P-101 检修记录');
  await page.evaluate(`(() => {
    const input = document.querySelector('.knowledge-document-upload input[type="file"]');
    const transfer = new DataTransfer();
    transfer.items.add(new File(['检修后密封无泄漏'], '泵检修记录.txt', { type: 'text/plain' }));
    input.files = transfer.files;
    input.dispatchEvent(new Event('change', { bubbles: true }));
  })()`);
  await until(`document.querySelector('.knowledge-document-modal')?.textContent.includes('泵检修记录.txt')`, '待上传文件未显示');
  await clickButton('上传并登记', `document.querySelector('.knowledge-document-modal')`);
  await until(`document.querySelector('.knowledge-document-table')?.textContent.includes('P-101 检修记录')`, '登记文档未进入文档列表');
  const uploadIndex = writes.findIndex(w => w.path === '/api/ledger/attachments/upload');
  const registerIndex = writes.findIndex(w => w.path === '/api/knowledge/documents');
  assert.ok(uploadIndex >= 0 && registerIndex > uploadIndex, '必须先上传附件再登记知识文档');
  const documentPayload = JSON.parse(writes[registerIndex].body);
  assert.deepEqual(documentPayload, { attachmentId: 901, equipmentId: 101, docType: null, title: 'P-101 检修记录' });
  assert.equal(writes.some(w => w.path.includes('/recognitions/')), false, '知识登记不得触发大模型识别');
  assert.equal(writes.some(w => ['/PUT', '/PATCH'].includes(w.method) && w.path.includes('/attachments/')), false, '不得修改原附件');

  // 文档审核与发布是两个独立动作，各有确认。
  const clickDocumentAction = async (action) => {
    await page.evaluate(`(() => {
      const row = [...document.querySelectorAll('.knowledge-document-table tbody tr')].find(r => r.textContent.includes('P-101 检修记录'));
      [...row.querySelectorAll('button')].find(b => b.textContent.trim() === ${JSON.stringify(action)}).click();
    })()`);
  };
  await clickDocumentAction('审核');
  await until(`[...document.querySelectorAll('.ant-popconfirm')].some(p => p.textContent.includes('审核后仍需单独发布'))`, '文档审核确认不明确');
  assert.equal(writes.filter(w => w.path === '/api/knowledge/documents/31/review').length, 0);
  await clickButton('确认审核', `document.querySelector('.ant-popconfirm:not(.ant-popover-hidden)')`);
  await until(`(() => {
    const row = [...document.querySelectorAll('.knowledge-document-table tbody tr')].find(r => r.textContent.includes('P-101 检修记录'));
    return row?.textContent.includes('已审核');
  })()`, '文档审核状态未更新');
  assert.equal(writes.some(w => w.path === '/api/knowledge/documents/31/publish'), false, '审核不得自动发布');

  await clickDocumentAction('发布');
  await until(`[...document.querySelectorAll('.ant-popconfirm')].some(p => p.textContent.includes('发布后将作为可检索知识来源'))`, '文档发布确认不明确');
  assert.equal(writes.filter(w => w.path === '/api/knowledge/documents/31/publish').length, 0);
  await clickButton('确认发布', `document.querySelector('.ant-popconfirm:not(.ant-popover-hidden)')`);
  await until(`(() => {
    const row = [...document.querySelectorAll('.knowledge-document-table tbody tr')].find(r => r.textContent.includes('P-101 检修记录'));
    return row?.textContent.includes('已发布');
  })()`, '文档发布状态未更新');

  await clickDocumentAction('引用');
  await until(`document.querySelectorAll('.ant-drawer-open .citation-item').length === 1`, '文档引用抽屉未打开');
  const documentCitationText = await page.evaluate(`document.querySelector('.ant-drawer-open').innerText`);
  assert.ok(documentCitationText.includes('第 3 页'));
  assert.ok(documentCitationText.includes('检修后盘车灵活'));
  await page.evaluate(`document.querySelector('.ant-drawer-open .ant-drawer-close').click()`);
  await until(`document.querySelectorAll('.ant-drawer-open').length === 0`, '文档引用抽屉未关闭');

  // 1000px 与宽屏下，新页面均不得横向挤入右侧智能体面板。
  const assertNoAgentOverlap = async (selector) => {
    const rect = await page.evaluate(`(() => {
      const page = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect();
      const element = document.querySelector(${JSON.stringify(selector)});
      const computed = getComputedStyle(element);
      const agent = document.querySelector('.agent-sider').getBoundingClientRect();
      return { right: page.right, agentLeft: agent.left, viewport: innerWidth, inline: element.style.cssText, computedRight: computed.right, transform: computed.transform };
    })()`);
    assert.ok(rect.right <= rect.agentLeft + 1, `${selector} 在 ${rect.viewport}px 下与智能体重叠：${JSON.stringify(rect)}`);
  };
  await page.send('Emulation.setDeviceMetricsOverride', { width: 1000, height: 900, deviceScaleFactor: 1, mobile: false });
  await page.wait(400);
  await assertNoAgentOverlap('.knowledge-center');
  await clickDocumentAction('引用');
  await until(`document.querySelectorAll('.ant-drawer-open .citation-item').length === 1`, '窄屏引用抽屉未打开');
  await page.wait(500);
  await assertNoAgentOverlap('.ant-drawer-open .ant-drawer-content-wrapper');
  await page.screenshot('knowledge-center-citations-1000.png');
  await page.evaluate(`document.querySelector('.ant-drawer-open .ant-drawer-close').click()`);
  await until(`document.querySelectorAll('.ant-drawer-open').length === 0`, '窄屏引用抽屉未关闭');
  await page.screenshot('knowledge-center-1000.png');
  await openMenu('equipment-overview');
  await setValue('.equipment-overview-id input', 101);
  await clickButton('查询设备');
  await until(`document.querySelector('.equipment-overview')?.textContent.includes('ERP-000101')`, '窄屏设备映射未加载');
  await assertNoAgentOverlap('.equipment-overview');
  await page.screenshot('equipment-overview-1000.png');
  await page.send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 1000, deviceScaleFactor: 1, mobile: false });
  await page.wait(300);
  await assertNoAgentOverlap('.equipment-overview');

  assert.equal(writes.some(w => w.path === '/api/agent/chat'), false, '不得调用真实或模拟 LLM 聊天');
  assert.equal(writes.some(w => w.path.includes('/promote')), false, '不得触发正式台账入库');
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  console.log('Knowledge center UI passed: restricted equipment overview, pending case, explicit review/publish confirmations, attachment reuse, published search and traceable citations.');
  console.log(`CDP intercepted ${writes.length} write requests; none reached the backend or an LLM.`);
}, { url: 'about:blank', port: 9235 });
