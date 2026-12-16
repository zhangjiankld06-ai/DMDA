// API 层：所有后端接口调用集中在这里
import axios from 'axios';

const api = axios.create({
  baseURL: '/api',
  timeout: 120000, // 智能体/报告生成可能较慢
});

// ==================== 设备主数据 ====================
export function fetchEquipments(params) {
  return api.get('/equipments', { params });
}
export function fetchOptions() {
  return api.get('/equipments/options');
}
export function fetchStats() {
  return api.get('/equipments/stats');
}
export function fetchDetail(id) {
  return api.get(`/equipments/${id}`);
}
export function fetchEquipmentOverview(id) {
  return api.get(`/platform/equipment/${id}/overview`);
}

export const searchArchives = (keyword, page, signal) =>
  api.get('/archives', { params: { keyword, page }, signal });
export const fetchArchive = (id, signal) => api.get(`/archives/${id}`, { signal });
export const fetchLedgerPreview = (id, signal) =>
  api.get(`/archives/${id}/ledger-preview`, { signal, timeout: 15000 });
export const fetchKnowledgePreview = (equipmentId, eventId, signal) =>
  api.get('/knowledge/extraction-preview', { params: { equipmentId, eventId }, signal, timeout: 15000 });
export const saveArchiveReview = (id, submission) => api.post(`/archives/${id}/reviews`, submission);

// ==================== 台账业务 ====================
export function uploadLedger(file, templateCode, candidates, onProgress) {
  const fd = new FormData();
  fd.append('file', file);
  // 多选只限定候选范围，绝不能把第一个候选当成强制模板。
  const forced = candidates?.length > 1 ? null : (templateCode || candidates?.[0]);
  if (forced) fd.append('templateCode', forced);
  if (candidates && candidates.length > 1) fd.append('candidates', candidates.join(','));
  return api.post('/ledger/upload', fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 300000,
    onUploadProgress: onProgress,
  });
}

// ==================== 压缩包导入 ====================
export function uploadPackage(file, onProgress) {
  const fd = new FormData();
  fd.append('file', file);
  return api.post('/ledger/packages/upload', fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 300000,
    onUploadProgress: onProgress,
  });
}
export function executePackage(id, includeUnknown = false) {
  return api.post(`/ledger/packages/${id}/execute`, null, {
    params: { includeUnknown },
    timeout: 300000,
  });
}
export function fetchPackages() {
  return api.get('/ledger/packages');
}
export function fetchPackage(id) {
  return api.get(`/ledger/packages/${id}`);
}
export function assignPackageFileTemplate(fileId, templateCode) {
  return api.post(`/ledger/packages/files/${fileId}/template`, null, { params: { templateCode } });
}

// ==================== 附件库（PDF/图片/文档） ====================
export function uploadAttachment(file, onProgress) {
  const fd = new FormData();
  fd.append('file', file);
  return api.post('/ledger/attachments/upload', fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 300000,
    onUploadProgress: onProgress,
  });
}
export function fetchAttachments() {
  return api.get('/ledger/attachments');
}
export function fetchAttachmentStats() {
  return api.get('/ledger/attachments/stats');
}
export function attachmentDownloadUrl(id) {
  return `/api/ledger/attachments/${id}/download`;
}

// ==================== 设备知识中心 ====================
export function fetchKnowledgeDocuments(equipmentId, status) {
  return api.get('/knowledge/documents', { params: { equipmentId, status: status || undefined } });
}
export function fetchKnowledgeCases(equipmentId, status) {
  return api.get('/knowledge/cases', { params: { equipmentId, status: status || undefined } });
}
export function registerKnowledgeDocument(body) {
  return api.post('/knowledge/documents', body);
}
export function reviewKnowledgeDocument(id) {
  return api.post(`/knowledge/documents/${id}/review`);
}
export function publishKnowledgeDocument(id) {
  return api.post(`/knowledge/documents/${id}/publish`);
}
export function fetchKnowledgeDocumentCitations(id) {
  return api.get(`/knowledge/documents/${id}/citations`);
}
export function createKnowledgeCase(body) {
  return api.post('/knowledge/cases', body);
}
export function reviewKnowledgeCase(id) {
  return api.post(`/knowledge/cases/${id}/review`);
}
export function searchKnowledgeCases(equipmentId, query, limit = 10) {
  return api.get('/knowledge/cases/search', { params: { equipmentId, query, limit } });
}

// ==================== 智能识别（图片/PDF → 字段 → 模板） ====================
export function recognizeAttachment(attachmentId) {
  return api.post(`/ledger/recognitions/${attachmentId}`, null, { timeout: 300000 });
}
export function fetchRecognitions() {
  return api.get('/ledger/recognitions');
}
export function fetchRecognition(id) {
  return api.get(`/ledger/recognitions/${id}`);
}
export function confirmRecognition(id, body) {
  return api.post(`/ledger/recognitions/${id}/confirm`, body);
}
export function createTemplateFromRecognition(id) {
  return api.post(`/ledger/recognitions/${id}/create-template`, null, { timeout: 300000 });
}

