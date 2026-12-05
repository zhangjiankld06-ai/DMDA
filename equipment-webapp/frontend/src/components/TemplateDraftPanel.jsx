import React, { useEffect, useRef, useState } from 'react';
import {
  Card, Table, Button, Input, Select, Space, Tag, Typography, message,
  Modal, Alert, InputNumber, Popconfirm, Tabs, Descriptions, Empty, Spin, Tooltip,
} from 'antd';
import {
  PlusOutlined, DeleteOutlined, CheckOutlined, CloseOutlined, SaveOutlined,
  RobotOutlined, ReloadOutlined,
} from '@ant-design/icons';
import { fetchDrafts, fetchDraft, updateDraft, adoptDraft, dismissDraft } from '../api';

const { Text, Paragraph } = Typography;

const TYPES = [
  { value: 'text', label: '文本' },
  { value: 'code', label: '编码' },
  { value: 'integer', label: '整数' },
  { value: 'number', label: '数字' },
  { value: 'date', label: '日期' },
  { value: 'dictionary', label: '字典' },
];
const SEVERITIES = [
  { value: '严重', label: '严重' },
  { value: '一般', label: '一般' },
  { value: '轻微', label: '轻微' },
  { value: '警告', label: '警告' },
  { value: '改进建议', label: '改进建议' },
];
const RULE_TYPES = [
  { value: 'required', label: '必填' },
  { value: 'regex', label: '正则格式' },
  { value: 'enum', label: '取值范围' },
  { value: 'range', label: '数值区间' },
  { value: 'unique', label: '唯一性' },
];
const SEV_COLOR = { 严重: 'red', 一般: 'orange', 轻微: 'gold', 警告: 'volcano', 改进建议: 'blue' };

/**
 * 模板草案面板：大模型推断出的模板与规则，在这里由用户修改、确认采纳
 */
