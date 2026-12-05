import React from 'react';
import { Card, Row, Col, Tag, Timeline, Empty } from 'antd';

/** 知识沉淀（v1 静态展示，后续可接工单/缺陷抽取） */
export default function KnowPage() {
  const items = [
    { t: '缺陷知识', n: 0, d: '从缺陷单抽取：现象、原因、机理、处置措施、备件使用', st: '待接入' },
    { t: '检修知识', n: 0, d: '从完工工单抽取：工序步骤、质检点、工时、备件消耗', st: '待接入' },
    { t: 'RCA 案例', n: 0, d: '故障处置完成后自动生成根因分析与处置经验', st: '待接入' },
    { t: '高质量案例', n: 0, d: '按完整度、复用次数、评审得分自动评选', st: '待接入' },
    { t: '知识条目', n: 0, d: '规范化、去重、纠错后的标准知识条目', st: '待接入' },
    { t: '检索服务', n: '—', d: '经智能问答向全员提供只读检索', st: '规划中' },
  ];

  return (
    <div>
      <Card title="知识沉淀" style={{ marginBottom: 16 }}>
        <Timeline
          items={[
            { color: 'green', children: 'v1：台账校验链路已打通（规则库 + 数据池 + 留痕）' },
            { color: 'blue', children: 'v2：接入文档识别（PDF/扫描件 → OCR + 多模态抽取）' },
            { color: 'gray', children: 'v3：接入工单/缺陷数据，自动抽取知识要素与 RCA 案例' },
          ]}
        />
      </Card>

      <Row gutter={[16, 16]}>
        {items.map((i) => (
          <Col span={8} key={i.t}>
            <Card size="small" title={i.t} extra={<Tag>{i.st}</Tag>}>
              <div style={{ fontSize: 13, color: '#666', minHeight: 48 }}>{i.d}</div>
            </Card>
          </Col>
        ))}
      </Row>
    </div>
  );
}
