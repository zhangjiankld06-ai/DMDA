import React, { useState } from 'react';
import { createRoot } from 'react-dom/client';
import {
  ApartmentOutlined, CheckOutlined, DatabaseOutlined, FileExcelOutlined, FilePdfOutlined,
  FileSearchOutlined, HistoryOutlined, SearchOutlined, CloseOutlined, SafetyCertificateOutlined,
} from '@ant-design/icons';
import { categories, devices, deviceKey, documentsFor, historyFor, independentBom, searchDevices } from './catalog.js';
import { reviewRows, restore, storageKey, updateField, validationError, isReviewed, submit,
  matchesLastRecord, persistReview } from './review.js';
import './pilot.css';

function Dialog({ title, close, children }) {
  const ref = React.useRef(null);
  React.useEffect(() => { ref.current.showModal(); }, []);
  return <dialog ref={ref} aria-label={title} onCancel={close}>
    <div className="line"><h2>{title}</h2><button onClick={close} aria-label="关闭"><CloseOutlined /></button></div>
    {children}
  </dialog>;
}

function Bom() {
  const bom = independentBom;
  return <>
    <p className="warning">测试环境的独立样例。设备 ID 为空，未挂接到任何设备。</p>
    <h3>{bom.deviceCode} · {bom.id}</h3>
    {bom.components.map(c => <section key={c.id}>
      <p>{c.componentName} × {c.componentNum}　{c.componentSpec}　{c.componentTexture}</p>
      <table><thead><tr><th>物料编码</th><th>物料名称</th><th>数量</th><th>库存</th></tr></thead>
        <tbody>{c.detailList.map(p => <tr key={p.id}><td>{p.materialCode ?? '未提供'}</td>
          <td>{p.materialName}</td><td>{p.amount} {p.meteringUnitName}</td><td>{p.stockAmount}</td></tr>)}</tbody>
      </table>
    </section>)}
    <p>仅展示交接包保留的部件与明细，归属依据为查询时的 BOM ID。</p>
  </>;
}

function Archive({ docs, open }) {
  return <div className="archives">
    <p>共 {docs.length} 份文档 · {docs.reduce((n, d) => n + d.files.length, 0)} 个附件。版本与摘录均为本地模拟。</p>
    {categories.map(cat => {
      const items = docs.filter(d => d.category === cat.id);
      return <section key={cat.id}>
        <div className="line"><h3>{cat.number}　{cat.name} <small>（{items.length}）</small></h3>
          <small>{cat.code} · {cat.id}</small></div>
        {items.map(d => <article key={d.id}>
          <b>{d.name}</b>
          <p>文档编码 {d.code}　文档 ID {d.id}{d.archiveNo && '　档案编号 ' + d.archiveNo}</p>
          <p>适用设备　{d.applicable.join('、')}{d.originalId && '　原样例别名 ' + d.originalId}</p>
          {d.files.map(f => <div key={f.id} className="file">
            {f.name.endsWith('pdf') ? <FilePdfOutlined /> : <FileExcelOutlined />}
            {f.name} <small>{f.id}</small>
            {f.versions.map(v => <button key={v.rev} onClick={() => open({ title: f.name + ' · ' + v.rev, body:
              <><p>{d.name}　/　附件 {f.id}　/　模拟摘录</p>
                {Object.entries(v.excerpts).map(([pos, text]) => <blockquote key={pos}>{pos}　{text}</blockquote>)}</> })}>
              查看 {v.rev}</button>)}
          </div>)}
        </article>)}
      </section>;
    })}
  </div>;
}

function History({ device }) {
  const bills = historyFor(device);
  if (!bills.length) return <p className="empty">交接包未提供这台设备的工单样例。</p>;
  return bills.map(b => <article key={b.id}>
    <h3>工单 {b.workBillNo}　<span className="pill">{b.stateString}</span></h3>
    <p>设备编码 {b.deviceCode}　/　工单类型 {b.workBillCode}</p>
    {b.parts.map(p => <blockquote key={p.rowId}>{p.materialName}　{p.materialCode ?? '编码未提供'}　消耗量 {p.consumption} {p.materialUnit}</blockquote>)}
    <small>仅展示脱敏样例中的维修与更换记录。</small>
  </article>);
}

