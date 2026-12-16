import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import KnowledgePreview from '../components/KnowledgePreview';
import {
  Alert, Button, Card, Drawer, Empty, Form, Input, InputNumber, Modal,
  Popconfirm, Select, Space, Table, Tabs, Tag, Upload, message,
} from 'antd';
import { CloudUploadOutlined, PlusOutlined, SearchOutlined } from '@ant-design/icons';
import {
  createKnowledgeCase, fetchKnowledgeCases, fetchKnowledgeDocumentCitations,
  fetchKnowledgeDocuments, publishKnowledgeDocument, registerKnowledgeDocument,
  reviewKnowledgeCase, reviewKnowledgeDocument, searchKnowledgeCases, uploadAttachment,
} from '../api';
import CitationList from '../components/CitationList';
import KnowledgeCaseEditor from '../components/KnowledgeCaseEditor';

const REVIEW_STATUS = {
  PENDING: { text: '待审核', color: 'orange' },
  REVIEWED: { text: '已审核', color: 'blue' },
  PUBLISHED: { text: '已发布', color: 'green' },
};
const PARSE_STATUS = {
  PENDING: { text: '待解析', color: 'orange' },
  PARSED: { text: '已解析', color: 'green' },
  PARSE_FAILED: { text: '解析失败', color: 'red' },
};
const textOrDash = (value) => value === null || value === undefined || value === '' ? '—' : value;
const statusTag = (value) => {
  const status = REVIEW_STATUS[value] || { text: value || '未知', color: 'default' };
  return <Tag color={status.color}>{status.text}</Tag>;
};
const errorText = (error) => error.response?.data?.message || error.message || '操作失败';

function EquipmentInput({ equipmentId, onEquipmentChange }) {
  return <InputNumber className="knowledge-equipment-id" aria-label="设备 ID"
    min={1} precision={0} value={equipmentId} onChange={onEquipmentChange}
    placeholder="设备 ID" style={{ width: 150 }} />;
}

export default function KnowledgeCenterPage(props) {
  if (import.meta.env.VITE_DMDA_R01 === 'true') {
    return <KnowledgePreview {...props} equipmentInput={<EquipmentInput {...props} />} />;
  }
  return <KnowledgeWorkspace {...props} />;
}

