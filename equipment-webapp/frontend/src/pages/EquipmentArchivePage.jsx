import React, { useEffect, useState } from 'react';
import {
  Alert, Button, Card, Collapse, Descriptions, Empty, Input, Modal, Progress,
  Space, Spin, Table, Tabs, Tag, Typography,
} from 'antd';
import { ArrowLeftOutlined, FileSearchOutlined, ReloadOutlined } from '@ant-design/icons';
import { fetchArchive, saveArchiveReview, searchArchives } from '../api';
import { confidenceOf } from '../components/recognitionConfidence';
import LedgerPreview from '../components/LedgerPreview';

const previewOnly = import.meta.env.VITE_DMDA_R01 === 'true';

const labels = ['设备图纸或说明书', '设计选型', '采购制造', '安装调试与验收', '维护手册', '工程资料'];
const display = value => value === '' || value == null ? '—' : value;
const errorOf = e => e.response?.data?.message || '无法访问档案服务，请检查后端与数据库配置。';
const columnsOf = pairs => pairs.map(([dataIndex, title]) => ({ dataIndex, title, render: display }));
const wide = { width: '100%', minWidth: 0 };

function Evidence({ field }) {
  const [open, setOpen] = useState(false);
  const e = field.evidence;
  if (!e) return <Tag color="orange">缺少证据</Tag>;
  return <>
    <Button type="link" style={{ padding: 0 }} onClick={() => setOpen(true)}>
      {e.locator || '位置待查'} · {e.revision}
    </Button>
    <Modal open={open} onCancel={() => setOpen(false)} footer={null} title={field.name + ' · 识别依据'}>
      <Descriptions column={1} size="small" bordered items={[
        ['文档 ID', e.documentId], ['附件', e.fileName], ['附件 ID', e.fileId], ['版本', e.revision],
        ['位置', e.locator], ['摘录', e.excerpt], ['原文单位', e.sourceUnit],
        ['识别记录', e.recognitionId], ['识别字段', e.fieldKey], ['表格行号', e.rowNo], ['SHA-256', e.sha256],
      ].map(([label, value]) => ({ key: label, label, children: display(value) }))} />
    </Modal>
  </>;
}

function Documents({ files }) {
  const groups = new Map(labels.map((name, i) => ['0' + (i + 1), { name, rows: [] }]));
  for (const file of files) {
    if (!groups.has(file.category)) groups.set(file.category, { name: '其他目录', rows: [] });
    groups.get(file.category).rows.push(file);
  }
  return <Collapse defaultActiveKey={['01']} items={Array.from(groups, ([key, group]) => ({
    key, label: key + '　' + group.name + '（' + new Set(group.rows.map(f => f.documentId)).size + ' 份）',
    children: <Table rowKey={r => JSON.stringify([r.documentId, r.fileId, r.revision])}
      size="small" dataSource={group.rows} pagination={false} scroll={{ x: 960 }} columns={[
        ...columnsOf([['title','文档'], ['docCode','文档编码'], ['archiveNo','档案编号'], ['fileName','附件'], ['revision','版本']]),
        { title: '来源标识', render: (_, f) => <>
          目录 {f.catalogCode} / {f.catalogId}<br />文档 {f.documentId}　附件 {display(f.fileId)}
        </> },
      ]} />,
  }))} />;
}

function Records({ records }) {
  if (!records.length) return <Empty description="暂无核对记录" />;
  return <Collapse defaultActiveKey={[String(records[0].number)]} items={records.map(r => ({
    key: String(r.number), label: '第 ' + r.number + ' 次　' + r.actor + '　' + r.time.replace('T', ' '),
    children: <Table size="small" rowKey={r => r.field.id} pagination={false} dataSource={r.fields} columns={[
      { title: '参数', render: (_, row) => row.field.name },
      { title: '当时原值', render: (_, row) => display(row.field.original) },
      { title: '识别值', render: (_, row) => display(row.field.detected) },
      { title: '当时置信度', render: (_, row) => confidenceOf(row.field.confidence, 0.8).percent },
      { title: '核对结果', render: (_, row) => row.field.hold || row.value + ' ' + row.field.unit },
      { title: '来源', render: (_, row) => <Evidence field={row.field} /> },
    ]} />,
  }))} />;
}