function Evidence({ row }) {
  const e = row.evidence;
  return <div className="evidence">
    <p>{e.docName}　/　{e.docId}</p>
    <h3><FileSearchOutlined />　{e.fileName}　{e.revision}</h3>
    <p>附件 {e.fileId}　·　{e.location}　·　模拟摘录</p>
    <blockquote>{e.excerpt}</blockquote>
    <p>{row.name}　平台原值 {row.original || '未填'}　识别值 {row.detected || '未识别'}　{row.unit || '单位待查'}</p>
  </div>;
}

function Records({ records }) {
  if (!records.length) return <p className="empty">尚未在此浏览器保存核对单。</p>;
  return records.map((record, i) => <details key={record.savedAt} open={i === 0}>
    <summary>第 {records.length - i} 次核对　{new Date(record.savedAt).toLocaleString('zh-CN')}</summary>
    <p>{record.equipmentCode}　/　平台 ID {record.platformId}</p>
    {record.fields.map(r => <article key={r.key}>
      <b>{r.name}　{r.confirmedValue === null ? r.disposition : r.confirmedValue + ' ' + r.unit}</b>
      <p>原值 {r.original || '未填'}　识别 {r.detected || '未识别'}　置信度 {r.confidence.percent}</p>
      {r.evidence && <small>{r.evidence.docId} / {r.evidence.fileName} / {r.evidence.revision} / {r.evidence.location}　{r.evidence.excerpt}</small>}
    </article>)}
  </details>);
}

function Review({ device, open }) {
  const rows = reviewRows(device);
  const key = storageKey(device);
  const [error, setError] = useState('');
  const previous = React.useRef(null);
  const [state, setState] = useState(() => {
    try {
      previous.current = localStorage.getItem(key);
      return restore(device, rows, previous.current);
    }
    catch { return null; }
  });
  if (!state) return <p role="alert">本地记录读取失败，请检查浏览器存储权限。已有数据未覆盖。</p>;
  if (!rows.length) return <p className="empty">暂无技术参数样例。可在「维修履历」查看工单和备件消耗。</p>;
  const { draft, records } = state;
  const count = rows.filter(r => isReviewed(r, draft)).length;
  const pending = rows.filter(r => r.hold).length;
  const saved = matchesLastRecord(rows, state);
  function persist(next) {
    try {
      previous.current = persistReview(localStorage, key, previous.current, next);
      setState(next);
      setError('');
    } catch (e) {
      setError(e instanceof DOMException ? '本地存储失败，改动未保存。请检查浏览器权限和可用空间。' : e.message);
    }
  }
  const change = (r, patch) => persist({ ...state, draft: updateField(draft, r, patch) });
  return <>
    <div className="line intro">
      <div><h2>技术参数核对</h2><p>点击来源查看模拟摘录。修改确认值后，需重新核对该项。</p></div>
      <button onClick={() => open({ title: '本地核对记录', body: <Records records={records} /> })}>
        <HistoryOutlined /> 核对记录（{records.length}）</button>
    </div>
    <div className="scroll"><table><thead><tr>
      {['参数', '平台原值', '识别值', '单位', '来源 / 版本', '置信度', '人工确认值', '逐项核对'].map(h => <th key={h}>{h}</th>)}
    </tr></thead><tbody>{rows.map(r => {
      const field = draft[r.key];
      const errorText = validationError(r, field.value);
      const done = isReviewed(r, draft);
      return <tr key={r.key}>
        <td data-label="参数"><b>{r.name}</b><small className={'diff ' + (r.diff === '差异' ? 'amber' : '')}>{r.diff} · {r.code}</small></td>
        <td data-label="平台原值">{r.original || <small>未填</small>}</td><td data-label="识别值"><strong>{r.detected || '—'}</strong></td>
        <td data-label="单位" title={r.unitCode}>{r.unit || '待查'}</td>
        <td data-label="来源 / 版本">{r.evidence ? <button className="link" onClick={() => open({ title: r.name + ' · 来源核对', body: <Evidence row={r} /> })}>
          <FileSearchOutlined /> {r.evidence.location} · {r.evidence.revision}</button> : <span className="amber">缺少证据</span>}</td>
        <td data-label="置信度"><span className={'pill ' + (r.confidence.needsReview ? 'warn' : 'ok')}>{r.confidence.percent}</span>
          {r.confidence.state === 'low' && <small className="diff amber">低置信</small>}</td>
        <td data-label="人工确认值">{r.hold ? <span className="amber">{r.hold}</span> : <>
          <input aria-label={r.name + '确认值'} aria-invalid={!!errorText} value={field.value}
            onChange={event => change(r, { value: event.target.value })} />
          {errorText && <small className="diff amber">{errorText}</small>}</>}</td>
        <td data-label="逐项核对"><button className={done ? 'done' : ''} disabled={!!errorText} aria-pressed={done}
          aria-label={r.name + '核对'} onClick={() => change(r, { confirmed: !done })}>
          {done ? <><CheckOutlined /> 已核对</> : r.hold ? '确认暂缺' : '确认'}</button></td>
      </tr>;
    })}</tbody></table></div>
    {pending > 0 && <p className="warning">有 {pending} 项证据或单位不足。确认暂缺只记录待补原因，不生成参数值。</p>}
    {error && <p role="alert">{error}</p>}
    <div className="line footer">
      <div><b>已核对 {count} / {rows.length}</b> <progress max={rows.length} value={count} /></div>
      <div className="actions"><small role="status">{saved ? '已保存到本机浏览器' : count < rows.length ? '还有 ' + (rows.length - count) + ' 项待核对' : '仅保存至本机浏览器'}</small>
        <button className="primary" disabled={count !== rows.length || !!saved}
          onClick={() => { try { persist(submit(device, state)); } catch (e) { setError(e.message); } }}>保存本地核对单</button>
      </div>
    </div>
  </>;
}

