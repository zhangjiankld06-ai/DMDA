import React from 'react';
import { Modal } from 'antd';
import { CloudUploadOutlined } from '@ant-design/icons';

/**
 * 资料上传弹窗
 * - 入口：「数据池」页面右上角的「资料上传」按钮（侧栏不再有独立菜单）
 * - 常驻挂载（forceRender、关闭不销毁）：上传进度、本轮结果、压缩包清点清单在再次打开时仍保留
 * - busy=true（正在上传/识别/解压）时不给关闭按钮、点遮罩和 Esc 也不关，避免进度条消失后用户以为上传中断
 */
export default function UploadModal({ open, onClose, busy = false, children }) {
  return (
    <Modal
      open={open}
      onCancel={busy ? undefined : onClose}
      title={(
        <span>
          <CloudUploadOutlined style={{ marginRight: 8, color: '#1677ff' }} />
          资料上传
        </span>
      )}
      width={1000}
      footer={null}
      forceRender
      maskClosable={false}
      closable={!busy}
      keyboard={!busy}
      styles={{ body: { maxHeight: '68vh', overflowY: 'auto', paddingRight: 4 } }}
    >
      {children}
    </Modal>
  );
}
