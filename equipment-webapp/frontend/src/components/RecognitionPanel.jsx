import React, { useEffect, useState } from 'react';
import {
  Card, Table, Button, Tag, Space, Empty, Alert, Input, Progress, message,
  Descriptions, Divider, List, Popconfirm, Checkbox,
} from 'antd';
import {
  fetchAttachments, recognizeAttachment, confirmRecognition,
  createTemplateFromRecognition, fetchRecognitions, fetchRecognition,
  attachmentDownloadUrl,
} from '../api';

const KIND_CN = {
  pdf: { text: 'PDF', color: 'volcano' },
  image: { text: '图片', color: 'purple' },
  word: { text: 'Word', color: 'blue' },
};

const TYPE_CN = {
  text: '文本', code: '编码', number: '数值', integer: '整数',
  date: '日期', dictionary: '字典值',
};

const DEFAULT_CONFIDENCE_THRESHOLD = 0.8;

function thresholdOf(result) {
  const value = Number(result?.lowConfidenceThreshold);
  return Number.isFinite(value) && value >= 0 && value <= 1 ? value : DEFAULT_CONFIDENCE_THRESHOLD;
}

function confidenceOf(value, threshold) {
  const numeric = (typeof value === 'number' || (typeof value === 'string' && value.trim() !== ''))
    ? Number(value) : NaN;
  if (!Number.isFinite(numeric) || numeric < 0 || numeric > 1) {
    return { state: 'unknown', percent: '未评估', needsReview: true, label: '未评估 · 需核对' };
  }
  const percent = `${Math.round(numeric * 100)}%`;
  if (numeric < threshold) {
    return { state: 'low', percent, needsReview: true, label: '低置信 · 需核对' };
  }
  return { state: 'high', percent, needsReview: false, label: '' };
}

function confidenceSummary(result) {
  const threshold = thresholdOf(result);
  const rows = Array.isArray(result?.rows) ? result.rows : [];
  const values = rows.length
    ? rows.flatMap((row, index) => Object.keys(row || {}).map((field) => result.rowConfidences?.[index]?.[field]))
    : Object.keys(result?.fields || {}).map((field) => result.fieldConfidence?.[field]);
  const assessed = values.map((value) => confidenceOf(value, threshold));
  return {
    low: assessed.filter((item) => item.state === 'low').length,
    unknown: assessed.filter((item) => item.state === 'unknown').length,
  };
}

function ConfidenceValue({ value, threshold, children }) {
  const confidence = confidenceOf(value, threshold);
  return (
    <div
      data-confidence-state={confidence.state}
      title={confidence.needsReview ? `${confidence.percent}，请人工核对` : `识别置信度 ${confidence.percent}`}
      style={{
        display: 'block', padding: 4, borderRadius: 4,
        background: confidence.needsReview ? '#fff7e6' : 'transparent',
      }}
    >
      {children}
      <div style={{ marginTop: 4, fontSize: 12 }}>
        <span style={{ color: '#595959', marginRight: 6 }}>{confidence.percent}</span>
        {confidence.needsReview && <Tag color="orange" style={{ marginInlineEnd: 0 }}>{confidence.label}</Tag>}
      </div>
    </div>
  );
}

function reviewValue(value) {
  if (value === null || value === undefined || value === '') return '—';
  return typeof value === 'object' ? JSON.stringify(value) : String(value);
}

