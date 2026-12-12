import React, { useEffect, useRef, useState } from 'react';
import {
  Alert, Button, Card, Descriptions, Drawer, Form, Input, InputNumber, Modal,
  Select, Space, Spin, Steps, Table, Tag, Timeline, Typography, DatePicker,
} from 'antd';
import { PlusOutlined, ReloadOutlined, SyncOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import {
  agentCancelAction, confirmWorkOrderAction, fetchWorkOrder, fetchWorkOrders,
  recoverWorkOrderCommand, syncWorkOrder, workOrderAction,
} from '../api';

const STATUSES = [
  { value: 'CREATED', label: '已创建', color: 'blue' },
  { value: 'ACCEPTED', label: '已接收', color: 'cyan' },
  { value: 'IN_PROGRESS', label: '执行中', color: 'processing' },
  { value: 'COMPLETED', label: '已完工', color: 'success' },
  { value: 'CLOSED', label: '已关闭', color: 'default' },
];
const ACTIONS = {
  create: { label: '创建工单', tool: 'work_order.create' },
  accept: { label: '接收工单', tool: 'work_order.accept' },
  progress: { label: '反馈进度', tool: 'work_order.progress' },
  complete: { label: '完工', tool: 'work_order.complete' },
  close: { label: '关闭工单', tool: 'work_order.close' },
};
const COMMAND_STATUS = {
  SUCCEEDED: { label: '执行成功', color: 'success' },
  FAILED: { label: '执行失败', color: 'error' },
  UNKNOWN: { label: '结果待核查', color: 'warning' },
};

function statusTag(value) {
  const status = STATUSES.find((item) => item.value === value);
  return <Tag color={status?.color || 'default'}>{status?.label || value || '—'}</Tag>;
}

function errorMessage(error) {
  return error.response?.data?.message || error.response?.data?.result || error.message || '请求失败';
}

function parseResult(value) {
  if (value && typeof value === 'object') return value;
  if (typeof value !== 'string') return {};
  try {
    const parsed = JSON.parse(value);
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch {
    return {};
  }
}

function isUnknownResult(response, data) {
  const text = typeof data.result === 'string' ? data.result : JSON.stringify(data.result || {});
  return response.status === 202 || data.status === 'UNKNOWN'
    || /UNKNOWN|TIMEOUT|timeout|结果未知|超时/.test(text);
}

function initialValues(action) {
  if (action === 'create') {
    const plannedStart = dayjs().add(1, 'day').startOf('hour');
    return { plannedStart, plannedEnd: plannedStart.add(2, 'hour') };
  }
  if (action === 'progress') return { progressPercent: 50 };
  if (action === 'complete') return { actualFinish: dayjs() };
  return {};
}

function withoutEmpty(values) {
  return Object.fromEntries(Object.entries(values).filter(([, value]) => (
    value !== undefined && value !== null && value !== ''
  )));
}

function actionArguments(action, values, order) {
  if (action === 'create') {
    return {
      deviceExternalCode: values.deviceExternalCode.trim(),
      title: values.title.trim(),
      description: values.description.trim(),
      workType: values.workType.trim(),
      professional: values.professional.trim(),
      plannedStart: values.plannedStart.format('YYYY-MM-DDTHH:mm:ss'),
      plannedEnd: values.plannedEnd.format('YYYY-MM-DDTHH:mm:ss'),
      attachments: [],
    };
  }
  const parameterFields = {
    accept: ['assignee', 'comment'],
    progress: ['feedback', 'progressPercent', 'hours'],
    complete: ['result', 'actualFinish', 'acceptanceComment'],
    close: ['closeComment'],
  };
  const parameters = withoutEmpty(Object.fromEntries(parameterFields[action].map((key) => [key, values[key]])));
  if (parameters.actualFinish) parameters.actualFinish = parameters.actualFinish.format('YYYY-MM-DDTHH:mm:ss');
  return {
    externalWorkOrderId: order.externalWorkOrderId,
    expectedRemoteStatus: order.remoteStatus,
    parameters,
  };
}

function allowedActions(order) {
  if (!order) return [];
  if (order.standardStatus === 'CREATED') return ['accept'];
  if (order.standardStatus === 'ACCEPTED') return ['progress'];
  if (order.standardStatus === 'IN_PROGRESS') return ['progress', 'complete'];
  if (order.standardStatus === 'COMPLETED') return ['close'];
  return [];
}

export default function WorkOrderPage() {
  const sessionId = useRef(`work-order-ui-${window.crypto?.randomUUID?.() || Date.now()}`).current;
  const [form] = Form.useForm();
  const [orders, setOrders] = useState([]);
  const [deviceFilter, setDeviceFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState(undefined);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState(null);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [detailId, setDetailId] = useState(null);
  const [selected, setSelected] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState('');
  const [busyId, setBusyId] = useState(null);
  const [editor, setEditor] = useState(null);
  const [pending, setPending] = useState(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [actionError, setActionError] = useState('');
  const [closeId, setCloseId] = useState('');
  const [history, setHistory] = useState([]);
  const [unknown, setUnknown] = useState(null);
  const [recovering, setRecovering] = useState(false);
  const detailRequestRef = useRef({ sequence: 0, targetId: null });
  const drawerFeedbackRef = useRef(null);

  const loadOrders = async (override) => {
    const criteria = override || {
      deviceExternalCode: deviceFilter.trim() || undefined,
      standardStatus: statusFilter || undefined,
    };
    setLoading(true);
    try {
      const response = await fetchWorkOrders(criteria);
      setOrders(Array.isArray(response.data) ? response.data : []);
      setError('');
    } catch (requestError) {
      setError(`工单查询失败：${errorMessage(requestError)}`);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadOrders({});
  }, []);

  useEffect(() => {
    if (!drawerOpen || (!error && !notice && !unknown)) return undefined;
    const frame = window.requestAnimationFrame(() => {
      drawerFeedbackRef.current?.scrollIntoView({ block: 'nearest' });
    });
    return () => window.cancelAnimationFrame(frame);
  }, [drawerOpen, error, notice, unknown]);

  const readDetail = async (id, open = false) => {
    const currentRequest = detailRequestRef.current;
    if (!open && currentRequest.targetId !== id) return;
    const sequence = currentRequest.sequence + 1;
    detailRequestRef.current = { sequence, targetId: id };
    if (open) {
      setDrawerOpen(true);
      setDetailId(id);
      setSelected(null);
    }
    setDetailLoading(true);
    setDetailError('');
    const isCurrent = () => (
      detailRequestRef.current.sequence === sequence && detailRequestRef.current.targetId === id
    );
    try {
      const response = await fetchWorkOrder(id);
      if (!isCurrent()) return;
      setSelected(response.data);
      setOrders((items) => items.map((item) => (
        item.externalWorkOrderId === id ? response.data : item
      )));
    } catch (requestError) {
      if (isCurrent()) setDetailError(`工单详情读取失败：${errorMessage(requestError)}`);
    } finally {
      if (isCurrent()) setDetailLoading(false);
    }
  };

  const closeDrawer = () => {
    detailRequestRef.current = {
      sequence: detailRequestRef.current.sequence + 1,
      targetId: null,
    };
    setDrawerOpen(false);
    setDetailId(null);
    setSelected(null);
    setDetailLoading(false);
    setDetailError('');
  };

  const synchronize = async (id) => {
    setBusyId(id);
    setError('');
    try {
      const response = await syncWorkOrder(id);
      setOrders((items) => items.map((item) => (
        item.externalWorkOrderId === id ? response.data : item
      )));
      if (detailId === id) setSelected(response.data);
      setNotice({ type: 'success', message: `状态同步成功：${id}` });
    } catch (requestError) {
      setError(`状态同步失败：${errorMessage(requestError)}`);
    } finally {
      setBusyId(null);
    }
  };

  const openEditor = (action, order = null) => {
    if (action !== 'create' && (
      !order || order.externalWorkOrderId !== detailRequestRef.current.targetId
    )) return;
    setEditor({ action, order, values: initialValues(action) });
    setPending(null);
    setActionError('');
    setError('');
    setNotice(null);
    setCloseId('');
  };

  const closeEditor = () => {
    if (actionBusy) return;
    setEditor(null);
    setPending(null);
    setActionError('');
    setCloseId('');
  };

  const submitPending = async () => {
    if (!editor || actionBusy) return;
    let values;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    setActionBusy(true);
    setActionError('');
    try {
      const args = actionArguments(editor.action, values, editor.order);
      const response = await workOrderAction(sessionId, ACTIONS[editor.action].tool, args);
      if (!response.data?.id || !response.data?.args?.commandId) {
        throw new Error('服务端待确认响应缺少 actionId 或 commandId');
      }
      setPending({ ...response.data, status: 'PENDING' });
    } catch (requestError) {
      setActionError(`提交待确认失败：${errorMessage(requestError)}`);
    } finally {
      setActionBusy(false);
    }
  };

  const cancelPending = async () => {
    if (!pending || actionBusy) return;
    setActionBusy(true);
    setActionError('');
    try {
      await agentCancelAction(sessionId, pending.id);
      closeEditor();
    } catch (requestError) {
      setActionError(`取消操作失败：${errorMessage(requestError)}`);
    } finally {
      setActionBusy(false);
    }
  };

  const recordCommand = (entry) => {
    setHistory((items) => [entry, ...items.filter((item) => item.commandId !== entry.commandId)]);
  };

  const confirmPending = async () => {
    if (!pending || pending.status !== 'PENDING' || actionBusy) return;
    if (editor?.action === 'close' && closeId.trim() !== pending.args.externalWorkOrderId) {
      setActionError('工单号不一致，未提交确认。请输入完整工单号后再确认关闭。');
      return;
    }
    setActionBusy(true);
    setActionError('');
    try {
      const response = await confirmWorkOrderAction(sessionId, pending.id);
      const data = response.data || {};
      const result = parseResult(data.result);
      const commandId = result.commandId || pending.args.commandId;
      const externalId = result.externalWorkOrderId || pending.args.externalWorkOrderId;
      const base = {
        commandId, externalWorkOrderId: externalId, tool: pending.tool,
        action: ACTIONS[editor.action].label, observedAt: result.observedAt || new Date().toISOString(),
      };
      if (isUnknownResult(response, data)) {
        recordCommand({ ...base, status: 'UNKNOWN', message: data.result || '结果待核查' });
        setUnknown({ ...base, message: '写入结果未知，不会自动重试；请通过只读恢复核查确认。' });
        setNotice(null);
        closeEditor();
        return;
      }
      if (data.status === 'SUCCESS' && response.status === 200 && externalId) {
        recordCommand({ ...base, status: 'SUCCEEDED', result });
        setNotice({ type: 'success', message: `${ACTIONS[editor.action].label}成功：${externalId}` });
        const shouldRefreshDetail = editor.order?.externalWorkOrderId === externalId;
        closeEditor();
        await loadOrders();
        if (shouldRefreshDetail) await readDetail(externalId);
        return;
      }
      const failure = typeof data.result === 'string' ? data.result : JSON.stringify(data.result || data);
      recordCommand({ ...base, status: 'FAILED', message: failure });
      setError(`${ACTIONS[editor.action].label}失败：${failure || '服务端未返回成功结果'}`);
      closeEditor();
    } catch (requestError) {
      const base = {
        commandId: pending.args.commandId,
        externalWorkOrderId: pending.args.externalWorkOrderId,
        tool: pending.tool,
        action: ACTIONS[editor.action].label,
        observedAt: new Date().toISOString(),
      };
      const httpResponse = requestError.response;
      if (httpResponse) {
        const httpStatus = httpResponse.status;
        if (httpStatus === 409 && httpResponse.data?.pendingAction?.status === 'UNKNOWN') {
          const message = `服务端返回结果待核查（HTTP 409）：${errorMessage(requestError)}。不会自动重试；请通过只读恢复核查确认。`;
          recordCommand({ ...base, status: 'UNKNOWN', message });
          setUnknown({ ...base, message });
          setNotice(null);
          closeEditor();
          return;
        }
        const message = `确认请求失败（HTTP ${httpStatus}）：${errorMessage(requestError)}`;
        if (httpStatus === 410 || httpStatus === 409) {
          setError(message);
          closeEditor();
        } else {
          setActionError(message);
        }
        return;
      }
      const message = `确认请求无响应或超时：${errorMessage(requestError)}。工单可能已执行，不会自动重试；请通过只读恢复核查确认。`;
      recordCommand({ ...base, status: 'UNKNOWN', message });
      setUnknown({ ...base, message });
      setNotice(null);
      closeEditor();
    } finally {
      setActionBusy(false);
    }
  };

  const recover = async () => {
    if (!unknown || recovering) return;
    setRecovering(true);
    setError('');
    try {
      const response = await recoverWorkOrderCommand(unknown.commandId);
      if (response.status === 202 || response.data?.status === 'UNKNOWN') {
        setUnknown((current) => ({ ...current, message: '结果仍待核查，未确认成功，也未重试写入。' }));
        setNotice({ type: 'warning', message: `结果仍待核查：${unknown.commandId}` });
        return;
      }
      const result = response.data || {};
      if (response.status === 200 && result.externalWorkOrderId) {
        recordCommand({ ...unknown, ...result, status: 'SUCCEEDED', result });
        setNotice({ type: 'success', message: `恢复核查完成：${result.externalWorkOrderId}` });
        setUnknown(null);
        await loadOrders();
        if (detailId === result.externalWorkOrderId) await readDetail(result.externalWorkOrderId);
        return;
      }
      setUnknown((current) => ({ ...current, message: '恢复核查未返回已确认结果，仍按结果待核查处理。' }));
    } catch (requestError) {
      setError(`恢复核查失败：${errorMessage(requestError)}`);
    } finally {
      setRecovering(false);
    }
  };

  const columns = [
    { title: '工单号', dataIndex: 'externalWorkOrderId', width: 140 },
    { title: '标题', dataIndex: 'title', ellipsis: true },
    { title: '设备编码', dataIndex: 'deviceExternalCode', width: 120 },
    { title: '标准状态', dataIndex: 'standardStatus', width: 100, render: statusTag },
    { title: '远程状态', dataIndex: 'remoteStatus', width: 130, render: (value) => value || '—' },
    { title: '最近观测', dataIndex: 'observedAt', width: 175, render: (value) => value || '—' },
    {
      title: '操作', key: 'actions', width: 140,
      render: (_, order) => (
        <Space size={4}>
          <Button type="link" size="small" onClick={() => readDetail(order.externalWorkOrderId, true)}>详情</Button>
          <Button
            type="link" size="small" loading={busyId === order.externalWorkOrderId}
            onClick={() => synchronize(order.externalWorkOrderId)}
          >同步</Button>
        </Space>
      ),
    },
  ];

  const detailHistory = history.filter((item) => item.externalWorkOrderId === selected?.externalWorkOrderId);
  const renderFeedback = () => (
    <>
      {notice && <Alert type={notice.type} showIcon message={notice.message} closable onClose={() => setNotice(null)} style={{ marginBottom: 16 }} />}
      {error && <Alert type="error" showIcon message={error} closable onClose={() => setError('')} style={{ marginBottom: 16 }} />}
      {unknown && (
        <Alert
          type="warning" showIcon message="结果待核查" style={{ marginBottom: 16 }}
          description={(
            <Space direction="vertical">
              <span>{unknown.message}</span>
              <span>命令号：{unknown.commandId}{unknown.externalWorkOrderId ? ` · 工单号：${unknown.externalWorkOrderId}` : ''}</span>
              <Button size="small" loading={recovering} onClick={recover}>恢复核查（只读）</Button>
            </Space>
          )}
        />
      )}
    </>
  );

  return (
    <div className="work-order-page">
      <Alert
        type="warning" showIcon message="模拟适配器"
        description="当前仅用于工单流程验证，不连接真实设备完整性平台。所有写操作均由服务端生成待确认操作，并在展示参数后由用户确认。"
        style={{ marginBottom: 16 }}
      />
      {!drawerOpen && renderFeedback()}

      <Card
        title="工单列表"
        extra={<Button type="primary" icon={<PlusOutlined />} onClick={() => openEditor('create')}>创建工单</Button>}
      >
        <Space className="work-order-query" wrap style={{ marginBottom: 16 }}>
          <Input
            aria-label="设备编码筛选" placeholder="设备编码" allowClear value={deviceFilter}
            onChange={(event) => setDeviceFilter(event.target.value)} style={{ width: 180 }}
          />
          <Select
            aria-label="标准状态筛选" placeholder="标准状态" allowClear value={statusFilter}
            onChange={setStatusFilter} style={{ width: 150 }}
            options={STATUSES.map(({ value, label }) => ({ value, label }))}
          />
          <Button type="primary" icon={<ReloadOutlined />} onClick={() => loadOrders()}>查询</Button>
          <Button onClick={() => { setDeviceFilter(''); setStatusFilter(undefined); loadOrders({}); }}>重置</Button>
        </Space>
        <Table
          rowKey="externalWorkOrderId" columns={columns} dataSource={orders} loading={loading}
          pagination={{ pageSize: 10, showTotal: (total) => `共 ${total} 条` }}
          locale={{ emptyText: '暂无工单' }}
        />
      </Card>

      <Drawer
        title={`工单详情${detailId ? ` · ${detailId}` : ''}`} width={720}
        open={drawerOpen} onClose={closeDrawer} destroyOnClose={false}
      >
        <div ref={drawerFeedbackRef} className="work-order-drawer-feedback">
          {drawerOpen && renderFeedback()}
        </div>
        {detailError && <Alert type="error" showIcon message={detailError} style={{ marginBottom: 16 }} />}
        <Spin spinning={detailLoading}>
          {selected && (
            <Space direction="vertical" size={20} style={{ width: '100%' }}>
              <div>
                <Space wrap>
                  {statusTag(selected.standardStatus)}
                  <Tag>远程状态：{selected.remoteStatus}</Tag>
                  <Tag color="orange">模拟适配器</Tag>
                </Space>
              </div>
              <Descriptions column={2} bordered size="small">
                <Descriptions.Item label="工单号">{selected.externalWorkOrderId}</Descriptions.Item>
                <Descriptions.Item label="设备编码">{selected.deviceExternalCode}</Descriptions.Item>
                <Descriptions.Item label="标题" span={2}>{selected.title}</Descriptions.Item>
                <Descriptions.Item label="作业内容" span={2}>{selected.description}</Descriptions.Item>
                <Descriptions.Item label="工单类型">{selected.workType}</Descriptions.Item>
                <Descriptions.Item label="专业">{selected.professional}</Descriptions.Item>
                <Descriptions.Item label="计划开始">{selected.plannedStart}</Descriptions.Item>
                <Descriptions.Item label="计划结束">{selected.plannedEnd}</Descriptions.Item>
                <Descriptions.Item label="来源系统">{selected.sourceSystem}</Descriptions.Item>
                <Descriptions.Item label="关联号">{selected.correlationId || '—'}</Descriptions.Item>
              </Descriptions>
              <div>
                <Typography.Title level={5}>状态进度</Typography.Title>
                <Steps
                  size="small" current={Math.max(0, STATUSES.findIndex((item) => item.value === selected.standardStatus))}
                  items={STATUSES.map((item) => ({ title: item.label, description: item.value }))}
                />
              </div>
              <div>
                <Typography.Title level={5}>状态时间线</Typography.Title>
                <Timeline items={[
                  { color: 'blue', children: `工单创建：${selected.createdAt || '—'}` },
                  { color: 'blue', children: `计划执行：${selected.plannedStart || '—'} 至 ${selected.plannedEnd || '—'}` },
                  { color: 'green', children: `最近远程观测：${selected.observedAt || '—'} · ${selected.remoteStatus}` },
                ]} />
              </div>
              <Space wrap>
                <Button
                  icon={<SyncOutlined />} loading={busyId === selected.externalWorkOrderId}
                  onClick={() => synchronize(selected.externalWorkOrderId)}
                >同步状态</Button>
                {allowedActions(selected).map((action) => (
                  <Button
                    key={action} type={action === 'close' ? 'primary' : 'default'} danger={action === 'close'}
                    onClick={() => openEditor(action, selected)}
                  >{ACTIONS[action].label}</Button>
                ))}
              </Space>
              <div>
                <Typography.Title level={5}>命令历史（本次会话）</Typography.Title>
                {selected.commandId && <p>当前远程命令号：{selected.commandId}</p>}
                {detailHistory.length ? (
                  <Timeline items={detailHistory.map((item) => ({
                    color: item.status === 'SUCCEEDED' ? 'green' : item.status === 'UNKNOWN' ? 'orange' : 'red',
                    children: (
                      <div>
                        <Space wrap><b>{item.action}</b><Tag color={COMMAND_STATUS[item.status]?.color}>{COMMAND_STATUS[item.status]?.label || item.status}</Tag></Space>
                        <div>命令号：{item.commandId}</div>
                        <div>时间：{item.observedAt}</div>
                        {item.message && <div>{String(item.message)}</div>}
                      </div>
                    ),
                  }))} />
                ) : <Typography.Text type="secondary">本次会话暂无已确认命令</Typography.Text>}
              </div>
            </Space>
          )}
        </Spin>
      </Drawer>

      <Modal
        title={pending ? `确认${ACTIONS[editor?.action]?.label || '操作'}` : ACTIONS[editor?.action]?.label || '工单操作'}
        open={!!editor} onCancel={pending ? cancelPending : closeEditor} footer={null}
        closable={!actionBusy} maskClosable={!actionBusy} destroyOnClose width={640}
      >
        {actionError && <Alert type="error" showIcon message={actionError} style={{ marginBottom: 16 }} />}
        {editor && !pending && (
          <Form form={form} layout="vertical" initialValues={editor.values} preserve={false}>
            {editor.action === 'create' && (
              <>
                <Form.Item name="deviceExternalCode" label="设备编码" rules={[{ required: true, whitespace: true }]}><Input aria-label="设备编码" /></Form.Item>
                <Form.Item name="title" label="工单标题" rules={[{ required: true, whitespace: true }]}><Input aria-label="工单标题" /></Form.Item>
                <Form.Item name="description" label="作业内容" rules={[{ required: true, whitespace: true }]}><Input.TextArea aria-label="作业内容" rows={3} /></Form.Item>
                <Space.Compact block>
                  <Form.Item name="workType" label="工单类型" rules={[{ required: true, whitespace: true }]} style={{ width: '50%' }}><Input aria-label="工单类型" /></Form.Item>
                  <Form.Item name="professional" label="专业" rules={[{ required: true, whitespace: true }]} style={{ width: '50%', marginLeft: 12 }}><Input aria-label="专业" /></Form.Item>
                </Space.Compact>
                <Form.Item name="plannedStart" label="计划开始" rules={[{ required: true }]}><DatePicker showTime style={{ width: '100%' }} /></Form.Item>
                <Form.Item name="plannedEnd" label="计划结束" rules={[{ required: true }]}><DatePicker showTime style={{ width: '100%' }} /></Form.Item>
              </>
            )}
            {editor.action === 'accept' && (
              <>
                <Form.Item name="assignee" label="接收人" rules={[{ required: true, whitespace: true }]}><Input aria-label="接收人" /></Form.Item>
                <Form.Item name="comment" label="接收备注"><Input.TextArea aria-label="接收备注" /></Form.Item>
              </>
            )}
            {editor.action === 'progress' && (
              <>
                <Form.Item name="feedback" label="执行反馈" rules={[{ required: true, whitespace: true }]}><Input.TextArea aria-label="执行反馈" /></Form.Item>
                <Form.Item name="progressPercent" label="进度百分比" rules={[{ required: true }]}><InputNumber aria-label="进度百分比" min={0} max={100} style={{ width: '100%' }} /></Form.Item>
                <Form.Item name="hours" label="工时"><InputNumber aria-label="工时" min={0} style={{ width: '100%' }} /></Form.Item>
              </>
            )}
            {editor.action === 'complete' && (
              <>
                <Form.Item name="result" label="完工结果" rules={[{ required: true, whitespace: true }]}><Input.TextArea aria-label="完工结果" /></Form.Item>
                <Form.Item name="actualFinish" label="实际完工时间" rules={[{ required: true }]}><DatePicker showTime style={{ width: '100%' }} /></Form.Item>
                <Form.Item name="acceptanceComment" label="验收备注"><Input.TextArea aria-label="验收备注" /></Form.Item>
              </>
            )}
            {editor.action === 'close' && (
              <Form.Item name="closeComment" label="关闭说明" rules={[{ required: true, whitespace: true }]}><Input.TextArea aria-label="关闭说明" /></Form.Item>
            )}
            <Space>
              <Button onClick={closeEditor} disabled={actionBusy}>取消</Button>
              <Button type="primary" loading={actionBusy} onClick={submitPending}>提交待确认</Button>
            </Space>
          </Form>
        )}
        {editor && pending && (
          <div className="work-order-pending" data-tool={pending.tool} data-action-id={pending.id}>
            <Alert type="info" showIcon message="待确认操作" description="参数已由服务端暂存；确认前不会执行，确认时只提交 actionId。" style={{ marginBottom: 16 }} />
            <Descriptions column={1} size="small" bordered>
              <Descriptions.Item label="操作 ID">{pending.id}</Descriptions.Item>
              <Descriptions.Item label="工具">{pending.tool}</Descriptions.Item>
              <Descriptions.Item label="摘要">{pending.summary}</Descriptions.Item>
              <Descriptions.Item label="过期时间">{pending.expiresAt}</Descriptions.Item>
            </Descriptions>
            <Typography.Title level={5} style={{ marginTop: 16 }}>参数摘要</Typography.Title>
            <pre style={{ maxHeight: 220, overflow: 'auto', whiteSpace: 'pre-wrap', wordBreak: 'break-all', background: '#f5f5f5', padding: 12 }}>
              {JSON.stringify(pending.args, null, 2)}
            </pre>
            {editor.action === 'close' && (
              <>
                <Alert type="warning" showIcon message="关闭是终止操作，仍需当次明确确认。" style={{ marginBottom: 12 }} />
                <Typography.Text strong>请输入完整工单号：{pending.args.externalWorkOrderId}</Typography.Text>
                <Input
                  aria-label="关闭工单号核对" value={closeId} disabled={actionBusy}
                  status={actionError.includes('工单号不一致') ? 'error' : ''}
                  onChange={(event) => { setCloseId(event.target.value); setActionError(''); }}
                  style={{ marginTop: 8, marginBottom: 16 }}
                />
              </>
            )}
            <Space>
              <Button onClick={cancelPending} disabled={actionBusy}>取消操作</Button>
              <Button
                type="primary" danger={editor.action === 'close'} loading={actionBusy} onClick={confirmPending}
              >{editor.action === 'close' ? '确认关闭' : '确认执行'}</Button>
            </Space>
          </div>
        )}
      </Modal>
    </div>
  );
}
