import React, { useEffect, useState } from 'react';
import {
  Card, Button, Modal, Table, Alert, Input, Space, Typography, Spin,
  Divider, Tag, message, Descriptions, Checkbox,
} from 'antd';
import { DeleteOutlined, WarningOutlined } from '@ant-design/icons';
import { fetchResetPreview, resetAllData } from '../api';

const { Text, Paragraph } = Typography;
const CONFIRM_WORD = '清空';

function fmtBytes(n) {
  if (!n) return '0 B';
  const u = ['B', 'KB', 'MB', 'GB'];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
  return `${v.toFixed(v >= 10 || i === 0 ? 0 : 1)} ${u[i]}`;
}

/** 一键清空业务数据：预览 → 双确认 → 执行 */
export default function ResetPanel({ onDone }) {
  const [open, setOpen] = useState(false);
  const [loading, setLoading] = useState(false);
  const [running, setRunning] = useState(false);
  const [preview, setPreview] = useState(null);
  const [typed, setTyped] = useState('');
  const [dropTpl, setDropTpl] = useState(false);
  const [keepFiles, setKeepFiles] = useState(false);

  const load = () => {
    setLoading(true);
    fetchResetPreview()
      .then((r) => setPreview(r.data))
      .catch((e) => message.error('读取统计失败：' + (e?.response?.data?.message || e.message)))
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    if (open) { load(); setTyped(''); }
  }, [open]);

  const doReset = () => {
    if (typed.trim() !== CONFIRM_WORD) {
      message.warning(`请输入「${CONFIRM_WORD}」两个字以确认`);
      return;
    }
    setRunning(true);
    resetAllData({ dropTplTables: dropTpl, keepFiles })
      .then((r) => {
        const d = r.data || {};
        message.success(
          `已清空 ${d.filesDeleted || 0} 个文件，释放 ${fmtBytes(d.bytesFreed)}；` +
          `主数据保留 ${d.keep?.equipment ?? '-'} 行`
        );
        setOpen(false);
        if (onDone) onDone(d);
      })
      .catch((e) => message.error('清空失败：' + (e?.response?.data?.message || e.message)))
      .finally(() => setRunning(false));
  };

  const items = (preview?.items || []).filter((x) => x.count > 0);
  const totalRows = preview?.totalRows || 0;
  const totalFiles = (preview?.items || [])
    .filter((x) => String(x.table).startsWith('__'))
    .reduce((s, x) => s + x.count, 0);

  return (
    <>
      <Card
        title={<span><WarningOutlined style={{ color: '#ff4d4f' }} /> 数据维护</span>}
        style={{ marginBottom: 16 }}
        size="small"
      >
        <Space wrap>
          <Button danger icon={<DeleteOutlined />} onClick={() => setOpen(true)}>
            一键清空所有数据
          </Button>
          <Text type="secondary">
            清空上传批次、数据池、校验问题、留痕、识别结果、附件及物理文件；
            <Text strong> 设备主数据与模板规则全部保留</Text>
          </Text>
        </Space>
      </Card>

      <Modal
        title={<span style={{ color: '#cf1322' }}><WarningOutlined /> 一键清空业务数据（不可恢复）</span>}
        open={open}
        onCancel={() => (running ? null : setOpen(false))}
        width={780}
        maskClosable={!running}
        closable={!running}
        footer={[
          <Button key="c" onClick={() => setOpen(false)} disabled={running}>取消</Button>,
          <Button
            key="r"
            danger
            type="primary"
            icon={<DeleteOutlined />}
            loading={running}
            disabled={loading || typed.trim() !== CONFIRM_WORD}
            onClick={doReset}
          >
            确认清空
          </Button>,
        ]}
      >
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="此操作会永久删除下列数据，且无法撤销"
          description="如需留档，请先备份数据库与 uploads/、reports/ 目录。"
        />

        {loading ? (
          <div style={{ textAlign: 'center', padding: 30 }}><Spin /></div>
        ) : (
          <>
            <Descriptions size="small" column={3} bordered style={{ marginBottom: 12 }}>
              <Descriptions.Item label="将删除记录">{totalRows.toLocaleString()} 行</Descriptions.Item>
              <Descriptions.Item label="将删除文件">{totalFiles} 个</Descriptions.Item>
              <Descriptions.Item label="文件总大小">
                {fmtBytes((preview?.uploadBytes || 0) + (preview?.reportBytes || 0))}
              </Descriptions.Item>
            </Descriptions>

            <Table
              size="small"
              rowKey={(r) => r.table + r.label}
              dataSource={items}
              pagination={items.length > 8 ? { pageSize: 8 } : false}
              locale={{ emptyText: '当前没有可清空的业务数据（已经是干净的）' }}
              columns={[
                { title: '数据表', dataIndex: 'table', width: 220, ellipsis: true,
                  render: (t) => <code style={{ fontSize: 12 }}>{t}</code> },
                { title: '说明', dataIndex: 'label' },
                { title: '行数', dataIndex: 'count', width: 90, align: 'right',
                  render: (n) => n.toLocaleString() },
              ]}
            />

            <Divider style={{ margin: '14px 0' }} />

            <Text type="success" strong>以下数据不会被删除：</Text>
            <div style={{ margin: '6px 0 12px' }}>
              <Space wrap size={[8, 8]}>
                <Tag color="green">设备主数据 {Number(preview?.keep?.equipment || 0).toLocaleString()} 行</Tag>
                <Tag color="green">模板 {preview?.keep?.templates ?? 0} 个</Tag>
                <Tag color="green">字段 {preview?.keep?.fields ?? 0} 条</Tag>
                <Tag color="green">字典 {preview?.keep?.dicts ?? 0} 条</Tag>
                <Tag color="green">规则包</Tag>
              </Space>
            </div>

            <Space direction="vertical" size={4} style={{ marginBottom: 10 }}>
              <Checkbox checked={dropTpl} onChange={(e) => setDropTpl(e.target.checked)}>
                连台账专表结构一起删除（勾选后 tpl_* 表会被 DROP，下次入库时重建）
              </Checkbox>
              <Checkbox checked={keepFiles} onChange={(e) => setKeepFiles(e.target.checked)}>
                只清数据库记录，保留 uploads/ 与 reports/ 里的物理文件
              </Checkbox>
            </Space>

            <Paragraph style={{ marginBottom: 4 }}>
              <Text strong>请输入「{CONFIRM_WORD}」以启用确认按钮：</Text>
            </Paragraph>
            <Input
              placeholder={`请输入 ${CONFIRM_WORD}`}
              value={typed}
              onChange={(e) => setTyped(e.target.value)}
              disabled={running}
              style={{ maxWidth: 240 }}
              status={typed && typed.trim() !== CONFIRM_WORD ? 'error' : ''}
            />
          </>
        )}
      </Modal>
    </>
  );
}
