import React, { useEffect, useState } from 'react';
import { Card, Table, Tag, Select, Space, Descriptions, message } from 'antd';
import { fetchTemplates, fetchRulePack } from '../api';

const typeCn = {
  text: '文本', code: '编码', number: '数值', integer: '整数',
  date: '日期', dictionary: '字典值',
};

/** 字段标准库：49 套模板 × 607 个字段 */
export default function StdlibPage() {
  const [templates, setTemplates] = useState([]);
  const [code, setCode] = useState();
  const [pack, setPack] = useState(null);

  useEffect(() => {
    fetchTemplates().then((r) => {
      setTemplates(r.data);
      if (r.data.length) setCode(r.data[0].templateCode);
    }).catch(() => {});
  }, []);

  useEffect(() => {
    if (!code) return;
    fetchRulePack(code).then((r) => setPack(r.data)).catch((e) => message.error(e.message));
  }, [code]);

  const grouped = {};
  templates.forEach((t) => {
    const c = t.category || '未分类';
    grouped[c] = grouped[c] || [];
    grouped[c].push(t);
  });

  return (
    <div>
      <Card title={`模板清单（${templates.length} 套，按类别）`} style={{ marginBottom: 16 }}>
        {Object.entries(grouped).map(([cat, list]) => (
          <div key={cat} style={{ marginBottom: 10 }}>
            <Tag color="blue">{cat}</Tag>
            <Space wrap size={[6, 6]} style={{ marginLeft: 6 }}>
              {list.map((t) => (
                <Tag
                  key={t.templateCode}
                  color={code === t.templateCode ? 'geekblue' : undefined}
                  style={{ cursor: 'pointer' }}
                  onClick={() => setCode(t.templateCode)}
                >
                  {t.templateCode}（{t.fieldCount}）
                </Tag>
              ))}
            </Space>
          </div>
        ))}
      </Card>

      <Card style={{ marginBottom: 16 }}>
        <Space size="large" wrap>
          <span>选择模板：</span>
          <Select
            showSearch
            style={{ width: 470 }}
            value={code}
            onChange={setCode}
            optionFilterProp="label"
            options={templates.map((t) => ({
              value: t.templateCode,
              label: `${t.templateCode} · ${t.templateName}`,
            }))}
          />
        </Space>
      </Card>

      {pack && (
        <>
          <Card title="模板信息" style={{ marginBottom: 16 }}>
            <Descriptions column={5} size="small">
              <Descriptions.Item label="模板编码">{pack.templateCode}</Descriptions.Item>
              <Descriptions.Item label="模板名称">{pack.templateName}</Descriptions.Item>
              <Descriptions.Item label="类别">{pack.category}</Descriptions.Item>
              <Descriptions.Item label="字段数">{pack.fields.length}</Descriptions.Item>
              <Descriptions.Item label="字典值">{pack.dictTotal}</Descriptions.Item>
            </Descriptions>
          </Card>

          <Card title={`字段清单（${pack.fields.length}）`}>
            <Table
              rowKey="nameNorm"
              size="small"
              dataSource={pack.fields}
              pagination={{ pageSize: 20, showTotal: (t) => `共 ${t} 条` }}
              columns={[
                { title: '#', key: 'idx', width: 56, render: (_, __, i) => i + 1 },
                { title: '字段名', dataIndex: 'nameNorm', width: 180 },
                { title: '原始名', dataIndex: 'name', width: 180, render: (v) => <span style={{ color: '#999' }}>{v}</span> },
                { title: '类型', dataIndex: 'dataType', width: 100, render: (t) => <Tag>{typeCn[t] || t}</Tag> },
                {
                  title: '必填', dataIndex: 'required', width: 80,
                  render: (v) => (v ? <Tag color="red">必填</Tag> : <Tag>选填</Tag>),
                },
                { title: '唯一', dataIndex: 'unique', width: 70, render: (v) => (v ? '是' : '-') },
                { title: '长度', dataIndex: 'maxLength', width: 80, render: (v) => v || '-' },
                { title: '字典值', dataIndex: 'dictValues', width: 80, render: (v) => (v ? `${v} 个` : '-') },
                { title: '字段说明', dataIndex: 'fieldDescription', ellipsis: true },
              ]}
            />
          </Card>
        </>
      )}
    </div>
  );
}