function ReviewSnapshot({ review }) {
  const multi = (review.originalRows || []).length > 0 || (review.finalRows || []).length > 0;
  const original = multi ? review.originalRows : review.originalFields;
  const final = multi ? review.finalRows : review.finalFields;
  return (
    <div style={{ marginTop: 16 }}>
      <Divider orientation="left" style={{ margin: '8px 0 16px' }}>人工核对快照</Divider>
      <Descriptions column={3} size="small" style={{ marginBottom: 12 }}>
        <Descriptions.Item label="核对人">{review.reviewedBy || '—'}</Descriptions.Item>
        <Descriptions.Item label="核对时间">{review.reviewedAt || '—'}</Descriptions.Item>
        <Descriptions.Item label="低置信核对">
          {review.lowConfidenceAcknowledged || review.ack ? '已确认' : '无需确认'}
        </Descriptions.Item>
      </Descriptions>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 12, marginBottom: 12 }}>
        <div>
          <b>原值</b>
          <pre style={{ background: '#fafafa', padding: 12, borderRadius: 6, fontSize: 12, whiteSpace: 'pre-wrap' }}>{JSON.stringify(original || {}, null, 2)}</pre>
        </div>
        <div>
          <b>最终值</b>
          <pre style={{ background: '#fafafa', padding: 12, borderRadius: 6, fontSize: 12, whiteSpace: 'pre-wrap' }}>{JSON.stringify(final || {}, null, 2)}</pre>
        </div>
      </div>
      <Table
        rowKey={(item, index) => `${item.path}-${index}`}
        size="small"
        pagination={false}
        dataSource={review.changes || []}
        locale={{ emptyText: '核对时未修改识别值' }}
        columns={[
          { title: '字段路径', dataIndex: 'path', width: 220 },
          { title: '原值', dataIndex: 'before', render: reviewValue },
          { title: '最终值', dataIndex: 'after', render: reviewValue },
        ]}
      />
    </div>
  );
}