function KnowledgeWorkspace({ agentOpen = true, equipmentId, onEquipmentChange }) {
  const [query, setQuery] = useState('');
  const [searching, setSearching] = useState(false);
  const [documents, setDocuments] = useState([]);
  const [cases, setCases] = useState([]);
  const [listLoading, setListLoading] = useState(false);
  const [listError, setListError] = useState('');
  const [actionError, setActionError] = useState('');
  const [activeTab, setActiveTab] = useState('documents');
  const [documentOpen, setDocumentOpen] = useState(false);
  const [documentSubmitting, setDocumentSubmitting] = useState(false);
  const [documentError, setDocumentError] = useState('');
  const [fileList, setFileList] = useState([]);
  const [caseOpen, setCaseOpen] = useState(false);
  const [busyKey, setBusyKey] = useState('');
  const [citations, setCitations] = useState([]);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [drawerTitle, setDrawerTitle] = useState('知识引用');
  const [viewportWidth, setViewportWidth] = useState(window.innerWidth);
  const [documentForm] = Form.useForm();
  const listSequence = useRef(0);

  useEffect(() => {
    const resize = () => setViewportWidth(window.innerWidth);
    window.addEventListener('resize', resize);
    return () => window.removeEventListener('resize', resize);
  }, []);

  const reloadLists = useCallback(async () => {
    if (!equipmentId) {
      setDocuments([]);
      setCases([]);
      setListError('');
      return true;
    }
    const sequence = ++listSequence.current;
    setListLoading(true);
    setListError('');
    try {
      const [documentResponse, caseResponse] = await Promise.all([
        fetchKnowledgeDocuments(equipmentId),
        fetchKnowledgeCases(equipmentId),
      ]);
      if (sequence !== listSequence.current) return false;
      setDocuments(documentResponse.data || []);
      setCases(caseResponse.data || []);
      return true;
    } catch (error) {
      if (sequence === listSequence.current) {
        setDocuments([]);
        setCases([]);
        setListError(errorText(error));
      }
      return false;
    } finally {
      if (sequence === listSequence.current) setListLoading(false);
    }
  }, [equipmentId]);

  // 首次进入（保留的设备）、切换设备时均以服务端列表为准，忽略旧设备的延迟响应。
  useEffect(() => {
    setDocuments([]);
    setCases([]);
    setActionError('');
    setDrawerOpen(false);
    reloadLists();
    return () => { listSequence.current += 1; };
  }, [reloadLists]);

  const drawerWidth = useMemo(() => {
    const available = viewportWidth - 216 - (agentOpen ? 400 : 0) - 32;
    return Math.min(680, Math.max(300, available));
  }, [viewportWidth, agentOpen]);

  const showCitations = (items, title) => {
    setCitations(items);
    setDrawerTitle(title);
    setDrawerOpen(true);
  };

  const search = async () => {
    if (!equipmentId) {
      message.warning('请先输入设备 ID');
      return;
    }
    if (!query.trim()) {
      message.warning('请输入检索关键词');
      return;
    }
    setSearching(true);
    setActionError('');
    try {
      const response = await searchKnowledgeCases(equipmentId, query.trim(), 10);
      showCitations(response.data || [], `“${query.trim()}”的已发布知识引用`);
    } catch (error) {
      const text = errorText(error);
      setActionError(text);
      message.error(text);
    } finally {
      setSearching(false);
    }
  };

  const openCaseEditor = () => {
    if (!equipmentId) {
      message.warning('请先输入设备 ID');
      return;
    }
    setCaseOpen(true);
  };

  const addCase = async (payload) => {
    setActionError('');
    try {
      await createKnowledgeCase(payload);
      await reloadLists();
      setActiveTab('cases');
      setCaseOpen(false);
      message.success('案例已登记为待审核，请由审核人确认后发布');
    } catch (error) {
      const text = errorText(error);
      setActionError(text);
      message.error(text);
      throw error;
    }
  };

  const openDocumentEditor = () => {
    if (!equipmentId) {
      message.warning('请先输入设备 ID');
      return;
    }
    setFileList([]);
    setDocumentError('');
    documentForm.resetFields();
    setDocumentOpen(true);
  };

  const registerDocument = async () => {
    let attachmentUploaded = false;
    try {
      const values = await documentForm.validateFields();
      if (!fileList.length) {
        message.warning('请选择需要登记的知识文档');
        return;
      }
      setDocumentSubmitting(true);
      setDocumentError('');
      const file = fileList[0].originFileObj || fileList[0];
      const attachment = await uploadAttachment(file);
      attachmentUploaded = true;
      await registerKnowledgeDocument({
        attachmentId: attachment.data.id,
        equipmentId,
        docType: values.docType || null,
        title: values.title,
      });
      await reloadLists();
      setActiveTab('documents');
      setDocumentOpen(false);
      setFileList([]);
      documentForm.resetFields();
      message.success('附件已上传，知识文档已登记为待审核');
    } catch (error) {
      if (error?.errorFields) return;
      const text = attachmentUploaded
        ? `附件已上传，但知识登记失败：${errorText(error)}`
        : `文档上传失败：${errorText(error)}`;
      setDocumentError(text);
      message.error(text);
    } finally {
      setDocumentSubmitting(false);
    }
  };

  const updateDocument = async (document, action) => {
    const key = `document-${action}-${document.id}`;
    setBusyKey(key);
    setActionError('');
    try {
      const request = action === 'review' ? reviewKnowledgeDocument : publishKnowledgeDocument;
      await request(document.id);
      await reloadLists();
      message.success(action === 'review' ? '文档已审核，仍需单独发布' : '文档已发布');
    } catch (error) {
      const text = errorText(error);
      setActionError(text);
      message.error(text);
    } finally {
      setBusyKey('');
    }
  };

  const publishCase = async (value) => {
    const key = `case-review-${value.id}`;
    setBusyKey(key);
    setActionError('');
    try {
      await reviewKnowledgeCase(value.id);
      await reloadLists();
      message.success('案例已审核并发布');
    } catch (error) {
      const text = errorText(error);
      setActionError(text);
      message.error(text);
    } finally {
      setBusyKey('');
    }
  };

  const loadDocumentCitations = async (document) => {
    setBusyKey(`document-citations-${document.id}`);
    setActionError('');
    try {
      const response = await fetchKnowledgeDocumentCitations(document.id);
      showCitations(response.data || [], `文档 #${document.id} 的引用`);
    } catch (error) {
      const text = errorText(error);
      setActionError(text);
      message.error(text);
    } finally {
      setBusyKey('');
    }
  };

  const documentColumns = [
    { title: 'ID', dataIndex: 'id', width: 70 },
    { title: '文档标题', dataIndex: 'title', width: 210, ellipsis: true, render: textOrDash },
    { title: '文档类型', dataIndex: 'docType', width: 120, render: textOrDash },
    { title: '来源', dataIndex: 'source', width: 120, render: textOrDash },
    { title: '版本', dataIndex: 'version', width: 80, render: (value) => value == null ? '—' : `v${value}` },
    { title: '审核状态', dataIndex: 'reviewStatus', width: 100, render: statusTag },
    {
      title: '解析状态 / 错误', dataIndex: 'parseStatus', width: 230,
      render: (value, document) => {
        const status = PARSE_STATUS[value];
        return (
          <div>
            {status ? <Tag color={status.color}>{status.text}</Tag> : '—'}
            {value === 'PARSE_FAILED' && (
              <div style={{ color: '#cf1322', fontSize: 12, lineHeight: 1.6, textAlign: 'left', whiteSpace: 'normal' }}>
                <div>{document.parseError || '未知解析错误'}</div>
                <strong>解析失败，不能发布</strong>
              </div>
            )}
          </div>
        );
      },
    },
    {
      title: '操作', key: 'actions', width: 190, fixed: 'right',
      render: (_, document) => (
        <Space wrap size={0}>
          {document.reviewStatus === 'PENDING' && (
            <Popconfirm
              title="确认审核此文档？"
              description="审核后仍需单独发布，不会自动成为可检索知识。"
              okText="确认审核"
              onConfirm={() => updateDocument(document, 'review')}
            >
              <Button type="link" size="small" loading={busyKey === `document-review-${document.id}`}>审核</Button>
            </Popconfirm>
          )}
          {document.reviewStatus === 'REVIEWED' && document.parseStatus === 'PARSED' && (
            <Popconfirm
              title="确认发布此文档？"
              description="发布后将作为可检索知识来源，请确认内容、权限与解析结果。"
              okText="确认发布"
              onConfirm={() => updateDocument(document, 'publish')}
            >
              <Button type="link" size="small" loading={busyKey === `document-publish-${document.id}`}>发布</Button>
            </Popconfirm>
          )}
          {document.reviewStatus === 'PUBLISHED' && (
            <Button
              type="link"
              size="small"
              loading={busyKey === `document-citations-${document.id}`}
              onClick={() => loadDocumentCitations(document)}
            >
              引用
            </Button>
          )}
        </Space>
      ),
    },
  ];

  const caseColumns = [
    { title: 'ID', dataIndex: 'id', width: 70 },
    { title: '案例标题', dataIndex: 'title', width: 210, ellipsis: true, render: textOrDash },
    { title: '设备类型', dataIndex: 'equipmentType', width: 120, render: textOrDash },
    { title: '异常现象', dataIndex: 'symptom', width: 240, ellipsis: true, render: textOrDash },
    {
      title: '文档来源', key: 'source', width: 210,
      render: (_, record) => record.sourceDocumentId ? (
        <span>
          文档 #{record.sourceDocumentId} · 第 {record.sourcePageNo} 页
          {record.sourceVersion != null ? ` · v${record.sourceVersion}` : ''}
        </span>
      ) : <Tag color="orange">无文档来源</Tag>,
    },
    { title: '审核状态', dataIndex: 'reviewStatus', width: 100, render: statusTag },
    {
      title: '操作', key: 'actions', width: 120, fixed: 'right',
      render: (_, record) => record.reviewStatus === 'PENDING' ? (
        <Popconfirm
          title="确认审核并发布此案例？"
          description="审核通过后将立即发布，并进入已发布知识检索。"
          okText="确认审核并发布"
          onConfirm={() => publishCase(record)}
        >
          <Button type="link" size="small" loading={busyKey === `case-review-${record.id}`}>审核并发布</Button>
        </Popconfirm>
      ) : <span style={{ color: '#98a2b3' }}>—</span>,
    },
  ];

  return (
    <div className="knowledge-center" style={{ maxWidth: '100%', minWidth: 0 }}>
      <Alert
        type="info"
        showIcon
        message="知识内容须经人工审核后发布"
        description="列表来自服务端，进入页面、切换设备和写操作成功后自动刷新。检索仅返回已发布知识；来源原文与案例摘要分开展示。"
        style={{ marginBottom: 16 }}
      />
      <Card style={{ marginBottom: 16 }}>
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, maxWidth: '100%' }}>
            <EquipmentInput equipmentId={equipmentId} onEquipmentChange={onEquipmentChange} />
          <Input
            className="knowledge-query-input"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            onPressEnter={search}
            placeholder="输入异常现象、原因或措施关键词"
            style={{ width: 'min(320px, 100%)', flex: '1 1 220px', minWidth: 180 }}
          />
          <Button
            className="knowledge-search-button"
            type="primary"
            icon={<SearchOutlined />}
            loading={searching}
            onClick={search}
          >
            检索已发布知识
          </Button>
          <Button icon={<CloudUploadOutlined />} onClick={openDocumentEditor}>上传登记文档</Button>
          <Button icon={<PlusOutlined />} onClick={openCaseEditor}>新增案例</Button>
        </div>
      </Card>

      {listError && <Alert className="knowledge-list-error" type="error" showIcon message="知识列表加载失败" description={listError} style={{ marginBottom: 16 }} />}
      {actionError && <Alert className="knowledge-action-error" type="error" showIcon message="知识操作失败" description={actionError} style={{ marginBottom: 16 }} />}

      <Card>
        <Tabs
          activeKey={activeTab}
          onChange={setActiveTab}
          items={[
            {
              key: 'documents',
              label: `知识文档（${documents.length}）`,
              children: (
                <Table
                  className="knowledge-document-table"
                  rowKey="id"
                  size="small"
                  loading={listLoading}
                  dataSource={documents}
                  columns={documentColumns}
                  pagination={false}
                  scroll={{ x: 1210 }}
                  locale={{ emptyText: <Empty description="当前设备暂无知识文档" /> }}
                />
              ),
            },
            {
              key: 'cases',
              label: `历史案例（${cases.length}）`,
              children: (
                <Table
                  className="knowledge-case-table"
                  rowKey="id"
                  size="small"
                  loading={listLoading}
                  dataSource={cases}
                  columns={caseColumns}
                  pagination={false}
                  scroll={{ x: 1080 }}
                  locale={{ emptyText: <Empty description="当前设备暂无历史案例" /> }}
                />
              ),
            },
          ]}
        />
      </Card>

      <Modal
        className="knowledge-document-modal"
        title="上传并登记知识文档"
        open={documentOpen}
        onCancel={() => setDocumentOpen(false)}
        onOk={registerDocument}
        okText="上传并登记"
        cancelText="取消"
        confirmLoading={documentSubmitting}
        destroyOnClose
      >
        <Alert
          type="info"
          showIcon
          message="复用附件库，原附件不会被修改"
          description="仅支持后端可解析的 TXT、DOCX、PDF；不调用大模型识别。登记后文档默认为待审核。"
          style={{ marginBottom: 16 }}
        />
        {documentError && <Alert className="knowledge-document-error" type="error" showIcon message={documentError} style={{ marginBottom: 16 }} />}
        <Form form={documentForm} name="document" layout="vertical" preserve={false}>
          <Form.Item label="文档标题" name="title" rules={[{ required: true, whitespace: true, message: '请输入文档标题' }]}>
            <Input maxLength={255} />
          </Form.Item>
          <Form.Item label="文档类型" name="docType">
            <Select
              allowClear
              placeholder="选择文档类型（可选）"
              options={['设备说明书', '检修报告', '检验报告', '其他'].map((value) => ({ value, label: value }))}
            />
          </Form.Item>
          <Form.Item label="知识文件" required>
            <Upload
              className="knowledge-document-upload"
              accept=".txt,.docx,.pdf"
              maxCount={1}
              fileList={fileList}
              beforeUpload={() => false}
              onChange={({ fileList: nextFiles }) => setFileList(nextFiles.slice(-1))}
            >
              <Button icon={<CloudUploadOutlined />}>选择文件</Button>
            </Upload>
          </Form.Item>
        </Form>
      </Modal>

      <KnowledgeCaseEditor
        open={caseOpen}
        equipmentId={equipmentId}
        documents={documents}
        onCancel={() => setCaseOpen(false)}
        onSubmit={addCase}
      />

      <Drawer
        title={drawerTitle}
        open={drawerOpen}
        onClose={() => setDrawerOpen(false)}
        width={drawerWidth}
        mask={false}
        styles={{ wrapper: { right: agentOpen ? 400 : 0 } }}
      >
        <CitationList items={citations} />
      </Drawer>
    </div>
  );
}
