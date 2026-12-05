import React, { useEffect, useMemo, useState } from 'react';
import {
  Card, Select, Button, Space, Table, Tag, Row, Col, Statistic, Modal, Input,
  message, Alert, Descriptions, Empty, Popconfirm, Tabs, Tooltip,
} from 'antd';
import {
  fetchTemplateDataOverview, fetchTemplateRows, validateTemplateAll,
  fetchTemplateIssues, updateRowField, promoteTemplateAll, fetchDrafts,
} from '../api';
import TemplateGroupSelect from '../components/TemplateGroupSelect';
import DraftsPage from './DraftsPage';

const ruleTypeCn = {
  required: '必填', length: '长度', regex: '格式', dict: '字典值', enum: '字典值',
  type: '数据类型', datatype: '数据类型', range: '数值范围', duplicate: '唯一性',
  unique: '唯一性', date_order: '日期逻辑', multivalue: '多值', conditional: '条件规则',
  cross_field: '跨字段', reference: '关联主数据', composite_unique: '组合唯一',
  preflight: '表头预检', whitespace: '空格检查',
};
const sevColor = { 错误: 'red', 警告: 'orange', 提示: 'blue' };
const STATUS_CN = {
  ok: { text: '正常', color: 'green' },
  error: { text: '有问题', color: 'red' },
  fixed: { text: '已修正', color: 'blue' },
};