/** 智能识别：图片/PDF 使用视觉模型；Word 正文/表格使用文本模型，再匹配模板。 */
export default function RecognitionPanel({ onBatchCreated, onTemplateCreated, focusRecognitionId, onFocusRecognitionConsumed }) {
  const [attachments, setAttachments] = useState([]);
  const [recognitions, setRecognitions] = useState([]);
  const [loadingId, setLoadingId] = useState(null);
  const [result, setResult] = useState(null);
  const [fields, setFields] = useState({});
  const [rows, setRows] = useState([]);
  const [acknowledged, setAcknowledged] = useState(false);
  const [busy, setBusy] = useState(false);

  const loadAttachments = () => fetchAttachments().then((r) => {
    setAttachments((r.data || []).filter((a) => a.kind === 'pdf' || a.kind === 'image' || a.kind === 'word'
      || ['doc', 'docx'].includes((a.ext || '').toLowerCase())));
  }).catch(() => {});
  const loadRecognitions = () => fetchRecognitions().then((r) => setRecognitions(r.data || [])).catch(() => {});

  useEffect(() => {
    loadAttachments();
    loadRecognitions();
  }, []);

  const showResult = (data) => {
    setResult(data);
    setFields(data.fields || {});
    setRows(Array.isArray(data.rows) ? data.rows.map((row) => ({ ...row })) : []);
    setAcknowledged(false);
  };

  const doRecognize = async (att) => {
    setLoadingId(att.id);
    setResult(null);
    try {
      const r = await recognizeAttachment(att.id);
      showResult(r.data);
      loadRecognitions();
      message.success(r.data.matched ? `匹配到模板 ${r.data.templateCode}` : '未匹配到模板，已生成模板建议');
    } catch (e) {
      loadRecognitions();
      message.error('识别失败：' + (e.response?.data?.message || e.message));
    } finally {
      setLoadingId(null);
    }
  };

  const openRecognition = async (id) => {
    try {
      const r = await fetchRecognition(id);
      showResult(r.data);
    } catch (e) {
      message.error('加载失败：' + e.message);
    }
  };

  useEffect(() => {
    if (focusRecognitionId === null || focusRecognitionId === undefined) return;
    openRecognition(focusRecognitionId);
    if (onFocusRecognitionConsumed) onFocusRecognitionConsumed();
  }, [focusRecognitionId]);

  const doConfirm = async () => {
    if (!result) return;
    const summary = confidenceSummary(result);
    if ((summary.low > 0 || summary.unknown > 0) && !acknowledged) {
      message.warning('请先勾选已核对全部低置信及未评估字段');
      return;
    }
    setBusy(true);
    try {
      const isMulti = Array.isArray(result.rows) && result.rows.length > 0;
      const body = isMulti
        ? { rows, lowConfidenceAcknowledged: acknowledged }
        : { fields, lowConfidenceAcknowledged: acknowledged };
      const r = await confirmRecognition(result.id, body);
      message.success(`已生成批次 ${r.data.batchNo}（${r.data.totalRows || 1} 行），去「补齐与确认」校验`);
      setResult(null);
      setAcknowledged(false);
      loadRecognitions();
      if (onBatchCreated) onBatchCreated(r.data.batchId);
    } catch (e) {
      message.error('生成批次失败：' + (e.response?.data?.message || e.message));
    } finally {
      setBusy(false);
    }
  };

  const doCreateTemplate = async () => {
    if (!result) return;
    setBusy(true);
    try {
      const r = await createTemplateFromRecognition(result.id);
      message.success(`模板已创建：${r.data.templateCode}（${r.data.fieldCount} 字段 / ${r.data.dictCount} 字典）`);
      loadRecognitions();
      setResult(null);
      if (onTemplateCreated) onTemplateCreated(r.data.templateCode);
    } catch (e) {
      message.error('创建模板失败：' + (e.response?.data?.message || e.message));
    } finally {
      setBusy(false);
    }
  };

  const proposal = result?.proposal;
  const threshold = thresholdOf(result);
  const summary = confidenceSummary(result);
  const needsReview = summary.low > 0 || summary.unknown > 0;
  const canConfirm = !result?.status || result.status === 'pending';
  const isMulti = Array.isArray(result?.rows) && result.rows.length > 0;

  return (
    <div>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message="智能识别：图片 / PDF / Word → 字段 → 自动匹配模板"
        description="图片/PDF 由视觉模型读图；Word 先抽取正文和表格，再由默认文本模型识别。匹配模板后须人工核对低置信及未评估字段，确认才生成批次；匹配不上可查看建议模板与规则。"
      />

      <Card title={`待识别资料（${attachments.length}）`} style={{ marginBottom: 16 }}>
        {attachments.length ? (
          <Table
            rowKey="id"
            size="small"
            dataSource={attachments}
            pagination={{ pageSize: 8 }}
            columns={[
              {
                title: '类型', dataIndex: 'kind', width: 80,
                render: (k) => {
                  const m = KIND_CN[k] || { text: k, color: 'default' };
                  return <Tag color={m.color}>{m.text}</Tag>;
                },
              },
              { title: '文件名', dataIndex: 'fileName', ellipsis: true },
              { title: '上传时间', dataIndex: 'createdAt', width: 170 },
              {
                title: '操作', key: 'op', width: 160,
                render: (_, r) => (
                  <Space>
                    <Button
                      type="link"
                      size="small"
                      loading={loadingId === r.id}
                      onClick={() => doRecognize(r)}
                    >
                      智能识别
                    </Button>
                    <a href={attachmentDownloadUrl(r.id)} target="_blank" rel="noreferrer">下载</a>
                  </Space>
                ),
              },
            ]}
          />
        ) : <Empty description="还没有上传图片/PDF/Word，请到「数据池」右上角「资料上传」上传" />}
      </Card>

      {result && (
        <Card
          title={`识别结果：${result.fileName}`}
          style={{ marginBottom: 16 }}
          extra={result.status === 'failed'
            ? <Tag color="red">识别失败</Tag>
            : (result.status === 'confirmed'
              ? <Tag color="green">已确认</Tag>
              : <Tag color={result.matched ? 'green' : 'orange'}>{result.matched ? '匹配成功' : '未匹配'}</Tag>)}
        >
          <Descriptions column={3} size="small" style={{ marginBottom: 12 }}>
            <Descriptions.Item label="识别方式">{result.engine === 'vision' ? '视觉识别' : '文本抽取'}</Descriptions.Item>
            <Descriptions.Item label="匹配模板">{result.templateCode || '—'}</Descriptions.Item>
            <Descriptions.Item label="置信度">
              {result.confidence !== null && result.confidence !== undefined && result.confidence !== '' ? (
                <Progress percent={Math.round(Number(result.confidence) * 100)} size="small" style={{ width: 140 }} />
              ) : '—'}
            </Descriptions.Item>
          </Descriptions>

          {result.reason && (
            <Alert type={result.status === 'failed' ? 'error' : 'warning'} showIcon message={result.reason} style={{ marginBottom: 12 }} />
          )}

          {result.status !== 'failed' && (result.matched ? (
            <>
              <Alert
                type={needsReview ? 'warning' : 'success'}
                showIcon
                style={{ marginBottom: 12 }}
                message={`字段置信核对：低置信 ${summary.low} 个 · 未评估 ${summary.unknown} 个`}
                description={needsReview ? '橙色字段须逐项核对；编辑识别值不会重估原置信度。' : '全部字段均已评估且达到阈值。'}
              />
              {needsReview && canConfirm && (
                <Checkbox
                  checked={acknowledged}
                  onChange={(e) => setAcknowledged(e.target.checked)}
                  style={{ marginBottom: 12 }}
                >
                  已核对全部低置信及未评估字段
                </Checkbox>
              )}
              {isMulti ? (
                <>
                  <Divider orientation="left" style={{ margin: '8px 0' }}>
                    提取到的记录（{rows.length} 行 · 逐格核对并修改）
                  </Divider>
                  <Table
                    size="small"
                    pagination={false}
                    scroll={{ x: 'max-content', y: 360 }}
                    dataSource={rows.map((row, i) => ({ ...row, __i: i }))}
                    rowKey="__i"
                    columns={(() => {
                      const keys = [...new Set(rows.flatMap((row) => Object.keys(row || {})))];
                      return [
                        { title: '行', dataIndex: '__i', width: 56, fixed: 'left', render: (i) => i + 1 },
                        ...keys.map((k) => ({
                          title: k, dataIndex: k, width: 190,
                          render: (_, record) => (
                            <ConfidenceValue value={result.rowConfidences?.[record.__i]?.[k]} threshold={threshold}>
                              <Input
                                size="small"
                                aria-label={`第${record.__i + 1}行 ${k}`}
                                value={rows[record.__i]?.[k] ?? ''}
                                disabled={!canConfirm}
                                onChange={(e) => setRows((previous) => previous.map((row, index) => (
                                  index === record.__i ? { ...row, [k]: e.target.value } : row
                                )))}
                              />
                            </ConfidenceValue>
                          ),
                        })),
                      ];
                    })()}
                  />
                </>
              ) : (
                <>
                  <Divider orientation="left" style={{ margin: '8px 0' }}>提取到的字段（可直接修改）</Divider>
                  <Table
                    rowKey="k"
                    size="small"
                    pagination={false}
                    dataSource={Object.entries(fields).map(([k, v]) => ({ k, v }))}
                    columns={[
                      { title: '字段', dataIndex: 'k', width: 200 },
                      {
                        title: '值（可编辑）与识别置信度', dataIndex: 'v',
                        render: (v, r) => (
                          <ConfidenceValue value={result.fieldConfidence?.[r.k]} threshold={threshold}>
                            <Input
                              size="small"
                              aria-label={`识别字段 ${r.k}`}
                              value={fields[r.k] ?? ''}
                              disabled={!canConfirm}
                              onChange={(e) => setFields((previous) => ({ ...previous, [r.k]: e.target.value }))}
                            />
                          </ConfidenceValue>
                        ),
                      },
                    ]}
                  />
                </>
              )}
              {result.missingRequired && result.missingRequired.length > 0 && (
                <Alert
                  type="info"
                  showIcon
                  style={{ marginTop: 12 }}
                  message={`模板必填但资料中缺失的字段（${result.missingRequired.length} 个）`}
                  description={result.missingRequired.join('、')}
                />
              )}
              {canConfirm && (
                <Space style={{ marginTop: 16 }}>
                  <Popconfirm
                    title="确认生成批次？"
                    description={`将把核对后的${isMulti ? `${rows.length} 行记录` : '字段'}写入数据池，之后可正常校验与入库。`}
                    onConfirm={doConfirm}
                    okText="确认"
                  >
                    <Button type="primary" loading={busy} disabled={needsReview && !acknowledged}>确认并生成批次</Button>
                  </Popconfirm>
                </Space>
              )}
            </>
          ) : (
            <>
              <Divider orientation="left" style={{ margin: '8px 0' }}>大模型建议的模板</Divider>
              {proposal ? (
                <>
                  <Descriptions column={3} size="small" style={{ marginBottom: 8 }}>
                    <Descriptions.Item label="建议编码">{proposal.code || '（自动生成）'}</Descriptions.Item>
                    <Descriptions.Item label="建议名称">{proposal.name}</Descriptions.Item>
                    <Descriptions.Item label="类别">{proposal.category}</Descriptions.Item>
                  </Descriptions>
                  <Table
                    rowKey={(r) => r.name}
                    size="small"
                    pagination={false}
                    dataSource={proposal.fields || []}
                    columns={[
                      { title: '字段', dataIndex: 'name', width: 180 },
                      { title: '类型', dataIndex: 'dataType', width: 90, render: (t) => <Tag>{TYPE_CN[t] || t}</Tag> },
                      { title: '必填', dataIndex: 'required', width: 70, render: (v) => (v ? '是' : '—') },
                      { title: '长度', dataIndex: 'maxLength', width: 70 },
                      {
                        title: '字典值', dataIndex: 'dictValues', width: 200, ellipsis: true,
                        render: (v) => (v && v.length ? v.join('、') : '—'),
                      },
                      { title: '说明', dataIndex: 'fieldDescription', ellipsis: true },
                    ]}
                  />
                  {(proposal.rules || []).length > 0 && (
                    <List
                      size="small"
                      header={<b>建议规则（{proposal.rules.length} 条）</b>}
                      style={{ marginTop: 12 }}
                      dataSource={proposal.rules}
                      renderItem={(r) => (
                        <List.Item>
                          <Tag>{r.field}</Tag>
                          <Tag color="blue">{r.ruleType}</Tag>
                          <span style={{ color: '#666' }}>{r.message}</span>
                        </List.Item>
                      )}
                    />
                  )}
                  <Space style={{ marginTop: 16 }}>
                    <Popconfirm
                      title="采用这套建议创建模板？"
                      description="创建后可在「规则库」里继续完善字段与规则。"
                      onConfirm={doCreateTemplate}
                      okText="创建模板"
                    >
                      <Button type="primary" loading={busy}>采用建议，创建模板</Button>
                    </Popconfirm>
                  </Space>
                </>
              ) : <Empty description="模型未给出模板建议" />}
            </>
          ))}

          {result.review && <ReviewSnapshot review={result.review} />}

          {result.rawText && (
            <details style={{ marginTop: 16 }}>
              <summary style={{ cursor: 'pointer', color: '#1677ff' }}>查看提取到的原文</summary>
              <pre style={{ background: '#fafafa', padding: 12, borderRadius: 6, fontSize: 12, whiteSpace: 'pre-wrap' }}>
                {result.rawText}
              </pre>
            </details>
          )}
        </Card>
      )}

      <Card title={`识别历史（${recognitions.length}）`}>
        {recognitions.length ? (
          <Table
            rowKey="id"
            size="small"
            dataSource={recognitions}
            pagination={{ pageSize: 10 }}
            columns={[
              { title: 'ID', dataIndex: 'id', width: 70 },
              { title: '文件', dataIndex: 'fileName', ellipsis: true },
              {
                title: '结果', dataIndex: 'matched', width: 110,
                render: (m, r) => (r.status === 'failed'
                  ? <Tag color="red">失败</Tag>
                  : (m ? <Tag color="green">{r.templateCode}</Tag> : <Tag color="orange">未匹配</Tag>)),
              },
              {
                title: '置信度', dataIndex: 'confidence', width: 90,
                render: (c) => (c !== null && c !== undefined && c !== '' ? Math.round(Number(c) * 100) + '%' : '—'),
              },
              {
                title: '状态', dataIndex: 'status', width: 100,
                render: (s) => (
                  <Tag color={{ pending: 'blue', confirmed: 'green', created: 'purple', failed: 'red', rejected: 'default' }[s] || 'default'}>
                    {{ pending: '待处理', confirmed: '已生成批次', created: '已建模板', failed: '失败', rejected: '已忽略' }[s] || s}
                  </Tag>
                ),
              },
              { title: '时间', dataIndex: 'createdAt', width: 170 },
              {
                title: '操作', key: 'op', width: 90,
                render: (_, r) => <a onClick={() => openRecognition(r.id)}>查看</a>,
              },
            ]}
          />
        ) : <Empty description="还没有识别记录" />}
      </Card>
    </div>
  );
}