function Review({ detail, onSaved, saving, setSaving }) {
  const { fields, device, threshold } = detail;
  const [draft, setDraft] = useState(() => Object.fromEntries(fields.map(f =>
    [f.id, { id: f.id, confirmed: false, value: f.hold ? null : f.detected ?? '' }])));
  const [error, showError] = useState('');
  const confirmed = fields.filter(f => draft[f.id].confirmed).length;
  function patch(id, change) {
    setDraft(prev => ({ ...prev, [id]: { ...prev[id], ...change } }));
    showError('');
  }
  async function submit() {
    setSaving(true);
    try {
      const response = await saveArchiveReview(device.id, {
        basis: detail.basis, decisions: fields.map(f => draft[f.id]),
      });
      onSaved(response.data);
    } catch (e) { showError(errorOf(e)); }
    finally { setSaving(false); }
  }
  if (!fields.length) return <Empty description="当前设备尚无技术参数" />;
  return <Space direction="vertical" style={wide} size={14}>
    <Typography.Text type="secondary">
      对照已关联附件的识别结果逐项确认。证据或单位不足时只能确认暂缺。核对单保存在 DMDA，不修改平台原值。
    </Typography.Text>
    <Table size="middle" pagination={false} rowKey="id" dataSource={fields} scroll={{ x: 940 }} columns={[
      { title: '参数', render: (_, f) => <><b>{f.name}</b><br /><Typography.Text type="secondary">{f.code}</Typography.Text></> },
      { title: '平台原值', dataIndex: 'original', render: display },
      { title: '识别值', render: (_, f) => <Space>{display(f.detected)}
        {f.detected != null && f.original !== f.detected &&
          <Tag color={f.original ? 'orange' : 'blue'}>{f.original ? '差异' : '待补'}</Tag>}</Space> },
      { title: '单位', dataIndex: 'unit', render: display },
      { title: '来源 / 版本', render: (_, f) => <Evidence field={f} /> },
      { title: '置信度', render: (_, f) => {
        const c = confidenceOf(f.confidence, threshold);
        return <Tag color={c.needsReview ? 'orange' : 'green'}>{c.percent}{c.state === 'low' && ' · 低'}</Tag>;
      } },
      { title: '人工确认值', width: 155, render: (_, f) => f.hold ? <Tag color="orange">{f.hold}</Tag> :
        <Input disabled={saving} aria-label={f.name + '确认值'} value={draft[f.id].value}
          onChange={e => patch(f.id, { value: e.target.value, confirmed: false })} /> },
      { title: '逐项核对', width: 114, render: (_, f) =>
        <Button size="small" disabled={saving || (!f.hold && !draft[f.id].value?.trim())}
          aria-pressed={draft[f.id].confirmed} aria-label={f.name + '核对'}
          onClick={() => patch(f.id, { confirmed: !draft[f.id].confirmed })}>
          {draft[f.id].confirmed ? '✓ 已核对' : f.hold ? '确认暂缺' : '确认'}
        </Button> },
    ]} />
    {error && <Alert type="error" showIcon message={error} />}
    <Space wrap>
      <Progress steps={Math.min(10, fields.length)} percent={confirmed / fields.length * 100} showInfo={false} />
      已核对 {confirmed} / {fields.length}
      <Button type="primary" disabled={confirmed !== fields.length} loading={saving} onClick={submit}>
        保存核对单
      </Button>
    </Space>
  </Space>;
}

