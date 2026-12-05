import React, { useEffect, useState } from 'react';
import {
  Card, Table, Tag, Select, Space, Tabs, Descriptions, Empty, message, Button,
  Modal, Form, Input, InputNumber, Checkbox, Popconfirm, Divider,
} from 'antd';
import {
  fetchTemplates, fetchRulePack, fetchRefDomains, fetchDicts,
  createTemplate, deleteTemplate, addTemplateField, updateField, deleteField,
  addDictValue,
} from '../api';
import TemplateGroupSelect from '../components/TemplateGroupSelect';

const typeCn = {
  text: '文本', code: '编码', number: '数值', integer: '整数',
  date: '日期', dictionary: '字典值',
};

/** 规则库：模板/字段/字典/关联/条件/特殊/全局（模板与字段可增删改） */
export default function RulesPage() {
  const [templates, setTemplates] = useState([]);
  const [code, setCode] = useState();
  const [pack, setPack] = useState(null);
  const [refDomains, setRefDomains] = useState({});
  const [dictField, setDictField] = useState(null);
  const [dictValues, setDictValues] = useState([]);
  const [loading, setLoading] = useState(false);

  const [createOpen, setCreateOpen] = useState(false);
  const [createForm] = Form.useForm();
  const [fieldModal, setFieldModal] = useState(null);
  const [fieldForm] = Form.useForm();
  const [newDict, setNewDict] = useState('');

  const loadTemplates = () => fetchTemplates().then((r) => {
    setTemplates(r.data);
    if (!code && r.data.length) setCode(r.data[0].templateCode);
  }).catch(() => {});

  const loadPack = (c) => {
    if (!c) return;
    setLoading(true);
    fetchRulePack(c)
      .then((r) => {
        setPack(r.data);
        setDictField(null);
        setDictValues([]);
      })
      .catch((e) => message.error('加载规则包失败：' + e.message))
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    loadTemplates();
    fetchRefDomains().then((r) => setRefDomains(r.data)).catch(() => {});
  }, []);

  useEffect(() => { loadPack(code); }, [code]);

  const loadDict = (field) => {
    setDictField(field);
    fetchDicts(code, field)
      .then((r) => setDictValues(Array.from(r.data.values || [])))
      .catch(() => {});
  };

  const doCreateTemplate = async () => {
    const v = await createForm.validateFields();
    const fields = (v.fields || []).map((f) => ({
      name: f.name,
      dataType: f.dataType || 'text',
      required: !!f.required,
      maxLength: f.maxLength || null,
      regex: f.regex || null,
      dictValues: f.dictValues ? String(f.dictValues).split(/[,，、\s]+/).filter(Boolean) : [],
    }));
    try {
      const r = await createTemplate({
        templateCode: v.templateCode, templateName: v.templateName,
        category: v.category || '自定义', fields,
      });
      message.success(`模板已创建：${r.data.templateCode}`);
      setCreateOpen(false);
      createForm.resetFields();
      await loadTemplates();
      setCode(r.data.templateCode);
    } catch (e) {
      message.error('创建失败：' + (e.response?.data?.message || e.message));
    }
  };

  const doDeleteTemplate = async (c) => {
    try {
      await deleteTemplate(c);
      message.success('模板已删除');
      setPack(null);
      setCode(null);
      loadTemplates();
    } catch (e) {
      message.error('删除失败：' + (e.response?.data?.message || e.message));
    }
  };

  const openFieldModal = (mode, record) => {
    setFieldModal({ mode, record });
    fieldForm.setFieldsValue(record ? {
      name: record.nameNorm,
      dataType: record.dataType,
      required: record.required,
      maxLength: record.maxLength,
      regex: record.regex,
      ruleDescription: record.ruleDescription,
      fieldDescription: record.fieldDescription,
    } : { dataType: 'text', required: false });
  };

  const doSaveField = async () => {
    const v = await fieldForm.validateFields();
    try {
      if (fieldModal.mode === 'add') {
        await addTemplateField(code, {
          ...v,
          dictValues: v.dictValues ? String(v.dictValues).split(/[,，、\s]+/).filter(Boolean) : [],
        });
        message.success('字段已添加');
      } else {
        await updateField(fieldModal.record.id, v);
        message.success('字段已更新');
      }
      setFieldModal(null);
      fieldForm.resetFields();
      loadPack(code);
      loadTemplates();
    } catch (e) {
      message.error('保存失败：' + (e.response?.data?.message || e.message));
    }
  };

  const doDeleteField = async (id) => {
    try {
      await deleteField(id);
      message.success('字段已删除');
      loadPack(code);
      loadTemplates();
    } catch (e) {
      message.error('删除失败：' + (e.response?.data?.message || e.message));
    }
  };

  const doAddDict = async () => {
    if (!newDict.trim() || !dictField) return;
    try {
      await addDictValue(code, dictField, newDict.trim());
      message.success('字典值已添加');
      setNewDict('');
      loadDict(dictField);
      loadPack(code);
    } catch (e) {
      message.error('添加失败：' + (e.response?.data?.message || e.message));
    }
  };

  const fieldColumns = [
    { title: '#', key: 'idx', width: 56, render: (_, __, i) => i + 1 },
    {
      title: '字段名', dataIndex: 'nameNorm', width: 170,
      render: (v, r) => (<span>{v}{r.required ? <span style={{ color: '#cf1322' }}> *</span> : null}</span>),
    },
    { title: '数据类型', dataIndex: 'dataType', width: 100, render: (t) => <Tag>{typeCn[t] || t}</Tag> },
    { title: '唯一', dataIndex: 'unique', width: 70, render: (v) => (v ? <Tag color="red">唯一</Tag> : '-') },
    { title: '长度上限', dataIndex: 'maxLength', width: 90, render: (v) => v || '-' },
    {
      title: '正则', dataIndex: 'regex', width: 180, ellipsis: true,
      render: (v) => (v ? <code style={{ fontSize: 11 }}>{v}</code> : '-'),
    },
    {
      title: '字典值', dataIndex: 'dictValues', width: 90,
      render: (v, r) => (v > 0 ? <a onClick={() => loadDict(r.nameNorm)}>{v} 个</a> : '-'),
    },
    { title: '说明', dataIndex: 'ruleDescription', ellipsis: true },
    {
      title: '操作', key: 'op', width: 120,
      render: (_, r) => (
        <Space size={4}>
          <a onClick={() => openFieldModal('edit', r)}>编辑</a>
          <Popconfirm title={`删除字段「${r.nameNorm}」？`} onConfirm={() => doDeleteField(r.id)}>
            <a style={{ color: '#cf1322' }}>删除</a>
          </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <div>
      <TemplateGroupSelect
        value={code}
        onChange={setCode}
        title="规则库 · 选择模板"
        countKey="fields"
        refreshKey={templates.length}
      />

      {!pack ? (
        <Card loading={loading}><Empty description="点击上方任意模板，查看与维护其规则" /></Card>
      ) : (
        <>
          <Card size="small" style={{ marginBottom: 16 }}>
            <Space size="large" wrap>
              <span>
                当前模板：<b>{pack.templateCode}</b> · {pack.templateName}
                <Tag style={{ marginLeft: 8 }} color="blue">{pack.category}</Tag>
              </span>
              <Button type="primary" onClick={() => setCreateOpen(true)}>新建模板</Button>
              <Popconfirm title={`删除模板「${pack.templateCode}」及其全部字段？`} onConfirm={() => doDeleteTemplate(pack.templateCode)}>
                <Button danger>删除当前模板</Button>
              </Popconfirm>
              <span style={{ color: '#999', fontSize: 12 }}>修改字段立即生效，下次校验按新规则执行</span>
            </Space>
          </Card>

          <Card>
            <Tabs
              items={[
                {
                  key: 'fields',
                  label: `字段规则（${pack.fields.length}）`,
                  children: (
                    <div>
                      <Space style={{ marginBottom: 12 }}>
                        <Button type="dashed" onClick={() => openFieldModal('add')}>+ 新增字段</Button>
                        <span style={{ color: '#999', fontSize: 12 }}>修改字段立即生效，下次校验按新规则执行</span>
                      </Space>
                      <Table
                        rowKey="id"
                        size="small"
                        dataSource={pack.fields}
                        pagination={{ pageSize: 20, showTotal: (t) => `共 ${t} 条` }}
                        columns={fieldColumns}
                      />
                    </div>
                  ),
                },
                {
                  key: 'dict',
                  label: `字典值（${pack.dictTotal}）`,
                  children: (
                    <div>
                      <Space style={{ marginBottom: 12 }} wrap>
                        <span>选择字段：</span>
                        {pack.fields.filter((f) => f.dictValues > 0).map((f) => (
                          <Tag
                            key={f.nameNorm}
                            color={dictField === f.nameNorm ? 'blue' : undefined}
                            style={{ cursor: 'pointer' }}
                            onClick={() => loadDict(f.nameNorm)}
                          >
                            {f.nameNorm}（{f.dictValues}）
                          </Tag>
                        ))}
                      </Space>
                      {dictField ? (
                        <div>
                          <Space style={{ marginBottom: 12 }}>
                            <Input
                              style={{ width: 260 }}
                              placeholder={`给「${dictField}」新增字典值`}
                              value={newDict}
                              onChange={(e) => setNewDict(e.target.value)}
                              onPressEnter={doAddDict}
                            />
                            <Button type="primary" onClick={doAddDict}>添加</Button>
                          </Space>
                          <Table
                            rowKey="v"
                            size="small"
                            dataSource={dictValues.map((v, i) => ({ v, i }))}
                            pagination={{ pageSize: 20 }}
                            columns={[
                              { title: '#', dataIndex: 'i', width: 60, render: (i) => i + 1 },
                              { title: `「${dictField}」允许值`, dataIndex: 'v' },
                            ]}
                          />
                        </div>
                      ) : (
                        <Empty description="点上方字段查看/维护字典值（严格匹配）" />
                      )}
                    </div>
                  ),
                },
                {
                  key: 'relation',
                  label: `关联规则（${pack.relations.length}）`,
                  children: (
                    <div>
                      <div style={{ marginBottom: 10, color: '#999', fontSize: 12 }}>
                        参考主数据可用性：
                        {Object.entries(refDomains).map(([k, v]) => (
                          <Tag key={k} color={v > 0 ? 'green' : 'default'} style={{ marginLeft: 6 }}>{k}：{v}</Tag>
                        ))}
                      </div>
                      <Table
                        rowKey="id"
                        size="small"
                        dataSource={pack.relations}
                        pagination={false}
                        columns={[
                          { title: '字段', dataIndex: 'currentFieldName', width: 160 },
                          {
                            title: '类型', dataIndex: 'relationType', width: 120,
                            render: (t) => <Tag>{t === 'self' ? '本表内引用' : '跨模板'}</Tag>,
                          },
                          { title: '目标字段', dataIndex: 'targetFieldName', width: 160, render: (v) => v || '-' },
                          { title: '目标模板', dataIndex: 'targetTemplateCode', width: 140, render: (v) => v || '-' },
                          { title: '说明', dataIndex: 'description', ellipsis: true },
                        ]}
                      />
                    </div>
                  ),
                },
                {
                  key: 'condition',
                  label: `条件规则（${pack.conditions.length}）`,
                  children: (
                    <Table
                      rowKey="id"
                      size="small"
                      dataSource={pack.conditions}
                      pagination={false}
                      columns={[
                        { title: '触发字段', dataIndex: 'conditionFieldName', width: 140 },
                        { title: '条件', dataIndex: 'relation', width: 110 },
                        { title: '动作', dataIndex: 'action', width: 150 },
                        { title: '目标字段', dataIndex: 'targetFieldName', width: 150 },
                        { title: '说明', dataIndex: 'description', ellipsis: true },
                      ]}
                    />
                  ),
                },
                {
                  key: 'special',
                  label: `特殊规则（${pack.specials.length}）`,
                  children: (
                    <Table
                      rowKey="id"
                      size="small"
                      dataSource={pack.specials}
                      pagination={false}
                      columns={[
                        { title: '类型', dataIndex: 'ruleType', width: 180 },
                        { title: '参数', dataIndex: 'paramsJson', ellipsis: true },
                      ]}
                    />
                  ),
                },
                {
                  key: 'global',
                  label: '全局规则',
                  children: (
                    <Table
                      rowKey="k"
                      size="small"
                      pagination={false}
                      dataSource={Object.entries(pack.globals || {}).map(([k, v]) => ({
                        k, v: typeof v === 'object' ? JSON.stringify(v) : String(v),
                      }))}
                      columns={[
                        { title: '规则', dataIndex: 'k', width: 260 },
                        { title: '取值', dataIndex: 'v', ellipsis: true },
                      ]}
                    />
                  ),
                },
              ]}
            />
          </Card>
        </>
      )}

      <Modal
        title="新建模板"
        open={createOpen}
        onOk={doCreateTemplate}
        onCancel={() => setCreateOpen(false)}
        okText="创建"
        width={860}
      >
        <Form form={createForm} layout="vertical">
          <Space size="middle" style={{ width: '100%' }}>
            <Form.Item name="templateCode" label="模板编码" rules={[{ required: true }]} style={{ width: 220 }}>
              <Input placeholder="如 TMP-VALVE-01" />
            </Form.Item>
            <Form.Item name="templateName" label="模板名称" rules={[{ required: true }]} style={{ width: 260 }}>
              <Input placeholder="如 阀门台账初始化模板" />
            </Form.Item>
            <Form.Item name="category" label="类别" style={{ width: 200 }}>
              <Input placeholder="如 静设备/阀门" />
            </Form.Item>
          </Space>
          <Divider orientation="left" style={{ margin: '4px 0 12px' }}>字段（也可稍后在字段页签维护）</Divider>
          <Form.List name="fields">
            {(items, { add, remove }) => (
              <>
                {items.map((item) => (
                  <Space key={item.key} align="baseline" style={{ display: 'flex', marginBottom: 6 }} wrap>
                    <Form.Item {...item} name={[item.name, 'name']} rules={[{ required: true, message: '字段名必填' }]} style={{ width: 170, marginBottom: 0 }}>
                      <Input placeholder="字段名" size="small" />
                    </Form.Item>
                    <Form.Item {...item} name={[item.name, 'dataType']} initialValue="text" style={{ width: 110, marginBottom: 0 }}>
                      <Select size="small" options={Object.entries(typeCn).map(([v, l]) => ({ value: v, label: l }))} />
                    </Form.Item>
                    <Form.Item {...item} name={[item.name, 'required']} valuePropName="checked" style={{ marginBottom: 0 }}>
                      <Checkbox>必填</Checkbox>
                    </Form.Item>
                    <Form.Item {...item} name={[item.name, 'maxLength']} style={{ width: 90, marginBottom: 0 }}>
                      <InputNumber size="small" placeholder="长度" style={{ width: '100%' }} />
                    </Form.Item>
                    <Form.Item {...item} name={[item.name, 'regex']} style={{ width: 150, marginBottom: 0 }}>
                      <Input size="small" placeholder="正则（可选）" />
                    </Form.Item>
                    <Form.Item {...item} name={[item.name, 'dictValues']} style={{ width: 190, marginBottom: 0 }}>
                      <Input size="small" placeholder="字典值（逗号分隔）" />
                    </Form.Item>
                    <a onClick={() => remove(item.name)} style={{ color: '#cf1322' }}>删除</a>
                  </Space>
                ))}
                <Button type="dashed" size="small" onClick={() => add({ dataType: 'text' })}>+ 添加字段</Button>
              </>
            )}
          </Form.List>
        </Form>
      </Modal>

      <Modal
        title={fieldModal?.mode === 'add' ? '新增字段' : `编辑字段：${fieldModal?.record?.nameNorm || ''}`}
        open={!!fieldModal}
        onOk={doSaveField}
        onCancel={() => { setFieldModal(null); fieldForm.resetFields(); }}
        okText="保存"
      >
        <Form form={fieldForm} layout="vertical">
          <Space size="middle" wrap>
            <Form.Item name="name" label="字段名" rules={[{ required: true }]} style={{ width: 220 }}>
              <Input />
            </Form.Item>
            <Form.Item name="dataType" label="数据类型" style={{ width: 150 }}>
              <Select options={Object.entries(typeCn).map(([v, l]) => ({ value: v, label: l }))} />
            </Form.Item>
            <Form.Item name="required" label="必填" valuePropName="checked">
              <Checkbox />
            </Form.Item>
            <Form.Item name="maxLength" label="长度上限" style={{ width: 120 }}>
              <InputNumber style={{ width: '100%' }} />
            </Form.Item>
          </Space>
          <Form.Item name="regex" label="正则（可选）">
            <Input placeholder="如 ^[ABC]$" />
          </Form.Item>
          {fieldModal?.mode === 'add' && (
            <Form.Item name="dictValues" label="字典值（逗号分隔，可选）">
              <Input placeholder="如 投用,停用,备用" />
            </Form.Item>
          )}
          <Form.Item name="ruleDescription" label="规则说明">
            <Input.TextArea rows={2} />
          </Form.Item>
          <Form.Item name="fieldDescription" label="字段说明">
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
