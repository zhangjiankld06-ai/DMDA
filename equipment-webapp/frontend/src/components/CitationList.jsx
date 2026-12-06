import React from 'react';
import { Alert, Empty, Space, Tag, Typography } from 'antd';

const textBlock = (label, value) => (
  <div style={{ marginTop: 10 }}>
    <Typography.Text strong>{label}</Typography.Text>
    <div style={{ whiteSpace: 'pre-wrap', wordBreak: 'break-word', color: '#1f2937', marginTop: 4 }}>
      {value}
    </div>
  </div>
);

/** 文档分块是来源原文；案例摘要单独展示，不能冒充来源文档原文。 */
export default function CitationList({ items = [] }) {
  if (!items.length) return <Empty description="未找到已发布知识，依据不足" />;

  return (
    <div className="citation-list">
      {items.map((item, index) => {
        const isCase = item.sourceType === 'CASE';
        const noDocumentSource = item.sourceStatus === 'NO_DOCUMENT_SOURCE'
          || item.sourceMessage === '无文档来源'
          || (isCase && !item.documentId);
        const sourceUnavailable = item.sourceStatus === 'SOURCE_UNAVAILABLE';
        const hasSourceOriginal = !isCase || (item.sourceStatus === 'DOCUMENT' && !!item.excerpt);
        const title = item.title || (isCase
          ? `案例 #${item.citationId ?? '—'}`
          : `文档 #${item.documentId ?? '—'}`);
        return (
          <div
            className="citation-item"
            key={`${item.sourceType || 'UNKNOWN'}-${item.citationId ?? index}`}
            style={{ border: '1px solid #e5eaf3', borderRadius: 8, padding: 14, marginBottom: 12, background: '#fff' }}
          >
            <Space wrap size={[8, 6]} style={{ marginBottom: 8 }}>
              <Tag color={isCase ? 'purple' : 'blue'}>{isCase ? '案例' : '文档'}</Tag>
              <Typography.Text strong>{title}</Typography.Text>
            </Space>
            <div style={{ color: '#667085', fontSize: 12, lineHeight: 1.8, wordBreak: 'break-word' }}>
              <div>引用 ID：{item.citationId ?? '—'}</div>
              <div>文档 ID：{item.documentId ?? '—'}</div>
              <div>页码：{item.pageNo == null ? '未提供' : `第 ${item.pageNo} 页`}</div>
              <div>版本：{item.version == null ? '未提供' : `版本 v${item.version}`}</div>
              <div>匹配得分：{item.score ?? 0}</div>
            </div>
            {noDocumentSource && (
              <Alert
                type="warning"
                showIcon
                message={item.sourceMessage || '无文档来源'}
                description="此案例没有可定位的文档、页码与来源版本，以下仅展示案例摘要，请人工复核。"
                style={{ marginTop: 10 }}
              />
            )}
            {sourceUnavailable && (
              <Alert
                type="warning"
                showIcon
                message={item.sourceMessage || '来源分块不存在'}
                description="无法取得来源原文，以下仅展示案例摘要。"
                style={{ marginTop: 10 }}
              />
            )}
            {hasSourceOriginal && textBlock('来源原文', item.excerpt || '未提供原文')}
            {isCase && (item.caseSummary || (!hasSourceOriginal && item.excerpt)) &&
              textBlock('案例摘要', item.caseSummary || item.excerpt)}
          </div>
        );
      })}
    </div>
  );
}
