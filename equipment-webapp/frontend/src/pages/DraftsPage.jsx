import React, { useEffect, useState } from 'react';
import { Card, Table, Tag, Typography, Button, Empty, Spin, Tooltip, Popconfirm, Space, message } from 'antd';
import { HistoryOutlined, ReloadOutlined, DeleteOutlined } from '@ant-design/icons';
import TemplateDraftPanel from '../components/TemplateDraftPanel';
import { fetchDrafts, deleteDraft } from '../api';

const { Text } = Typography;

const STATUS_TAG = {
  pending: { color: 'orange', text: '待确认' },
  adopted: { color: 'green', text: '已采纳' },
  dismissed: { color: 'default', text: '已忽略' },
};

/**
 * 模板草案内容区：大模型对匹配不上模板的文件推断出的模板与规则，
 * 在这里由用户检查、修改、采纳（建模板 + 数据入库）或忽略。
 * 现已集成进「补齐与确认（模板草案）」页面，作为第一个页签。
 */
export default function DraftsPage({ onAdopted }) {
  const [history, setHistory] = useState([]);
  const [loading, setLoading] = useState(false);

  const loadHistory = () => {
    setLoading(true);
    // 不传 status 拿全部，前端过滤出已处理的（待确认的由上方面板负责）
    fetchDrafts()
      .then((r) => {
        const all = r.data || [];
        setHistory(all.filter((d) => d.status !== 'pending'));
      })
      .catch(() => {})
      .finally(() => setLoading(false));
  };

  useEffect(() => { loadHistory(); }, []);

  const doDelete = async (id) => {
    try {
      await deleteDraft(id);
      message.success('已删除该草案记录');
      loadHistory();
    } catch (e) {
      message.error('删除失败：' + (e?.response?.data?.message || e.message));
    }
  };

  const doClearAll = async () => {
    try {
      await Promise.all(history.map((d) => deleteDraft(d.id)));
      message.success(`已清空 ${history.length} 条已处理记录`);
      loadHistory();
    } catch (e) {
      message.error('清空失败：' + (e?.response?.data?.message || e.message));
      loadHistory();
    }
  };

  return (
    <div>
      <TemplateDraftPanel onAdopted={(r) => { loadHistory(); if (onAdopted) onAdopted(r); }} />

      <Card
        title={<span><HistoryOutlined /> 已处理的草案</span>}
        size="small"
        extra={
          <Space size={8}>
            {history.length > 0 && (
              <Popconfirm
                title={`清空全部 ${history.length} 条已处理记录？`}
                description="只删历史记录与暂存文件，已建的模板不受影响。"
                okText="清空"
                okButtonProps={{ danger: true }}
                onConfirm={doClearAll}
              >
                <Button size="small" danger icon={<DeleteOutlined />}>清空已处理</Button>
              </Popconfirm>
            )}
            <Button size="small" icon={<ReloadOutlined />} onClick={loadHistory}>刷新</Button>
          </Space>
        }
      >
        {loading ? (
          <div style={{ textAlign: 'center', padding: 20 }}><Spin /></div>
        ) : history.length === 0 ? (
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description="还没有处理记录。采纳或忽略草案后会出现在这里。"
          />
        ) : (
          <Table
            rowKey="id"
            size="small"
            dataSource={history}
            pagination={{ pageSize: 10, showSizeChanger: false }}
            columns={[
              { title: '编号', dataIndex: 'id', width: 70 },
              { title: '来源文件', dataIndex: 'fileName', ellipsis: true },
              {
                title: '模板编码', dataIndex: 'code', width: 150,
                render: (v) => <Tag color="blue">{v}</Tag>,
              },
              { title: '模板名称', dataIndex: 'name', width: 220, ellipsis: true },
              { title: '类别', dataIndex: 'category', width: 170, ellipsis: true },
              { title: '行数', dataIndex: 'totalRows', width: 70, align: 'right' },
              {
                title: '状态', dataIndex: 'status', width: 90, align: 'center',
                render: (v) => {
                  const s = STATUS_TAG[v] || { color: 'default', text: v };
                  return <Tag color={s.color}>{s.text}</Tag>;
                },
              },
              {
                title: '处理时间', dataIndex: 'updatedAt', width: 160,
                render: (v) => <Text type="secondary">{(v || '').replace('T', ' ').slice(0, 19)}</Text>,
              },
              {
                title: '操作', width: 80, align: 'center',
                render: (_, r) => (
                  <Popconfirm
                    title="删除这条草案记录？"
                    description="只删除这条历史记录（含暂存的原始文件），已建的模板不受影响。"
                    okText="删除"
                    okButtonProps={{ danger: true }}
                    onConfirm={() => doDelete(r.id)}
                  >
                    <Button size="small" type="text" danger icon={<DeleteOutlined />} />
                  </Popconfirm>
                ),
              },
            ]}
          />
        )}
      </Card>
    </div>
  );
}
