import React, { useEffect, useState, useCallback } from 'react';
import {
  Card, Row, Col, Form, Input, Select, Button, Table, Tag,
  Drawer, Descriptions, Statistic, Space, message,
} from 'antd';
import { SearchOutlined, ReloadOutlined } from '@ant-design/icons';
import { fetchEquipments, fetchOptions, fetchStats, fetchDetail } from '../api';

const columns = [
  { title: 'ID', dataIndex: 'id', width: 70, fixed: 'left' },
  { title: '设备编码', dataIndex: 'equipmentCode', width: 190, ellipsis: true },
  { title: '设备名称', dataIndex: 'equipmentName', width: 260, ellipsis: true },
  { title: '专业', dataIndex: 'specialty', width: 80 },
  { title: '位号', dataIndex: 'tagNumber', width: 110 },
  {
    title: '等级', dataIndex: 'grade', width: 70,
    render: (g) => {
      if (!g) return '-';
      const color = { A: 'red', B: 'orange', C: 'blue', D: 'default' }[g] || 'default';
      return <Tag color={color}>{g}</Tag>;
    },
  },
  { title: '状态', dataIndex: 'status', width: 90 },
  {
    title: '特种设备', dataIndex: 'isSpecial', width: 90,
    render: (v) => (v === '是' ? <Tag color="volcano">特种设备</Tag> : v || '-'),
  },
  { title: '公司代码', dataIndex: 'companyCode', width: 95 },
  { title: '投入运行日期', dataIndex: 'commissionDate', width: 120 },
  {
    title: '操作', key: 'action', width: 80, fixed: 'right',
    render: (_, record) => <a onClick={() => openDetail(record.id)}>详情</a>,
  },
];

let openDetailFn = null;

function openDetail(id) {
  if (openDetailFn) openDetailFn(id);
}

export default function MasterDataPage() {
  const [data, setData] = useState([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(false);
  const [options, setOptions] = useState({ specialties: [], statuses: [], grades: [] });
  const [stats, setStats] = useState(null);
  const [detail, setDetail] = useState(null);
  const [detailOpen, setDetailOpen] = useState(false);
  const [pagination, setPagination] = useState({ current: 1, pageSize: 20 });
  const [formValues, setFormValues] = useState({});

  const load = useCallback(async (page, pageSize, values) => {
    setLoading(true);
    try {
      const res = await fetchEquipments({
        page, size: pageSize,
        keyword: values.keyword || undefined,
        specialty: values.specialty || undefined,
        status: values.status || undefined,
        grade: values.grade || undefined,
      });
      setData(res.data.content);
      setTotal(res.data.totalElements);
      setPagination({ current: res.data.number + 1, pageSize: res.data.size });
    } catch (e) {
      message.error('查询失败：' + (e.response?.data?.message || e.message));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchOptions().then((r) => setOptions(r.data)).catch(() => {});
    fetchStats().then((r) => setStats(r.data)).catch(() => {});
    load(1, 20, {});
  }, [load]);

  openDetailFn = async (id) => {
    try {
      const res = await fetchDetail(id);
      setDetail(res.data);
      setDetailOpen(true);
    } catch {
      message.error('加载详情失败');
    }
  };

  const onSearch = (values) => {
    setFormValues(values);
    load(1, pagination.pageSize, values);
  };

  return (
    <div>
      <Row gutter={16} style={{ marginBottom: 16 }}>
        {[
          { title: '设备总数', value: stats?.total },
          { title: '特种设备', value: stats?.specialCount },
          { title: '高危泵', value: stats?.highRiskPumpCount },
        ].map((s) => (
          <Col span={8} key={s.title}>
            <Card className="stat-card">
              <Statistic title={s.title} value={s.value ?? '...'} />
            </Card>
          </Col>
        ))}
      </Row>

      <Card>
        <Form layout="inline" onFinish={onSearch} style={{ marginBottom: 16, flexWrap: 'wrap', rowGap: 8 }}>
          <Form.Item name="keyword">
            <Input allowClear placeholder="名称 / 位号 / 编码 关键字" style={{ width: 240 }} prefix={<SearchOutlined />} />
          </Form.Item>
          <Form.Item name="specialty">
            <Select allowClear placeholder="设备专业" style={{ width: 130 }}
              options={options.specialties.map((v) => ({ value: v, label: v }))} />
          </Form.Item>
          <Form.Item name="status">
            <Select allowClear placeholder="设备状态" style={{ width: 130 }}
              options={options.statuses.map((v) => ({ value: v, label: v }))} />
          </Form.Item>
          <Form.Item name="grade">
            <Select allowClear placeholder="设备等级" style={{ width: 110 }}
              options={options.grades.map((v) => ({ value: v, label: v }))} />
          </Form.Item>
          <Form.Item>
            <Space>
              <Button type="primary" htmlType="submit" icon={<SearchOutlined />}>查询</Button>
              <Button icon={<ReloadOutlined />} onClick={() => { setFormValues({}); load(1, 20, {}); }}>重置</Button>
            </Space>
          </Form.Item>
        </Form>

        <Table
          rowKey="id"
          columns={columns}
          dataSource={data}
          loading={loading}
          scroll={{ x: 1300 }}
          pagination={{
            ...pagination,
            total,
            showSizeChanger: true,
            showQuickJumper: true,
            showTotal: (t) => `共 ${t.toLocaleString()} 条`,
            onChange: (page, pageSize) => load(page, pageSize, formValues),
          }}
        />
      </Card>

      <Drawer
        title={detail ? `设备详情：${detail.equipmentName || detail.equipmentCode}` : ''}
        width={720}
        open={detailOpen}
        onClose={() => setDetailOpen(false)}
      >
        {detail && (
          <Descriptions bordered column={2} size="small">
            {[
              ['ERP设备编码', 'erpCode'], ['设备编码', 'equipmentCode'],
              ['设备名称', 'equipmentName'], ['设备专业', 'specialty'],
              ['设备位号', 'tagNumber'], ['设备等级', 'grade'],
              ['设备分类编码', 'categoryCode'], ['功能位置编码', 'funcLocationCode'],
              ['计划员组编码', 'plannerGroupCode'], ['设备状态', 'status'],
              ['设备技术状态', 'techStatus'], ['特种设备', 'isSpecial'],
              ['高危泵', 'isHighRiskPump'], ['公司代码', 'companyCode'],
              ['成本中心编码', 'costCenterCode'], ['上一级设备编码', 'parentCode'],
              ['重量', 'weight'], ['重量单位', 'weightUnit'],
              ['尺寸大小', 'dimension'], ['投入运行日期', 'commissionDate'],
              ['购置金额(元)', 'purchaseAmount'], ['购置日期', 'purchaseDate'],
              ['制造商', 'manufacturer'], ['制造商国家', 'manufacturerCountry'],
              ['规格型号', 'specModel'], ['制造年', 'manufactureYear'],
              ['制造月', 'manufactureMonth'], ['出厂编号', 'factoryNumber'],
              ['销售商', 'seller'], ['资产编码', 'assetCode'],
              ['折旧年限(年)', 'depreciationYears'], ['维修单位编码', 'repairUnitCode'],
              ['WBS编码', 'wbsCode'], ['安装日期', 'installDate'],
              ['安装地点', 'installLocation'], ['安装单位', 'installUnit'],
              ['工厂区域编码', 'plantAreaCode'], ['设计单位', 'designUnit'],
            ].map(([label, key]) => (
              <Descriptions.Item key={key} label={label}>
                {detail[key] ?? '-'}
              </Descriptions.Item>
            ))}
          </Descriptions>
        )}
      </Drawer>
    </div>
  );
}
