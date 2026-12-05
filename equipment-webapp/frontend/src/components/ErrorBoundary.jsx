import React from 'react';
import { Result, Button } from 'antd';

/**
 * 错误边界：任何页面渲染异常时显示错误详情，而不是整页白屏
 * 白屏是最难排查的状态——有了它，至少能看到"哪个错误"
 */
export default class ErrorBoundary extends React.Component {
  constructor(props) {
    super(props);
    this.state = { error: null };
  }

  static getDerivedStateFromError(error) {
    return { error };
  }

  componentDidCatch(error, info) {
    // 控制台保留完整堆栈，方便排查
    console.error('页面渲染出错:', error, info);
  }

  render() {
    const { error } = this.state;
    if (error) {
      return (
        <Result
          status="error"
          title="页面渲染出错"
          subTitle={String(error?.message || error)}
          extra={[
            <Button type="primary" key="reload" onClick={() => window.location.reload()}>
              刷新页面
            </Button>,
            <Button key="reset" onClick={() => this.setState({ error: null })}>
              重试
            </Button>,
          ]}
        >
          <pre style={{
            maxHeight: 240, overflow: 'auto', background: '#fafafa',
            border: '1px solid #f0f0f0', borderRadius: 6, padding: 12,
            fontSize: 12, color: '#8c8c8c', whiteSpace: 'pre-wrap',
          }}>
            {String(error?.stack || error)}
          </pre>
        </Result>
      );
    }
    return this.props.children;
  }
}
