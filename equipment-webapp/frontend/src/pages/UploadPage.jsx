import React, { useEffect, useState } from 'react';
import {
  Card, Upload, Button, Select, Space, Alert, Descriptions, message, Table, Tag,
  Row, Col, Statistic, Popconfirm, Empty, Tooltip, Progress,
} from 'antd';
import { InboxOutlined, LoadingOutlined } from '@ant-design/icons';
import {
  uploadLedger, fetchTemplates, fetchBatches,
  uploadPackage, executePackage, fetchPackages, fetchPackage, assignPackageFileTemplate,
  uploadAttachment, fetchAttachments, attachmentDownloadUrl,
  recognizeAttachment, confirmRecognition, validateBatch,
} from '../api';

const STATUS_CN = {
  parsed: { text: '已解析', color: 'blue' },
  validated: { text: '已校验', color: 'orange' },
  confirmed: { text: '已确认', color: 'cyan' },
  imported: { text: '已入库', color: 'green' },
};

const KIND_CN = {
  excel: { text: 'Excel', color: 'green' },
  pdf: { text: 'PDF', color: 'volcano' },
  image: { text: '图片', color: 'purple' },
  word: { text: 'Word', color: 'blue' },
  other: { text: '其他', color: 'default' },
};

const FILE_STATUS = {
  ready: { text: '可入池', color: 'green' },
  unknown: { text: '待确认', color: 'orange' },
  archived: { text: '已归档', color: 'blue' },
  imported: { text: '已入池', color: 'cyan' },
  skipped: { text: '已跳过', color: 'default' },
  failed: { text: '失败', color: 'red' },
};

const PKG_STATUS = {
  inspected: { text: '已清点', color: 'blue' },
  processing: { text: '处理中', color: 'orange' },
  done: { text: '已完成', color: 'green' },
  failed: { text: '失败', color: 'red' },
};

const fmtSize = (n) => {
  if (n === null || n === undefined) return '-';
  if (n < 1024) return n + ' B';
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB';
  return (n / 1024 / 1024).toFixed(1) + ' MB';
};

const ACCEPT = '.xlsx,.xls,.zip,.pdf,.png,.jpg,.jpeg,.bmp,.gif,.webp,.doc,.docx,.txt,.csv';

/**
 * 资料上传：一个入口，按文件类型自动分流；支持一次拖多个文件
 * 现在以弹窗形式挂在「数据池」右上角按钮上（见 components/UploadModal.jsx），不再是独立菜单页。
 * props:
 *   - open          弹窗是否打开；每次重新打开都刷新历史批次/附件/导入包
 *   - onBusyChange  上传/识别/解压进行中时通知外壳，外壳据此禁止关闭弹窗
 */
