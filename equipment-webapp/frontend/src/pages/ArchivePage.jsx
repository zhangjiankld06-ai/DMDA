import React, { useEffect, useState } from 'react';
import { Card, Table, Tag, Space, Select, Empty, Tabs, message } from 'antd';
import { fetchLogs, fetchBatches, fetchRecords, fetchTableInfo } from '../api';
import TemplateGroupSelect from '../components/TemplateGroupSelect';

/** 入库与追溯：按【模板】查看已入库数据（专表）+ 导入留痕 */
export default function ArchivePage({ batchId, onSelectBatch }) {
  const [logs, setLogs] = useState([]);
  const [batches, setBatches] = useState([]);

  // 专表数据
  const [code, setCode] = useState();
  const [info, setInfo] = useState(null);
  const [records, setRecords] = useState([]);
  const [fields, setFields] = useState([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    fetchBatches().then((r) => setBatches(r.data)).catch(() => {});
  }, []);

  useEffect(() => {
    fetchLogs(batchId || undefined).then((r) => setLogs(r.data)).catch(() => {});
  }, [batchId]);

  const loadRecords = (c, p = 1, s = 20) => {
    if (!c) return;
    setLoading(true);
    Promise.all([fetchTableInfo(c), fetchRecords(c, p, s)])
      .then(([i, r]) => {
        setInfo(i.data);
        setRecords(r.data.content || []);
        setTotal(r.data.total || 0);
        setFields(r.data.fields || []);
      })
      .catch((e) => message.error('加载专表数据失败：' + (e.response?.data?.message || e.message)))
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    if (code) loadRecords(code, 1, size);
  }, [code]);

  return (
    <div>
      <TemplateGroupSelect
        value={code}
        onChange={setCode}
        title="入库与追溯 · 选择模板"
        refreshKey={logs.length}
      />

      <Card>
        <Tabs
          items={[
            {
              key: 'records',
              label: code ? `已入库数据${total ? `（${total}）` : ''}` : '已入库数据',
              children: !code ? (
                <Empty description="点击上方模板标签，查看该类台账已入库的数据" />
              ) : info?.isEquipmentTemplate ? (
                <Empty description="设备主数据的专表就是 equipment 主表（19.7 万行），请到左侧「设备主数据」菜单查看" />
              ) : !info?.exists ? (
                <Empty description="该模板还没有专表——入库时会自动创建" />
              ) : records.length ? (
                <div>
                  <Space style={{ marginBottom: 12 }} wrap>
                    <Tag color="blue">{info.tableName}</Tag>
                    <span style={{ color: '#999', fontSize: 12 }}>共 {total} 行</span>
                  </Space>
                  <Table
                    rowKey="id"
                    size="small"
                    loading={loading}
                    scroll={{ x: 1600 }}
                    dataSource={records}
                    pagination={{
                      current: page,
                      pageSize: size,
                      total,
                      showSizeChanger: true,
                      showTotal: (t) => `共 ${t} 行`,
                      onChange: (p, s) => { setPage(p); setSize(s); loadRecords(code, p, s); },
                    }}
                    columns={[
                      { title: 'ID', dataIndex: 'id', width: 80, fixed: 'left' },
                      { title: '批次', dataIndex: 'batchId', width: 80 },
                      { title: '原行号', dataIndex: 'rowNo', width: 80 },
                      { title: '主键值', dataIndex: 'bizKey', width: 160 },
                      ...fields.slice(0, 10).map((f) => ({
                        title: f,
                        key: f,
                        width: 150,
                        ellipsis: true,
                        render: (_, r) => {
                          const v = r.data?.[f];
                          if (v === null || v === undefined || v === '') return '-';
                          return String(v);
                        },
                      })),
                      { title: '入库时间', dataIndex: 'importedAt', width: 170 },
                    ]}
                  />
                </div>
              ) : (
                <Empty description="该专表还没有数据——去「补齐与确认」确认入库" />
              ),
            },
            {
              key: 'logs',
              label: `导入留痕（${logs.length}）`,
              children: (
                <div>
                  <Card size="small" style={{ marginBottom: 12 }}>
                    <Space>
                      <span>按批次筛选留痕：</span>
                      <Select
                        allowClear
                        style={{ width: 380 }}
                        placeholder="全部批次"
                        value={batchId}
                        onChange={onSelectBatch}
                        options={batches.map((b) => ({ value: b.id, label: `${b.batchNo} · ${b.fileName}` }))}
                      />
                    </Space>
                  </Card>
                  {logs.length ? (
                    <Table
                      rowKey="id"
                      size="small"
                      dataSource={logs}
                      scroll={{ x: 1200 }}
                      pagination={{ pageSize: 20, showTotal: (t) => `共 ${t} 条` }}
                      columns={[
                        { title: '时间', dataIndex: 'createdAt', width: 180 },
                        { title: '批次', dataIndex: 'batchId', width: 80 },
                        { title: '行号', dataIndex: 'rowNo', width: 80 },
                        {
                          title: '动作', dataIndex: 'action', width: 100,
                          render: (a) => (
                            <Tag color={a === 'insert' ? 'green' : a === 'update' ? 'orange' : 'default'}>
                              {a === 'insert' ? '新增' : a === 'update' ? '更新' : a}
                            </Tag>
                          ),
                        },
                        { title: '业务主键 / 设备编码', dataIndex: 'equipmentCode', width: 220 },
                        { title: '变更内容', dataIndex: 'diffJson', ellipsis: true },
                      ]}
                    />
                  ) : <Empty description="暂无留痕记录" />}
                </div>
              ),
            },
          ]}
        />
      </Card>
    </div>
  );
}
