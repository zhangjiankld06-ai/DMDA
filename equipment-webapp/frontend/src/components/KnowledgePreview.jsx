import React, { useCallback, useState } from 'react';
import { Alert, Button, Card, Descriptions, Input, Modal, Space, Table, Tag } from 'antd';
import { FileSearchOutlined } from '@ant-design/icons';
import { fetchKnowledgePreview } from '../api';
import ReadOnlyPreview, { PreviewHeading } from './ReadOnlyPreview';

const labels = { DEFECT: '缺陷记录', ORDER: '维修工单', REPORT: '检修报告' };
const facts = [
  ['symptom', '故障现象'], ['cause', '报告所列原因'], ['action', '已执行措施'], ['result', '验收结果'],
];
const states = { FOUND: ['有记录', 'blue'], CONFLICT: ['来源冲突', 'orange'], MISSING: ['无依据', 'default'] };

function SourceDetail({ item, close }) {
  return <Modal title="原文依据" open onCancel={close} footer={null} width={610}>
    <Descriptions size="small" column={2} bordered styles={{ label: { width: 98, whiteSpace: 'nowrap' } }}>
      <Descriptions.Item label="来源类型">{labels[item.sourceType]}</Descriptions.Item>
      <Descriptions.Item label="记录 ID">{item.recordId}</Descriptions.Item>
      <Descriptions.Item label="版本">{item.version}</Descriptions.Item>
      {item.page != null && <Descriptions.Item label="页码">第 {item.page} 页</Descriptions.Item>}
      {item.workBillNo && <Descriptions.Item label="工单号">{item.workBillNo}</Descriptions.Item>}
      <Descriptions.Item label="字段路径" span={2}><code>{item.path}</code></Descriptions.Item>
      <Descriptions.Item label="原始摘录" span={2}>
        <div style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{item.excerpt}</div>
      </Descriptions.Item>
    </Descriptions>
  </Modal>;
}

function EventFacts({ data }) {
  const [source, open] = useState(null);
  const conflicts = facts.filter(([key]) => data[key].state === 'CONFLICT');
  const reference = (item) => <Button type="link" size="small" className="record-source"
    icon={<FileSearchOutlined />} onClick={() => open(item)}>
    {labels[item.sourceType]} {item.recordId} · 版本 {item.version}{item.page != null && ' · 第 ' + item.page + ' 页'}
  </Button>;
  const columns = [
    { title: '物料编码', dataIndex: 'materialCode', render: v => v ?? '未提供' },
    { title: '备件名称', dataIndex: 'materialName', render: v => v ?? '未提供' },
    { title: '实际消耗', dataIndex: 'consumption', render: v => <strong>{v ?? '未记录'}</strong> },
    { title: '单位', dataIndex: 'unit', render: v => v ?? '—' },
    { title: '原文依据', render: (_, part) => reference(part) },
  ];
  return <div className="event-facts">
    <PreviewHeading title={'设备 ' + data.equipmentId + '　/　事件 ' + data.eventId}
      description="按来源原文整理，仅展示明确记载的事实。">
      <span>可见记录<strong>{data.recordIds.length}</strong></span>
      <span>有冲突的项目<strong>{conflicts.length}</strong></span>
      <span>用料明细<strong>{data.parts.length}</strong></span>
    </PreviewHeading>
    {conflicts.length > 0 && <Alert type="warning" showIcon
      message={conflicts.map(([, title]) => title).join('、') + '不一致，请对照原文核实。'} />}
    <div className="event-rows">
      {facts.map(([key, title]) => {
        const { state, candidates } = data[key];
        const [status, color] = states[state];
        return <section key={key} data-fact={key} className={state === 'CONFLICT' ? 'conflicting' : ''}>
          <h4>{title}</h4><Tag color={color}>{status}</Tag>
          <div>{candidates.length ? candidates.map(item =>
            <div key={JSON.stringify([item.recordId, item.version, item.path])} className="event-value">
              <span>{item.value}</span>{reference(item)}
            </div>) : <span className="preview-caption">暂无明确记录</span>}</div>
        </section>;
      })}
    </div>
    <h4>备件消耗</h4>
    {data.parts.length ? <Table size="small" columns={columns} dataSource={data.parts}
      rowKey={item => JSON.stringify([item.recordId, item.version, item.path])}
      pagination={false} scroll={{ x: 650 }} /> : <span className="preview-caption">没有实际用料明细</span>}
    {source && <SourceDetail item={source} close={() => open(null)} />}
  </div>;
}

export default function KnowledgePreview({ equipmentId, equipmentInput, onEquipmentChange }) {
  const [input, setInput] = useState('EV-01');
  const eventId = input.trim();
  const load = useCallback(async signal => {
    const response = await fetchKnowledgePreview(equipmentId, eventId, signal);
    if (response.data?.equipmentId !== String(equipmentId) || response.data?.eventId !== eventId) {
      throw new Error('Preview scope mismatch');
    }
    return response;
  }, [equipmentId, eventId]);
  return <div className="knowledge-preview">
    <Card>
      <PreviewHeading title="知识抽取预览" description="每次查询一台设备的一个事件。可输入编号，或选择下方演示样例。" />
      <Space size={24} wrap>
        <Space>设备 ID {equipmentInput}
          {[101, 102].map(id => <Button key={id} data-equipment={id}
            type={equipmentId === id ? 'primary' : 'default'}
            onClick={() => onEquipmentChange(id)}>{id}</Button>)}
        </Space>
        <Space>事件号
          <Input aria-label="事件号" value={input} allowClear placeholder="完整事件号"
            onChange={e => setInput(e.target.value)} style={{ width: 145 }} />
          {['EV-01', 'EV-02', 'EV-03'].map(id => <Button key={id} data-event={id}
            type={eventId === id ? 'primary' : 'default'} onClick={() => setInput(id)}>{id}</Button>)}
        </Space>
      </Space>
    </Card>
    <Card>
      {Number.isSafeInteger(equipmentId) && equipmentId > 0 && eventId
        ? <ReadOnlyPreview scope={JSON.stringify([equipmentId, eventId])} load={load}
          missing="该设备和事件下没有可见记录，请检查编号。">{data => <EventFacts data={data} />}</ReadOnlyPreview>
        : <Alert type="info" showIcon message="请填写有效的设备 ID 和完整事件号。" />}
    </Card>
  </div>;
}