export default function UploadPage({ open = true, onBusyChange, onUploaded, onGo }) {
  const [templates, setTemplates] = useState([]);
  const [templateCodes, setTemplateCodes] = useState([]);   // 多选指定模板
  const [uploading, setUploading] = useState(false);
  const [result, setResult] = useState(null);               // 最近一次 Excel 解析结果
  const [draftResult, setDraftResult] = useState(null);     // 匹配不上时的草案结果
  const [results, setResults] = useState([]);               // 本轮多文件处理结果
  const [batches, setBatches] = useState([]);

  // 压缩包
  const [pkgResult, setPkgResult] = useState(null);
  const [executing, setExecuting] = useState(false);
  const [packages, setPackages] = useState([]);

  // 附件库
  const [attachments, setAttachments] = useState([]);

  // 顺序处理队列：多个文件依次上传，避免并发挤压后端
  const queueRef = React.useRef(Promise.resolve());
  const pendingRef = React.useRef(0);

  // 实时进度：{ total, done, file, phase, uploadPct, startAt }
  // phase: queued 排队 / uploading 上传中 / parsing 解析匹配 / inspecting 解压清点 / archiving 归档
  const [progress, setProgress] = useState(null);
  const [, tickTick] = useState(0);   // 每秒触发一次重渲染，刷新"已用时"

  useEffect(() => {
    if (!uploading || !progress) return undefined;
    const t = setInterval(() => tickTick((x) => x + 1), 1000);
    return () => clearInterval(t);
  }, [uploading, progress]);

  const loadBatches = () => fetchBatches().then((r) => setBatches(r.data)).catch(() => {});
  const loadPackages = () => fetchPackages().then((r) => setPackages(r.data)).catch(() => {});
  const loadAttachments = () => fetchAttachments().then((r) => setAttachments(r.data)).catch(() => {});

  useEffect(() => {
    fetchTemplates().then((r) => setTemplates(r.data)).catch(() => {});
    loadBatches();
    loadPackages();
    loadAttachments();
  }, []);

  // 弹窗每次重新打开：刷新历史列表（组件常驻不卸载，挂载时的那次加载不会重跑）
  useEffect(() => {
    if (open) {
      loadBatches();
      loadPackages();
      loadAttachments();
    }
  }, [open]);

  // 上传 / 大模型识别 / 压缩包执行进行中 → 通知外壳锁住弹窗
  useEffect(() => {
    if (onBusyChange) onBusyChange(uploading || executing);
  }, [uploading, executing]);

  const setPhase = (phase, extra = {}) =>
    setProgress((p) => (p ? { ...p, phase, ...extra } : p));

  const onUploadPct = (e) => {
    if (!e || !e.total) return;
    const pct = Math.round((e.loaded / e.total) * 100);
    setProgress((p) => (p ? { ...p, uploadPct: pct } : p));
  };

  // ==================== 统一入口：按扩展名分流，多文件顺序处理 ====================
  const doUpload = (file) => {
    setUploading(true);
    setProgress((p) => {
      // 上一轮已全部完成（或首次上传）→ 新一轮计数
      const fresh = !p || p.done >= p.total;
      return fresh
        ? { total: 1, done: 0, file: file.name, phase: 'queued', uploadPct: 0, startAt: Date.now() }
        : { ...p, total: p.total + 1, file: file.name, phase: 'queued', uploadPct: 0 };
    });
    queueRef.current = queueRef.current
      .then(() => processOne(file))
      .catch(() => {})
      .finally(() => {
        // 队列空了才关 loading（简单判断：微任务后再看）
        setTimeout(() => {
          if (!pendingRef.current) setUploading(false);
        }, 50);
      });
    return false;
  };

  const processOne = async (file) => {
    pendingRef.current += 1;
    try {
      const name = file.name.toLowerCase();
      if (name.endsWith('.zip')) return await doUploadPackage(file);
      if (/\.(xlsx|xlsm|xls)$/.test(name)) return await doUploadExcel(file);
      return await doUploadAttachment(file);
    } finally {
      pendingRef.current -= 1;
      setProgress((p) => (p ? { ...p, done: p.done + 1, uploadPct: 100 } : p));
    }
  };

  const doUploadExcel = async (file) => {
    try {
      setPhase('uploading');
      const res = await uploadLedger(file, templateCodes.length === 1 ? templateCodes[0] : null, templateCodes || [], (e) => {
        onUploadPct(e);
        // 上传完、响应未回 → 后端正在解析匹配
        if (e && e.total && e.loaded >= e.total) setPhase('parsing');
      });
      // 匹配不上：后端已让大模型生成模板草案
      if (res.data.status === 'NEED_TEMPLATE') {
        setDraftResult(res.data);
        setResults((prev) => [...prev, {
          file: file.name,
          ok: false,
          needTemplate: true,
          draftId: res.data.draftId,
          rows: res.data.totalRows,
          error: `未匹配到模板，已生成草案 #${res.data.draftId}（${res.data.draft?.name || ''}）`,
        }]);
        message.warning(
          `${file.name}：没有匹配到模板，大模型已推断出草案 #${res.data.draftId}，请到下方检查修改后采纳`
        );
        return;
      }
      setResult(res.data);
      const fixed = res.data.standardizedCount ?? 0;
      const fixedRows = res.data.standardizedRows ?? 0;
      const checkNote = res.data.autoValidated
        ? `自动校验 ${res.data.problemCount ?? 0} 个问题`
        : '未自动校验（空批次或超过 2000 行，请在数据池手动校验）';
      setResults((prev) => [...prev, {
        file: file.name,
        ok: true,
        templateCode: res.data.templateCode,
        rows: res.data.totalRows,
        batchNo: res.data.batchNo,
        note: `自动修正 ${fixed} 处 / ${fixedRows} 行 · ${checkNote}`,
      }]);
      message.success(`${file.name}：解析完成 ${res.data.totalRows} 行，自动修正 ${fixed} 处；${checkNote}`);
      loadBatches();
      if (onUploaded) onUploaded(res.data.batchId);
    } catch (e) {
      setResults((prev) => [...prev, { file: file.name, ok: false, error: e.response?.data?.message || e.message }]);
      message.error(`${file.name}：` + (e.response?.data?.message || e.message));
    }
  };

  const doUploadPackage = async (file) => {
    try {
      setPhase('uploading');
      const res = await uploadPackage(file, (e) => {
        onUploadPct(e);
        if (e && e.total && e.loaded >= e.total) setPhase('inspecting');
      });
      setPkgResult(res.data);
      message.success(`压缩包清点完成：${res.data.fileCount} 个文件`);
      loadPackages();
    } catch (e) {
      message.error('压缩包解析失败：' + (e.response?.data?.message || e.message));
    }
  };

  const doUploadAttachment = async (file) => {
    try {
      setPhase('uploading');
      const res = await uploadAttachment(file, (e) => {
        onUploadPct(e);
        if (e && e.total && e.loaded >= e.total) setPhase('archiving');
      });
      loadAttachments();

      const kind = res.data?.kind;
      const attId = res.data?.id;

      // 图片 / PDF / Word：归档后继续走「识别字段 → 匹配模板 → 生成批次 → 校验」
      // 旧 Word 附件可能仍是 kind=other，因此同时按扩展名兼容。
      if (attId && (kind === 'image' || kind === 'pdf' || kind === 'word' || /\.(doc|docx)$/i.test(file.name))) {
        setPhase('recognizing');
        const rec = await recognizeAttachment(attId);
        const d = rec.data || {};
        const pct = Math.round(Number(d.confidence || 0) * 100);
        const fieldCount = Object.keys(d.fields || {}).length;

        if (d.matched) {
          setPhase('importing');
          // 多行（表格截图）时后端存的是 rows 数组，不传覆盖字段；单行（铭牌）时把识别值传回
          const isMulti = Array.isArray(d.rows) && d.rows.length > 0;
          const cf = await confirmRecognition(d.id, isMulti ? null : (d.fields || {}));
          const batchId = cf.data.batchId;
          const batchNo = cf.data.batchNo;
          const rowCount = cf.data.totalRows || (isMulti ? d.rows.length : 1);

          // 自动跑一遍校验，用户进「补齐与确认」就能直接看到问题清单
          let issueTxt = '';
          try {
            const v = await validateBatch(batchId);
            issueTxt = `，校验出 ${v.data?.problemCount ?? 0} 个问题`;
          } catch (err) { /* 校验失败不影响入池 */ }

          setResults((prev) => [...prev, {
            file: file.name,
            ok: true,
            templateCode: d.templateCode,
            rows: rowCount,
            batchNo,
            note: `识别 ${rowCount} 条记录 · 置信度 ${pct}%${issueTxt}`,
          }]);
          message.success(`${file.name}：识别 ${rowCount} 条记录 → ${d.templateCode}，已入数据池${issueTxt}`);
          loadBatches();
          if (onUploaded) onUploaded(batchId);
        } else {
          const rowsCount = Array.isArray(d.rows) ? d.rows.length : 0;
          setResults((prev) => [...prev, {
            file: file.name,
            ok: false,
            needTemplate: true,
            note: `识别 ${fieldCount} 个字段${rowsCount ? ` · ${rowsCount} 行` : ''} · 置信度 ${pct}%`,
            error: '未匹配到模板，大模型已给出模板建议，请到「识别与抽取 → 智能识别」查看',
          }]);
          message.warning(`${file.name}：未匹配到模板（置信度 ${pct}%），请到「识别与抽取」查看大模型给的模板建议`);
        }
        return;
      }

      // txt / csv 等其他附件：仅归档
      if (res.data.duplicated) {
        message.warning(`${file.name}：${res.data.message}`);
      } else {
        message.success(`${file.name}：已归档（${res.data.note || '附件'}）`);
      }
      setResults((prev) => [...prev, {
        file: file.name,
        ok: true,
        note: res.data.duplicated ? '已存在（内容相同，未重复入库）' : '已归档到附件库',
      }]);
    } catch (e) {
      setResults((prev) => [...prev, {
        file: file.name, ok: false,
        error: e.response?.data?.message || e.message,
      }]);
      message.error(`${file.name}：` + (e.response?.data?.message || e.message));
    }
  };

  // ==================== 压缩包执行 ====================
  const doExecute = async () => {
    if (!pkgResult) return;
    setExecuting(true);
    try {
      const res = await executePackage(pkgResult.packageId);
      const d = res.data;
      message.success(`处理完成：入池 ${d.imported} 个，跳过 ${d.skipped} 个`);
      const detail = await fetchPackage(pkgResult.packageId);
      setPkgResult({ ...pkgResult, files: detail.data.files, executed: d });
      loadBatches();
      loadPackages();
    } catch (e) {
      message.error('执行失败：' + (e.response?.data?.message || e.message));
    } finally {
      setExecuting(false);
    }
  };

  const assignTemplate = async (fileId, code) => {
    try {
      await assignPackageFileTemplate(fileId, code);
      message.success('已指定模板');
      const detail = await fetchPackage(pkgResult.packageId);
      setPkgResult({ ...pkgResult, files: detail.data.files });
    } catch (e) {
      message.error('指定失败：' + (e.response?.data?.message || e.message));
    }
  };

  const pkgFileColumns = [
    {
      title: '类型', dataIndex: 'kind', width: 90,
      render: (k) => {
        const m = KIND_CN[k] || { text: k, color: 'default' };
        return <Tag color={m.color}>{m.text}</Tag>;
      },
    },
    { title: '文件名', dataIndex: 'relPath', ellipsis: true },
    { title: '大小', dataIndex: 'size', width: 90, render: fmtSize },
    {
      title: '匹配模板', dataIndex: 'templateCode', width: 130,
      render: (v, r) => (v
        ? <span>{v}<br /><span style={{ color: '#999', fontSize: 11 }}>{Math.round((r.matchScore || 0) * 100)}%</span></span>
        : '-'),
    },
    {
      title: '状态', dataIndex: 'status', width: 100,
      render: (s) => {
        const m = FILE_STATUS[s] || { text: s, color: 'default' };
        return <Tag color={m.color}>{m.text}</Tag>;
      },
    },
    {
      title: '说明', dataIndex: 'note', ellipsis: true,
      render: (v) => <Tooltip title={v}>{v}</Tooltip>,
    },
    {
      title: '操作', key: 'op', width: 190,
      render: (_, r) => {
        if (r.kind !== 'excel') return <span style={{ color: '#bbb' }}>归档</span>;
        if (r.status === 'imported') return <span style={{ color: '#52c41a' }}>批次 #{r.batchId}</span>;
        return (
          <Select
            size="small"
            placeholder="指定模板"
            style={{ width: 160 }}
            showSearch
            optionFilterProp="label"
            onChange={(v) => assignTemplate(r.id, v)}
            options={templates.map((t) => ({ value: t.templateCode, label: t.templateCode }))}
          />
        );
      },
    },
  ];

  return (
    <div>
      <Card title="拖入或选择文件（按类型自动分流）" style={{ marginBottom: 16 }}>
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          <Alert
            type="info"
            showIcon
            message="上传什么都能处理，按类型自动走不同链路"
            description={
              <div>
                <b>Excel</b>（.xlsx/.xls）→ 解析表头、匹配模板、自动标准化并留痕、写入数据池；不超过 2000 行会自动校验，之后可线上修改或导出 Excel 线下修改；
                <b>图片 / PDF</b>（铭牌、台账照片、扫描件）→ 大模型读图识别字段 → 自动匹配模板 → 生成批次并校验，之后去「补齐与确认」修正入库；
                <b>Word</b>（.doc/.docx）→ 正文/表格抽取 → 模板识别 → 台账草稿，沿用现有确认入池与校验链；
                <b>压缩包</b>（.zip）→ 先清点（已知模板 Excel 待确认入池 / 未知模板待指定 / 附件归档），确认后一键处理；
                <b>其他文件</b>（txt/csv）→ 归档到附件库，可下载查看
              </div>
            }
          />
          <div>
            <span style={{ marginRight: 8 }}>指定模板（可多选，仅对 Excel 生效）：</span>
            <Select
              mode="multiple"
              allowClear
              showSearch
              style={{ width: 480 }}
              placeholder={`不选 = 全部 ${templates.length} 套模板自动匹配`}
              value={templateCodes}
              onChange={setTemplateCodes}
              optionFilterProp="label"
              maxTagCount={3}
              options={templates.map((t) => ({
                value: t.templateCode,
                label: `${t.templateCode} · ${t.templateName}`,
              }))}
            />
            <div style={{ color: '#999', fontSize: 12, marginTop: 4 }}>
              选 1 个 = 该 Excel 强制按此模板解析；选多个 = 限定自动匹配的候选范围（一次上传多种台账时用）；不选 = 全部模板自动匹配
            </div>
          </div>

          <Upload.Dragger
            accept={ACCEPT}
            multiple
            showUploadList={false}
            beforeUpload={doUpload}
            disabled={uploading}
          >
            <p className="ant-upload-drag-icon"><InboxOutlined /></p>
            <p className="ant-upload-text">点击或拖拽文件到这里（可多选）</p>
            <p className="ant-upload-hint">
              支持 Excel（.xlsx/.xls）· 压缩包（.zip）· PDF · 图片 · Word · txt/csv；单文件 ≤ 200MB
            </p>
          </Upload.Dragger>

          {uploading && progress && (() => {
            const PHASE_TXT = {
              queued: '排队等待…',
              uploading: `上传中 ${progress.uploadPct}%`,
              parsing: '解析表头、匹配模板中…（匹配不上会推断草案，稍慢）',
              inspecting: '解压清点中…（可能较慢）',
              archiving: '归档中…',
              recognizing: '资料识别中…（图片/PDF 读图，Word 抽取正文及表格）',
              importing: '匹配模板、写入数据池并校验中…',
            };
            const cur = Math.min(progress.done + 1, progress.total);
            const pct = Math.min(99, Math.round(
              ((progress.done + (progress.uploadPct >= 100 ? 0.95 : progress.uploadPct / 100)) / progress.total) * 100
            ));
            const elapsed = Math.max(0, Math.round((Date.now() - (progress.startAt || Date.now())) / 1000));
            const mm = String(Math.floor(elapsed / 60)).padStart(2, '0');
            const ss = String(elapsed % 60).padStart(2, '0');
            return (
              <Alert
                type="info"
                showIcon
                icon={<LoadingOutlined spin />}
                message={`正在处理 ${cur}/${progress.total}：${progress.file}`}
                description={
                  <div>
                    <div style={{ marginBottom: 4, fontSize: 12, color: '#555' }}>
                      {PHASE_TXT[progress.phase] || progress.phase} · 已用时 {mm}:{ss}
                      {progress.total > 1 ? ' · 多文件按顺序逐个处理' : ''}
                    </div>
                    <Progress percent={pct} status="active" size="small" />
                  </div>
                }
              />
            );
          })()}

          {results.length > 0 && (
            <Table
              rowKey={(r) => r.file + r.batchNo}
              size="small"
              pagination={false}
              dataSource={results}
              columns={[
                { title: '文件', dataIndex: 'file', ellipsis: true },
                {
                  title: '结果', dataIndex: 'ok', width: 100,
                  render: (ok, r) => (ok
                    ? <Tag color="green">成功</Tag>
                    : (r.needTemplate ? <Tag color="orange">待建模板</Tag> : <Tag color="red">失败</Tag>)),
                },
                { title: '匹配模板', dataIndex: 'templateCode', width: 120, render: (v) => v || '-' },
                { title: '行数', dataIndex: 'rows', width: 70, render: (v) => v ?? '-' },
                { title: '批次', dataIndex: 'batchNo', width: 170, render: (v) => v || '-' },
                {
                  title: '说明', dataIndex: 'note', ellipsis: true,
                  render: (v) => (v ? <span style={{ color: '#555' }}>{v}</span> : '-'),
                },
                {
                  title: '错误信息', dataIndex: 'error', ellipsis: true,
                  render: (v) => (v ? <span style={{ color: '#cf1322' }}>{v}</span> : '-'),
                },
              ]}
            />
          )}

          {draftResult && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 12 }}
              message={`「${draftResult.fileName}」没有匹配到任何现有模板`}
              description={
                <div>
                  <p style={{ margin: '4px 0' }}>
                    大模型已根据表头和样本数据推断出一套模板与规则草案
                    <Tag color="blue" style={{ marginLeft: 6 }}>草案 #{draftResult.draftId}</Tag>
                    <b>{draftResult.draft?.name}</b>
                  </p>
                  <p style={{ margin: '4px 0', color: '#8c8c8c' }}>
                    共 {draftResult.totalRows} 行 · {draftResult.headers?.length || 0} 列。
                    请到 <a onClick={() => onGo && onGo('verify')}><b>补齐与确认</b></a> 页面
                    检查字段和规则，修改后点「保存并采纳」即可建模板并入库。
                  </p>
                  <Space>
                    <Button size="small" type="primary" onClick={() => onGo && onGo('verify')}>
                      去查看并修改草案
                    </Button>
                    <Button size="small" onClick={() => setDraftResult(null)}>知道了</Button>
                  </Space>
                </div>
              }
            />
          )}

          {result && (
            <Alert
              type={result.autoValidated && (result.problemCount || 0) > 0 ? 'warning' : 'success'}
              showIcon
              message={`Excel 解析成功：${result.batchNo}`}
              description={
                <div>
                  <Descriptions size="small" column={2} style={{ marginTop: 8 }}>
                    <Descriptions.Item label="文件">{result.fileName}</Descriptions.Item>
                    <Descriptions.Item label="匹配模板">{result.templateCode} · {result.templateName}</Descriptions.Item>
                    <Descriptions.Item label="数据行数">{result.totalRows}</Descriptions.Item>
                    <Descriptions.Item label="字段命中">{result.matchedFields} / {result.fieldCount}</Descriptions.Item>
                    <Descriptions.Item label="自动标准化">
                      修正 {result.standardizedCount ?? 0} 处 / {result.standardizedRows ?? 0} 行
                    </Descriptions.Item>
                    <Descriptions.Item label="自动校验">
                      {result.autoValidated
                        ? `${result.problemCount ?? 0} 个问题（错误 ${result.error ?? 0}，警告 ${result.warning ?? 0}）`
                        : '未自动校验（空批次或超过 2000 行）'}
                    </Descriptions.Item>
                    <Descriptions.Item label="字典值">{result.dictCount} 个</Descriptions.Item>
                    <Descriptions.Item label="表头行">第 {result.headerRowIndex} 行</Descriptions.Item>
                  </Descriptions>
                  <div style={{ margin: '8px 0', color: '#595959' }}>
                    所有自动修正均已留痕。可在线点击单元格修改，或导出带红色问题标记、问题清单和修正记录的 Excel；线下改完后重新上传即可再次清洗校验。
                  </div>
                  <Button size="small" type="primary" onClick={() => onGo && onGo('pool')}>
                    去数据池修改 / 导出
                  </Button>
                </div>
              }
            />
          )}
        </Space>
      </Card>

      {pkgResult && (
        <>
          <Card title={`压缩包清点结果：${pkgResult.packageNo}`} style={{ marginBottom: 16 }}>
            <Row gutter={16} style={{ marginBottom: 12 }}>
              {[
                { title: '文件总数', value: pkgResult.fileCount },
                { title: '已知模板 Excel', value: pkgResult.excelKnown },
                { title: '未知模板 Excel', value: pkgResult.excelUnknown },
                { title: 'PDF', value: pkgResult.pdfCount },
                { title: '图片', value: pkgResult.imageCount },
                { title: '其他', value: pkgResult.otherCount },
              ].map((s) => (
                <Col span={4} key={s.title}>
                  <Card className="stat-card"><Statistic title={s.title} value={s.value} /></Card>
                </Col>
              ))}
            </Row>
            {pkgResult.notes && pkgResult.notes.length > 0 && (
              <Alert type="warning" showIcon message={pkgResult.notes.join('；')} style={{ marginBottom: 12 }} />
            )}
            <Space>
              <Popconfirm
                title="开始处理？"
                description={`将把 ${pkgResult.excelKnown} 个已知模板 Excel 入数据池，附件归档。`}
                onConfirm={doExecute}
                okText="开始处理"
              >
                <Button type="primary" loading={executing} disabled={!!pkgResult.executed}>
                  {pkgResult.executed ? '已处理' : '开始处理'}
                </Button>
              </Popconfirm>
              {pkgResult.executed && (
                <span style={{ color: '#52c41a' }}>
                  已入池 {pkgResult.executed.imported} 个，跳过 {pkgResult.executed.skipped} 个
                </span>
              )}
            </Space>
          </Card>

          <Card title="包内文件明细" style={{ marginBottom: 16 }}>
            <Table
              rowKey="id"
              size="small"
              dataSource={pkgResult.files}
              pagination={{ pageSize: 20 }}
              scroll={{ x: 1200 }}
              columns={pkgFileColumns}
            />
          </Card>
        </>
      )}

      <Row gutter={16}>
        <Col span={12}>
          <Card title={`历史批次（${batches.length}）`}>
            {batches.length ? (
              <Table
                rowKey="id"
                size="small"
                dataSource={batches}
                pagination={{ pageSize: 8 }}
                columns={[
                  { title: '批次号', dataIndex: 'batchNo', width: 170 },
                  { title: '文件', dataIndex: 'fileName', ellipsis: true },
                  { title: '行数', dataIndex: 'totalRows', width: 70 },
                  {
                    title: '状态', dataIndex: 'status', width: 90,
                    render: (s) => {
                      const m = STATUS_CN[s] || { text: s, color: 'default' };
                      return <Tag color={m.color}>{m.text}</Tag>;
                    },
                  },
                ]}
              />
            ) : <Empty description="还没有上传过 Excel" />}
          </Card>
        </Col>
        <Col span={12}>
          <Card title={`附件库（${attachments.length}）`}>
            {attachments.length ? (
              <Table
                rowKey="id"
                size="small"
                dataSource={attachments}
                pagination={{ pageSize: 8 }}
                columns={[
                  {
                    title: '类型', dataIndex: 'kind', width: 80,
                    render: (k) => {
                      const m = KIND_CN[k] || { text: k, color: 'default' };
                      return <Tag color={m.color}>{m.text}</Tag>;
                    },
                  },
                  { title: '文件名', dataIndex: 'fileName', ellipsis: true },
                  {
                    title: '操作', key: 'op', width: 70,
                    render: (_, r) => (
                      <a href={attachmentDownloadUrl(r.id)} target="_blank" rel="noreferrer">下载</a>
                    ),
                  },
                ]}
              />
            ) : <Empty description="还没有上传过附件（PDF / 图片 / Word 等）" />}
          </Card>
        </Col>
      </Row>

      <Card title={`历史导入包（${packages.length}）`} style={{ marginTop: 16 }}>
        {packages.length ? (
          <Table
            rowKey="id"
            size="small"
            dataSource={packages}
            pagination={{ pageSize: 8 }}
            columns={[
              { title: '包号', dataIndex: 'packageNo', width: 200 },
              { title: '压缩包', dataIndex: 'fileName', ellipsis: true },
              { title: '文件数', dataIndex: 'fileCount', width: 80 },
              { title: '已知Excel', dataIndex: 'excelKnown', width: 90 },
              { title: '未知Excel', dataIndex: 'excelUnknown', width: 90 },
              {
                title: '附件', width: 80,
                render: (_, r) => (r.pdfCount || 0) + (r.imageCount || 0) + (r.otherCount || 0),
              },
              {
                title: '状态', dataIndex: 'status', width: 90,
                render: (s) => {
                  const m = PKG_STATUS[s] || { text: s, color: 'default' };
                  return <Tag color={m.color}>{m.text}</Tag>;
                },
              },
              { title: '时间', dataIndex: 'createdAt', width: 160 },
            ]}
          />
        ) : <Empty description="还没有导入过压缩包" />}
      </Card>
    </div>
  );
}
