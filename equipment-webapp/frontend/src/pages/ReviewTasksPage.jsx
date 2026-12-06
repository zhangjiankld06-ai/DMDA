import React, { useEffect, useState } from 'react';
import { Alert, Button, Card, Empty, Input, Space, Table, Tag } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import AdviceReviewCard from '../components/AdviceReviewCard';
import {
  completeBusinessDraft, fetchAnalysis, fetchBusinessDrafts, fetchReviewAdvice, fetchReviewTasks,
} from '../api';

const draftContent = (draft) => {
  try {
    const value = JSON.parse(draft.contentJson || '{}');
    return value.content || draft.contentJson || '—';
  } catch {
    return '草稿内容无法读取';
  }
};

function DraftFeedback({ draft, onCompleted }) {
  const [result, setResult] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  const submit = async () => {
    if (!result.trim()) {
      setError('执行结果不能为空');
      return;
    }
    setLoading(true);
    setError('');
    try {
      const response = await completeBusinessDraft(draft.id, { executionResult: result.trim() });
      onCompleted(response.data);
    } catch (e) {
      setError(e.response?.data?.message || e.message || '执行反馈保存失败');
    } finally {
      setLoading(false);
    }
  };

  return (
    <Space direction="vertical" style={{ width: '100%', marginTop: 10 }}>
      <Input.TextArea
        className={`draft-execution-${draft.id}`}
        value={result}
        onChange={(event) => setResult(event.target.value)}
        placeholder="录入实际执行结果与专家反馈"
        autoSize={{ minRows: 2, maxRows: 4 }}
      />
      <Button type="primary" loading={loading} onClick={submit}>保存执行反馈</Button>
      {error && <Alert className="draft-feedback-error" type="error" showIcon message={error} />}
    </Space>
  );
}

