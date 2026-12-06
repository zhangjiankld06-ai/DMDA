import React, { useState } from 'react';
import { Alert, Button, Input, InputNumber, Space } from 'antd';
import { PlusCircleOutlined } from '@ant-design/icons';
import { registerAnomaly } from '../api';

/** 只负责登记异常；分析、建议和审核必须由后续明确操作触发。 */
export default function AnomalyRegisterForm({ onRegistered }) {
  const [equipmentId, setEquipmentId] = useState(null);
  const [description, setDescription] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  const submit = async () => {
    if (!Number.isInteger(equipmentId) || equipmentId <= 0) {
      setError('请输入有效的设备 ID');
      return;
    }
    if (!description.trim()) {
      setError('请输入异常描述');
      return;
    }
    setLoading(true);
    setError('');
    try {
      const response = await registerAnomaly({ equipmentId, description: description.trim() });
      if (onRegistered) await onRegistered(response.data);
    } catch (e) {
      setError(e.response?.data?.message || e.message || '异常登记失败');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="anomaly-register-form">
      <Space direction="vertical" size={12} style={{ width: '100%' }}>
        <Space wrap>
          <InputNumber
            className="anomaly-equipment-id"
            min={1}
            precision={0}
            value={equipmentId}
            onChange={setEquipmentId}
            placeholder="设备 ID"
            style={{ width: 180 }}
            disabled={loading}
          />
          <Button
            type="primary"
            icon={<PlusCircleOutlined />}
            loading={loading}
            onClick={submit}
          >
            登记异常
          </Button>
        </Space>
        <Input.TextArea
          className="anomaly-description"
          value={description}
          onChange={(event) => setDescription(event.target.value)}
          placeholder="描述设备异常现象、发生时间和已完成的现场检查（最多 2000 字）"
          autoSize={{ minRows: 3, maxRows: 6 }}
          maxLength={2000}
          showCount
          disabled={loading}
        />
      </Space>
      {error && <Alert className="anomaly-register-error" type="error" showIcon message={error} style={{ marginTop: 12 }} />}
    </div>
  );
}
