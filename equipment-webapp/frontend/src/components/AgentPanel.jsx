import React, { useRef, useState, useEffect } from 'react';
import { Input, Button, Tag, Space, Alert } from 'antd';
import { SendOutlined, RobotOutlined, ToolOutlined, ClearOutlined } from '@ant-design/icons';
import {
  agentBindTemplate, agentCancelAction, agentCancelProposal, agentChat, agentConfirmAction,
  agentConfirmProposal, agentNewSession,
} from '../api';

const CHIPS = [
  '现在有哪些批次？',
  '校验最新批次',
  '严重问题有哪些？',
  '生成校验报告',
  '在用高危泵有多少台？',
];

/** 智能体对话面板：模板修改只展示服务端方案，最终写入由后端确认接口执行。 */
export default function AgentPanel({
  currentBatchId, onBatchChanged, currentTemplateCode, onTemplateUpdated,
}) {
  const [messages, setMessages] = useState([
    {
      who: 'agent',
      text: '我是智能台账生成智能体。你可以直接对我说：\n• 「校验最新批次」\n• 「第 15 行的设备位号改成 P-102/A」\n• 「把当前模板的设备编码设为必填」\n• 「生成报告」「确认入库」\n\n模板修改会先展示我的理解和前后差异，只有你确认后才会保存。',
    },
  ]);
  const [input, setInput] = useState('');
  const [loading, setLoading] = useState(false);
  const [sessionId, setSessionId] = useState(null);
  const [proposal, setProposal] = useState(null);
  const [pendingAction, setPendingAction] = useState(null);
  const [pendingActionError, setPendingActionError] = useState('');
  const bodyRef = useRef(null);
  const lastTemplateRef = useRef(currentTemplateCode);
  const requestSeq = useRef(0);

  useEffect(() => {
    if (bodyRef.current) bodyRef.current.scrollTop = bodyRef.current.scrollHeight;
  }, [messages, loading, proposal, pendingAction]);

  useEffect(() => {
    if (lastTemplateRef.current === currentTemplateCode) return;
    lastTemplateRef.current = currentTemplateCode;
    requestSeq.current += 1;
    const contextSeq = requestSeq.current;
    setProposal(null);
    setLoading(false);
    if (sessionId) {
      agentBindTemplate(sessionId, currentTemplateCode || null).catch(() => {
        if (contextSeq !== requestSeq.current) return;
        setMessages((items) => [...items, {
          who: 'agent', text: '当前模板上下文同步失败，请稍后重试；旧方案不会在本页面继续确认。',
        }]);
      });
    }
  }, [currentTemplateCode, sessionId]);

  const send = async (text) => {
    const q = (text || input).trim();
    if (!q || loading) return;
    const seq = ++requestSeq.current;
    setInput('');
    setMessages((m) => [...m, { who: 'user', text: q }]);
    setLoading(true);
    try {
      const r = await agentChat(sessionId, q, currentTemplateCode);
      if (seq !== requestSeq.current) return;
      const d = r.data;
      setSessionId(d.sessionId);
      setProposal(d.pendingProposal || null);
      setPendingAction((current) => {
        if (d.pendingAction) return { ...d.pendingAction, status: 'PENDING' };
        if (!current || current.status !== 'PENDING') return null;
        const expiresAt = Date.parse(current.expiresAt);
        return Number.isNaN(expiresAt) || expiresAt > Date.now() ? current : null;
      });
      setPendingActionError('');
      setMessages((m) => [...m, {
        who: 'agent',
        text: d.reply,
        tools: d.toolCalls || [],
      }]);
      if (d.currentBatchId && onBatchChanged) onBatchChanged(d.currentBatchId);
      if (d.templateChange && onTemplateUpdated) onTemplateUpdated(d.templateChange);
    } catch (e) {
      if (seq !== requestSeq.current) return;
      setMessages((m) => [...m, {
        who: 'agent',
        text: '请求失败：' + (e.response?.data?.message || e.message) + '\n请确认后端已启动。',
      }]);
    } finally {
      if (seq === requestSeq.current) setLoading(false);
    }
  };

  const confirm = async () => {
    if (!proposal || loading) return;
    const seq = ++requestSeq.current;
    setLoading(true);
    try {
      const r = await agentConfirmProposal(sessionId, proposal.proposalId);
      if (seq !== requestSeq.current) {
        // 后端可能已在切换前完成合法确认；状态不回填，但仍刷新模板数据。
        if (onTemplateUpdated) onTemplateUpdated(r.data);
        return;
      }
      setProposal(null);
      setMessages((items) => [...items, {
        who: 'agent',
        text: `已完成模板 ${r.data.templateCode} 的修改并保存审计。历史数据未改动，也不会自动重新校验或入库。`,
      }]);
      if (onTemplateUpdated) onTemplateUpdated(r.data);
    } catch (e) {
      if (seq !== requestSeq.current) return;
      setMessages((items) => [...items, {
        who: 'agent', text: '确认失败：' + (e.response?.data?.message || e.message),
      }]);
    } finally {
      if (seq === requestSeq.current) setLoading(false);
    }
  };

  const cancel = async () => {
    if (!proposal || loading) return;
    const seq = ++requestSeq.current;
    setLoading(true);
    try {
      await agentCancelProposal(sessionId, proposal.proposalId);
      if (seq !== requestSeq.current) return;
      setProposal(null);
      setMessages((items) => [...items, { who: 'agent', text: '已取消本次模板修改方案，未写入任何配置。' }]);
    } catch (e) {
      if (seq !== requestSeq.current) return;
      setMessages((items) => [...items, {
        who: 'agent', text: '取消失败：' + (e.response?.data?.message || e.message),
      }]);
    } finally {
      if (seq === requestSeq.current) setLoading(false);
    }
  };

  const confirmAction = async () => {
    if (!pendingAction || loading) return;
    if (pendingAction.status !== 'PENDING') {
      setPendingActionError(`操作当前状态为 ${pendingAction.status}，不能重复确认。`);
      return;
    }
    const seq = ++requestSeq.current;
    setLoading(true);
    setPendingActionError('');
    try {
      const r = await agentConfirmAction(sessionId, pendingAction.id);
      if (seq !== requestSeq.current) return;
      const status = r.data.status || 'SUCCESS';
      setPendingAction({ ...pendingAction, status, result: r.data.result });
      setMessages((items) => [...items, {
        who: 'agent',
        text: status === 'SUCCESS'
          ? `待确认操作 ${pendingAction.id} 已执行成功。服务端会拒绝重复确认。`
          : `待确认操作 ${pendingAction.id} 执行失败：${r.data.result || '未知错误'}`,
      }]);
    } catch (e) {
      if (seq !== requestSeq.current) return;
      setPendingActionError('确认失败：' + (e.response?.data?.message || e.message));
    } finally {
      if (seq === requestSeq.current) setLoading(false);
    }
  };

  const cancelAction = async () => {
    if (!pendingAction || loading) return;
    if (pendingAction.status !== 'PENDING') {
      setPendingActionError(pendingAction.status === 'CANCELLED'
        ? '操作已取消，不能重复取消。'
        : `操作当前状态为 ${pendingAction.status}，不能取消。`);
      return;
    }
    const seq = ++requestSeq.current;
    setLoading(true);
    setPendingActionError('');
    try {
      const r = await agentCancelAction(sessionId, pendingAction.id);
      if (seq !== requestSeq.current) return;
      setPendingAction({ ...pendingAction, status: r.data.status || 'CANCELLED' });
      setMessages((items) => [...items, {
        who: 'agent', text: `待确认操作 ${pendingAction.id} 已取消，未执行任何业务写入。`,
      }]);
    } catch (e) {
      if (seq !== requestSeq.current) return;
      setPendingActionError('取消失败：' + (e.response?.data?.message || e.message));
    } finally {
      if (seq === requestSeq.current) setLoading(false);
    }
  };

  const reset = async () => {
    const seq = ++requestSeq.current;
    const previous = sessionId;
    setLoading(false);
    let invalidated = true;
    try {
      const r = await agentNewSession(previous);
      if (seq !== requestSeq.current) return;
      setSessionId(r.data.sessionId);
    } catch {
      if (seq !== requestSeq.current) return;
      invalidated = false;
      setSessionId(null);
    }
    setProposal(null);
    setPendingAction(null);
    setPendingActionError('');
    setMessages([{
      who: 'agent',
      text: invalidated
        ? '已开启新会话，上一个会话的待确认模板方案和通用操作已作废。有什么要处理的？'
        : '本地已开启新会话，但旧会话方案和操作作废请求失败；旧项目不会在本页面继续确认。',
    }]);
  };

  return (
    <div className="agent-panel">
      <div className="agent-header">
        <div className="agent-avatar"><RobotOutlined /></div>
        <div style={{ flex: 1 }}>
          <div className="agent-title">智能台账生成智能体</div>
          <div className="agent-sub">
            <span className="dot" /> EP-Ledger v1.0 · {currentBatchId ? `当前批次 #${currentBatchId}` : '未绑定批次'}
            {' · '}{currentTemplateCode ? `当前模板 ${currentTemplateCode}` : '未绑定模板'}
          </div>
        </div>
        <Button type="text" size="small" icon={<ClearOutlined />} onClick={reset} title="新会话" />
      </div>

      <div className="agent-body" ref={bodyRef}>
        {messages.map((m, i) => (
          <div key={i} className={`msg ${m.who}`}>
            <div className="avatar">{m.who === 'agent' ? 'AI' : '我'}</div>
            <div className="bubble">
              <div style={{ whiteSpace: 'pre-wrap' }}>{m.text}</div>
              {m.tools && m.tools.length > 0 && (
                <div style={{ marginTop: 8 }}>
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    {m.tools.map((t, k) => (
                      <div key={k} className="tool-trace">
                        <ToolOutlined /> <b>{t.name}</b>
                        <span style={{ color: '#999', marginLeft: 6 }}>
                          {Object.keys(t.args || {}).length ? JSON.stringify(t.args) : ''}
                        </span>
                      </div>
                    ))}
                  </Space>
                </div>
              )}
            </div>
          </div>
        ))}
        {loading && (
          <div className="msg agent">
            <div className="avatar">AI</div>
            <div className="bubble"><span className="typing"><i /><i /><i /></span></div>
          </div>
        )}
      </div>

      <div className="agent-footer">
        {pendingAction && (
          <div className="pending-action-card" data-action-id={pendingAction.id} style={{
            border: '1px solid #91caff', background: '#e6f4ff', borderRadius: 6,
            padding: 12, marginBottom: 10, fontSize: 12,
          }}>
            <Alert
              type="info" showIcon message="待确认的通用写操作"
              description={`${pendingAction.id} · 确认前不会执行；与模板修改方案使用不同接口和标识。`}
              style={{ marginBottom: 8, padding: 0, background: 'transparent', border: 0 }}
            />
            <div style={{ marginBottom: 6 }}>
              <Tag className="agent-action-status" color={pendingAction.status === 'SUCCESS' ? 'green' : pendingAction.status === 'CANCELLED' ? 'default' : 'blue'}>
                {pendingAction.status}
              </Tag>
              <b>{pendingAction.tool}</b>
            </div>
            <div style={{ marginBottom: 6 }}><b>摘要：</b>{pendingAction.summary || '—'}</div>
            <div style={{ marginBottom: 6 }}><b>参数：</b>
              <pre style={{ whiteSpace: 'pre-wrap', wordBreak: 'break-all', margin: '4px 0 0' }}>
                {JSON.stringify(pendingAction.args || {}, null, 2)}
              </pre>
            </div>
            <div style={{ marginBottom: 10 }}><b>过期时间：</b>{pendingAction.expiresAt || '—'}</div>
            {pendingAction.result && (
              <div style={{ maxHeight: 90, overflow: 'auto', marginBottom: 8 }}><b>执行结果：</b>{pendingAction.result}</div>
            )}
            {pendingActionError && (
              <Alert className="pending-action-error" type="warning" showIcon message={pendingActionError} style={{ marginBottom: 8 }} />
            )}
            <Space>
              <Button type="primary" size="small" loading={loading} onClick={confirmAction}>确认执行</Button>
              <Button size="small" disabled={loading} onClick={cancelAction}>取消操作</Button>
            </Space>
          </div>
        )}
        {proposal && (
          <div className="template-proposal" style={{
            border: '1px solid #ffe58f', background: '#fffbe6', borderRadius: 6,
            padding: 12, marginBottom: 10, fontSize: 12,
          }}>
            <Alert
              type="warning" showIcon message="待确认的模板修改方案"
              description={`${proposal.templateCode} · ${proposal.changeCount || 0} 处差异；确认前不会写入。`}
              style={{ marginBottom: 8, padding: 0, background: 'transparent', border: 0 }}
            />
            <div style={{ maxHeight: 170, overflow: 'auto', marginBottom: 10 }}>
              {(proposal.changes || []).map((change, index) => (
                <div key={index} style={{ padding: '4px 0', borderBottom: '1px dashed #f0f0f0' }}>
                  <b>{change.target}</b> · {change.property}<br />
                  <span style={{ color: '#999' }}>{displayValue(change.before)}</span>
                  <span style={{ margin: '0 8px' }}>→</span>
                  <span style={{ color: '#cf1322', fontWeight: 600 }}>{displayValue(change.after)}</span>
                </div>
              ))}
            </div>
            <Space>
              <Button type="primary" size="small" loading={loading} onClick={confirm}>确认修改</Button>
              <Button size="small" disabled={loading} onClick={cancel}>取消方案</Button>
            </Space>
          </div>
        )}
        <div className="chips">
          {CHIPS.map((c) => (
            <Tag key={c} className="chip" onClick={() => send(c)}>{c}</Tag>
          ))}
        </div>
        <div className="input-row">
          <Input.TextArea
            value={input}
            onChange={(e) => setInput(e.target.value)}
            placeholder="对智能体说点什么…（Enter 发送，Shift+Enter 换行）"
            autoSize={{ minRows: 1, maxRows: 4 }}
            onPressEnter={(e) => {
              if (!e.shiftKey) {
                e.preventDefault();
                send();
              }
            }}
          />
          <Button type="primary" icon={<SendOutlined />} onClick={() => send()} loading={loading} />
        </div>
      </div>
    </div>
  );
}

function displayValue(value) {
  if (value == null || value === '') return '（空）';
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}