/** 审核任务与内部草稿均从服务端重载，越权记录由后端过滤。 */
export default function ReviewTasksPage() {
  const [tasks, setTasks] = useState([]);
  const [drafts, setDrafts] = useState([]);
  const [selected, setSelected] = useState(null);
  const [loading, setLoading] = useState(false);
  const [detailLoading, setDetailLoading] = useState(false);
  const [error, setError] = useState('');

  const load = async () => {
    setLoading(true);
    setError('');
    try {
      const [taskResponse, draftResponse] = await Promise.all([fetchReviewTasks(), fetchBusinessDrafts()]);
      setTasks(taskResponse.data);
      setDrafts(draftResponse.data);
    } catch (e) {
      setTasks([]);
      setDrafts([]);
      setError(e.response?.data?.message || e.message || '审核任务加载失败');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => { load(); }, []);

  const openTask = async (task) => {
    setDetailLoading(true);
    setError('');
    try {
      const detail = await fetchReviewAdvice(task.targetId);
      const analysis = await fetchAnalysis(detail.data.anomaly.id);
      setSelected({
        ...analysis.data,
        anomaly: detail.data.anomaly,
        report: detail.data.report,
        advice: detail.data.advice,
      });
    } catch (e) {
      setSelected(null);
      setError(e.response?.data?.message || e.message || '建议详情加载失败');
    } finally {
      setDetailLoading(false);
    }
  };

  const updateDraft = (value) => {
    setDrafts((items) => items.some((item) => item.id === value.id)
      ? items.map((item) => item.id === value.id ? value : item)
      : [value, ...items]);
  };

  const columns = [
    { title: '任务 ID', dataIndex: 'id', width: 90 },
    { title: '建议 ID', dataIndex: 'targetId', width: 90 },
    { title: '版本', dataIndex: 'version', width: 80, render: (value) => `v${value}` },
    { title: '设备 ID', dataIndex: 'equipmentId', width: 90 },
    { title: '登记人', dataIndex: 'createdBy', width: 120, render: (value) => value || '—' },
    { title: '审核人', dataIndex: 'reviewerId', width: 120, render: (value) => value || '—' },
    { title: '状态', dataIndex: 'status', width: 150, render: (value) => <Tag>{value}</Tag> },
    { title: '审核意见', dataIndex: 'comment', ellipsis: true, render: (value) => value || '—' },
    { title: '更新时间', dataIndex: 'updatedAt', width: 180 },
    {
      title: '操作', key: 'action', fixed: 'right', width: 110,
      render: (_, task) => <Button size="small" onClick={() => openTask(task)}>查看建议</Button>,
    },
  ];

  const selectedDraft = selected?.advice
    ? drafts.find((item) => item.adviceId === selected.advice.id && item.adviceVersion === selected.advice.version)
    : null;

  return (
    <div className="review-tasks-page" style={{ minWidth: 0 }}>
      {error && <Alert className="review-page-error" type="error" showIcon message={error} style={{ marginBottom: 16 }} />}
      <Card
        title={`审核任务（${tasks.length}）`}
        extra={<Button icon={<ReloadOutlined />} loading={loading} onClick={load}>刷新任务</Button>}
        style={{ marginBottom: 16 }}
      >
        <Table
          className="review-task-table"
          rowKey="id"
          size="small"
          loading={loading}
          columns={columns}
          dataSource={tasks}
          pagination={false}
          scroll={{ x: 1180 }}
        />
      </Card>

      {detailLoading && <Alert type="info" showIcon message="正在加载建议与证据…" style={{ marginBottom: 16 }} />}
      {selected?.advice && (
        <div className="review-task-detail" style={{ marginBottom: 16 }}>
          <Card title={`异常 ${selected.anomaly?.eventNo || '—'} · 证据与历史案例`} style={{ marginBottom: 16 }}>
            <div style={{ marginBottom: 10 }}>{selected.anomaly?.description}</div>
            {(selected.evidence || []).map((item, index) => (
              <div key={`${item.citationId}-${index}`} className="citation-item" style={{ padding: '6px 0' }}>
                <Tag>{item.sourceType}</Tag><b>{item.citationId}</b> · 第 {item.pageNo || '—'} 页 · 版本 {item.version || '—'}
                <div>{item.excerpt || item.caseSummary}</div>
              </div>
            ))}
            {(!selected.evidence || selected.evidence.length === 0) && <Empty description="暂无证据" />}
          </Card>
          <AdviceReviewCard
            advice={selected.advice}
            draft={selectedDraft}
            onAdviceChange={async (value) => {
              setSelected((current) => ({ ...current, advice: value }));
              await load();
            }}
            onDraftChange={updateDraft}
          />
        </div>
      )}

      <Card title={`平台内部草稿（${drafts.length}）`}>
        <div className="review-draft-list">
          {drafts.map((draft) => (
            <Card className={`review-draft-${draft.id}`} key={draft.id} size="small"
              title={<Space>草稿 #{draft.id}<Tag>建议 #{draft.adviceId} · v{draft.adviceVersion}</Tag><Tag>{draft.status}</Tag></Space>}
              style={{ marginBottom: 12 }}>
              <div style={{ whiteSpace: 'pre-wrap', marginBottom: 8 }}>{draftContent(draft)}</div>
              <div style={{ color: '#595959' }}>幂等键：{draft.idempotencyKey || '—'}</div>
              <div style={{ color: '#595959' }}>创建人：{draft.createdBy || '—'} · 更新时间：{draft.updatedAt || '—'}</div>
              <Alert type="info" showIcon message="内部草稿，不是正式工单，也未回写外部系统。" style={{ marginTop: 8 }} />
              {draft.lastError && <Alert type="error" showIcon message={draft.lastError} style={{ marginTop: 8 }} />}
              {draft.status === 'DRAFT'
                ? <DraftFeedback draft={draft} onCompleted={updateDraft} />
                : <Alert type="success" showIcon message="执行反馈" description={draft.executionResult || '—'} style={{ marginTop: 8 }} />}
            </Card>
          ))}
          {drafts.length === 0 && <Empty description="暂无内部业务草稿" />}
        </div>
      </Card>
    </div>
  );
}
