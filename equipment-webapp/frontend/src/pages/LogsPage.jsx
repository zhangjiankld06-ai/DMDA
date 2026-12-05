import React, { useEffect, useState } from 'react';
import { Card, Table, Tag, Space, Button } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { fetchBatches, fetchLogs } from '../api';
import ResetPanel from '../components/ResetPanel';

/** 运行日志：批次轨迹 + 入库留痕 + 数据维护 */
export default function LogsPage() {
  const [batches, setBatches] = useState([]);
  const [logs, setLogs] = useState([]);

  const load = () => {
    fetchBatches().then((r) => setBatches(r.data)).catch(() => {});
    fetchLogs().then((r) => setLogs(r.data)).catch(() => {});
  };

  useEffect(() => { load(); }, []);

  return (
    <div>
      <ResetPanel onDone={load} />

      <Card
        title="批次运行轨迹"
        style={{ marginBottom: 16 }}
        extra={<Button size="small" icon={<ReloadOutlined />} onClick={load}>刷新</Button>}
      >
        <Table
          rowKey="id"
          size="small"
          dataSource={batches}
          pagination={{ pageSize: 10 }}
          columns={[
            { title: '批次号', dataIndex: 'batchNo', width: 200 },
            { title: '文件', dataIndex: 'fileName', ellipsis: true },
            { title: '模板', dataIndex: 'templateCode', width: 110 },
            { title: '行数', dataIndex: 'totalRows', width: 90 },
            { title: '问题数', dataIndex: 'problemCount', width: 90 },
            { title: '创建时间', dataIndex: 'createdAt', width: 180 },
            {
              title: '状态', dataIndex: 'status', width: 110,
              render: (s) => {
                const m = { parsed: ['已解析', 'blue'], validated: ['已校验', 'orange'],
                            confirmed: ['已确认', 'cyan'], imported: ['已入库', 'green'] }[s]
                          || [s, 'default'];
                return <Tag color={m[1]}>{m[0]}</Tag>;
              },
            },
          ]}
        />
      </Card>

      <Card title={`入库留痕（最近 ${logs.length} 条）`}>
        <Table
          rowKey="id"
          size="small"
          dataSource={logs}
          pagination={{ pageSize: 10 }}
          columns={[
            { title: '时间', dataIndex: 'createdAt', width: 180 },
            { title: '批次', dataIndex: 'batchId', width: 80 },
            { title: '行号', dataIndex: 'rowNo', width: 80 },
            { title: '动作', dataIndex: 'action', width: 90, render: (a) => <Tag>{a}</Tag> },
            { title: '设备编码', dataIndex: 'equipmentCode', width: 200 },
            { title: '变更', dataIndex: 'diffJson', ellipsis: true },
          ]}
        />
      </Card>
    </div>
  );
}