// ==================== 模板与规则维护 ====================
export function createTemplate(body) {
  return api.post('/ledger/templates', body);
}
export function updateTemplate(code, body) {
  return api.put(`/ledger/templates/${code}`, body);
}
export function deleteTemplate(code) {
  return api.delete(`/ledger/templates/${code}`);
}
export function addTemplateField(code, body) {
  return api.post(`/ledger/templates/${code}/fields`, body);
}
export function updateField(fieldId, body) {
  return api.put(`/ledger/fields/${fieldId}`, body);
}
export function deleteField(fieldId) {
  return api.delete(`/ledger/fields/${fieldId}`);
}
export function addDictValue(code, fieldName, value) {
  return api.post(`/ledger/templates/${code}/dicts`, null, { params: { fieldName, value } });
}
export function deleteDictValue(dictId) {
  return api.delete(`/ledger/dicts/${dictId}`);
}
/** 当前模板统一维护入口：pool 直接保存，agent 仅由确认接口间接触发。 */
export function maintainTemplate(code, changes) {
  return api.put(`/ledger/templates/${code}/maintenance`, { changes });
}
export function fetchTemplateRuleConfig(code) {
  return api.get(`/ledger/templates/${code}/maintenance/rules`);
}
export function fetchTemplateAudits(code) {
  return api.get(`/ledger/templates/${code}/maintenance/audit`);
}

// ==================== 按模板管理数据（跨批次） ====================
export function fetchTemplateDataOverview() {
  return api.get('/ledger/template-data');
}
export function fetchTemplateRows(code, page = 1, size = 20, onlyProblem = false) {
  return api.get(`/ledger/templates/${code}/rows`, { params: { page, size, onlyProblem } });
}
export function validateTemplateAll(code) {
  return api.post(`/ledger/templates/${code}/validate-all`, null, { timeout: 300000 });
}
export function fetchTemplateIssues(code, page = 1, size = 20, severity) {
  return api.get(`/ledger/templates/${code}/issues-all`, { params: { page, size, severity } });
}
export function updateRowField(rowId, fieldName, value) {
  return api.put(`/ledger/rows/${rowId}/field`, { fieldName, value });
}
export function promoteTemplateAll(code) {
  return api.post(`/ledger/templates/${code}/promote-all`, null, { timeout: 300000 });
}
export function fetchBatches() {
  return api.get('/ledger/batches');
}
export function fetchBatch(id) {
  return api.get(`/ledger/batches/${id}`);
}
export function deleteImportBatch(id, batchNo) {
  return api.delete(`/ledger/batches/${id}`, { data: { batchNo, confirm: true } });
}
export function fetchRows(id, params) {
  return api.get(`/ledger/batches/${id}/rows`, { params });
}
export function validateBatch(id) {
  return api.post(`/ledger/batches/${id}/validate`);
}
export function fetchIssues(id, params) {
  return api.get(`/ledger/batches/${id}/issues`, { params });
}
export function generateReport(id) {
  return api.post(`/ledger/batches/${id}/report`);
}
export function reportDownloadUrl(id) {
  return `/api/ledger/batches/${id}/report/download`;
}
export function standardizedDownloadUrl(id) {
  return `/api/ledger/batches/${id}/standardized.xlsx`;
}
/** 线下修改后的标准化 Excel 回填原批次；与 /ledger/upload 新建批次入口分离。 */
export function importStandardized(batchId, file, onProgress) {
  const fd = new FormData();
  fd.append('file', file);
  return api.post(`/ledger/batches/${batchId}/standardized-import`, fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 300000,
    onUploadProgress: onProgress,
  });
}
export function fixRow(id, body) {
  return api.post(`/ledger/batches/${id}/fix`, body);
}
export function promoteBatch(id) {
  return api.post(`/ledger/batches/${id}/promote`);
}
export function fetchTemplates() {
  return api.get('/ledger/templates');
}
/** 某模板的完整规则包 */
export function fetchRulePack(templateCode) {
  return api.get('/ledger/rule-pack', { params: { templateCode } });
}
/** 参考主数据域统计 */
export function fetchRefDomains() {
  return api.get('/ledger/ref-domains');
}
/** 字典值 */
export function fetchDicts(templateCode, fieldName) {
  return api.get('/ledger/dicts', { params: { templateCode, fieldName } });
}
export function fetchRules(templateCode) {
  return api.get('/ledger/rules', { params: { templateCode } });
}
export function toggleRule(id, enabled) {
  return api.post(`/ledger/rules/${id}/toggle`, null, { params: { enabled } });
}
export function fetchLogs(batchId) {
  return api.get('/ledger/logs', { params: { batchId } });
}
/** 某模板专表已入库数据 */
export function fetchRecords(templateCode, page = 1, size = 20) {
  return api.get(`/ledger/templates/${templateCode}/records`, { params: { page, size } });
}
/** 专表信息 */
export function fetchTableInfo(templateCode) {
  return api.get(`/ledger/templates/${templateCode}/table`);
}
export function fetchDashboard() {
  return api.get('/ledger/dashboard');
}

