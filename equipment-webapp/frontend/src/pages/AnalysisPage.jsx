import React, { useState } from 'react';
import { Alert, Button, Card, Drawer, Empty, Space, Tag } from 'antd';
import { ExperimentOutlined, FileSearchOutlined, ReloadOutlined } from '@ant-design/icons';
import AnomalyRegisterForm from '../components/AnomalyRegisterForm';
import AdviceReviewCard from '../components/AdviceReviewCard';
import { analyzeAnomaly, fetchAnalysis, fetchAnalysisEvidence } from '../api';

const statusColor = (status) => ({
  COMPLETED: 'green', ACCEPTED: 'green', INSUFFICIENT_EVIDENCE: 'orange',
  CASE_SEARCH_ONLY: 'gold', MODEL_OUTPUT_REJECTED: 'red', REJECTED: 'red',
}[status] || 'blue');

function EvidenceList({ items, empty = '暂无可用证据' }) {
  if (!items?.length) return <Empty description={empty} image={Empty.PRESENTED_IMAGE_SIMPLE} />;
  return items.map((item, index) => (
    <div className="citation-item" key={`${item.citationId}-${index}`} style={{ padding: '10px 0', borderBottom: '1px solid #f0f0f0' }}>
      <Space wrap>
        <Tag color={item.sourceType === 'CASE' ? 'purple' : 'geekblue'}>{item.sourceType}</Tag>
        <b>{item.citationId}</b>
        <span>文档 #{item.documentId || '—'} · 第 {item.pageNo || '—'} 页 · 版本 {item.version || '—'}</span>
      </Space>
      {item.title && <div style={{ marginTop: 4, fontWeight: 600 }}>{item.title}</div>}
      {item.excerpt && <div style={{ marginTop: 4 }}>来源原文：{item.excerpt}</div>}
      {item.caseSummary && <div style={{ color: '#595959' }}>案例摘要：{item.caseSummary}</div>}
      {item.sourceMessage && <div style={{ color: '#cf1322' }}>{item.sourceMessage}</div>}
    </div>
  ));
}