export default function TemplateDraftPanel({ onAdopted }) {
  const [drafts, setDrafts] = useState([]);
  const [loading, setLoading] = useState(false);
  const [current, setCurrent] = useState(null);   // 正在编辑的草案详情
  const [fields, setFields] = useState([]);
  const [rules, setRules] = useState([]);
  const [meta, setMeta] = useState({ code: '', name: '', category: '' });
  const [saving, setSaving] = useState(false);
  const [adopting, setAdopting] = useState(false);
  const [open, setOpen] = useState(false);
  // 弹窗可拖拽调大小：右下角把手，同时改宽和高
  const [modalW, setModalW] = useState(1280);
  const [bodyH, setBodyH] = useState(560);
  const resizeStart = useRef(null);

  const startResize = (e) => {
    e.preventDefault();
    e.stopPropagation();
    resizeStart.current = { x: e.clientX, y: e.clientY, w: modalW, h: bodyH };
    const move = (ev) => {
      setModalW(Math.max(760, resizeStart.current.w + ev.clientX - resizeStart.current.x));
      setBodyH(Math.max(320, resizeStart.current.h + ev.clientY - resizeStart.current.y));
    };
    const up = () => {
      window.removeEventListener('mousemove', move);
      window.removeEventListener('mouseup', up);
      document.body.style.cursor = '';
      document.body.style.userSelect = '';
    };
    document.body.style.cursor = 'nwse-resize';
    document.body.style.userSelect = 'none';
    window.addEventListener('mousemove', move);
    window.addEventListener('mouseup', up);
  };

  const tableH = Math.max(140, bodyH - 250);   // 页签内表格可用高度

  const load = () => {
    setLoading(true);
    fetchDrafts('pending')
      .then((r) => setDrafts(r.data || []))
      .catch(() => {})
      .finally(() => setLoading(false));
  };

  useEffect(() => { load(); }, []);

  const openDraft = (id) => {
    fetchDraft(id)
      .then((r) => {
        const d = r.data;
        setCurrent(d);
        // 按原始表头（Excel 列顺序）排列：一行一个表头，从上到下对照检查
        const hdrIndex = (h) => (d.headers || []).indexOf(h);
        setFields((d.fields || [])
          .map((f, i) => ({ ...f, __k: i, __hdr: hdrIndex(f.sourceHeader) }))
          .sort((a, b) => {
            if (a.__hdr !== -1 && b.__hdr !== -1) return a.__hdr - b.__hdr;
            if (a.__hdr !== -1) return -1;
            if (b.__hdr !== -1) return 1;
            return a.__k - b.__k;
          }));
        setRules((d.rules || []).map((x, i) => ({ ...x, __k: i })));
        setMeta({ code: d.code, name: d.name, category: d.category });
        setOpen(true);
      })
      .catch((e) => message.error('读取草案失败：' + (e?.response?.data?.message || e.message)));
  };

  // ---- 字段编辑 ----
  const patchField = (idx, key, val) => {
    setFields((prev) => prev.map((f, i) => (i === idx ? { ...f, [key]: val } : f)));
  };
  const addField = () => {
    setFields((prev) => [...prev, {
      __k: 'n' + Date.now(), name: '', dataType: 'text', required: false,
      maxLength: 0, regex: '', dictValues: [], fieldDescription: '', sourceHeader: '',
    }]);
  };
  const delField = (idx) => setFields((prev) => prev.filter((_, i) => i !== idx));

  // ---- 规则编辑 ----
  const patchRule = (idx, key, val) => {
    setRules((prev) => prev.map((r, i) => (i === idx ? { ...r, [key]: val } : r)));
  };
  const addRule = () => {
    setRules((prev) => [...prev, {
      __k: 'n' + Date.now(), field: fields[0]?.name || '', ruleType: 'required',
      param: '', severity: '一般', message: '',
    }]);
  };
  const delRule = (idx) => setRules((prev) => prev.filter((_, i) => i !== idx));

  const save = async (silent = false) => {
    if (!current) return;
    const cleanFields = fields
      .filter((f) => (f.name || '').trim())
      .map((f) => ({
        name: f.name.trim(),
        dataType: f.dataType,
        required: !!f.required,
        maxLength: Number(f.maxLength) || 0,
        regex: f.regex || '',
        dictValues: Array.isArray(f.dictValues) ? f.dictValues
          : String(f.dictValues || '').split(/[,，;；\s]+/).filter(Boolean),
        fieldDescription: f.fieldDescription || '',
        sourceHeader: f.sourceHeader || '',
      }));
    const cleanRules = rules
      .filter((r) => (r.field || '').trim())
      .map((r) => ({
        field: r.field.trim(), ruleType: r.ruleType,
        param: r.param || '', severity: r.severity || '一般', message: r.message || '',
      }));
    setSaving(true);
    try {
      const r = await updateDraft(current.id, {
        code: meta.code, name: meta.name, category: meta.category,
        fields: cleanFields, rules: cleanRules,
      });
      setCurrent(r.data);
      // 保存后按原始表头顺序重排，保持"一行一个表头"的检查视角
      const hdrIndex = (h) => (r.data.headers || []).indexOf(h);
      setFields((r.data.fields || [])
        .map((f, i) => ({ ...f, __k: i, __hdr: hdrIndex(f.sourceHeader) }))
        .sort((a, b) => {
          if (a.__hdr !== -1 && b.__hdr !== -1) return a.__hdr - b.__hdr;
          if (a.__hdr !== -1) return -1;
          if (b.__hdr !== -1) return 1;
          return a.__k - b.__k;
        }));
      setRules((r.data.rules || []).map((x, i) => ({ ...x, __k: i })));
      if (!silent) message.success('草案已保存');
      return true;
    } catch (e) {
      message.error('保存失败：' + (e?.response?.data?.message || e.message));
      return false;
    } finally {
      setSaving(false);
    }
  };

  const doAdopt = async () => {
    if (!meta.code || !meta.name) {
      message.warning('模板编码和名称不能为空');
      return;
    }
    setAdopting(true);
    try {
      if (!(await save(true))) return;
      const r = await adoptDraft(current.id);
      message.success(`已采纳并创建模板 ${r.data.templateCode}，${r.data.totalRows || 0} 行已解析入库`);
      setOpen(false);
      load();
      if (onAdopted) onAdopted(r.data);
    } catch (e) {
      message.error('采纳失败：' + (e?.response?.data?.message || e.message));
    } finally {
      setAdopting(false);
    }
  };

  const doDismiss = async (id) => {
    try {
      await dismissDraft(id);
      message.success('已忽略该草案');
      load();
    } catch (e) {
      message.error('操作失败：' + (e?.response?.data?.message || e.message));
    }
  };

  // ===== 字段表（转置视图：行为属性、列为字段，横向对比 38 列的必填/类型）=====
  const ATTR_ROWS = [
    { key: 'name', label: '字段名' },
    { key: 'dataType', label: '类型' },
    { key: 'required', label: '必填' },
    { key: 'maxLength', label: '长度' },
    { key: 'dictValues', label: '字典值' },
    { key: 'fieldDescription', label: '业务说明' },
    { key: '__op', label: '操作' },
  ];

  const fieldCell = (attrKey, f, idx) => {
    switch (attrKey) {
      case 'name':
        return <Input size="small" value={f.name} style={{ textAlign: 'center' }}
          onChange={(e) => patchField(idx, 'name', e.target.value)} />;
      case 'dataType':
        return (
          <Select size="small" value={f.dataType} style={{ width: '100%' }}
            options={TYPES} onChange={(x) => patchField(idx, 'dataType', x)} />
        );
      case 'required':
        return (
          <Select size="small" value={f.required ? 1 : 0} style={{ width: '100%' }}
            options={[{ value: 1, label: '是' }, { value: 0, label: '否' }]}
            onChange={(x) => patchField(idx, 'required', x === 1)} />
        );
      case 'maxLength':
        return (
          <InputNumber size="small" min={0} value={f.maxLength}
            style={{ width: '100%', textAlign: 'center' }}
            onChange={(x) => patchField(idx, 'maxLength', x)} />
        );
      case 'dictValues': {
        const text = Array.isArray(f.dictValues) ? f.dictValues.join(',') : (f.dictValues || '');
        return (
          <Input size="small" value={text} disabled={f.dataType !== 'dictionary'}
            placeholder={f.dataType === 'dictionary' ? '是,否' : '仅字典类型'}
            onChange={(e) => patchField(idx, 'dictValues', e.target.value)} />
        );
      }
      case 'fieldDescription':
        return (
          <Input size="small" value={f.fieldDescription}
            onChange={(e) => patchField(idx, 'fieldDescription', e.target.value)} />
        );
      case '__op':
        return (
          <Button size="small" danger type="text" icon={<DeleteOutlined />} onClick={() => delField(idx)} />
        );
      default:
        return null;
    }
  };

  const fieldCols = [
    { title: '属性', dataIndex: 'label', width: 96, fixed: 'left' },
    ...fields.map((f, idx) => ({
      key: String(f.__k),
      width: 160,
      title: (
        <span style={{ fontSize: 12 }}>
          {idx + 1}. {f.sourceHeader || f.name || '新增列'}
        </span>
      ),
      render: (_, attr) => fieldCell(attr.key, f, idx),
    })),
  ];

  // ===== 规则表（转置视图：行为属性、列为规则，与字段表同一风格）=====
  const RULE_ATTR_ROWS = [
    { key: 'field', label: '字段' },
    { key: 'ruleType', label: '规则类型' },
    { key: 'param', label: '参数' },
    { key: 'severity', label: '严重程度' },
    { key: 'message', label: '问题描述' },
    { key: '__op', label: '操作' },
  ];

  const ruleCell = (attrKey, r, idx) => {
    switch (attrKey) {
      case 'field':
        return (
          <Select size="small" value={r.field} style={{ width: '100%' }} showSearch
            optionFilterProp="label"
            options={fields.filter((f) => f.name).map((f) => ({ value: f.name, label: f.name }))}
            onChange={(x) => patchRule(idx, 'field', x)} />
        );
      case 'ruleType':
        return (
          <Select size="small" value={r.ruleType} style={{ width: '100%' }}
            options={RULE_TYPES} onChange={(x) => patchRule(idx, 'ruleType', x)} />
        );
      case 'param':
        return (
          <Input size="small" value={r.param}
            onChange={(e) => patchRule(idx, 'param', e.target.value)} />
        );
      case 'severity':
        return (
          <Select size="small" value={r.severity} style={{ width: '100%' }}
            options={SEVERITIES} onChange={(x) => patchRule(idx, 'severity', x)} />
        );
      case 'message':
        return (
          <Input size="small" value={r.message}
            onChange={(e) => patchRule(idx, 'message', e.target.value)} />
        );
      case '__op':
        return (
          <Button size="small" danger type="text" icon={<DeleteOutlined />} onClick={() => delRule(idx)} />
        );
      default:
        return null;
    }
  };

  const ruleCols = [
    { title: '属性', dataIndex: 'label', width: 96, fixed: 'left' },
    ...rules.map((r, idx) => ({
      key: String(r.__k),
      width: 180,
      title: (
        <span style={{ fontSize: 12 }}>
          {idx + 1}. {r.field || '未选字段'}
        </span>
      ),
      render: (_, attr) => ruleCell(attr.key, r, idx),
    })),
  ];

  return (
    <>
      <Card
        title={<span><RobotOutlined style={{ color: '#1677ff' }} /> 待确认的模板草案</span>}
        size="small"
        style={{ marginBottom: 16 }}
        extra={<Button size="small" icon={<ReloadOutlined />} onClick={load}>刷新</Button>}
      >
        {loading ? (
          <div style={{ textAlign: 'center', padding: 20 }}><Spin /></div>
        ) : drafts.length === 0 ? (
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description="没有待确认的草案。上传匹配不上模板的文件时，会自动生成草案。"
          />
        ) : (
          <Table
            rowKey="id"
            size="small"
            dataSource={drafts}
            pagination={false}
            columns={[
              { title: '编号', dataIndex: 'id', width: 70 },
              { title: '来源文件', dataIndex: 'fileName', ellipsis: true },
              { title: '建议编码', dataIndex: 'code', width: 130,
                render: (v) => <Tag color="blue">{v}</Tag> },
              { title: '建议名称', dataIndex: 'name', width: 190, ellipsis: true },
              { title: '类别', dataIndex: 'category', width: 170, ellipsis: true },
              { title: '行数', dataIndex: 'totalRows', width: 70, align: 'right' },
              {
                title: '操作', width: 170, align: 'center',
                render: (_, r) => (
                  <Space size={4}>
                    <Button size="small" type="primary" ghost
                      onClick={() => openDraft(r.id)}>查看/修改</Button>
                    <Popconfirm title="忽略后草案将不再提示，确定？"
                      onConfirm={() => doDismiss(r.id)}>
                      <Button size="small" type="text" danger icon={<CloseOutlined />} />
                    </Popconfirm>
                  </Space>
                ),
              },
            ]}
          />
        )}
      </Card>

      <Modal
        title={<span><RobotOutlined /> 模板草案 #{current?.id} · 请检查并修改后采纳</span>}
        open={open}
        onCancel={() => setOpen(false)}
        width={modalW}
        footer={[
          <Button key="c" onClick={() => setOpen(false)}>取消</Button>,
          <Button key="s" icon={<SaveOutlined />} loading={saving} onClick={() => save(false)}>
            保存草案
          </Button>,
          <Button key="a" type="primary" icon={<CheckOutlined />} loading={adopting}
            onClick={doAdopt}>
            保存并采纳（建模板 + 入库）
          </Button>,
        ]}
      >
        {current && (
          <div style={{ position: 'relative' }}>
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 12 }}
              message={`大模型判断：${current.reason || '（无说明）'}`}
              description={`来源文件「${current.fileName}」，共 ${current.totalRows} 行。确认后会创建模板并从原文件重新解析入库。`}
            />

            <Space size={12} wrap style={{ marginBottom: 12 }}>
              <span>
                <Text strong>模板编码：</Text>
                <Input size="small" style={{ width: 170 }} value={meta.code}
                  onChange={(e) => setMeta({ ...meta, code: e.target.value })} />
              </span>
              <span>
                <Text strong>模板名称：</Text>
                <Input size="small" style={{ width: 240 }} value={meta.name}
                  onChange={(e) => setMeta({ ...meta, name: e.target.value })} />
              </span>
              <span>
                <Text strong>类别：</Text>
                <Input size="small" style={{ width: 220 }} value={meta.category}
                  onChange={(e) => setMeta({ ...meta, category: e.target.value })} />
              </span>
            </Space>

            <Tabs
              size="small"
              items={[
                {
                  key: 'f',
                  label: `字段（${fields.length}）`,
                  children: (
                    <>
                      <Space style={{ marginBottom: 8 }}>
                        <Button size="small" icon={<PlusOutlined />} onClick={addField}>添加字段</Button>
                        <Text type="secondary">
                          每列对应 Excel 的一列（按列顺序排列），横向逐列核对字段名、类型、必填、字典值
                        </Text>
                      </Space>
                      <Table
                        rowKey="key"
                        size="small"
                        dataSource={ATTR_ROWS}
                        columns={fieldCols}
                        pagination={false}
                        scroll={{ x: 'max-content', y: tableH }}
                      />
                    </>
                  ),
                },
                {
                  key: 'r',
                  label: `规则（${rules.length}）`,
                  children: (
                    <>
                      <Space style={{ marginBottom: 8 }}>
                        <Button size="small" icon={<PlusOutlined />} onClick={addRule}>添加规则</Button>
                        <Text type="secondary">
                          必填/正则类规则会在采纳时写入规则包；enum、range 类会保留在草案里作说明
                        </Text>
                      </Space>
                      <Table
                        rowKey="key"
                        size="small"
                        dataSource={RULE_ATTR_ROWS}
                        columns={ruleCols}
                        pagination={false}
                        scroll={{ x: 'max-content', y: tableH }}
                        locale={{ emptyText: '大模型没有给出规则建议，可自行添加' }}
                      />
                    </>
                  ),
                },
                {
                  key: 's',
                  label: '样本数据',
                  children: (
                    <Table
                      rowKey={(_, i) => i}
                      size="small"
                      dataSource={current.sampleRows || []}
                      pagination={false}
                      scroll={{ x: 'max-content', y: tableH + 60 }}
                      columns={(current.headers || []).map((h) => ({
                        title: h, dataIndex: h, width: 130, ellipsis: true,
                      }))}
                    />
                  ),
                },
                {
                  key: 'h',
                  label: '原始表头',
                  children: (
                    <Space wrap size={[6, 6]}>
                      {(current.headers || []).map((h, i) => (
                        <Tag key={i}>{i + 1}. {h}</Tag>
                      ))}
                    </Space>
                  ),
                },
              ]}
            />

            {/* 右下角拖拽把手：按住可同时调整弹窗宽高 */}
            <Tooltip title="拖拽调整弹窗大小" mouseEnterDelay={0.4}>
              <span
                onMouseDown={startResize}
                style={{
                  position: 'absolute', right: 0, bottom: -14, width: 18, height: 18,
                  cursor: 'nwse-resize', zIndex: 20, display: 'block',
                  background:
                    'linear-gradient(135deg, transparent 0 46%, rgba(0,0,0,0.22) 46% 52%, transparent 52% 66%, rgba(0,0,0,0.22) 66% 72%, transparent 72%)',
                  borderRadius: '0 0 8px 0',
                }}
              />
            </Tooltip>
          </div>
        )}
      </Modal>
    </>
  );
}
