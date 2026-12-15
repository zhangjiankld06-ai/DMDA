import React, { useState } from 'react';
import { Alert, Button, Card, Descriptions, Empty, InputNumber, Space, Table, Tag } from 'antd';
import { SearchOutlined } from '@ant-design/icons';
import { fetchEquipmentOverview } from '../api';

const display = (value) => value === null || value === undefined || value === '' ? '—' : value;

/** 设备全景仅渲染后端受限 DTO，避免把设备主数据实体中的其他字段带入页面。 */
export default function EquipmentOverviewPage() {
  const [equipmentId, setEquipmentId] = useState(null);
  const [overview, setOverview] = useState(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  const load = async () => {
    if (!equipmentId) {
      setError('请输入有效的设备 ID');
      return;
    }
    setLoading(true);
    setError('');
    try {
      const response = await fetchEquipmentOverview(equipmentId);
      setOverview(response.data);
    } catch (e) {
      setOverview(null);
      setError(e.response?.data?.message || e.response?.data?.error || e.message || '设备全景加载失败');
    } finally {
      setLoading(false);
    }
  };

  const equipment = overview?.equipment;
  const mappingColumns = [
    { title: '映射 ID', dataIndex: 'id', width: 90 },
    { title: '来源系统', dataIndex: 'sourceSystem', width: 140 },
    { title: '外部设备编码', dataIndex: 'externalEquipmentCode', width: 210, ellipsis: true },
    {
      title: '映射元数据', dataIndex: 'mappingMetadataJson', ellipsis: true,
      render: (value) => display(value),
    },
    {
      title: '状态', dataIndex: 'enabled', width: 90,
      render: (enabled) => enabled ? <Tag color="green">启用</Tag> : <Tag>停用</Tag>,
    },
  ];

  return (
    <div className="equipment-overview" style={{ maxWidth: '100%', minWidth: 0 }}>
      <Card title="设备全景查询" style={{ marginBottom: 16 }}
        extra={<Button href="./pilot.html" target="_blank" rel="noopener">设备档案试点（本地样例）</Button>}>
        <Space wrap>
          <InputNumber
            className="equipment-overview-id"
            min={1}
            precision={0}
            style={{ width: 180 }}
            placeholder="输入设备 ID"
            value={equipmentId}
            onChange={setEquipmentId}
            onPressEnter={load}
          />
          <Button type="primary" icon={<SearchOutlined />} loading={loading} onClick={load}>
            查询设备
          </Button>
        </Space>
        <div style={{ color: '#8c8c8c', fontSize: 12, marginTop: 8 }}>
          仅展示设备主对象的受限字段及外部编码映射，不展示财务、组织等敏感信息。
        </div>
        {error && <Alert type="error" showIcon message={error} style={{ marginTop: 12 }} />}
      </Card>

      {equipment && (
        <Card title="设备主对象" style={{ marginBottom: 16 }}>
          <Descriptions bordered size="small" column={1}>
            <Descriptions.Item label="设备 ID">{display(equipment.id)}</Descriptions.Item>
            <Descriptions.Item label="设备编码">{display(equipment.equipmentCode)}</Descriptions.Item>
            <Descriptions.Item label="设备名称">{display(equipment.equipmentName)}</Descriptions.Item>
            <Descriptions.Item label="设备专业">{display(equipment.specialty)}</Descriptions.Item>
            <Descriptions.Item label="位号">{display(equipment.tagNumber)}</Descriptions.Item>
            <Descriptions.Item label="设备等级">{display(equipment.grade)}</Descriptions.Item>
            <Descriptions.Item label="运行状态">{display(equipment.status)}</Descriptions.Item>
          </Descriptions>
        </Card>
      )}

      {overview && (
        <Card title={`外部编码映射（${overview.externalMappings?.length || 0}）`}>
          <Table
            rowKey="id"
            size="small"
            loading={loading}
            pagination={false}
            dataSource={overview.externalMappings || []}
            columns={mappingColumns}
            scroll={{ x: 760 }}
            locale={{ emptyText: <Empty description="暂无外部编码映射" /> }}
          />
        </Card>
      )}
    </div>
  );
}
