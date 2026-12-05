import React from 'react';
import { Card, Steps, Row, Col, Tag, Divider } from 'antd';

const stages = [
  { title: '资料上传', desc: '上传设备台账 Excel（支持 .xlsx/.xls），系统自动识别表头并匹配模板' },
  { title: '识别与抽取', desc: '按模板字段清单映射中文列名，统计字段命中率，识别缺失字段' },
  { title: '数据池', desc: '新数据先进入待检区（不直接写正式表），逐行展示原始值与校验状态' },
  { title: '补齐与确认', desc: '按规则库校验：必填/格式/字典/重复/日期逻辑，问题清单逐条修正' },
  { title: '入库与追溯', desc: '确认后写入设备主数据表，逐行留痕（新增/更新 + 字段级变更）' },
];

export default function FlowPage() {
  return (
    <div>
      <Card title="台账生成链路" style={{ marginBottom: 16 }}>
        <Steps
          current={-1}
          items={stages.map((s) => ({ title: s.title, description: <span style={{ fontSize: 12 }}>{s.desc}</span> }))}
        />
      </Card>

      <Row gutter={16}>
        <Col span={12}>
          <Card title="三类问题，三种动作">
            <p><Tag color="red">严重</Tag> 必填缺失、编码重复、公司代码非法 —— 必须修正后才能入库</p>
            <Divider style={{ margin: '12px 0' }} />
            <p><Tag color="orange">一般</Tag> 格式不符、字典值越界、日期非法 —— 建议修正，否则导入后系统会二次报错</p>
            <Divider style={{ margin: '12px 0' }} />
            <p><Tag color="blue">改进建议</Tag> 数值范围、编码规范 —— 可保留，但影响数据质量评分</p>
          </Card>
        </Col>
        <Col span={12}>
          <Card title="人机分工">
            <p><b>智能体做：</b>解析文件、匹配模板、跑规则、生成报告、汇总问题、批量修正建议</p>
            <Divider style={{ margin: '12px 0' }} />
            <p><b>人做：</b>确认业务判断（如「这个位号到底该填什么」）、最终点击确认入库</p>
            <Divider style={{ margin: '12px 0' }} />
            <p style={{ color: '#999', fontSize: 12 }}>
              核心原则：机器负责"发现与整理"，人负责"判断与拍板"。写库操作永远需要人确认。
            </p>
          </Card>
        </Col>
      </Row>
    </div>
  );
}
