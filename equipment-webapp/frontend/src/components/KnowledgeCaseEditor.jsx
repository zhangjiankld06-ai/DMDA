import React, { useEffect } from 'react';
import { Alert, Form, Input, InputNumber, Modal, Select } from 'antd';

const emptyToNull = (value) => value === undefined || value === '' ? null : value;

/** 手工案例只提交后端 CreateRequest 允许的字段，审核状态和来源版本由服务端决定。 */
export default function KnowledgeCaseEditor({ open, equipmentId, documents, onCancel, onSubmit }) {
  const [form] = Form.useForm();
  const [submitting, setSubmitting] = React.useState(false);
  const sourceDocumentId = Form.useWatch('sourceDocumentId', form);

  useEffect(() => {
    if (open) {
      form.resetFields();
      form.setFieldsValue({ equipmentId });
    }
  }, [open, equipmentId, form]);

  const finish = async (values) => {
    setSubmitting(true);
    try {
      await onSubmit({
        equipmentType: emptyToNull(values.equipmentType),
        equipmentId,
        title: values.title,
        symptom: emptyToNull(values.symptom),
        faultPart: emptyToNull(values.faultPart),
        cause: emptyToNull(values.cause),
        inspectionProcess: emptyToNull(values.inspectionProcess),
        action: emptyToNull(values.action),
        repairResult: emptyToNull(values.repairResult),
        sourceDocumentId: values.sourceDocumentId || null,
        sourcePageNo: values.sourceDocumentId ? values.sourcePageNo : null,
      });
      form.resetFields();
    } catch {
      // 父组件已展示后端错误，保留表单内容供用户修正。
    } finally {
      setSubmitting(false);
    }
  };

  const availableDocuments = documents.filter((document) => (
    document.equipmentId === equipmentId && document.reviewStatus === 'PUBLISHED'
  ));

  return (
    <Modal
      className="knowledge-case-editor"
      title="新增知识案例"
      open={open}
      onCancel={onCancel}
      onOk={() => form.submit()}
      okText="提交待审核案例"
      confirmLoading={submitting}
      width={720}
      destroyOnClose
    >
      <Alert
        type="info"
        showIcon
        message="新案例默认待审核"
        description="提交后不会自动发布；审核人确认后，案例才会进入已发布知识检索。"
        style={{ marginBottom: 16 }}
      />
      <Form form={form} name="case" layout="vertical" onFinish={finish} preserve={false}>
        <Form.Item label="设备 ID" name="equipmentId">
          <InputNumber style={{ width: '100%' }} disabled />
        </Form.Item>
        <Form.Item label="案例标题" name="title" rules={[{ required: true, whitespace: true, message: '请输入案例标题' }]}>
          <Input maxLength={255} placeholder="概括异常现象与处置对象" />
        </Form.Item>
        <Form.Item label="设备类型" name="equipmentType">
          <Input maxLength={64} placeholder="例如：离心泵" />
        </Form.Item>
        <Form.Item label="异常现象" name="symptom">
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item label="故障部位" name="faultPart">
          <Input />
        </Form.Item>
        <Form.Item label="故障原因" name="cause">
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item label="检查过程" name="inspectionProcess">
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item label="处置措施" name="action">
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item label="维修结果" name="repairResult">
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item label="来源文档（可选）" name="sourceDocumentId">
          <Select
            allowClear
            placeholder={availableDocuments.length ? '选择当前设备的已发布文档' : '暂无可选文档，可创建无文档来源案例'}
            options={availableDocuments.map((document) => ({
              value: document.id,
              label: `文档 #${document.id} · ${document.title || '未命名文档'}`,
            }))}
          />
        </Form.Item>
        {sourceDocumentId ? (
          <Form.Item
            label="来源页码"
            name="sourcePageNo"
            rules={[{ required: true, message: '有文档来源时必须填写有效页码' }]}
          >
            <InputNumber min={1} precision={0} style={{ width: '100%' }} placeholder="输入来源文档页码" />
          </Form.Item>
        ) : (
          <Alert type="warning" showIcon message="无文档来源" style={{ marginBottom: 16 }} />
        )}
      </Form>
    </Modal>
  );
}
