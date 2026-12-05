import React, { useEffect, useMemo, useState } from 'react';
import { Card, Tag, Space, Empty } from 'antd';
import { fetchTemplates, fetchTemplateDataOverview } from '../api';

/**
 * 模板分组选择器（与字段标准库一致的交互）
 * 按类别分组，点击模板标签选中
 * countKey='rows'：括号内显示数据行数（数据池/补齐/入库用）
 * countKey='fields'：括号内显示字段数（字段标准库/规则库用）
 */
export default function TemplateGroupSelect({
  value, onChange, title = '选择模板', refreshKey = 0, countKey = 'rows',
}) {
  const [templates, setTemplates] = useState([]);
  const [rowCounts, setRowCounts] = useState({});
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    setLoading(true);
    Promise.all([fetchTemplates(), fetchTemplateDataOverview()])
      .then(([t, o]) => {
        setTemplates(t.data || []);
        const counts = {};
        (o.data || []).forEach((x) => { counts[x.templateCode] = x.rowCount || 0; });
        setRowCounts(counts);
      })
      .catch(() => {})
      .finally(() => setLoading(false));
  }, [refreshKey]);

  const grouped = useMemo(() => {
    const g = {};
    (templates || []).forEach((t) => {
      const c = t.category || '未分类';
      (g[c] = g[c] || []).push(t);
    });
    return g;
  }, [templates]);

  // 刷新行数（父页面校验/入库后调用 refreshKey 变化时重新拉）
  return (
    <Card
      size="small"
      title={`${title}（${templates.length} 套模板，按类别分组，括号内为${countKey === 'fields' ? '字段数' : '数据行数'}）`}
      style={{ marginBottom: 16 }}
      loading={loading}
    >
      {templates.length === 0 ? (
        <Empty description="暂无模板" />
      ) : (
        Object.entries(grouped).map(([cat, list]) => (
          <div key={cat} style={{ marginBottom: 8 }}>
            <Tag color="blue">{cat}</Tag>
            <Space wrap size={[6, 6]} style={{ marginLeft: 6 }}>
              {list.map((t) => {
                const selected = value === t.templateCode;
                const rows = rowCounts[t.templateCode] || 0;
                const countText = countKey === 'fields'
                  ? `${t.fieldCount ?? 0} 字段`
                  : (rows > 0 ? `${rows} 行` : '无数据');
                const dim = countKey === 'rows' && rows === 0 && !selected;
                return (
                  <Tag
                    key={t.templateCode}
                    color={selected ? 'geekblue' : undefined}
                    style={{ cursor: 'pointer', opacity: dim ? 0.55 : 1 }}
                    onClick={() => onChange && onChange(t.templateCode)}
                  >
                    {t.templateCode}（{countText}）
                  </Tag>
                );
              })}
            </Space>
          </div>
        ))
      )}
    </Card>
  );
}
