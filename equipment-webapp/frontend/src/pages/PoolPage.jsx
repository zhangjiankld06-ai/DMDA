import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Card, Table, Tag, Space, Switch, Empty, Button, Descriptions, Select, Tooltip, Badge, Input,
  Popconfirm, Modal, Upload, message,
} from 'antd';
import { CloudUploadOutlined, DeleteOutlined, DownloadOutlined, SettingOutlined, UploadOutlined } from '@ant-design/icons';
import TemplateMaintenanceDrawer from '../components/TemplateMaintenanceDrawer';
import {
  fetchTemplateRows, fetchRows, fetchTemplates, fetchTemplateDataOverview, fetchBatches,
  fetchIssues, updateRowField, validateBatch, validateTemplateAll, promoteBatch,
  standardizedDownloadUrl, importStandardized, deleteImportBatch,
} from '../api';
import { matchFuzzy } from '../fuzzy';

const ALL = 'all';
const STATUS_CN = {
  parsed: { text: '已解析', color: 'blue' },
  validated: { text: '已校验', color: 'orange' },
  confirmed: { text: '已确认', color: 'cyan' },
  imported: { text: '已入库', color: 'green' },
};

/**
 * 数据池：选模板 → 选批次 → 查看 / 直接修改 / 校验 / 入库
 * - 顶部：模板下拉（按编码/名称/类别模糊搜索）+ 右上角「资料上传」按钮
 * - 批次标签：该模板下的各批次（最新在前）+「全部批次」合并视图；点哪个批次就看哪个批次的数据
 * - 单元格点击即可修改（不校验对错，存的是你输入的值）；修改后点「重新校验」刷新问题状态
 * - 有问题的值红字显示：收起时是出问题的单元格，展开时是出问题的字段（悬停看说明）
 * - 行号 + 批次号可回溯到原文件
 *
 * 数据来源（均为现有接口）：
 *   - 全部批次合并视图：/ledger/templates/{code}/rows（同时取字段清单）
 *   - 单个批次：        /ledger/batches/{id}/rows
 *   - 问题明细：        /ledger/batches/{id}/issues（按当前页涉及的批次逐个取）
 *   - 批次清单：        /ledger/batches —— 后端只返回全局最近 BATCH_CAP 个批次
 */
const BATCH_CAP = 50;
const ISSUE_PAGE_SIZE = 5000;   // 只查询当前展示行；这些行的问题超过一页时继续取完

