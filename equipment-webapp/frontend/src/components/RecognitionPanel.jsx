import React, { useEffect, useState } from 'react';
import {
  Card, Table, Button, Tag, Space, Empty, Alert, Input, Progress, message,
  Descriptions, Divider, List, Popconfirm, Tooltip,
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

/** 智能识别：图片/PDF 使用视觉模型；Word 正文/表格使用文本模型，再匹配模板。 */
export default function RecognitionPanel({ onBatchCreated, onTemplateCreated }) {
  const [attachments, setAttachments] = useState([]);
  const [recognitions, setRecognitions] = useState([]);
  const [loadingId, setLoadingId] = useState(null);
  const [result, setResult] = useState(null);
  const [fields, setFields] = useState({});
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

  const doRecognize = async (att) => {
    setLoadingId(att.id);
    setResult(null);
    try {
      const r = await recognizeAttachment(att.id);
      setResult(r.data);
      setFields(r.data.fields || {});
      loadRecognitions();
      message.success(r.data.matched ? `匹配到模板 ${r.data.templateCode}` : '未匹配到模板，已生成模板建议');
    } catch (e) {
      message.error('识别失败：' + (e.response?.data?.message || e.message));
    } finally {
      setLoadingId(null);
    }
  };

  const openRecognition = async (id) => {
    try {
      const r = await fetchRecognition(id);
      setResult({ ...r.data, proposal: r.data.proposal, missingRequired: [] });
      setFields(r.data.fields || {});
    } catch (e) {
      message.error('加载失败：' + e.message);
    }
  };

  const doConfirm = async () => {
    if (!result) return;
    setBusy(true);
    try {
      // 多行（表格截图）：不传覆盖值，后端按 rows 数组整体入库；单行（铭牌）：传用户核对过的字段
      const isMulti = Array.isArray(result.rows) && result.rows.length > 0;
      const r = await confirmRecognition(result.id, isMulti ? null : fields);
      message.success(`已生成批次 ${r.data.batchNo}（${r.data.totalRows || 1} 行），去「补齐与确认」校验`);
      setResult(null);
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

  return (
    <div>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message="智能识别：图片 / PDF / Word → 字段 → 自动匹配模板"
        description="图片/PDF 由视觉模型读图；Word 先抽取正文和表格，再由默认文本模型识别。匹配到模板（置信度 ≥75%）→ 确认后生成批次入数据池；匹配不上 → 由模型给出建议模板与规则，你确认后可一键建模板。"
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
          extra={<Tag color={result.matched ? 'green' : 'orange'}>{result.matched ? '匹配成功' : '未匹配'}</Tag>}
        >
          <Descriptions column={3} size="small" style={{ marginBottom: 12 }}>
            <Descriptions.Item label="识别方式">{result.engine === 'vision' ? '视觉识别' : '文本抽取'}</Descriptions.Item>
            <Descriptions.Item label="匹配模板">{result.templateCode || '—'}</Descriptions.Item>
            <Descriptions.Item label="置信度">
              {result.confidence ? (
                <Progress percent={Math.round(Number(result.confidence) * 100)} size="small" style={{ width: 140 }} />
              ) : '—'}
            </Descriptions.Item>
          </Descriptions>

          {result.reason && (
            <Alert type="warning" showIcon message={result.reason} style={{ marginBottom: 12 }} />
          )}

          {result.matched ? (
            <>
              {Array.isArray(result.rows) && result.rows.length > 0 ? (
                <>
                  <Divider orientation="left" style={{ margin: '8px 0' }}>
                    提取到的记录（{result.rows.length} 行 · 到「补齐与确认」中逐行修正）
                  </Divider>
                  <Table
                    size="small"
                    pagination={false}
                    scroll={{ x: 'max-content', y: 360 }}
                    dataSource={result.rows.map((row, i) => ({ ...row, __i: i }))}
                    rowKey="__i"
                    columns={(() => {
                      const keys = Object.keys(result.rows[0] || {});
                      return [
                        { title: '行', dataIndex: '__i', width: 56, fixed: 'left',
                          render: (i) => i + 1 },
                        ...keys.map((k) => ({
                          title: k, dataIndex: k, width: 150, ellipsis: true,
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
                        title: '值（可编辑）', dataIndex: 'v',
                        render: (v, r) => (
                          <Input
                            size="small"
                            value={fields[r.k] ?? ''}
                            onChange={(e) => setFields({ ...fields, [r.k]: e.target.value })}
                          />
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
              <Space style={{ marginTop: 16 }}>
                <Popconfirm
                  title="确认生成批次？"
                  description="将把这批字段写入数据池（单行），之后可正常校验与入库。"
                  onConfirm={doConfirm}
                  okText="确认"
                >
                  <Button type="primary" loading={busy}>确认并生成批次</Button>
                </Popconfirm>
              </Space>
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
          )}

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
                render: (m, r) => (m
                  ? <Tag color="green">{r.templateCode}</Tag>
                  : <Tag color="orange">未匹配</Tag>),
              },
              {
                title: '置信度', dataIndex: 'confidence', width: 90,
                render: (c) => (c ? Math.round(Number(c) * 100) + '%' : '—'),
              },
              {
                title: '状态', dataIndex: 'status', width: 100,
                render: (s) => (
                  <Tag color={{ pending: 'blue', confirmed: 'green', created: 'purple', rejected: 'default' }[s] || 'default'}>
                    {{ pending: '待处理', confirmed: '已生成批次', created: '已建模板', rejected: '已忽略' }[s] || s}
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
