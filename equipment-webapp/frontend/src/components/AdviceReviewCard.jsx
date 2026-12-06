import React, { useEffect, useState } from 'react';
import { Alert, Button, Card, Descriptions, Input, Space, Tag } from 'antd';
import {
  acceptAdvice, completeBusinessDraft, createAdviceDraft, rejectAdvice, reviseAdvice,
} from '../api';

const errorMessage = (error, fallback) => error.response?.data?.message || error.message || fallback;
const parseJson = (value, fallback) => {
  if (!value) return fallback;
  try { return JSON.parse(value); } catch { return null; }
};

/** 检修建议人工审核卡：修订产生新版本，采纳后仅生成平台内部草稿。 */
export default function AdviceReviewCard({ advice, draft: initialDraft, onAdviceChange, onDraftChange }) {
  const [comment, setComment] = useState('');
  const [editing, setEditing] = useState(false);
  const [revision, setRevision] = useState(advice.content || '');
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const [draft, setDraft] = useState(null);
  const [executionResult, setExecutionResult] = useState('');

  useEffect(() => {
    const matching = initialDraft
      && initialDraft.adviceId === advice.id && initialDraft.adviceVersion === advice.version
      ? initialDraft : null;
    setDraft(matching);
    setExecutionResult(matching?.executionResult || '');
    setComment('');
    setEditing(false);
    setRevision(advice.content || '');
    setError('');
  }, [advice.id, advice.version, initialDraft?.id, initialDraft?.status]);

  const review = async (action, request) => {
    setBusy(action);
    setError('');
    try {
      const response = await request();
      if (onAdviceChange) await onAdviceChange(response.data);
    } catch (e) {
      setError(errorMessage(e, '审核操作失败'));
    } finally {
      setBusy('');
    }
  };

  const submitRevision = () => {
    if (!revision.trim()) {
      setError('修订后的建议内容不能为空');
      return;
    }
    review('revise', () => reviseAdvice(advice.id, { content: revision.trim(), comment: comment || null }));
  };

  const makeDraft = async () => {
    setBusy('draft');
    setError('');
    try {
      const response = await createAdviceDraft(advice.id);
      setDraft(response.data);
      setExecutionResult(response.data.executionResult || '');
      if (onDraftChange) await onDraftChange(response.data);
    } catch (e) {
      setError(errorMessage(e, '内部草稿生成失败'));
    } finally {
      setBusy('');
    }
  };

  const complete = async () => {
    if (!executionResult.trim()) {
      setError('执行结果不能为空');
      return;
    }
    setBusy('complete');
    setError('');
    try {
      const response = await completeBusinessDraft(draft.id, { executionResult: executionResult.trim() });
      setDraft(response.data);
      setExecutionResult(response.data.executionResult || '');
      if (onDraftChange) await onDraftChange(response.data);
    } catch (e) {
      setError(errorMessage(e, '执行反馈保存失败'));
    } finally {
      setBusy('');
    }
  };

  const citations = parseJson(advice.citationsJson, []);
  const ruleCheck = parseJson(advice.ruleCheckJson, null);
  const pending = advice.reviewStatus === 'PENDING_REVIEW';
  const revisable = pending || advice.reviewStatus === 'REJECTED';

  return (
    <Card
      className="advice-review-card"
      title={<Space>检修建议 #{advice.id}<Tag color="blue">v{advice.version}</Tag><Tag>{advice.reviewStatus}</Tag></Space>}
    >
      <div style={{ whiteSpace: 'pre-wrap', lineHeight: 1.8, marginBottom: 12 }}>{advice.content}</div>
      <Descriptions size="small" column={1} bordered style={{ marginBottom: 12 }}>
        <Descriptions.Item label="风险说明">{advice.riskNote || '—'}</Descriptions.Item>
        <Descriptions.Item label="规则校验">
          {advice.ruleCheckJson && !ruleCheck
            ? '规则校验结果无法读取'
            : `${ruleCheck?.status || '—'}；仍需人工审核=${String(ruleCheck?.reviewRequired !== false)}`}
        </Descriptions.Item>
        <Descriptions.Item label="更新时间">{advice.updatedAt || '—'}</Descriptions.Item>
      </Descriptions>

      <div className="advice-citations" style={{ marginBottom: 12 }}>
        <b>建议引用（{Array.isArray(citations) ? citations.length : 0}）</b>
        {advice.citationsJson && !Array.isArray(citations) && (
          <Alert type="error" showIcon message="建议引用格式无法读取" style={{ marginTop: 8 }} />
        )}
        {Array.isArray(citations) && citations.map((citation, index) => (
          <div key={`${citation.citationId}-${index}`} className="citation-item" style={{ padding: '8px 0', borderBottom: '1px solid #f0f0f0' }}>
            <Space wrap>
              <Tag color={citation.sourceType === 'CASE' ? 'purple' : 'geekblue'}>{citation.sourceType}</Tag>
              <b>{citation.citationId}</b>
              <span>文档 #{citation.documentId || '—'} · 第 {citation.pageNo || '—'} 页 · 版本 {citation.version || '—'}</span>
            </Space>
            {citation.excerpt && <div style={{ marginTop: 4 }}>来源原文：{citation.excerpt}</div>}
            {citation.caseSummary && <div style={{ color: '#595959' }}>案例摘要：{citation.caseSummary}</div>}
            {citation.sourceMessage && <div style={{ color: '#cf1322' }}>{citation.sourceMessage}</div>}
          </div>
        ))}
      </div>

      {revisable && (
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Input.TextArea
            className="advice-review-comment"
            value={comment}
            onChange={(event) => setComment(event.target.value)}
            placeholder="审核意见（可选）"
            autoSize={{ minRows: 2, maxRows: 4 }}
          />
          {editing && (
            <Input.TextArea
              className="advice-revision-input"
              value={revision}
              onChange={(event) => setRevision(event.target.value)}
              autoSize={{ minRows: 4, maxRows: 8 }}
              placeholder="修订后的建议内容；提交后生成独立新版本"
            />
          )}
          <Space wrap>
            {pending && (
              <Button type="primary" loading={busy === 'accept'} disabled={Boolean(busy)}
                onClick={() => review('accept', () => acceptAdvice(advice.id, { comment: comment || null }))}>
                采纳建议
              </Button>
            )}
            {!editing ? (
              <Button disabled={Boolean(busy)} onClick={() => { setEditing(true); setRevision(advice.content || ''); }}>
                修改建议
              </Button>
            ) : (
              <>
                <Button type="primary" loading={busy === 'revise'} disabled={Boolean(busy)} onClick={submitRevision}>
                  提交修订
                </Button>
                <Button disabled={Boolean(busy)} onClick={() => { setEditing(false); setRevision(advice.content || ''); }}>
                  取消修订
                </Button>
              </>
            )}
            {pending && (
              <Button danger loading={busy === 'reject'} disabled={Boolean(busy)}
                onClick={() => review('reject', () => rejectAdvice(advice.id, { comment: comment || null }))}>
                驳回建议
              </Button>
            )}
          </Space>
        </Space>
      )}

      {advice.reviewStatus === 'ACCEPTED' && (
        <div style={{ marginTop: 12 }}>
          <Button type="primary" loading={busy === 'draft'} disabled={Boolean(busy)} onClick={makeDraft}>
            {draft ? '获取幂等内部草稿' : '生成内部草稿'}
          </Button>
        </div>
      )}

      {draft && (
        <Card className="business-draft-card" size="small" title={`内部业务草稿 #${draft.id}`} style={{ marginTop: 16 }}>
          <Space wrap style={{ marginBottom: 8 }}>
            <Tag color={draft.status === 'COMPLETED' ? 'green' : 'gold'}>{draft.status}</Tag>
            <Tag>建议 v{draft.adviceVersion}</Tag>
            <span>{draft.idempotencyKey}</span>
          </Space>
          <Alert type="info" showIcon message="仅保存平台内部草稿，不创建正式工单，也不回写外部系统。" style={{ marginBottom: 10 }} />
          {draft.lastError && <Alert type="error" showIcon message={draft.lastError} style={{ marginBottom: 10 }} />}
          {draft.status === 'DRAFT' ? (
            <Space direction="vertical" style={{ width: '100%' }}>
              <Input.TextArea
                className="draft-execution-input"
                value={executionResult}
                onChange={(event) => setExecutionResult(event.target.value)}
                placeholder="记录实际执行结果；保存后会形成待审核内部案例"
                autoSize={{ minRows: 2, maxRows: 5 }}
              />
              <Button type="primary" loading={busy === 'complete'} disabled={Boolean(busy)} onClick={complete}>
                记录执行反馈
              </Button>
            </Space>
          ) : (
            <div style={{ whiteSpace: 'pre-wrap' }}><b>执行反馈：</b>{draft.executionResult || '—'}</div>
          )}
        </Card>
      )}
      {error && <Alert className="advice-review-error" type="error" showIcon message={error} style={{ marginTop: 12 }} />}
    </Card>
  );
}