export default function PoolPage({ batchId, onSelectBatch, onGo, onOpenUpload, refreshKey, onTemplateChanged }) {
  const [templates, setTemplates] = useState([]);
  const [overview, setOverview] = useState({});          // code → { rowCount, batchCount, issueCount }
  const [allBatches, setAllBatches] = useState([]);      // 全局批次清单（最近 BATCH_CAP 个）
  const [code, setCode] = useState();
  const [sel, setSel] = useState(ALL);                    // 当前查看的批次：ALL 或批次 id
  const [picked, setPicked] = useState({ code: undefined, id: ALL });   // 用户在哪个模板下手动点了哪个批次
  const [rows, setRows] = useState([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [onlyIssues, setOnlyIssues] = useState(false);
  const [loading, setLoading] = useState(false);
  const [fields, setFields] = useState([]);
  const [rowIssues, setRowIssues] = useState({});        // "批次id|行号" → { 字段名: 最严重的一条问题 }
  const [issuesReady, setIssuesReady] = useState(false);  // 当前页涉及批次的问题明细是否都已取回
  const [tick, setTick] = useState(0);                     // 本页内部触发的重新加载（改完/校验完/入库完）
  const [busy, setBusy] = useState(false);
  const [deletingId, setDeletingId] = useState(null);
  const [maintenanceOpen, setMaintenanceOpen] = useState(false);
  const reqSeq = useRef(0);                                // 请求序号：只认最后一次请求的结果
  const deleteBusyRef = useRef(false);                      // 同步防重，覆盖确认按钮连续点击
  const deleteModalRef = useRef(false);                     // 弹窗级防重，在创建 Modal 前生效
  const externalBatchRef = useRef(null);                   // 已同步到模板的外部批次，避免用户手选模板后被拉回

  const changeTemplate = (value) => {
    setCode(value);
    setMaintenanceOpen(false);
    if (onTemplateChanged) onTemplateChanged(value || null);
  };

  const loadMeta = () => {
    Promise.all([fetchTemplates(), fetchTemplateDataOverview()])
      .then(([t, o]) => {
        setTemplates(t.data || []);
        const m = {};
        (o.data || []).forEach((x) => { m[x.templateCode] = x; });
        setOverview(m);
      })
      .catch(() => {});
    fetchBatches().then((r) => setAllBatches(r.data || [])).catch(() => {});
  };

  useEffect(loadMeta, [refreshKey, tick]);

  // 当前模板下的批次，最新在前（接口本身按 id 倒序）
  const batches = useMemo(() => allBatches.filter((b) => b.templateCode === code), [allBatches, code]);
  const current = templates.find((t) => t.templateCode === code);
  const ov = overview[code] || {};

  // 上传完成后，外部当前批次可能属于另一个模板；先同步模板，再由下面的选择逻辑定位批次。
  useEffect(() => {
    if (!batchId || externalBatchRef.current === batchId) return;
    const b = allBatches.find((x) => x.id === batchId);
    if (!b) return;
    externalBatchRef.current = batchId;
    setPicked({ code: b.templateCode, id: batchId });
    if (b.templateCode !== code) changeTemplate(b.templateCode);
  }, [batchId, allBatches]);

  // 选哪个批次（优先级从高到低）：
  //   1. 外部"当前批次"属于本模板 → 跟随它（上传完回到数据池直接看到刚传的批次）
  //   2. 用户在本模板下手动点过「全部批次」或某个批次，且该批次还在 → 尊重用户的选择
  //   3. 否则（刚换了模板 / 批次清单才加载出来）→ 默认最新批次；没有批次 → 全部批次
  useEffect(() => {
    if (!code) return;
    if (batchId && batches.some((b) => b.id === batchId)) { setSel(batchId); return; }
    if (picked.code === code && (picked.id === ALL || batches.some((b) => b.id === picked.id))) {
      setSel(picked.id);
      return;
    }
    setSel(batches.length ? batches[0].id : ALL);
  }, [code, batches, batchId, picked]);

  // 换模板：字段清单取一次（单批次接口不返回字段），页码回到第 1 页
  useEffect(() => {
    setPage(1);
    setFields([]);
    if (!code) return;
    fetchTemplateRows(code, 1, 1)
      .then((r) => setFields(r.data?.fields || []))
      .catch(() => {});
  }, [code]);

  // 取当前页数据 + 这些行所属批次的问题明细
  useEffect(() => {
    if (!code) return;
    const seq = ++reqSeq.current;
    setLoading(true);
    setIssuesReady(false);
    const req = sel === ALL
      ? fetchTemplateRows(code, page, size, onlyIssues)
      : fetchRows(sel, { page, size, onlyIssues });
    req.then((r) => {
      if (seq !== reqSeq.current) return;   // 已被更新的请求取代
      const d = r.data || {};
      const content = (d.content || []).map((x) => ({ ...x, batchId: x.batchId ?? sel }));
      setRows(content);
      setTotal(d.total ?? d.totalElements ?? 0);
      return loadIssuesFor(content, seq);
    })
      .catch((e) => {
        if (seq !== reqSeq.current) return;
        message.error('加载失败：' + (e.response?.data?.message || e.message));
      })
      .finally(() => { if (seq === reqSeq.current) setLoading(false); });
  }, [code, sel, page, size, onlyIssues, refreshKey, tick]);

  async function fetchVisibleRowIssues(id, rowNos) {
    if (!rowNos.length) return [];
    try {
      const scopedRows = rowNos.join(',');
      const first = await fetchIssues(id, { page: 1, size: ISSUE_PAGE_SIZE, rowNos: scopedRows });
      const d = first.data || {};
      const all = [...(d.content || [])];
      const pages = d.totalPages || 1;
      for (let p = 2; p <= pages; p += 1) {
        const next = await fetchIssues(id, { page: p, size: ISSUE_PAGE_SIZE, rowNos: scopedRows });
        all.push(...(next.data?.content || []));
      }
      return all;
    } catch {
      return [];
    }
  }

  /** 只取当前展示行的问题，整理成 "批次id|行号" → { 字段: 问题 }；当前行的问题本身仍分页取完。 */
  async function loadIssuesFor(content, seq) {
    const rowsByBatch = new Map();
    content.forEach((x) => {
      if (!x.batchId || x.rowNo == null) return;
      const rowNos = rowsByBatch.get(x.batchId) || [];
      rowNos.push(x.rowNo);
      rowsByBatch.set(x.batchId, rowNos);
    });
    const lists = await Promise.all([...rowsByBatch.entries()]
      .map(([id, rowNos]) => fetchVisibleRowIssues(id, rowNos)));
    if (seq !== reqSeq.current) return;
    const m = {};
    lists.flat().forEach((i) => {
      const k = `${i.batchId}|${i.rowNo}`;
      const f = i.fieldName || '';
      const bucket = (m[k] = m[k] || { any: false, fields: {} });
      bucket.any = true;
      // 同一字段多条问题时保留"错误"优先，其次保留先出现的
      const prev = bucket.fields[f];
      if (!prev || (prev.severity !== '错误' && i.severity === '错误')) bucket.fields[f] = i;
    });
    setRowIssues(m);
    setIssuesReady(true);
  }

  const changeBatch = (id) => {
    setPage(1);
    setPicked({ code, id });
    setSel(id);
    if (onSelectBatch) onSelectBatch(id === ALL ? null : id);
  };

  const doDelete = async (batch) => {
    if (deleteBusyRef.current) return;
    deleteBusyRef.current = true;
    setDeletingId(batch.id);
    try {
      const r = await deleteImportBatch(batch.id, batch.batchNo);
      if (sel === batch.id) changeBatch(ALL);
      setTick((t) => t + 1);
      message.success(`批次 ${batch.batchNo} 已删除，清理暂存 ${r.data?.deletedStagingRows ?? 0} 行`);
    } catch (e) {
      message.error('删除失败：' + (e.response?.data?.message || e.message));
    } finally {
      deleteBusyRef.current = false;
      deleteModalRef.current = false;
      setDeletingId(null);
    }
  };

  const confirmDelete = (batch) => {
    if (deleteModalRef.current || deleteBusyRef.current) {
      message.warning('已有批次删除操作正在进行，请先完成当前操作');
      return;
    }
    deleteModalRef.current = true;
    const st = STATUS_CN[batch.status] || { text: batch.status };
    let submitted = false;
    Modal.confirm({
      title: '确认删除批次？',
      content: (
        <div style={{ lineHeight: 1.9 }}>
          <div>批次号：<b>{batch.batchNo}</b></div>
          <div>文件名：<b>{batch.fileName || '—'}</b></div>
          <div>行数：<b>{batch.totalRows ?? 0} 行</b></div>
          <div>状态：<b>{st.text}</b></div>
          {batch.status === 'imported' && (
            <div style={{ color: '#ff4d4f', marginTop: 8 }}>
              删除不回滚正式设备/专表数据，但删除暂存、问题和批次留痕。
            </div>
          )}
        </div>
      ),
      okText: '确认删除',
      cancelText: '取消',
      okButtonProps: { danger: true },
      onCancel: () => { deleteModalRef.current = false; },
      onOk: () => {
        if (submitted) return;
        submitted = true;
        return doDelete(batch);
      },
    });
  };

  // ==================== 直接修改 ====================
  const onCellSaved = async (rowId, fieldName, value) => {
    try {
      await updateRowField(rowId, fieldName, value);
      setRows((rs) => rs.map((r) => (r.id === rowId
        ? { ...r, data: { ...(r.data || {}), [fieldName]: value } }
        : r)));
      message.success('已保存。点「重新校验」后问题红字才会更新');
    } catch (e) {
      message.error('保存失败：' + (e.response?.data?.message || e.message));
    }
  };

  // ==================== 校验 / 入库 ====================
  const doValidate = async () => {
    if (!code) return;
    setBusy(true);
    try {
      if (sel === ALL) {
        const r = await validateTemplateAll(code);
        message.success(`校验完成：${r.data.totalRows} 行，${r.data.problemCount} 个问题`);
      } else {
        const r = await validateBatch(sel);
        message.success(`校验完成：${r.data.totalRows} 行，${r.data.problemCount} 个问题`);
      }
      setTick((t) => t + 1);
    } catch (e) {
      message.error('校验失败：' + (e.response?.data?.message || e.message));
    } finally {
      setBusy(false);
    }
  };

  const doPromote = async () => {
    if (sel === ALL) return;
    setBusy(true);
    try {
      const r = await promoteBatch(sel);
      message.success(`入库完成：新增 ${r.data.inserted || 0} 行` + (r.data.updated ? `，更新 ${r.data.updated} 行` : ''));
      setTick((t) => t + 1);
    } catch (e) {
      message.error('入库失败：' + (e.response?.data?.message || e.message));
    } finally {
      setBusy(false);
    }
  };

  const doImport = async (file) => {
    if (sel === ALL || singleImported) return;
    setBusy(true);
    try {
      const r = await importStandardized(sel, file);
      const d = r.data || {};
      const validation = d.autoValidated
        ? `自动校验 ${d.problemCount ?? 0} 个问题`
        : '数据较多，请点击“重新校验”';
      message.success(`回填完成：${d.updatedRows ?? 0} 行、${d.changedCells ?? 0} 个单元格已更新；${validation}；目标批次 ${d.batchNo || selBatch?.batchNo || sel}`, 6);
      setTick((t) => t + 1);
    } catch (e) {
      message.error('回填失败：' + (e.response?.data?.message || e.message), 6);
    } finally {
      setBusy(false);
    }
  };

  const beforeImport = (file) => {
    if (sel === ALL || singleImported || busy) return false;
    Modal.confirm({
      title: '确认回填当前批次？',
      content: (
        <div style={{ lineHeight: 1.8 }}>
          <div>文件：<b>{file.name}</b></div>
          <div>目标批次：<b>{selBatch?.batchNo || `#${sel}`}</b></div>
          <div style={{ color: '#595959', marginTop: 8 }}>
            系统将核对文件批次号、表头和每一行，检查通过后覆盖当前批次对应字段并保留修改留痕。
            不支持增删行；回填后自动重新校验，<b>不会自动入库</b>。
          </div>
        </div>
      ),
      okText: '确认回填',
      cancelText: '取消',
      onOk: () => doImport(file),
    });
    return false;
  };

  const uploadButton = (
    <Button type="primary" icon={<CloudUploadOutlined />} onClick={onOpenUpload}>
      资料上传
    </Button>
  );

  const options = templates.map((t) => ({
    value: t.templateCode,
    label: `${t.templateCode} · ${t.templateName}`,
    searchText: `${t.templateCode} ${t.templateName} ${t.category || ''}`.toLowerCase(),
    rowCount: overview[t.templateCode]?.rowCount || 0,
  }));

  const selBatch = batches.find((b) => b.id === sel);
  const listTitle = sel === ALL ? '全部批次' : (selBatch?.batchNo || `批次 #${sel}`);
  const batchByNo = useMemo(() => {
    const m = {};
    allBatches.forEach((b) => { m[b.batchNo] = b; });
    return m;
  }, [allBatches]);
  const singleImported = sel !== ALL && selBatch?.status === 'imported';
  const selProblems = selBatch?.problemCount || 0;

  const chipStyle = (checked) => ({
    borderColor: checked ? '#1677ff' : '#d9d9d9',
    background: checked ? '#e6f4ff' : '#fff',
    color: checked ? '#1677ff' : '#595959',
  });

  const batchChip = (b) => {
    const st = STATUS_CN[b.status] || { text: b.status };
    const checked = sel === b.id;
    return (
      <Tooltip
        key={b.id}
        title={`${b.fileName || ''} · ${st.text} · ${b.totalRows ?? 0} 行 · ${b.problemCount || 0} 个问题`}
      >
        {/* CheckableTag 的 onChange 在 antd 5 里是必填 */}
        <Tag.CheckableTag checked={checked} onChange={() => changeBatch(b.id)} className="pool-chip" style={chipStyle(checked)}>
          <span className="pool-chip-no">{b.batchNo}</span>
          <span className="pool-chip-meta">· {b.totalRows ?? 0} 行</span>
          {(b.problemCount || 0) > 0 && <Badge dot color="red"><span className="pool-chip-meta">· 有问题</span></Badge>}
          {b.status === 'imported' && <Tag color="green" style={{ marginInlineEnd: 0, lineHeight: '18px' }}>已入库</Tag>}
          <Button
            type="text"
            danger
            size="small"
            className="pool-batch-delete"
            aria-label={`删除批次 ${b.batchNo}`}
            title={`删除批次 ${b.batchNo}`}
            icon={<DeleteOutlined />}
            loading={deletingId === b.id}
            disabled={deletingId === b.id}
            style={{ width: 18, minWidth: 18, height: 18, padding: 0, marginTop: -4, marginRight: -4 }}
            onMouseDown={(e) => { e.stopPropagation(); e.preventDefault(); }}
            onClick={(e) => { e.stopPropagation(); e.preventDefault(); confirmDelete(b); }}
          />
        </Tag.CheckableTag>
      </Tooltip>
    );
  };

  /** 某行某字段的问题；没有返回 undefined */
  const issueOf = (r, f) => rowIssues[`${r.batchId}|${r.rowNo}`]?.fields?.[f]
    || rowIssues[`${r.batchId}|${r.rowNo}`]?.fields?.[''];
  /** 这一行是否可改：已入库的批次只读 */
  const rowEditable = (r) => {
    if (sel !== ALL) return !singleImported;
    const owner = batchByNo[r.batchNo];
    return owner ? owner.status !== 'imported' : false;
  };
  /** 单元格：点击可改；有问题的值红字 */
  const renderCell = (r, f, wrap) => (
    <EditCell
      key={`${r.id}|${f}`}
      rowId={r.id}
      field={f}
      value={r.data?.[f]}
      editable={rowEditable(r)}
      issue={issueOf(r, f)}
      wrap={wrap}
      onSaved={onCellSaved}
    />
  );
  // 问题明细还没取回时，先让"有问题"的整行变红；取回后改为只红出问题的单元格
  const rowClassName = (r) => ((r.issueCount || 0) > 0 && !(issuesReady && rowIssues[`${r.batchId}|${r.rowNo}`])
    ? 'pool-row-error' : '');

  return (
    <div>
      <Card size="small" title="数据池 · 选择模板" extra={uploadButton} style={{ marginBottom: 12 }}>
        <Select
          showSearch
          allowClear
          style={{ width: 600, maxWidth: '100%' }}
          placeholder="输入模板编码 / 名称 / 类别，多个关键词用空格分隔"
          value={code}
          onChange={changeTemplate}
          optionFilterProp="searchText"
          filterOption={(input, option) => matchFuzzy(input, option?.searchText)}
          options={options}
          optionRender={(opt) => {
            const [c, ...rest] = String(opt.label).split(' · ');
            return (
              <div className="pool-option">
                <span className="pool-option-code">{c}</span>
                <span className="pool-option-name">{rest.join(' · ')}</span>
                <span className="pool-option-count">{opt.data.rowCount > 0 ? `${opt.data.rowCount} 行` : '无数据'}</span>
              </div>
            );
          }}
          notFoundContent="没有匹配的模板"
        />
        <Button
          icon={<SettingOutlined />}
          style={{ marginLeft: 8 }}
          disabled={!code}
          onClick={() => setMaintenanceOpen(true)}
        >
          维护当前模板
        </Button>
        {current && (
          <span style={{ marginLeft: 12, color: '#595959' }}>
            {current.category && <Tag color="blue" style={{ marginInlineEnd: 6 }}>{current.category}</Tag>}
            {ov.batchCount ?? batches.length} 个批次 · {ov.rowCount || 0} 行
          </span>
        )}
      </Card>

      {!code ? (
        <Card>
          <Empty description="在上方搜索并选择一个模板，查看数据池中对应批次的数据；新数据从右上角「资料上传」导入">
            {onOpenUpload && (
              <Button type="primary" icon={<CloudUploadOutlined />} onClick={onOpenUpload}>
                资料上传
              </Button>
            )}
          </Empty>
        </Card>
      ) : (
        <>
          <Card size="small" style={{ marginBottom: 12 }}>
            <Space size={[8, 8]} wrap>
              <Tag.CheckableTag checked={sel === ALL} onChange={() => changeBatch(ALL)} className="pool-chip" style={chipStyle(sel === ALL)}>
                <span className="pool-chip-no">全部批次</span>
                <span className="pool-chip-meta">· {ov.rowCount || 0} 行</span>
              </Tag.CheckableTag>
              {batches.map(batchChip)}
              {batches.length === 0 && <span style={{ color: '#999' }}>该模板下还没有批次</span>}
            </Space>
            <div className="pool-note">
              <span>
                点批次标签切换查看对应数据；行号 + 批次号可回溯到原文件
                {allBatches.length >= BATCH_CAP && '（批次清单只取最近 50 次上传，较早的批次未单独列出，其数据仍在「全部批次」中）'}
              </span>
              <span>
                只看有问题的行：<Switch checked={onlyIssues} onChange={(v) => { setPage(1); setOnlyIssues(v); }} size="small" />
              </span>
            </div>
          </Card>

          <Card
            size="small"
            title={`数据池 · ${listTitle}（共 ${total} 行）`}
            extra={(
              <Space size={4} wrap>
                <Tooltip title={sel === ALL
                  ? '回填按批次进行，请先点选一个具体批次'
                  : singleImported ? '该批次已入库，数据只读' : '选择线下修改的标准化 Excel，校验后回填当前批次'}>
                  <Upload
                    className="pool-standardized-import"
                    accept=".xlsx"
                    showUploadList={false}
                    beforeUpload={beforeImport}
                    disabled={sel === ALL || singleImported || busy}
                  >
                    <Button
                      size="small"
                      icon={<UploadOutlined />}
                      disabled={sel === ALL || singleImported || busy}
                    >
                      导入修改版
                    </Button>
                  </Upload>
                </Tooltip>
                {sel === ALL ? (
                  <Tooltip title="导出按批次进行，请先点选一个具体批次">
                    <Button size="small" icon={<DownloadOutlined />} disabled>导出标准化 Excel</Button>
                  </Tooltip>
                ) : (
                  <Tooltip title="红色标出问题，附问题清单和自动修正记录；线下改完后点“导入修改版”回填">
                    <Button size="small" icon={<DownloadOutlined />} href={standardizedDownloadUrl(sel)}>
                      导出标准化 Excel
                    </Button>
                  </Tooltip>
                )}
                <Button type="primary" size="small" loading={busy} onClick={doValidate}>
                  {sel === ALL ? '校验全部批次' : '重新校验'}
                </Button>
                {sel === ALL ? (
                  <Tooltip title="入库按批次进行，请先点选一个具体批次">
                    <Button size="small" disabled>入库</Button>
                  </Tooltip>
                ) : (
                  <Popconfirm
                    title="确认入库？"
                    description={singleImported
                      ? '该批次已入库'
                      : `将把本批次 ${selBatch?.totalRows ?? 0} 行写入正式表${selProblems > 0 ? `；本批次目前还有 ${selProblems} 个问题` : ''}`}
                    okText="入库"
                    onConfirm={doPromote}
                    disabled={singleImported || busy}
                  >
                    <Button size="small" loading={busy} disabled={singleImported}>入库</Button>
                  </Popconfirm>
                )}
                <Button type="link" size="small" onClick={() => onGo && onGo('verify')}>补齐与确认页 →</Button>
              </Space>
            )}
            style={{ marginBottom: 16 }}
          >
            <div className="pool-hint">
              点击单元格可直接修改（回车或点别处保存，Esc 取消）；<span className="pool-problem">红色</span>是有问题的值，悬停看说明。
              也可导出标准化 Excel，按「问题清单」线下修改，保存后点「导入修改版」回填当前批次。
              {singleImported && ' 该批次已入库，数据只读。'}
            </div>
            <Table
              rowKey="id"
              size="small"
              loading={loading}
              scroll={{ x: 1400 }}
              dataSource={rows}
              rowClassName={rowClassName}
              pagination={{
                current: page,
                pageSize: size,
                total,
                showSizeChanger: true,
                showTotal: (t) => `共 ${t} 行`,
                onChange: (p, s) => { setPage(p); setSize(s); },
              }}
              columns={[
                ...(sel === ALL ? [{ title: '批次', dataIndex: 'batchNo', width: 180, fixed: 'left' }] : []),
                { title: '行号', dataIndex: 'rowNo', width: 70, fixed: 'left' },
                {
                  title: '校验', dataIndex: 'checkStatus', width: 90,
                  render: (s, r) => {
                    if (s === 'error' || (r.issueCount || 0) > 0) return <Tag color="red">{r.issueCount} 个问题</Tag>;
                    const ownerStatus = sel === ALL ? batchByNo[r.batchNo]?.status : selBatch?.status;
                    if (s === 'unchecked' || ownerStatus === 'parsed') return <Tag>未校验</Tag>;
                    return <Tag color="green">通过</Tag>;
                  },
                },
                ...fields.slice(0, 8).map((h) => ({
                  title: h,
                  key: h,
                  width: 150,
                  render: (_, r) => renderCell(r, h, false),
                })),
              ]}
              expandable={{
                expandedRowRender: (r) => (
                  <Descriptions column={3} size="small" className="pool-expanded">
                    {fields.map((f) => (
                      <Descriptions.Item key={f} label={f}>
                        {renderCell(r, f, true)}
                      </Descriptions.Item>
                    ))}
                  </Descriptions>
                ),
              }}
            />
          </Card>
        </>
      )}
      <TemplateMaintenanceDrawer
        open={maintenanceOpen}
        templateCode={code}
        onClose={() => setMaintenanceOpen(false)}
        onSaved={() => setTick((value) => value + 1)}
      />
    </div>
  );
}

/**
 * 可编辑单元格
 * - 非编辑态：显示文本；点击进入编辑（editable=false 时只读）；issue 有值时红字并悬停显示问题说明
 * - 编辑态：单行输入框（回车/失焦保存，Esc 取消）；长文本或多行内容用多行输入框（Ctrl+回车保存）
 * - 值没变化不调用接口
 * - 注意：Esc 取消时输入框直接卸载，不会触发 blur 来复位标记，所以每次进入编辑都要把取消标记清零
 *   （否则"Esc 一次之后再改"会被静默丢弃）
 */
function EditCell({ rowId, field, value, editable, issue, wrap, onSaved }) {
  const [editing, setEditing] = useState(false);
  const cancelRef = useRef(false);
  const raw = value ?? '';

  if (editing) {
    const finish = (v) => {
      setEditing(false);
      if (cancelRef.current) { cancelRef.current = false; return; }
      const nv = v ?? '';
      if (nv === raw) return;
      if (onSaved) onSaved(rowId, field, nv);
    };
    const long = raw.length > 50 || raw.includes('\n');
    const props = {
      size: 'small',
      autoFocus: true,
      defaultValue: raw,
      style: { width: '100%' },
      onBlur: (e) => finish(e.target.value),
      onKeyDown: (e) => {
        if (e.key === 'Escape') { cancelRef.current = true; setEditing(false); }
        if (long && e.key === 'Enter' && (e.ctrlKey || e.metaKey)) e.target.blur();
      },
    };
    return long
      ? <Input.TextArea {...props} autoSize={{ minRows: 2, maxRows: 8 }} />
      : <Input {...props} onPressEnter={(e) => e.target.blur()} />;
  }

  const empty = raw === '';
  const cls = [
    'pool-edit',
    wrap ? 'pool-edit-wrap' : '',
    editable ? '' : 'pool-edit-readonly',
    issue ? 'pool-problem' : '',
    empty ? 'pool-empty' : '',
  ].filter(Boolean).join(' ');
  const span = (
    <span
      className={cls}
      onClick={editable ? () => { cancelRef.current = false; setEditing(true); } : undefined}
    >
      {empty ? '—' : raw}
    </span>
  );
  return issue
    ? <Tooltip title={`${issue.severity || '问题'}：${issue.message || ''}`}>{span}</Tooltip>
    : span;
}
