// 知识列表持久化与错误反馈：全部 API 由 CDP 接管，任何写请求都不会进入真实后端。
import assert from 'node:assert/strict';
import { withPage } from './helpers/edge.mjs';

const pageUrl = process.env.APP_URL || 'http://127.0.0.1:5183/';

await withPage(async (page) => {
  const writes = [];
  const events = [];
  let failNextReview = false;
  let failNextRegistration = false;
  let failNextSearch = false;
  let nextAttachmentId = 901;
  let documents = [
    {
      id: 11, attachmentId: 111, equipmentId: 101, docType: '检修报告', title: 'PENDING 检修文档',
      version: 1, source: 'ATTACHMENT', permissionScope: 'EXPERT', reviewStatus: 'PENDING',
      reviewerId: null, parseStatus: 'PARSED', parseError: null,
    },
    {
      id: 12, attachmentId: 112, equipmentId: 101, docType: '设备说明书', title: 'REVIEWED 设备说明书',
      version: 2, source: 'ATTACHMENT', permissionScope: 'EXPERT', reviewStatus: 'REVIEWED',
      reviewerId: 'expert-01', parseStatus: 'PARSED', parseError: null,
    },
    {
      id: 13, attachmentId: 113, equipmentId: 101, docType: '检验报告', title: 'PARSE_FAILED 检验报告',
      version: 1, source: 'ATTACHMENT', permissionScope: 'EXPERT', reviewStatus: 'REVIEWED',
      reviewerId: 'expert-01', parseStatus: 'PARSE_FAILED', parseError: 'PDF 第 2 页无法解析',
    },
  ];
  let cases = [
    {
      id: 21, equipmentId: 101, equipmentType: '离心泵', title: 'PENDING 机封泄漏案例',
      symptom: '机封滴漏', reviewStatus: 'PENDING', sourceDocumentId: null, sourcePageNo: null,
      sourceVersion: null, permissionScope: 'EXPERT',
    },
    {
      id: 22, equipmentId: 101, equipmentType: '离心泵', title: '已发布无来源案例',
      symptom: '泵振动升高', reviewStatus: 'PUBLISHED', sourceDocumentId: null, sourcePageNo: null,
      sourceVersion: null, permissionScope: 'EXPERT',
    },
  ];
  const overview = {
    equipment: {
      id: 101, equipmentCode: 'EQ-P-101', equipmentName: '原油泵 P-101', specialty: '动设备',
      tagNumber: 'P-101', grade: 'A', status: '运行',
    },
    externalMappings: [
      { id: 1, sourceSystem: 'ERP', externalEquipmentCode: 'ERP-000101', mappingMetadataJson: '{"plant":"D1"}', enabled: true },
    ],
  };
  const citations = [
    {
      citationId: 71, documentId: 12, pageNo: 8, excerpt: '文档来源原文：停机检查联轴器。',
      caseSummary: null, score: 3, version: 2, sourceType: 'DOCUMENT',
    },
    {
      citationId: 23, documentId: 12, pageNo: 8, excerpt: '真实来源分块原文：检查联轴器与基础螺栓。',
      caseSummary: '案例摘要：泵振动升高，历史上发现联轴器不对中。',
      score: 2, version: 2, sourceType: 'CASE', sourceStatus: 'DOCUMENT', title: '有来源文档的案例',
    },
    {
      citationId: 22, documentId: null, pageNo: null, excerpt: '案例摘要：无来源案例，仅作人工复核参考。',
      caseSummary: '案例摘要：无来源案例，仅作人工复核参考。',
      score: 1, version: null, sourceType: 'CASE', sourceStatus: 'NO_DOCUMENT_SOURCE',
      sourceMessage: '无文档来源', title: '已发布无来源案例',
    },
  ];

  page.onRequest(async ({ url, method, body, fulfill }) => {
    if (!url.includes('/api/')) return false;
    const parsed = new URL(url);
    const p = parsed.pathname;
    const isWrite = ['POST', 'PUT', 'PATCH', 'DELETE'].includes(method);
    if (isWrite) {
      writes.push({ path: p, method, body });
      events.push(`write:${p}`);
    }
    let response = [];
    let httpStatus = 200;

    if (p === '/api/ledger/drafts' && method === 'GET') response = [];
    else if (p === '/api/agent/session' && method === 'POST') response = { sessionId: 'knowledge-ui-test' };
    else if (p === '/api/platform/equipment/101/overview' && method === 'GET') response = overview;
    else if (p === '/api/knowledge/documents' && method === 'GET') {
      const equipmentId = Number(parsed.searchParams.get('equipmentId'));
      const status = parsed.searchParams.get('status');
      events.push(`get:documents:${equipmentId}`);
      if (equipmentId === 403) {
        response = { message: '无权限读取设备：403' };
        httpStatus = 403;
      } else {
        response = documents.filter(item => item.equipmentId === equipmentId && (!status || item.reviewStatus === status));
      }
    } else if (p === '/api/knowledge/cases' && method === 'GET') {
      const equipmentId = Number(parsed.searchParams.get('equipmentId'));
      const status = parsed.searchParams.get('status');
      events.push(`get:cases:${equipmentId}`);
      if (equipmentId === 403) {
        response = { message: '无权限读取设备：403' };
        httpStatus = 403;
      } else {
        response = cases.filter(item => item.equipmentId === equipmentId && (!status || item.reviewStatus === status));
      }
    } else if (p === '/api/knowledge/cases/search' && method === 'GET') {
      if (failNextSearch) {
        failNextSearch = false;
        response = { message: '检索服务不可用' };
        httpStatus = 500;
      } else response = citations;
    } else if (p === '/api/ledger/attachments/upload' && method === 'POST') {
      response = { id: nextAttachmentId++, fileName: '泵检修记录.txt', kind: 'other', duplicated: false };
    } else if (p === '/api/knowledge/documents' && method === 'POST') {
      if (failNextRegistration) {
        failNextRegistration = false;
        response = { message: '附件内容与知识类型不匹配' };
        httpStatus = 400;
      } else {
        const request = JSON.parse(body);
        const value = {
          id: 31, attachmentId: request.attachmentId, equipmentId: request.equipmentId,
          docType: request.docType || null, title: request.title, version: 1, source: 'ATTACHMENT',
          permissionScope: 'EXPERT', reviewStatus: 'PENDING', reviewerId: null,
          parseStatus: 'PARSED', parseError: null,
        };
        documents = [...documents, value];
        response = value;
      }
    } else if (p === '/api/knowledge/documents/11/review' && method === 'POST') {
      if (failNextReview) {
        failNextReview = false;
        response = { message: '仅 PENDING 文档可审核' };
        httpStatus = 409;
      } else {
        const current = documents.find(item => item.id === 11);
        const reviewed = { ...current, reviewStatus: 'REVIEWED', reviewerId: 'test-reviewer', title: '服务端重载：已审核检修文档' };
        documents = documents.map(item => item.id === 11 ? reviewed : item);
        response = { ...reviewed, title: 'POST 响应不应代替列表重载' };
      }
    } else if (p === '/api/knowledge/documents/12/publish' && method === 'POST') {
      const current = documents.find(item => item.id === 12);
      const published = { ...current, reviewStatus: 'PUBLISHED' };
      documents = documents.map(item => item.id === 12 ? published : item);
      response = published;
    } else if (p === '/api/knowledge/documents/12/citations' && method === 'GET') {
      response = [citations[0]];
    } else if (p === '/api/knowledge/cases' && method === 'POST') {
      const request = JSON.parse(body);
      const value = {
        id: 41, equipmentType: request.equipmentType, equipmentId: request.equipmentId,
        title: request.title, symptom: request.symptom, faultPart: request.faultPart || null,
        cause: request.cause || null, inspectionProcess: request.inspectionProcess || null,
        action: request.action || null, repairResult: request.repairResult || null,
        permissionScope: 'EXPERT', sourceDocumentId: request.sourceDocumentId || null,
        sourcePageNo: request.sourcePageNo || null, sourceVersion: null, reviewStatus: 'PENDING',
        reviewerId: null,
      };
      cases = [...cases, value];
      response = value;
    } else if (p === '/api/knowledge/cases/41/review' && method === 'POST') {
      const current = cases.find(item => item.id === 41);
      const reviewed = { ...current, reviewStatus: 'PUBLISHED', reviewerId: 'test-reviewer' };
      cases = cases.map(item => item.id === 41 ? reviewed : item);
      response = reviewed;
    }

    await fulfill(response, httpStatus);
    return true;
  });

  const until = async (expression, label, tries = 80) => {
    for (let i = 0; i < tries; i += 1) {
      if (await page.evaluate(expression)) return;
      await page.wait(150);
    }
    throw new Error(`${label}；${await page.evaluate('document.body.innerText.slice(-6000)')}`);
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
      const button = [...root.querySelectorAll('button')].find(b => b.textContent.replaceAll(' ', '') === ${JSON.stringify(text)});
      if (!button) throw new Error('找不到按钮：' + ${JSON.stringify(text)} + '；可见按钮：' + [...root.querySelectorAll('button')].map(b => b.textContent).join('|') + '；root=' + root.className);
      button.click();
    })()`);
  };
  const openMenu = async (key) => {
    await page.evaluate(`document.querySelector('.app-sider [data-menu-id$="-${key}"]').click()`);
    await page.wait(250);
  };
  const clickDocumentAction = async (title, action) => {
    await page.evaluate(`(() => {
      const row = [...document.querySelectorAll('.knowledge-document-table tbody tr')].find(r => r.textContent.includes(${JSON.stringify(title)}));
      if (!row) throw new Error('找不到文档行：' + ${JSON.stringify(title)});
      [...row.querySelectorAll('button')].find(b => b.textContent.trim() === ${JSON.stringify(action)}).click();
    })()`);
  };
  const selectFile = async (name) => {
    await page.evaluate(`(() => {
      const input = document.querySelector('.knowledge-document-upload input[type="file"]');
      const transfer = new DataTransfer();
      transfer.items.add(new File(['检修后密封无泄漏'], ${JSON.stringify(name)}, { type: 'text/plain' }));
      input.files = transfer.files;
      input.dispatchEvent(new Event('change', { bubbles: true }));
    })()`);
  };
  const assertReloadedAfter = (path) => {
    const writeIndex = events.lastIndexOf(`write:${path}`);
    assert.ok(writeIndex >= 0, `缺少写请求 ${path}`);
    const after = events.slice(writeIndex + 1);
    assert.ok(after.includes('get:documents:101'), `${path} 后应重新 GET 文档列表：${after.join(',')}`);
    assert.ok(after.includes('get:cases:101'), `${path} 后应重新 GET 案例列表：${after.join(',')}`);
  };

  await page.send('Page.navigate', { url: pageUrl });
  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 12`, '菜单未加载');

  // 受限设备全景仍只显示 DTO 字段。
  await openMenu('equipment-overview');
  await setValue('.equipment-overview-id input', 101);
  await clickButton('查询设备');
  await until(`document.querySelector('.equipment-overview')?.textContent.includes('ERP-000101')`, '设备全景未加载');
  assert.equal(await page.evaluate(`document.querySelector('.equipment-overview').innerText.includes('companyCode')`), false);

  // 选择设备后必须从服务端加载既有 PENDING / REVIEWED / PARSE_FAILED。
  await openMenu('know');
  await setValue('.knowledge-equipment-id input', 101);
  await until(`document.querySelector('.knowledge-document-table')?.textContent.includes('PENDING 检修文档')`, '既有待审核文档未从服务端加载');
  const initialDocumentText = await page.evaluate(`document.querySelector('.knowledge-document-table').innerText`);
  assert.ok(initialDocumentText.includes('REVIEWED 设备说明书'));
  assert.ok(initialDocumentText.includes('PDF 第 2 页无法解析'));
  assert.ok(initialDocumentText.includes('解析失败，不能发布'));
  assert.equal(await page.evaluate(`(() => {
    const row = [...document.querySelectorAll('.knowledge-document-table tbody tr')].find(r => r.textContent.includes('PARSE_FAILED 检验报告'));
    return [...row.querySelectorAll('button')].some(b => b.textContent.trim() === '发布');
  })()`), false, '解析失败文档不得提供发布操作');

  // 真实刷新页面后仍应保留设备上下文并从服务端恢复全部状态。
  const beforePageReload = events.filter(event => event === 'get:documents:101').length;
  await page.send('Page.reload', { ignoreCache: true });
  await until(`document.querySelectorAll('.app-sider .ant-menu-item').length >= 12`, '刷新后应用未加载');
  await openMenu('know');
  await until(`document.querySelector('.knowledge-document-table')?.textContent.includes('PENDING 检修文档')`, '真实刷新后待审核文档消失');
  assert.equal(await page.evaluate(`document.querySelector('.knowledge-equipment-id input').value`), '101', '刷新后应恢复设备上下文');
  assert.ok(events.filter(event => event === 'get:documents:101').length > beforePageReload, '真实刷新后必须重新 GET');

  // 离开再进入应保留设备并重新 GET，既有待审核文档仍可继续审核。
  const beforeReentry = events.filter(event => event === 'get:documents:101').length;
  await openMenu('logs');
  await openMenu('know');
  await until(`document.querySelector('.knowledge-document-table')?.textContent.includes('PENDING 检修文档')`, '离开再进入后待审核文档消失');
  assert.ok(events.filter(event => event === 'get:documents:101').length > beforeReentry, '重新进入页面必须重新 GET');

  // 409 状态冲突和后续成功均展示真实结果；只有成功写操作才重载。
  failNextReview = true;
  await clickDocumentAction('PENDING 检修文档', '审核');
  await clickButton('确认审核', `document.querySelector('.ant-popconfirm:not(.ant-popover-hidden)')`);
  await until(`document.querySelector('.knowledge-action-error')?.textContent.includes('仅 PENDING 文档可审核')`, '409 状态冲突未展示');
  assert.equal(events.slice(events.lastIndexOf('write:/api/knowledge/documents/11/review') + 1).includes('get:documents:101'), false, '失败写操作不得伪装成功重载');

  await clickDocumentAction('PENDING 检修文档', '审核');
  await clickButton('确认审核', `document.querySelector('.ant-popconfirm:not(.ant-popover-hidden)')`);
  await until(`document.querySelector('.knowledge-document-table')?.textContent.includes('服务端重载：已审核检修文档')`, '审核后未采用 GET 列表内容');
  assertReloadedAfter('/api/knowledge/documents/11/review');

  await clickDocumentAction('REVIEWED 设备说明书', '发布');
  await clickButton('确认发布', `document.querySelector('.ant-popconfirm:not(.ant-popover-hidden)')`);
  await until(`(() => {
    const row = [...document.querySelectorAll('.knowledge-document-table tbody tr')].find(r => r.textContent.includes('REVIEWED 设备说明书'));
    return row?.textContent.includes('已发布');
  })()`, '文档发布后未重载状态');
  assertReloadedAfter('/api/knowledge/documents/12/publish');

  // 新增与审核案例均以服务端列表为准，浏览器不提交审核字段。
  await clickButton('新增案例');
  await setValue('#case_title', '新增待审核案例');
  await setValue('#case_equipmentType', '离心泵');
  await setValue('#case_symptom', '机封处出现滴漏');
  await clickButton('提交待审核案例', `document.querySelector('.knowledge-case-editor')`);
  await until(`document.querySelector('.knowledge-case-table')?.textContent.includes('新增待审核案例')`, '新增案例后未重载');
  assertReloadedAfter('/api/knowledge/cases');
  const createCase = writes.find(w => w.path === '/api/knowledge/cases' && w.method === 'POST');
  const casePayload = JSON.parse(createCase.body);
  assert.equal(casePayload.equipmentId, 101);
  assert.equal('reviewStatus' in casePayload, false);
  assert.equal('reviewerId' in casePayload, false);
  await page.evaluate(`(() => {
    const row = [...document.querySelectorAll('.knowledge-case-table tbody tr')].find(r => r.textContent.includes('新增待审核案例'));
    [...row.querySelectorAll('button')].find(b => b.textContent.includes('审核并发布')).click();
  })()`);
  await clickButton('确认审核并发布', `document.querySelector('.ant-popconfirm:not(.ant-popover-hidden)')`);
  await until(`(() => {
    const row = [...document.querySelectorAll('.knowledge-case-table tbody tr')].find(r => r.textContent.includes('新增待审核案例'));
    return row?.textContent.includes('已发布');
  })()`, '案例审核后未重载');
  assertReloadedAfter('/api/knowledge/cases/41/review');

  // 上传只接受后端支持的 txt/docx/pdf；登记成功后重新 GET。
  await clickButton('上传登记文档');
  const accept = await page.evaluate(`document.querySelector('.knowledge-document-upload input[type="file"]').getAttribute('accept')`);
  assert.equal(accept, '.txt,.docx,.pdf');
  await setValue('#document_title', 'P-101 新检修记录');
  await selectFile('泵检修记录.txt');
  await clickButton('上传并登记', `document.querySelector('.knowledge-document-modal')`);
  await until(`document.querySelector('.knowledge-document-table')?.textContent.includes('P-101 新检修记录')`, '文档登记后未重载');
  assertReloadedAfter('/api/knowledge/documents');
  assert.equal(writes.some(w => w.path.includes('/recognitions/')), false, '不得调用大模型识别');

  // 附件上传成功但知识登记失败：保留弹窗并明确两个步骤的结果。
  failNextRegistration = true;
  await clickButton('上传登记文档');
  await setValue('#document_title', '登记失败文档');
  await selectFile('登记失败.txt');
  await clickButton('上传并登记', `document.querySelector('.knowledge-document-modal')`);
  await until(`document.querySelector('.knowledge-document-error')?.textContent.includes('附件已上传，但知识登记失败')`, '未明确展示上传成功但登记失败');
  assert.ok(await page.evaluate(`document.querySelector('.knowledge-document-error').innerText.includes('附件内容与知识类型不匹配')`));
  assert.equal(await page.evaluate(`!!document.querySelector('.knowledge-document-modal')`), true, '登记失败后应保留编辑弹窗');
  await clickButton('取消', `document.querySelector('.ant-modal-wrap:not([style*="display: none"]) .knowledge-document-modal')`);

  // 403 必须持久展示并清空上一设备列表，不能泄露旧记录或计数。
  await setValue('.knowledge-equipment-id input', 403);
  await until(`document.querySelector('.knowledge-list-error')?.textContent.includes('无权限读取设备：403')`, '列表 403 未展示');
  assert.equal(await page.evaluate(`document.querySelector('.knowledge-document-table').innerText.includes('P-101 新检修记录')`), false, '403 后不得保留上一设备记录');
  assert.ok(await page.evaluate(`document.querySelector('.ant-tabs').innerText.includes('知识文档（0）')`), '403 后文档计数必须清零');
  await setValue('.knowledge-equipment-id input', 101);
  await until(`document.querySelector('.knowledge-document-table')?.textContent.includes('P-101 新检修记录')`, '切回设备后未重新加载');

  // 检索失败展示后端错误；成功时来源原文与案例摘要分开展示。
  failNextSearch = true;
  await setValue('.knowledge-query-input', '振动');
  await clickButton('检索已发布知识');
  await until(`document.querySelector('.knowledge-action-error')?.textContent.includes('检索服务不可用')`, '检索失败未展示');
  await clickButton('检索已发布知识');
  await until(`document.querySelectorAll('.ant-drawer-open .citation-item').length === 3`, '检索引用未加载');
  const sourcedText = await page.evaluate(`(() => {
    const item = [...document.querySelectorAll('.ant-drawer-open .citation-item')].find(i => i.textContent.includes('有来源文档的案例'));
    return item.innerText;
  })()`);
  assert.ok(sourcedText.includes('来源原文'));
  assert.ok(sourcedText.includes('真实来源分块原文：检查联轴器与基础螺栓。'));
  assert.ok(sourcedText.includes('案例摘要'));
  assert.ok(sourcedText.includes('案例摘要：泵振动升高'));
  const unsourcedText = await page.evaluate(`(() => {
    const item = [...document.querySelectorAll('.ant-drawer-open .citation-item')].find(i => i.textContent.includes('已发布无来源案例'));
    return item.innerText;
  })()`);
  assert.ok(unsourcedText.includes('无文档来源'));
  assert.ok(unsourcedText.includes('案例摘要'));
  assert.equal(unsourcedText.includes('来源原文'), false, '无来源案例摘要不得冒充来源原文');
  await page.evaluate(`document.querySelector('.ant-drawer-open .ant-drawer-close').click()`);
  await until(`document.querySelectorAll('.ant-drawer-open').length === 0`, '引用抽屉未关闭');

  // 已发布文档可直接加载来源分块；1000px 抽屉不得覆盖智能体。
  await clickDocumentAction('REVIEWED 设备说明书', '引用');
  await until(`document.querySelectorAll('.ant-drawer-open .citation-item').length === 1`, '文档引用未打开');
  assert.ok(await page.evaluate(`document.querySelector('.ant-drawer-open').innerText.includes('文档来源原文')`));
  await page.evaluate(`document.querySelector('.ant-drawer-open .ant-drawer-close').click()`);
  await page.send('Emulation.setDeviceMetricsOverride', { width: 1000, height: 900, deviceScaleFactor: 1, mobile: false });
  await page.wait(400);
  await clickDocumentAction('REVIEWED 设备说明书', '引用');
  await until(`document.querySelectorAll('.ant-drawer-open .citation-item').length === 1`, '窄屏引用未打开');
  await page.wait(500);
  const drawerRect = await page.evaluate(`(() => {
    const drawer = document.querySelector('.ant-drawer-open .ant-drawer-content-wrapper').getBoundingClientRect();
    const agent = document.querySelector('.agent-sider').getBoundingClientRect();
    return { right: drawer.right, agentLeft: agent.left };
  })()`);
  assert.ok(drawerRect.right <= drawerRect.agentLeft + 1, `引用抽屉不得覆盖智能体：${JSON.stringify(drawerRect)}`);
  await page.screenshot('knowledge-center-citations-1000.png');

  assert.equal(writes.some(w => w.path === '/api/agent/chat'), false, '不得调用 LLM');
  assert.equal(writes.some(w => w.path.includes('/promote')), false, '不得触发正式台账入库');
  assert.deepEqual(page.errors.filter(Boolean), [], '浏览器不应有未捕获异常');
  console.log('Knowledge UI passed: server lists survive re-entry, writes reload GETs, 403/409/registration/search errors are visible, parse failures cannot publish, citations separate source text and case summary.');
  console.log(`CDP intercepted ${writes.length} writes; document GETs=${events.filter(e => e.startsWith('get:documents')).length}, case GETs=${events.filter(e => e.startsWith('get:cases')).length}.`);
}, { url: 'about:blank', port: 9235 });