// ==================== 异常分析与人工审核 ====================
export function registerAnomaly(body) {
  return api.post('/analysis/anomalies', body);
}
export function fetchAnalysis(id) {
  return api.get(`/analysis/anomalies/${id}`);
}
export function fetchAnalysisEvidence(id) {
  return api.get(`/analysis/anomalies/${id}/evidence`);
}
export function analyzeAnomaly(id) {
  return api.post(`/analysis/anomalies/${id}/analyze`);
}
export function generateAnomalyAdvice(id) {
  return api.post(`/analysis/anomalies/${id}/advice`);
}
export function fetchReviewAdvice(id) {
  return api.get(`/review/advice/${id}`);
}
export function acceptAdvice(id, body) {
  return api.post(`/review/advice/${id}/accept`, body);
}
export function reviseAdvice(id, body) {
  return api.post(`/review/advice/${id}/revise`, body);
}
export function rejectAdvice(id, body) {
  return api.post(`/review/advice/${id}/reject`, body);
}
export function createAdviceDraft(id) {
  return api.post(`/review/advice/${id}/draft`);
}
export function fetchReviewTasks() {
  return api.get('/review/tasks');
}
export function fetchBusinessDrafts() {
  return api.get('/review/drafts');
}
export function completeBusinessDraft(id, body) {
  return api.post(`/review/drafts/${id}/complete`, body);
}

// ==================== 工单控制（模拟适配器） ====================
export function fetchWorkOrders(params = {}) {
  return api.get('/work-orders', { params });
}
export function fetchWorkOrder(id) {
  return api.get(`/work-orders/${encodeURIComponent(id)}`);
}
export function syncWorkOrder(id) {
  return api.post(`/work-orders/${encodeURIComponent(id)}/sync`);
}
/** 只读恢复核查；202 表示结果仍未知，不代表执行成功。 */
export function recoverWorkOrderCommand(commandId) {
  return api.post(`/work-orders/commands/${encodeURIComponent(commandId)}/recover`);
}
/** 写操作只创建服务端 pending，不在这里直接执行。 */
export function workOrderAction(sessionId, tool, args) {
  return api.post(`/work-orders/actions/${encodeURIComponent(tool)}`, { sessionId, args });
}
export function confirmWorkOrderAction(sessionId, actionId) {
  return agentConfirmAction(sessionId, actionId);
}

// ==================== 智能体 ====================
export function agentChat(sessionId, message, templateCode) {
  return api.post('/agent/chat', { sessionId, message, templateCode });
}
export function agentConfirmProposal(sessionId, proposalId) {
  return api.post('/agent/proposals/confirm', { sessionId, proposalId });
}
export function agentCancelProposal(sessionId, proposalId) {
  return api.post('/agent/proposals/cancel', { sessionId, proposalId });
}
export function agentConfirmAction(sessionId, actionId) {
  return api.post('/agent/actions/confirm', { sessionId, actionId });
}
export function agentCancelAction(sessionId, actionId) {
  return api.post('/agent/actions/cancel', { sessionId, actionId });
}
export function agentBindTemplate(sessionId, templateCode) {
  return api.post('/agent/template-context', { sessionId, templateCode });
}
export function agentNewSession(previousSessionId) {
  return api.post('/agent/session', { previousSessionId });
}

// ==================== 模板草案（匹配不上时由大模型推断） ====================
/** 草案列表，status=pending 只看待确认 */
export function fetchDrafts(status) {
  return api.get('/ledger/drafts', { params: { status } });
}
export function fetchDraft(id) {
  return api.get(`/ledger/drafts/${id}`);
}
/** 修改草案：字段、规则、名称、类别都可改 */
export function updateDraft(id, body) {
  return api.put(`/ledger/drafts/${id}`, body);
}
/** 采纳草案 → 建模板 + 重新解析入库 */
export function adoptDraft(id) {
  return api.post(`/ledger/drafts/${id}/adopt`);
}
/** 忽略草案 */
export function dismissDraft(id) {
  return api.post(`/ledger/drafts/${id}/dismiss`);
}
/** 删除已处理的草案记录（adopted / dismissed） */
export function deleteDraft(id) {
  return api.delete(`/ledger/drafts/${id}`);
}

// ==================== 一键清空业务数据 ====================
/** 清空前预览：各表将删除多少行 */
export function fetchResetPreview() {
  return api.get('/ledger/reset/preview');
}
/** 执行清空（不可恢复）。confirm 必须是 CLEAR-ALL */
export function resetAllData({ dropTplTables = false, keepFiles = false } = {}) {
  return api.post('/ledger/reset', null, {
    params: { confirm: 'CLEAR-ALL', dropTplTables, keepFiles },
  });
}