/** 异常登记、证据分析、建议生成与人工处置的完整入口。 */
export default function AnalysisPage() {
  const [anomaly, setAnomaly] = useState(null);
  const [analysis, setAnalysis] = useState(null);
  const [draft, setDraft] = useState(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [citationOpen, setCitationOpen] = useState(false);

  const registered = async (value) => {
    setAnomaly(value);
    setAnalysis({ status: value.status, anomaly: value, report: null, advice: null, evidence: [], cases: [] });
    setDraft(null);
    setError('');
    try {
      const response = await fetchAnalysis(value.id);
      setAnalysis({ ...response.data, anomaly: response.data.anomaly || value });
    } catch (e) {
      setError(e.response?.data?.message || e.message || '异常详情加载失败');
    }
  };

  const analyze = async () => {
    if (!anomaly) return;
    setLoading(true);
    setError('');
    try {
      const response = await analyzeAnomaly(anomaly.id);
      setAnalysis({ ...response.data, anomaly });
      setDraft(null);
    } catch (e) {
      setError(e.response?.data?.message || e.message || '异常分析失败');
    } finally {
      setLoading(false);
    }
  };

  const refreshEvidence = async () => {
    if (!anomaly) return;
    setLoading(true);
    setError('');
    try {
      const response = await fetchAnalysisEvidence(anomaly.id);
      setAnalysis((current) => ({
        ...(current || {}), anomaly, evidence: response.data,
        cases: response.data.filter((item) => item.sourceType === 'CASE'),
      }));
    } catch (e) {
      setError(e.response?.data?.message || e.message || '证据加载失败');
    } finally {
      setLoading(false);
    }
  };

  const report = analysis?.report;
  const status = analysis?.status || anomaly?.status;
  const degraded = ['INSUFFICIENT_EVIDENCE', 'CASE_SEARCH_ONLY', 'MODEL_OUTPUT_REJECTED'].includes(status);

  return (
    <div className="analysis-page" style={{ minWidth: 0 }}>
      <Card title="登记设备异常" style={{ marginBottom: 16 }}>
        <AnomalyRegisterForm onRegistered={registered} />
        <Alert
          type="info"
          showIcon
          message="系统只使用有权限访问的已发布知识和历史案例；无证据或模型降级时不会生成故障诊断。"
          style={{ marginTop: 12 }}
        />
      </Card>

      {error && <Alert className="analysis-error" type="error" showIcon message={error} style={{ marginBottom: 16 }} />}

      {anomaly && (
        <Card
          title={<Space>异常事件 #{anomaly.id}<Tag color={statusColor(status)}>{status}</Tag></Space>}
          extra={(
            <Space wrap>
              <Button icon={<ReloadOutlined />} disabled={loading} onClick={refreshEvidence}>刷新证据</Button>
              <Button type="primary" icon={<ExperimentOutlined />} loading={loading} onClick={analyze}>
                生成分析与建议
              </Button>
            </Space>
          )}
          style={{ marginBottom: 16 }}
        >
          <div><b>事件编号：</b>{anomaly.eventNo}</div>
          <div><b>设备 ID：</b>{anomaly.equipmentId}</div>
          <div><b>登记人：</b>{anomaly.createdBy || '—'}</div>
          <div style={{ whiteSpace: 'pre-wrap', marginTop: 8 }}><b>异常描述：</b>{anomaly.description}</div>
        </Card>
      )}

      {report && (
        <Card className="analysis-report" title="分析报告" style={{ marginBottom: 16 }}>
          <Space wrap style={{ marginBottom: 12 }}>
            <Tag color={statusColor(status)}>{status}</Tag>
            <span>报告 #{report.id}</span>
            <span>模型版本：{report.modelVersion || '未调用模型'}</span>
          </Space>
          {status === 'COMPLETED' && report.summary && (
            <Alert type="info" showIcon message="分析摘要（仍需人工审核）" description={report.summary} style={{ marginBottom: 10 }} />
          )}
          {degraded && (
            <Alert
              className="analysis-degraded"
              type={status === 'MODEL_OUTPUT_REJECTED' ? 'error' : 'warning'}
              showIcon
              message={status === 'INSUFFICIENT_EVIDENCE'
                ? '依据不足：未生成诊断或检修建议，请补充已发布设备资料或历史案例。'
                : status === 'CASE_SEARCH_ONLY'
                  ? '模型不可用，仅展示已发布历史案例，不构成当前故障诊断或检修建议。'
                  : '模型输出未通过确定性校验，未生成诊断或检修建议。'}
              description={[report.summary, report.confidenceNote, report.failureReason].filter(Boolean).join('；')}
              style={{ marginBottom: 10 }}
            />
          )}
          {!degraded && report.confidenceNote && <div style={{ color: '#595959' }}>{report.confidenceNote}</div>}
        </Card>
      )}

      {analysis && (
        <>
          <Card
            className="analysis-evidence"
            title={`证据清单（${analysis.evidence?.length || 0}）`}
            extra={<Button icon={<FileSearchOutlined />} onClick={() => setCitationOpen(true)}>查看引用抽屉</Button>}
            style={{ marginBottom: 16 }}
          >
            <EvidenceList items={analysis.evidence} empty="尚无分析证据；登记后请点击“生成分析与建议”" />
          </Card>
          <Card className="analysis-cases" title={`相似历史案例（${analysis.cases?.length || 0}）`} style={{ marginBottom: 16 }}>
            <Alert type="warning" showIcon message="历史案例仅供专业复核，不代表当前设备已确诊。" style={{ marginBottom: 8 }} />
            <EvidenceList items={analysis.cases} empty="暂无相似历史案例" />
          </Card>
        </>
      )}

      {analysis?.advice && (
        <AdviceReviewCard
          advice={analysis.advice}
          draft={draft}
          onAdviceChange={(value) => setAnalysis((current) => ({ ...current, advice: value }))}
          onDraftChange={setDraft}
        />
      )}

      <Drawer title="本次证据与建议引用" width={560} open={citationOpen} onClose={() => setCitationOpen(false)}>
        <EvidenceList items={analysis?.evidence || []} />
      </Drawer>
    </div>
  );
}
