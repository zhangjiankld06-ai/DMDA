import React, { useEffect, useState } from 'react';
import { Card, Row, Col, Statistic, Table, Tag, Empty } from 'antd';
import { fetchDashboard } from '../api';

const statusMap = {
  parsed: { text: '已解析', color: 'blue' },
  validated: { text: '已校验', color: 'orange' },
  imported: { text: '已入库', color: 'green' },
  confirmed: { text: '已确认', color: 'cyan' },
};

export default function CockpitPage({ onGo }) {
  const [d, setD] = useState(null);

  useEffect(() => {
    fetchDashboard().then((r) => setD(r.data)).catch(() => {});
  }, []);

  return (
    <div>
      <Row gutter={16} style={{ marginBottom: 16 }}>
        {[
          { title: '设备主数据总量', value: d?.equipmentCount },
          { title: '导入批次数', value: d?.batchCount },
          { title: '累计校验行数', value: d?.totalRows },
          { title: '累计发现问题', value: d?.problemCount },
        ].map((s) => (
          <Col span={6} key={s.title}>
            <Card className="stat-card">
              <Statistic title={s.title} value={s.value ?? '...'} />
            </Card>
          </Col>
        ))}
      </Row>

      <Card title="最近批次" extra={<a onClick={() => onGo && onGo('pool')}>去数据池上传 →</a>}>
        {d && d.recentBatches && d.recentBatches.length > 0 ? (
          <Table
            rowKey="id"
            size="small"
            pagination={false}
            dataSource={d.recentBatches}
            columns={[
              { title: '批次号', dataIndex: 'batchNo', width: 200 },
              { title: '文件', dataIndex: 'fileName', ellipsis: true },
              { title: '模板', dataIndex: 'templateCode', width: 110 },
              { title: '行数', dataIndex: 'totalRows', width: 90 },
              { title: '问题数', dataIndex: 'problemCount', width: 90 },
              {
                title: '状态', dataIndex: 'status', width: 100,
                render: (s) => {
                  const m = statusMap[s] || { text: s, color: 'default' };
                  return <Tag color={m.color}>{m.text}</Tag>;
                },
              },
            ]}
          />
        ) : (
          <Empty description="还没有批次，先去「数据池」右上角「资料上传」传一个文件" />
        )}
      </Card>
    </div>
  );
}
