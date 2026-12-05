import React, { useEffect, useState } from 'react';
import {
  Alert, Button, Card, Checkbox, Drawer, Empty, Form, Input, InputNumber,
  message, Modal, Popconfirm, Select, Space, Switch, Table, Tabs, Tag,
} from 'antd';
import { SaveOutlined } from '@ant-design/icons';
import {
  fetchDicts, fetchRulePack, fetchTemplateAudits, fetchTemplateRuleConfig,
  maintainTemplate,
} from '../api';

const TYPE_OPTIONS = [
  { value: 'text', label: '文本' }, { value: 'code', label: '编码' },
  { value: 'number', label: '数值' }, { value: 'integer', label: '整数' },
  { value: 'date', label: '日期' }, { value: 'dictionary', label: '字典值' },
];
const FIELD_PROPERTIES = [
  'dataType', 'required', 'maxLength', 'regex', 'ruleDescription', 'fieldDescription',
];

/** 数据池当前模板维护：只允许白名单配置，不开放编码、字段名和删除操作。 */
export default function TemplateMaintenanceDrawer({ open, templateCode, onClose, onSaved }) {
  const [pack, setPack] = useState(null);
  const [ruleConfig, setRuleConfig] = useState({ relations: [], conditions: [], specials: [] });
  const [audits, setAudits] = useState([]);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [editing, setEditing] = useState(null);
  const [dictField, setDictField] = useState(null);
  const [dictItems, setDictItems] = useState([]);
  const [newDict, setNewDict] = useState('');
  const [templateForm] = Form.useForm();
  const [fieldForm] = Form.useForm();

  const load = async () => {
    if (!templateCode) return;
    setLoading(true);
    try {
      const [p, rules, logs] = await Promise.all([
        fetchRulePack(templateCode),
        fetchTemplateRuleConfig(templateCode),
        fetchTemplateAudits(templateCode),
      ]);
      setPack(p.data);
      setRuleConfig({
        relations: rules.data?.relations || [],
        conditions: rules.data?.conditions || [],
        specials: rules.data?.specials || [],
      });
      setAudits(logs.data || []);
      templateForm.setFieldsValue({
        templateCode: p.data.templateCode,
        templateName: p.data.templateName,
        category: p.data.category,
      });
    } catch (e) {
      message.error('加载模板配置失败：' + (e.response?.data?.message || e.message));
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (open) {
      setPack(null);
      setDictField(null);
      setDictItems([]);
      load();
    }
  }, [open, templateCode]);

  const saveChanges = async (changes, success = '模板配置已保存') => {
    if (!changes.length) {
      message.info('没有需要保存的变化');
      return false;
    }
    setSaving(true);
    try {
      const r = await maintainTemplate(templateCode, changes);
      message.success(`${success}，已记录 ${r.data.changeCount || 0} 处前后差异`);
      if (onSaved) onSaved(r.data);
      await load();
      return true;
    } catch (e) {
      message.error('保存失败：' + (e.response?.data?.message || e.message));
      return false;
    } finally {
      setSaving(false);
    }
  };

  const saveTemplate = async () => {
    const values = await templateForm.validateFields();
    const change = { type: 'template' };
    ['templateName', 'category'].forEach((key) => {
      if ((values[key] ?? null) !== (pack[key] ?? null)) change[key] = values[key];
    });
    await saveChanges([change], '模板基本信息已保存');
  };

  const openField = (record) => {
    setEditing(record);
    fieldForm.setFieldsValue({
      name: record.nameNorm,
      dataType: record.dataType,
      required: !!record.required,
      maxLength: record.maxLength,
      regex: record.regex,
      ruleDescription: record.ruleDescription,
      fieldDescription: record.fieldDescription,
    });
  };

  const saveField = async () => {
    const values = await fieldForm.validateFields();
    const change = { type: 'field', fieldId: editing.id };
    FIELD_PROPERTIES.forEach((key) => {
      const before = editing[key] ?? null;
      const after = values[key] ?? null;
      if (before !== after) change[key] = values[key];
    });
    const saved = await saveChanges([change], `字段「${editing.nameNorm}」已保存`);
    if (saved) {
      setEditing(null);
      fieldForm.resetFields();
    }
  };

  const loadDict = async (field) => {
    setDictField(field);
    if (!field) {
      setDictItems([]);
      return;
    }
    try {
      const r = await fetchDicts(templateCode, field);
      setDictItems(r.data.items || Array.from(r.data.values || []).map((value, i) => ({ id: null, value, i })));
    } catch (e) {
      message.error('加载字典失败：' + (e.response?.data?.message || e.message));
    }
  };

  const addDict = async () => {
    const value = newDict.trim();
    if (!dictField || !value) return;
    const saved = await saveChanges(
      [{ type: 'dict_add', fieldName: dictField, value }],
      '字典值已添加',
    );
    if (saved) {
      setNewDict('');
      await loadDict(dictField);
    }
  };

  const removeDict = async (item) => {
    if (!item.id) {
      message.warning('字典行缺少 id，请刷新后重试');
      return;
    }
    const saved = await saveChanges([{ type: 'dict_delete', dictId: item.id }], '字典值已删除');
    if (saved) await loadDict(dictField);
  };

  const toggleRule = (ruleType, record, enabled) => saveChanges(
    [{ type: 'rule_enabled', ruleType, ruleId: record.id, enabled }],
    '规则启停状态已保存',
  );

  const fieldColumns = [
    { title: '#', width: 52, render: (_, __, index) => index + 1 },
    {
      title: '字段名（只读）', dataIndex: 'nameNorm', width: 170,
      render: (value, record) => <span>{value}{record.required && <span style={{ color: '#cf1322' }}> *</span>}</span>,
    },
    {
      title: '类型', dataIndex: 'dataType', width: 90,
      render: (value) => <Tag>{TYPE_OPTIONS.find((x) => x.value === value)?.label || value}</Tag>,
    },
    { title: '必填', dataIndex: 'required', width: 70, render: (value) => (value ? '是' : '否') },
    { title: '长度', dataIndex: 'maxLength', width: 80, render: (value) => value ?? '—' },
    { title: '正则', dataIndex: 'regex', width: 170, ellipsis: true, render: (value) => value || '—' },
    { title: '字典', dataIndex: 'dictValues', width: 70, render: (value) => value || 0 },
    { title: '规则说明', dataIndex: 'ruleDescription', ellipsis: true, render: (value) => value || '—' },
    {
      title: '操作', key: 'op', width: 72, fixed: 'right',
      render: (_, record) => <a onClick={() => openField(record)}>编辑</a>,
    },
  ];

  const ruleSwitch = (ruleType) => ({
    title: '启用', key: 'enabled', width: 90,
    render: (_, record) => (
      <Switch
        size="small"
        checked={record.enabled !== 0}
        disabled={saving}
        onChange={(checked) => toggleRule(ruleType, record, checked)}
      />
    ),
  });

  const ruleTables = (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Card size="small" title={`关联规则（${ruleConfig.relations.length}）`}>
        <Table
          rowKey="id" size="small" pagination={false} dataSource={ruleConfig.relations}
          columns={[
            { title: '当前字段', dataIndex: 'currentFieldName', width: 160 },
            { title: '目标字段', dataIndex: 'targetFieldName', width: 160 },
            { title: '目标模板', dataIndex: 'targetTemplateCode', width: 140 },
            { title: '说明', dataIndex: 'description', ellipsis: true },
            ruleSwitch('relation'),
          ]}
        />
      </Card>
      <Card size="small" title={`条件规则（${ruleConfig.conditions.length}）`}>
        <Table
          rowKey="id" size="small" pagination={false} dataSource={ruleConfig.conditions}
          columns={[
            { title: '触发字段', dataIndex: 'conditionFieldName', width: 150 },
            { title: '条件', dataIndex: 'relation', width: 100 },
            { title: '动作', dataIndex: 'action', width: 140 },
            { title: '目标字段', dataIndex: 'targetFieldName', width: 150 },
            { title: '说明', dataIndex: 'description', ellipsis: true },
            ruleSwitch('condition'),
          ]}
        />
      </Card>
      <Card size="small" title={`特殊规则（${ruleConfig.specials.length}）`}>
        <Table
          rowKey="id" size="small" pagination={false} dataSource={ruleConfig.specials}
          columns={[
            { title: '类型', dataIndex: 'ruleType', width: 190 },
            { title: '参数', dataIndex: 'paramsJson', ellipsis: true },
            ruleSwitch('special'),
          ]}
        />
      </Card>
      <Alert type="info" showIcon message="全局规则由多个模板共享，此处保持只读，避免影响其他模板。" />
    </Space>
  );

  const tabs = [
    {
      key: 'basic', label: '基本信息',
      children: (
        <Form form={templateForm} layout="vertical" style={{ maxWidth: 560 }}>
          <Form.Item name="templateCode" label="模板编码（只读）"><Input disabled /></Form.Item>
          <Form.Item name="templateName" label="模板名称" rules={[{ required: true, message: '模板名称不能为空' }]}>
            <Input maxLength={128} />
          </Form.Item>
          <Form.Item name="category" label="类别"><Input maxLength={64} /></Form.Item>
          <Button type="primary" icon={<SaveOutlined />} loading={saving} onClick={saveTemplate}>保存基本信息</Button>
        </Form>
      ),
    },
    {
      key: 'fields', label: `字段与校验（${pack?.fields?.length || 0}）`,
      children: (
        <Table
          rowKey="id" size="small" loading={loading} dataSource={pack?.fields || []}
          columns={fieldColumns} scroll={{ x: 1100 }} pagination={{ pageSize: 15, showTotal: (n) => `共 ${n} 个字段` }}
        />
      ),
    },
    {
      key: 'dict', label: `字典配置（${pack?.dictTotal || 0}）`,
      children: (
        <div>
          <Space wrap style={{ marginBottom: 16 }}>
            <span>字段：</span>
            <Select
              showSearch optionFilterProp="label" style={{ width: 260 }} value={dictField}
              placeholder="选择要维护字典的字段" onChange={loadDict}
              options={(pack?.fields || []).map((f) => ({ value: f.nameNorm, label: f.nameNorm }))}
            />
            <Input
              style={{ width: 220 }} value={newDict} onChange={(e) => setNewDict(e.target.value)}
              placeholder="新增允许值" onPressEnter={addDict}
            />
            <Button type="primary" disabled={!dictField || !newDict.trim()} loading={saving} onClick={addDict}>添加字典值</Button>
          </Space>
          {dictField ? (
            <Table
              rowKey={(item) => item.id ?? item.value} size="small" dataSource={dictItems}
              pagination={{ pageSize: 15 }}
              columns={[
                { title: '允许值', dataIndex: 'value' },
                {
                  title: '操作', width: 100,
                  render: (_, item) => (
                    <Popconfirm title={`删除字典值「${item.value}」？`} onConfirm={() => removeDict(item)}>
                      <a style={{ color: '#cf1322' }}>删除</a>
                    </Popconfirm>
                  ),
                },
              ]}
            />
          ) : <Empty description="请选择字段" />}
        </div>
      ),
    },
    { key: 'rules', label: '规则启停', children: ruleTables },
    {
      key: 'audit', label: `修改留痕（${audits.length}）`,
      children: (
        <Table
          rowKey="id" size="small" dataSource={audits} pagination={{ pageSize: 10 }}
          columns={[
            { title: '时间', dataIndex: 'createdAt', width: 180 },
            { title: '来源', dataIndex: 'source', width: 100, render: (v) => <Tag color={v === 'agent' ? 'purple' : 'blue'}>{v === 'agent' ? '智能体' : '数据池'}</Tag> },
            {
              title: '修改前后差异（JSON）', dataIndex: 'diffJson',
              render: (value) => <pre style={{ whiteSpace: 'pre-wrap', margin: 0, fontSize: 12 }}>{formatDiff(value)}</pre>,
            },
          ]}
        />
      ),
    },
  ];

  return (
    <>
      <Drawer
        title={`维护当前模板 · ${templateCode || ''}`}
        open={open} onClose={onClose} width={980} loading={loading && !pack}
        extra={<Tag color="blue">{pack?.category || '未分类'}</Tag>}
      >
        <Alert
          type="warning" showIcon style={{ marginBottom: 16 }}
          message="模板编码和字段名只读；保存立即生效并留痕，但不会自动重新校验、入库或修改历史数据。"
        />
        <Tabs defaultActiveKey="fields" items={tabs} />
      </Drawer>

      <Modal
        className="template-field-modal"
        title={`编辑字段：${editing?.nameNorm || ''}`}
        open={!!editing} onOk={saveField} okText="保存字段" confirmLoading={saving}
        onCancel={() => { setEditing(null); fieldForm.resetFields(); }}
      >
        <Form form={fieldForm} layout="vertical">
          <Form.Item name="name" label="字段名"><Input disabled /></Form.Item>
          <Space size="middle" wrap>
            <Form.Item name="dataType" label="数据类型" style={{ width: 160 }}><Select options={TYPE_OPTIONS} /></Form.Item>
            <Form.Item name="required" label="必填" valuePropName="checked"><Checkbox /></Form.Item>
            <Form.Item name="maxLength" label="长度上限" style={{ width: 150 }}>
              <InputNumber min={1} precision={0} style={{ width: '100%' }} placeholder="留空则不限制" />
            </Form.Item>
          </Space>
          <Form.Item name="regex" label="正则（可选）"><Input placeholder="如 ^[A-Z0-9-]+$" /></Form.Item>
          <Form.Item name="ruleDescription" label="规则说明"><Input.TextArea rows={2} /></Form.Item>
          <Form.Item name="fieldDescription" label="字段说明"><Input.TextArea rows={2} /></Form.Item>
        </Form>
      </Modal>
    </>
  );
}

function formatDiff(value) {
  try {
    return JSON.stringify(JSON.parse(value), null, 2);
  } catch {
    return value || '';
  }
}