function Detail({ id, back }) {
  const [data, setData] = useState(null);
  const [error, showError] = useState('');
  const [saving, setSaving] = useState(false);
  const [load, reload] = useState(0);
  const [tab, select] = useState(previewOnly ? 'preview' : 'fields');
  const [receipt, saved] = useState(null);
  useEffect(() => {
    const request = new AbortController();
    setData(null);
    showError('');
    fetchArchive(id, request.signal).then(r => {
      if (!request.signal.aborted) setData(r.data);
    }).catch(e => {
      if (!request.signal.aborted) showError(errorOf(e));
    });
    return () => request.abort();
  }, [id, load]);
  const d = data?.device;
  return <Space direction="vertical" size={16} style={wide}>
    <Space>
      <Button aria-label="返回设备列表" icon={<ArrowLeftOutlined />} disabled={saving} onClick={back}>返回设备列表</Button>
      <Button icon={<ReloadOutlined />} disabled={saving} onClick={() => {
        saved(null); reload(v => v + 1);
      }}>重新读取识别结果</Button>
      {!previewOnly && <Typography.Text type="secondary">返回或重新读取会清空尚未保存的核对内容</Typography.Text>}
    </Space>
    {receipt && <Alert showIcon type="success" message={'核对单已保存至 DMDA · 第 ' + receipt.number + ' 次核对'} />}
    {error ? <Alert type="error" message={error} /> : !d ? <Spin /> : <>
      <Card title={<Space>{d.name}<Tag color="blue">{d.tag}</Tag><Tag>{d.status || '状态未知'}</Tag></Space>}
        extra={<Tag color={d.source === 'P1_DEMO' ? 'orange' : 'blue'}>{d.source === 'P1_DEMO' ? '隔离演示库' : d.source}</Tag>}>
        <Descriptions size="small" column={{ xs: 1, sm: 1, lg: 2, xxl: 3 }} items={[
          ['设备编码', d.code], ['平台 ID', d.platformId], ['DMDA 设备 ID', d.equipmentId],
          ['所属组织', d.org], ['所属装置', d.unit], ['在役区间', d.period],
        ].map(([label, value]) => ({ key: label, label, children: display(value) }))} />
      </Card>
      <Card styles={{ body: { paddingTop: 4 } }}>
        <Tabs activeKey={tab} onChange={select} items={[
          previewOnly ? { key: 'preview', label: '台账草稿预览', children:
            <LedgerPreview device={d} evidence={f => <Evidence field={f} />} /> }
          : { key: 'fields', label: '技术参数与智能补档', children:
            <Review detail={data} saving={saving} setSaving={setSaving} onSaved={r => {
              saved(r); select('history'); reload(v => v + 1);
            }} /> },
          { key: 'files', label: '档案目录', children: <Documents files={data.files} /> },
          { key: 'maintenance', label: '维修履历', children: <Table size="small" rowKey="key"
            dataSource={data.maintenance.map((v, key) => ({ ...v, key }))}
            columns={columnsOf([['billNo','工单编号'],['status','状态'],['materialCode','物料编码'],
              ['material','物料名称'],['consumption','消耗量'],['unit','单位']])} /> },
          { key: 'parts', label: '设备 BOM', children: <Table size="small" rowKey="key"
            dataSource={data.bom.map((v, key) => ({ ...v, key }))}
            columns={columnsOf([['bomId','BOM ID'],['component','部件'],['materialCode','物料编码'],
              ['material','物料名称'],['amount','数量'],['unit','单位']])} /> },
          { key: 'history', label: '核对记录（最近 20 次）', children: <Records records={data.reviews} /> },
        ]} />
      </Card>
    </>}
  </Space>;
}

export default function EquipmentArchivePage() {
  const [filter, search] = useState({ keyword: '', page: 1 });
  const [id, choose] = useState(null);
  const [result, setResult] = useState(null);
  const [error, showError] = useState('');
  useEffect(() => {
    const request = new AbortController();
    showError('');
    setResult(null);
    searchArchives(filter.keyword, filter.page, request.signal).then(r => {
      if (!request.signal.aborted) setResult(r.data);
    }).catch(e => {
      if (!request.signal.aborted) showError(errorOf(e));
    });
    return () => request.abort();
  }, [filter]);
  if (id) return <Detail key={id} id={id} back={() => choose(null)} />;
  return <Card className="equipment-archives" title="一机一档" extra={!previewOnly && <Button href="./pilot.html" target="_blank" rel="noopener">离线样例</Button>}>
    <Space direction="vertical" size={16} style={wide}>
      <Space wrap>
        <Input.Search allowClear defaultValue={filter.keyword} style={{ width: 350 }} placeholder="设备编码、名称或位号"
          onSearch={keyword => search({ keyword, page: 1 })} enterButton="检索" />
        {result?.items?.[0]?.source === 'P1_DEMO' && <Tag color="orange">隔离演示库 · 模拟数据</Tag>}
      </Space>
      <Typography.Text type="secondary">仅显示已授权设备。同位号时请核对组织、装置和在役区间。</Typography.Text>
      {error ? <Alert showIcon type="warning" message={error} /> : <>
        <Table rowKey="id" loading={!result} pagination={false} dataSource={result?.items || []} scroll={{ x: 860 }}
          columns={[...columnsOf([['code','设备编码'],['name','名称'],['tag','位号'],['org','组织'],
            ['unit','装置'],['period','在役区间'],['status','状态']]),
            { title: '操作', fixed: 'right', width: 130, render: (_, d) =>
              <Button type="link" icon={<FileSearchOutlined />} onClick={() => choose(d.id)}>查看档案</Button> }]} />
        <Space>
          <Button disabled={filter.page === 1 || !result} onClick={() => search({ ...filter, page: filter.page - 1 })}>上一页</Button>
          第 {filter.page} 页
          <Button disabled={!result?.hasNext} onClick={() => search({ ...filter, page: filter.page + 1 })}>下一页</Button>
        </Space>
      </>}
    </Space>
  </Card>;
}