/** 模板草案（原补齐与确认）：草案确认建模板 + 按模板管理数据校验 → 修正 → 入库 */
export default function VerifyPage({ onGo }) {
  const [overview, setOverview] = useState([]);
  const [code, setCode] = useState();
  const [stats, setStats] = useState(null);
  const [tab, setTab] = useState('data');
  const [pendingDrafts, setPendingDrafts] = useState(0);
  const [tabTouched, setTabTouched] = useState(false);

  const [rows, setRows] = useState([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [fields, setFields] = useState([]);
  const [onlyProblem, setOnlyProblem] = useState(false);
  const [loading, setLoading] = useState(false);

  const [issues, setIssues] = useState([]);
  const [issueTotal, setIssueTotal] = useState(0);
  const [issuePage, setIssuePage] = useState(1);
  const [severity, setSeverity] = useState();

  const [fixing, setFixing] = useState(null);
  const [fixValue, setFixValue] = useState('');
  const [busy, setBusy] = useState(false);
  const [promoteResult, setPromoteResult] = useState(null);
  const [refreshKey, setRefreshKey] = useState(0);

  const loadOverview = () => fetchTemplateDataOverview()
    .then((r) => {
      setOverview(r.data || []);
      if (!code && r.data?.length) setCode(r.data[0].templateCode);
    })
    .catch(() => {});

  const loadPendingDrafts = () => fetchDrafts('pending')
    .then((r) => {
      const n = (r.data || []).length;
      setPendingDrafts(n);
      // 首次进入且有待确认草案时，默认停在草案页签（用户手动切过就不再抢）
      if (n > 0 && !tabTouched) setTab('drafts');
    })
    .catch(() => {});

  const loadRows = (c = code, p = page, s = size, op = onlyProblem) => {
    if (!c) return;
    setLoading(true);
    fetchTemplateRows(c, p, s, op)
      .then((r) => {
        setRows(r.data.content || []);
        setTotal(r.data.total || 0);
        setFields(r.data.fields || []);
      })
      .catch((e) => message.error('加载数据失败：' + (e.response?.data?.message || e.message)))
      .finally(() => setLoading(false));
  };

  const loadIssues = (c = code, p = issuePage, sev = severity) => {
    if (!c) return;
    fetchTemplateIssues(c, p, 20, sev)
      .then((r) => {
        setIssues(r.data.content || []);
        setIssueTotal(r.data.total || 0);
      })
      .catch(() => {});
  };

  useEffect(() => { loadOverview(); loadPendingDrafts(); }, []);

  useEffect(() => {
    if (!code) return;
    setStats(null);
    setPromoteResult(null);
    setPage(1);
    setIssuePage(1);
    loadRows(code, 1, size, onlyProblem);
    loadIssues(code, 1, severity);
  }, [code]);

  const current = useMemo(
    () => overview.find((o) => o.templateCode === code),
    [overview, code],
  );

  const doValidate = async () => {
    if (!code) return;
    setBusy(true);
    try {
      const r = await validateTemplateAll(code);
      setStats(r.data);
      message.success(`校验完成：${r.data.totalRows} 行，${r.data.problemCount} 个问题`);
      loadRows(code, 1, size, onlyProblem);
      loadIssues(code, 1, severity);
      loadOverview();
      setRefreshKey((k) => k + 1);
      setTab('issues');
    } catch (e) {
      message.error('校验失败：' + (e.response?.data?.message || e.message));
    } finally {
      setBusy(false);
    }
  };

  const doPromote = async () => {
    if (!code) return;
    setBusy(true);
    try {
      const r = await promoteTemplateAll(code);
      setPromoteResult(r.data);
      message.success(`入库完成：新增 ${r.data.inserted || 0} 行`);
      loadOverview();
      setRefreshKey((k) => k + 1);
    } catch (e) {
      message.error('入库失败：' + (e.response?.data?.message || e.message));
    } finally {
      setBusy(false);
    }
  };

  const doFix = async () => {
    if (!fixing) return;
    try {
      await updateRowField(fixing.rowId, fixing.fieldName, fixValue);
      message.success('已修正，建议重新校验确认');
      setFixing(null);
      loadIssues(code, issuePage, severity);
      loadRows(code, page, size, onlyProblem);
    } catch (e) {
      message.error('修正失败：' + (e.response?.data?.message || e.message));
    }
  };

  const dataColumns = [
    { title: '批次', dataIndex: 'batchNo', width: 190, fixed: 'left' },
    { title: '行号', dataIndex: 'rowNo', width: 70, fixed: 'left' },
    ...fields.slice(0, 6).map((f) => ({
      title: f,
      key: f,
      width: 150,
      ellipsis: true,
      render: (_, r) => {
        const v = r.data?.[f];
        return v === null || v === undefined || v === ''
          ? <span style={{ color: '#ccc' }}>—</span> : String(v);
      },
    })),
    {
      title: '问题', dataIndex: 'issueCount', width: 80,
      render: (n) => (n > 0 ? <Tag color="red">{n}</Tag> : <Tag color="green">0</Tag>),
    },
    {
      title: '状态', dataIndex: 'checkStatus', width: 90,
      render: (s) => {
        const m = STATUS_CN[s] || { text: s, color: 'default' };
        return <Tag color={m.color}>{m.text}</Tag>;
      },
    },
  ];

  const issueColumns = [
    { title: '批次', dataIndex: 'batchNo', width: 180 },
    { title: '行号', dataIndex: 'rowNo', width: 70 },
    { title: '字段', dataIndex: 'fieldName', width: 140 },
    { title: '规则', dataIndex: 'ruleType', width: 100, render: (t) => <Tag>{ruleTypeCn[t] || t}</Tag> },
    { title: '级别', dataIndex: 'severity', width: 80, render: (s) => <Tag color={sevColor[s] || 'default'}>{s}</Tag> },
    { title: '说明', dataIndex: 'message', ellipsis: true },
    {
      title: '当前值', dataIndex: 'currentValue', width: 140, ellipsis: true,
      render: (v) => (v ? <Tooltip title={v}>{v}</Tooltip> : '—'),
    },
    {
      title: '操作', key: 'op', width: 80,
      render: (_, r) => (r.rowId
        ? <a onClick={() => { setFixing(r); setFixValue(r.currentValue || ''); }}>修正</a>
        : <span style={{ color: '#bbb' }}>—</span>),
    },
  ];

  const handleAdopted = (r) => {
    loadPendingDrafts();
    loadOverview();
    if (r?.templateCode) {
      setCode(r.templateCode);
      setTab('data');
    }
  };

  /** 数据/问题清单页签共用头部：模板选择 + 操作条 + 统计。
   *  放在页签内容里而不是 Tabs 上方，这样页签栏始终固定在页面顶部，切换页签不会跳位置。 */
  const renderDataHeader = () => (
    <>
      <TemplateGroupSelect
        value={code}
        onChange={setCode}
        title="补齐与确认 · 选择模板"
        refreshKey={refreshKey}
      />

      {code && (
        <>
          <Card size="small" style={{ marginBottom: 16 }}>
            <Space size="large" wrap>
              <span>
                当前模板：<b>{current?.templateCode}</b> · {current?.templateName}
                <Tag style={{ marginLeft: 8 }} color="blue">{current?.batchCount ?? 0} 个批次</Tag>
              </span>
              <Button type="primary" loading={busy} onClick={doValidate}>校验该模板全部数据</Button>
              <Popconfirm
                title="确认入库？"
                description={`将把「${current?.templateName}」下 ${current?.rowCount ?? 0} 行全部写入目标表`}
                onConfirm={doPromote}
                okText="入库"
              >
                <Button loading={busy}>一键入库</Button>
              </Popconfirm>
              {onGo && <Button type="link" onClick={() => onGo('pool')}>去数据池上传更多数据 →</Button>}
            </Space>
          </Card>

          <Row gutter={16} style={{ marginBottom: 16 }}>
            {[
              { title: '数据行数', value: current?.rowCount ?? 0 },
              { title: '涉及批次', value: current?.batchCount ?? 0 },
              { title: '问题总数', value: stats ? stats.problemCount : (current?.issueCount ?? 0) },
              { title: '错误', value: stats ? stats.error : '—' },
              { title: '警告', value: stats ? stats.warning : '—' },
              { title: '有问题行数', value: stats ? stats.errorRows : '—' },
            ].map((s) => (
              <Col span={4} key={s.title}>
                <Card className="stat-card"><Statistic title={s.title} value={s.value} /></Card>
              </Col>
            ))}
          </Row>

          {promoteResult && (
            <Alert
              type={(promoteResult.inserted || 0) > 0 ? 'success' : 'warning'}
              showIcon
              style={{ marginBottom: 16 }}
              message={`入库完成 → ${promoteResult.target}`}
              description={`新增 ${promoteResult.inserted || 0} 行，更新 ${promoteResult.updated || 0} 行，跳过 ${promoteResult.skipped || 0} 行`}
            />
          )}
        </>
      )}
    </>
  );

  return (
    <div>
      <Card>
        <Tabs
          activeKey={tab}
          onChange={(k) => { setTab(k); setTabTouched(true); }}
          items={[
            {
              key: 'drafts',
              label: `模板草案（${pendingDrafts}）`,
              children: <DraftsPage onAdopted={handleAdopted} />,
            },
            {
              key: 'data',
              label: `数据（${total}）`,
              children: !code ? (
                <div>
                  {renderDataHeader()}
                  <Empty description="先在上方选择一个模板" />
                </div>
              ) : (
                <div>
                  {renderDataHeader()}
                  <Space style={{ marginBottom: 12 }}>
                    <Button
                      size="small"
                      type={onlyProblem ? 'primary' : 'default'}
                      onClick={() => {
                        const v = !onlyProblem;
                        setOnlyProblem(v);
                        setPage(1);
                        loadRows(code, 1, size, v);
                      }}
                    >
                      只看有问题行
                    </Button>
                    <span style={{ color: '#999', fontSize: 12 }}>
                      该模板下所有批次的数据合并展示（批次 + 行号可回溯到原文件）
                    </span>
                  </Space>
                  <Table
                    rowKey="id"
                    size="small"
                    loading={loading}
                    dataSource={rows}
                    scroll={{ x: 1400 }}
                    pagination={{
                      current: page,
                      pageSize: size,
                      total,
                      showSizeChanger: true,
                      showTotal: (t) => `共 ${t} 行`,
                      onChange: (p, s) => { setPage(p); setSize(s); loadRows(code, p, s, onlyProblem); },
                    }}
                    columns={dataColumns}
                    expandable={{
                      expandedRowRender: (r) => (
                        <div style={{ padding: '4px 8px' }}>
                          <Descriptions column={3} size="small">
                            {fields.map((f) => (
                              <Descriptions.Item key={f} label={f}>
                                {r.data?.[f] || <span style={{ color: '#ccc' }}>—</span>}
                              </Descriptions.Item>
                            ))}
                          </Descriptions>
                        </div>
                      ),
                    }}
                  />
                </div>
              ),
            },
            {
              key: 'issues',
              label: `问题清单（${issueTotal}）`,
              children: !code ? (
                <div>
                  {renderDataHeader()}
                  <Empty description="先在上方选择一个模板" />
                </div>
              ) : (
                <div>
                  {renderDataHeader()}
                  <Space style={{ marginBottom: 12 }}>
                    <span>级别：</span>
                    <Select
                      allowClear
                      style={{ width: 140 }}
                      placeholder="全部"
                      value={severity}
                      onChange={(v) => { setSeverity(v); setIssuePage(1); loadIssues(code, 1, v); }}
                      options={['错误', '警告', '提示'].map((v) => ({ value: v, label: v }))}
                    />
                  </Space>
                  <Table
                    rowKey="id"
                    size="small"
                    dataSource={issues}
                    scroll={{ x: 1200 }}
                    pagination={{
                      current: issuePage,
                      pageSize: 20,
                      total: issueTotal,
                      showTotal: (t) => `共 ${t} 条`,
                      onChange: (p) => { setIssuePage(p); loadIssues(code, p, severity); },
                    }}
                    columns={issueColumns}
                  />
                </div>
              ),
            },
          ]}
        />
      </Card>

      <Modal
        title={`修正：${fixing?.fieldName || ''}`}
        open={!!fixing}
        onOk={doFix}
        onCancel={() => setFixing(null)}
        okText="保存"
      >
        <div style={{ marginBottom: 8, color: '#999', fontSize: 12 }}>{fixing?.message}</div>
        <Input
          value={fixValue}
          onChange={(e) => setFixValue(e.target.value)}
          placeholder="输入正确值"
        />
      </Modal>
    </div>
  );
}