function Detail({ device, open }) {
  const [tab, setTab] = useState(0);
  const docs = documentsFor(device);
  return <main>
    <div className="heading">
      <div className="line"><h1>{device.deviceName} <span className="tag">{device.deviceTagNo}</span></h1>
        <span className="pill">{device.origin}</span></div>
      <p>设备编码　<b>{device.deviceCode}</b>　　 平台 ID　{device.id}</p>
      <div className="info">{[['所属组织', device.orgName], ['所属装置', device.equipmentName], ['在役区间', device.period], ['设备状态', device.deviceStatusName]]
        .map(([title, value]) => <div key={title}><small>{title}</small><b>{value || '未提供'}</b></div>)}</div>
    </div>
    <div className="panel">
      <nav>{['补档核对', '档案目录（' + docs.length + '）', '维修履历'].map((t, i) =>
        <button key={i} aria-pressed={tab === i} onClick={() => setTab(i)}>{t}</button>)}</nav>
      {tab === 0 && <Review device={device} open={open} />}
      {tab === 1 && <Archive docs={docs} open={open} />}
      {tab === 2 && <History device={device} />}
    </div>
    <div className="note"><SafetyCertificateOutlined />　脱敏与模拟数据 · 识别结果为预设样例 · 不连接或回写完整性系统</div>
  </main>;
}

function App() {
  const [query, setQuery] = useState('');
  const [chosen, select] = useState(devices[0]);
  const [dialog, open] = useState(null);
  const results = searchDevices(query);
  const current = results.includes(chosen) ? chosen : results.length === 1 ? results[0] : null;
  return <>
    <header><div><DatabaseOutlined /> 设备档案中心 <small>P1 本地试点</small></div>
      <button onClick={() => open({ title: '独立 BOM 样例', body: <Bom /> })}><ApartmentOutlined /> 独立 BOM 样例</button></header>
    <div className="layout">
      <aside>
        <div className="line"><h2>设备检索</h2><small>{results.length} 台</small></div>
        <label><SearchOutlined /><input type="search" placeholder="编码、名称或位号" value={query}
          onChange={e => { setQuery(e.target.value); select(null); }} /></label>
        {results.map(d => <button className="device" key={deviceKey(d)} aria-pressed={current === d} onClick={() => select(d)}>
          <div className="line"><b>{d.deviceName}</b>{devices.some(other => other !== d && other.deviceTagNo === d.deviceTagNo)
            && <span className="pill warn">同位号</span>}</div>
          <div className="code">{d.deviceTagNo} · {d.deviceCode}</div>
          <small>{d.orgName || '组织未提供'}　{d.equipmentName || '装置未提供'}</small>
          <small>{d.period || '在役区间未提供'}</small>
        </button>)}
        {!results.length && <p>没有匹配设备</p>}
      </aside>
      {current ? <Detail key={deviceKey(current)} device={current} open={open} /> :
        <main className="panel empty">{results.length ? '请核对左侧的组织、装置和在役区间，再选择设备。' : '请更换检索条件。'}</main>}
    </div>
    {dialog && <Dialog title={dialog.title} close={() => open(null)}>{dialog.body}</Dialog>}
  </>;
}

createRoot(document.getElementById('root')).render(<App />);
