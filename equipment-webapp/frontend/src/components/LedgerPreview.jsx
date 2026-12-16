import React, { useCallback } from 'react';
import { Empty, Table, Tag } from 'antd';
import { InfoCircleOutlined } from '@ant-design/icons';
import { fetchLedgerPreview } from '../api';
import { confidenceOf } from './recognitionConfidence';
import ReadOnlyPreview, { PreviewHeading } from './ReadOnlyPreview';

const statuses = {
  ADD: ['待补', 'blue'], DIFFERENT: ['差异', 'orange'], SAME: ['一致', 'green'], HOLD: ['暂缺', 'default'],
};
const reasons = {
  NO_PARAMETER: '台账缺参数', NO_EVIDENCE: '缺少证据', MULTIPLE_MATCHES: '匹配到多项参数',
  UNIT_UNKNOWN: '单位待查', UNIT_MISMATCH: '单位不一致', INVALID_VALUE: '数值、长度或精度不符',
  MISSING_LOCATOR: '缺少原文位置', NO_VALUE: '没有识别值', SOURCE_HOLD: '资料待核查',
};

function Draft({ data, evidence }) {
  const { fields, templateId, templateVersion, threshold } = data;
  if (!fields.length) return <Empty description="模板中没有可预览的字段" />;
  const flagged = fields.filter(f => f.status !== 'HOLD' && f.confidenceState !== 'HIGH').length;
  return <div className="ledger-preview">
    <PreviewHeading title={'参数模板　' + templateId + ' · ' + templateVersion}
      description={'合成模板 · 共 ' + fields.length + ' 个目标字段 · 需重点核对 ' + flagged + ' 项'}>
      {Object.entries(statuses).map(([id, [name]]) =>
        <span key={id}>{name}<strong>{fields.filter(f => f.status === id).length}</strong></span>)}
    </PreviewHeading>
    <Table rowKey="target" size="middle" pagination={false} scroll={{ x: 845 }} dataSource={fields} columns={[
      { title: '模板字段', render: (_, f) => <><b>{f.name}</b>
        <div className="preview-caption target">{f.target} ← {f.code}</div>
        {f.sourceName && f.sourceName !== f.name && <div className="preview-caption">原名 {f.sourceName}</div>}</> },
      { title: '原值', render: (_, f) => f.original ?? '—' },
      { title: '识别候选值', render: (_, f) => f.status === 'HOLD' ? '—' : <span className="candidate">{f.detected}</span> },
      { title: '模板单位', dataIndex: 'unit' },
      { title: '比对结果', render: (_, f) => {
        const [label, color] = statuses[f.status];
        return <><Tag color={color}>{label}</Tag>{f.reason &&
          <div className="preview-caption">{reasons[f.reason] || '待核验'}</div>}</>;
      } },
      { title: '置信度', render: (_, f) => {
        if (f.status === 'HOLD') return '—';
        const c = confidenceOf(f.confidence, threshold);
        return <span className={c.needsReview ? 'flagged' : ''}>{c.percent}{c.state === 'low' && ' · 低置信'}</span>;
      } },
      { title: '原文依据', render: (_, f) => f.evidence ? evidence(f) : '—' },
    ]} />
    <div className="explain"><InfoCircleOutlined />　候选值仅供核对。低置信和未评估的字段需人工核实，暂缺项不生成候选值。</div>
  </div>;
}

export default function LedgerPreview({ device, evidence }) {
  const load = useCallback(async signal => {
    const response = await fetchLedgerPreview(device.id, signal);
    const data = response.data;
    if (data.archiveId !== device.id || data.equipmentId !== device.equipmentId ||
        data.source !== device.source || data.platformId !== device.platformId) {
      throw new Error('预览对象与档案不符');
    }
    return response;
  }, [device]);
  return <ReadOnlyPreview scope={device.id} load={load} missing="当前设备没有适用的台账模板">
    {data => <Draft data={data} evidence={evidence} />}
  </ReadOnlyPreview>;
}
