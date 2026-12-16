import React, { useEffect, useState } from 'react';
import { Alert, Button, Spin } from 'antd';
import './readOnlyPreview.css';

// 切换对象时按 key 丢弃旧的请求状态，避免重新渲染时闪现前一台设备。
export default function ReadOnlyPreview({ scope, ...props }) {
  return <PreviewRequest key={scope} {...props} />;
}

function PreviewRequest({ load, missing, children }) {
  const [state, setState] = useState({});
  const [attempt, retry] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setState({});
    load(signal).then(({ data }) => {
      if (signal.aborted) return;
      if (data?.readOnly !== true) throw new Error('Invalid preview');
      setState({ data });
    }).catch(e => {
      if (!signal.aborted) setState({ error: e.response?.status || -1 });
    });
    return () => controller.abort();
  }, [load, attempt]);

  if (state.error) {
    const errors = {
      400: '查询条件无效，请检查输入。',
      403: '没有查看该设备或来源资料的权限。',
      404: missing,
      409: '同一版本的来源记录内容不一致，请先核实原件。',
    };
    return <Alert showIcon type={state.error === 404 ? 'info' : 'warning'}
      message={errors[state.error] || '读取失败，请检查连接后重试。'}
      action={<Button className="preview-retry" onClick={() => retry(n => n + 1)}>重试</Button>} />;
  }
  if (!state.data) return <div className="preview-loading" role="status"><Spin /> 正在读取预览数据…</div>;
  return children(state.data);
}

export function PreviewHeading({ title, description, children }) {
  return <div className="preview-heading">
    <div><h3>{title}</h3><div className="preview-caption">{description}</div></div>
    <div className="preview-stats">{children}</div>
  </div>;
}
