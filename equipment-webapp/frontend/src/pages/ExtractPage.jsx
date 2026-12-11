import React, { useEffect, useMemo, useState } from 'react';
import { Card, Select, Table, Tag, Space, Descriptions, Empty, Progress, Button, Alert, Tabs } from 'antd';
import { fetchBatches, fetchBatch, fetchRows, fetchRulePack } from '../api';
import RecognitionPanel from '../components/RecognitionPanel';

/** 识别与抽取：展示批次解析结果与字段命中情况 */
export default function ExtractPage({ batchId, onSelectBatch, onGo, focusRecognitionId, onFocusRecognitionConsumed }) {
  const [activeTab, setActiveTab] = useState('parse');
  const [batches, setBatches] = useState([]);
  const [batch, setBatch] = useState(null);
  const [headers, setHeaders] = useState([]);
  const [pack, setPack] = useState(null);
  const [sample, setSample] = useState([]);

  useEffect(() => {
    if (focusRecognitionId !== null && focusRecognitionId !== undefined) setActiveTab('ai');
  }, [focusRecognitionId]);

  useEffect(() => {
    fetchBatches().then((r) => {
      setBatches(r.data);
      if (!batchId && r.data.length) onSelectBatch(r.data[0].id);
    }).catch(() => {});
  }, []);

  useEffect(() => {
    if (!batchId) return;
    fetchBatch(batchId).then((r) => {
      setBatch(r.data);
      if (r.data.templateCode) {
        fetchRulePack(r.data.templateCode).then((x) => setPack(x.data)).catch(() => {});
      }
    }).catch(() => {});
    fetchRows(batchId, { page: 1, size: 5 }).then((r) => {
      const rows = r.data.content || [];
      setSample(rows);
      const keys = rows.length ? Object.keys(rows[0].data).filter((k) => k !== '__row_no__') : [];
      setHeaders(keys);
    }).catch(() => {});
  }, [batchId]);

  const fields = pack?.fields || [];

  const coverage = useMemo(() => {
    if (!fields.length) return 0;
    const hit = fields.filter((f) => headers.includes(f.nameNorm)).length;
    return Math.round((hit / fields.length) * 100);
  }, [fields, headers]);

  const matched = fields.filter((f) => headers.includes(f.nameNorm));
  const missing = fields.filter((f) => !headers.includes(f.nameNorm));
  const missingRequired = missing.filter((f) => f.required);
  const extra = headers.filter((h) => !fields.some((f) => f.nameNorm === h));

  const parseContent = (
    <div>
      <Card style={{ marginBottom: 16 }}>
        <Space size="large">
          <span>选择批次：</span>
          <Select
            style={{ width: 380 }}
            value={batchId}
            onChange={onSelectBatch}
            options={batches.map((b) => ({ value: b.id, label: `${b.batchNo} · ${b.fileName}` }))}
            placeholder="选择批次"
          />
          {batch && (
            <Tag color={coverage === 0 && headers.length > 0 && fields.length > 0 ? 'red' : 'blue'}>
              {batch.templateCode}{coverage === 0 && headers.length > 0 && fields.length > 0 ? ' · 未匹配' : ''}
            </Tag>
          )}
        </Space>
      </Card>

      {!batch ? (
        <Card><Empty description="暂无批次，请先上传 Excel" /></Card>
      ) : (
        <>
          <Card title="批次解析结果" style={{ marginBottom: 16 }}>
            <Descriptions column={3} size="small">
              <Descriptions.Item label="批次号">{batch.batchNo}</Descriptions.Item>
              <Descriptions.Item label="原始文件">{batch.fileName}</Descriptions.Item>
              <Descriptions.Item label="数据行数">{batch.totalRows}</Descriptions.Item>
              <Descriptions.Item label="模板">{batch.templateCode} · {pack?.templateName}</Descriptions.Item>
              <Descriptions.Item label="识别字段数">{headers.length}</Descriptions.Item>
              <Descriptions.Item label="字段命中率">
                <Progress percent={coverage} size="small" style={{ width: 140 }} />
              </Descriptions.Item>
            </Descriptions>
          </Card>

          {coverage === 0 && headers.length > 0 && fields.length > 0 && (
            <Alert
              type="error"
              showIcon
              style={{ marginBottom: 16 }}
              message="该批次没有匹配到合适的模板（字段命中率 0%）"
              description={
                <div style={{ fontSize: 12 }}>
                  数据列与模板「{batch.templateCode}」的字段完全对不上，继续用它校验只会产生误报。
                  大模型已根据这份文件的表头推断出一套模板草案，
                  请到 <a onClick={() => onGo && onGo('verify')}><b>模板草案</b></a> 页面检查修改后采纳。
                </div>
              }
              action={
                <Button size="small" type="primary" danger onClick={() => onGo && onGo('verify')}>
                  去处理模板草案
                </Button>
              }
            />
          )}

          {(missingRequired.length > 0 || extra.length > 0) && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 16 }}
              message={`字段对不上：缺少必填列 ${missingRequired.length} 个${extra.length ? `，多出模板外列 ${extra.length} 个` : ''}`}
              description={
                <div style={{ fontSize: 12 }}>
                  {missingRequired.length > 0 && (
                    <div>
                      缺少必填列：<b style={{ color: '#cf1322' }}>{missingRequired.map((f) => f.nameNorm).join('、')}</b>
                      （这些列的所有行都会报「必填缺失」）
                    </div>
                  )}
                  {extra.length > 0 && (
                    <div>
                      模板外列：{extra.join('、')}（不参与校验与入库；若是名称差异，请对照「字段标准库」的字段名）
                    </div>
                  )}
                </div>
              }
            />
          )}

          <Card
            title={`字段清单（命中 ${matched.length} / 模板 ${fields.length}）`}
            extra={<Button type="link" onClick={() => onGo && onGo('verify')}>去校验 →</Button>}
            style={{ marginBottom: 16 }}
          >
            <Space wrap size={[8, 8]}>
              {fields.map((f) => (
                <Tag key={f.nameNorm} color={headers.includes(f.nameNorm) ? 'green' : 'default'}>
                  {f.nameNorm}{f.required ? ' *' : ''}
                </Tag>
              ))}
            </Space>
          </Card>

          <Card title="抽取结果预览（前 5 行）">
            {sample.length ? (
              <Table
                rowKey="id"
                size="small"
                scroll={{ x: 1600 }}
                pagination={false}
                dataSource={sample}
                columns={[
                  { title: '行号', dataIndex: 'rowNo', width: 70, fixed: 'left' },
                  ...headers.slice(0, 12).map((h) => ({
                    title: h,
                    key: h,
                    width: 140,
                    ellipsis: true,
                    render: (_, r) => r.data[h] || '-',
                  })),
                ]}
              />
            ) : <Empty description="暂无数据" />}
          </Card>
        </>
      )}
    </div>
  );

  return (
    <Tabs
      activeKey={activeTab}
      onChange={setActiveTab}
      items={[
        { key: 'parse', label: '台账解析', children: parseContent },
        {
          key: 'ai',
          label: '智能识别（图片/PDF/Word）',
          children: (
            <RecognitionPanel
              onBatchCreated={onSelectBatch}
              focusRecognitionId={focusRecognitionId}
              onFocusRecognitionConsumed={onFocusRecognitionConsumed}
            />
          ),
        },
      ]}
    />
  );
}
