import React, { useEffect, useState } from 'react';
import { Layout, Menu, Button, Tag, Badge } from 'antd';
import {
  ApartmentOutlined, DashboardOutlined, ScanOutlined,
  DatabaseOutlined, TableOutlined, CheckCircleOutlined, HistoryOutlined,
  ProfileOutlined, SafetyCertificateOutlined, ReadOutlined, FileSearchOutlined,
  RobotOutlined, DeploymentUnitOutlined, WarningOutlined, AuditOutlined, ControlOutlined,
} from '@ant-design/icons';

import FlowPage from './pages/FlowPage';
import CockpitPage from './pages/CockpitPage';
import ExtractPage from './pages/ExtractPage';
import PoolPage from './pages/PoolPage';
import UploadPage from './pages/UploadPage';
import UploadModal from './components/UploadModal';
import MasterDataPage from './pages/MasterDataPage';
import VerifyPage from './pages/VerifyPage';
import ArchivePage from './pages/ArchivePage';
import StdlibPage from './pages/StdlibPage';
import RulesPage from './pages/RulesPage';
import KnowPage from './pages/KnowPage';
import EquipmentOverviewPage from './pages/EquipmentOverviewPage';
import EquipmentArchivePage from './pages/EquipmentArchivePage';
import AnalysisPage from './pages/AnalysisPage';
import ReviewTasksPage from './pages/ReviewTasksPage';
import WorkOrderPage from './pages/WorkOrderPage';
import LogsPage from './pages/LogsPage';
import AgentPanel from './components/AgentPanel';
import ErrorBoundary from './components/ErrorBoundary';
import { fetchDrafts } from './api';

const { Header, Sider, Content } = Layout;
const previewOnly = import.meta.env.VITE_DMDA_R01 === 'true';
const previewRoute = () => window.location.hash === '#knowledge-preview' ? 'know' : 'equipment-archives';

const MENU = [
  {
    key: 'ledger', label: '智能台账', icon: <DatabaseOutlined />, children: [
      { key: 'pool', label: '数据池', icon: <DatabaseOutlined /> },
      { key: 'extract', label: '识别与抽取', icon: <ScanOutlined /> },
      { key: 'master', label: '设备主数据', icon: <TableOutlined /> },
      { key: 'verify', label: '补齐与确认', icon: <CheckCircleOutlined /> },
      { key: 'archive', label: '入库与追溯', icon: <HistoryOutlined /> },
      { key: 'stdlib', label: '字段标准库', icon: <ProfileOutlined /> },
      { key: 'rules', label: '规则库', icon: <SafetyCertificateOutlined /> },
      { key: 'logs', label: '运行日志', icon: <FileSearchOutlined /> },
    ],
  },
  { key: 'know', label: '知识中心', icon: <ReadOutlined /> },
  { key: 'equipment-overview', label: '设备全景', icon: <DeploymentUnitOutlined /> },
  { key: 'equipment-archives', label: '设备档案', icon: <FileSearchOutlined /> },
  { key: 'analysis', label: '异常处置', icon: <WarningOutlined /> },
  { key: 'review-tasks', label: '审核任务', icon: <AuditOutlined /> },
  {
    key: 'workbench', label: '智能体工作台', icon: <RobotOutlined />, children: [
      { key: 'flow', label: '流程总览', icon: <ApartmentOutlined /> },
      { key: 'cockpit', label: '总览驾驶舱', icon: <DashboardOutlined /> },
      { key: 'work-orders', label: '工单控制', icon: <ControlOutlined /> },
    ],
  },
];

const TITLES = {
  flow: ['流程总览', '数据池上传资料 → 识别抽取 → 校验补齐 → 入库追溯：全链路自动化，人只做判断与拍板'],
  cockpit: ['总览驾驶舱', '批次、行数、问题数、入库情况一屏掌握'],
  pool: ['数据池', '点击右上角「资料上传」导入新数据；新数据先进入待检区，逐行查看原始值与校验状态'],
  extract: ['识别与抽取', '查看解析结果、字段命中率与抽取样本'],
  master: ['设备主数据', '正式台账查询（19.7 万行），支持关键字与多条件筛选'],
  verify: ['补齐与确认', '模板草案确认建模板 → 数据校验补齐 → 一键入库'],
  archive: ['入库与追溯', '每次入库的新增/更新动作与字段级变更留痕'],
  stdlib: ['字段标准库', '模板 × 字段清单，识别与校验均以此为准'],
  rules: ['规则库', '必填/长度/格式/字典/类型/范围/重复/日期逻辑，可启停'],
  know: ['知识中心', '文档登记、案例审核发布、已发布知识检索与原文引用'],
  logs: ['运行日志', '批次轨迹与入库留痕全量记录'],
  'equipment-overview': ['设备全景', '查看受限设备主对象与外部系统编码映射'],
  'equipment-archives': ['设备档案', '查看设备资料、技术参数、维修履历与物料清单'],
  analysis: ['异常处置', '登记异常、核验证据与案例、生成带引用建议并完成人工处置'],
  'review-tasks': ['审核任务', '审核建议版本、管理平台内部草稿并记录执行反馈'],
  'work-orders': ['工单控制', '模拟适配器全流程验证；写入必须先暂存并由用户确认'],
};

export default function App() {
  const openArchives = previewOnly || window.location.hash === '#equipment-archives';
  const [page, setPage] = useState(previewOnly ? previewRoute() : openArchives ? 'equipment-archives' : 'cockpit');
  useEffect(() => {
    if (!previewOnly) return;
    const navigate = () => setPage(previewRoute());
    window.addEventListener('hashchange', navigate);
    return () => window.removeEventListener('hashchange', navigate);
  }, []);
  const [openModules, setOpenModules] = useState(['ledger', 'workbench']);
  const [batchId, setBatchId] = useState(null);
  const [currentTemplateCode, setCurrentTemplateCode] = useState(null);
  const [agentOpen, setAgentOpen] = useState(!openArchives);
  const [knowledgeEquipmentId, setKnowledgeEquipmentIdState] = useState(() => {
    if (previewOnly) return 101;
    const stored = Number(window.sessionStorage.getItem('knowledge-center.equipment-id'));
    return Number.isInteger(stored) && stored > 0 ? stored : null;
  });
  const [pendingDrafts, setPendingDrafts] = useState(0);
  // 资料上传已不再是独立菜单，而是「数据池」右上角按钮打开的弹窗
  const [uploadOpen, setUploadOpen] = useState(false);
  const [uploadBusy, setUploadBusy] = useState(false);   // 上传/识别/解压进行中：弹窗不允许关闭
  const [poolRefresh, setPoolRefresh] = useState(0);   // 弹窗关闭后让数据池重新拉行数
  const [focusRecognitionId, setFocusRecognitionId] = useState(null);

  const go = (k, recognitionId = null) => {
    if (previewOnly) window.location.hash = k === 'know' ? 'knowledge-preview' : 'equipment-archives';
    setFocusRecognitionId(k === 'extract' ? recognitionId : null);
    setPage(k);
  };

  const setKnowledgeEquipmentId = (value) => {
    setKnowledgeEquipmentIdState(value);
    if (previewOnly) return;
    if (value) window.sessionStorage.setItem('knowledge-center.equipment-id', String(value));
    else window.sessionStorage.removeItem('knowledge-center.equipment-id');
  };

  const openUpload = () => setUploadOpen(true);
  // 关闭弹窗 = 本轮上传结束：不管成功几个文件，都让数据池刷新一次
  const closeUpload = () => { setUploadOpen(false); setPoolRefresh((x) => x + 1); };
  // 弹窗内的"去某页面"跳转：先关弹窗再切页
  const goFromUpload = (k, recognitionId) => { closeUpload(); go(k, recognitionId); };

  // 待确认草案数：挂载时 + 每次切页时刷新，用于菜单徽标
  useEffect(() => {
    if (previewOnly) return;
    fetchDrafts('pending')
      .then((r) => setPendingDrafts((r.data || []).length))
      .catch(() => {});
  }, [page]);

  const menuWithBadge = MENU.map((item) => {
    if (!item.children) return item;
    return {
      ...item,
      children: item.children.map((child) => {
        if (child.key !== 'verify') return child;
        return {
          ...child,
          label: pendingDrafts > 0 ? (
            <Badge count={pendingDrafts} size="small" offset={[6, 0]}>{child.label}</Badge>
          ) : child.label,
        };
      }),
    };
  });

  const renderPage = () => {
    switch (page) {
      case 'flow': return <FlowPage />;
      case 'cockpit': return <CockpitPage onGo={go} />;
      case 'extract': return (
        <ExtractPage
          batchId={batchId}
          onSelectBatch={setBatchId}
          onGo={go}
          focusRecognitionId={focusRecognitionId}
          onFocusRecognitionConsumed={() => setFocusRecognitionId(null)}
        />
      );
      case 'pool': return (
        <PoolPage
          batchId={batchId}
          onSelectBatch={setBatchId}
          onGo={go}
          onOpenUpload={openUpload}
          onTemplateChanged={setCurrentTemplateCode}
          refreshKey={`${batchId || 0}-${poolRefresh}`}
        />
      );
      case 'master': return <MasterDataPage />;
      case 'verify': return <VerifyPage onGo={go} />;
      case 'archive': return <ArchivePage batchId={batchId} onSelectBatch={setBatchId} />;
      case 'stdlib': return <StdlibPage />;
      case 'rules': return <RulesPage onGo={go} />;
      case 'know': return (
        <KnowPage
          agentOpen={agentOpen}
          equipmentId={knowledgeEquipmentId}
          onEquipmentChange={setKnowledgeEquipmentId}
        />
      );
      case 'logs': return <LogsPage />;
      case 'equipment-overview': return <EquipmentOverviewPage />;
      case 'equipment-archives': return <EquipmentArchivePage />;
      case 'analysis': return <AnalysisPage />;
      case 'review-tasks': return <ReviewTasksPage />;
      case 'work-orders': return <WorkOrderPage />;
      default: return <CockpitPage onGo={go} />;
    }
  };

  const [title, subtitle] = TITLES[page] || ['', ''];

  return (
    <Layout style={{ minHeight: '100vh' }}>
      <Sider width={232} className="app-sider" theme="light">
        <div className="logo">
          <span className="logo-icon">⚡</span>
          <div>
            <div className="logo-title">设备智能中枢</div>
            <div className="logo-sub">设备完整性</div>
          </div>
        </div>
        <Menu
          mode="inline"
          selectedKeys={[page]}
          openKeys={openModules}
          onOpenChange={setOpenModules}
          onClick={(e) => go(e.key)}
          items={previewOnly ? MENU.filter(item => ['equipment-archives', 'know'].includes(item.key)) : menuWithBadge}
          style={{ borderInlineEnd: 'none', maxHeight: 'calc(100vh - 76px)', overflowY: 'auto' }}
        />
      </Sider>

      <Layout>
        <Header className="top-header">
          <div>
            <span className="page-title">{title}</span>
              <span className="page-sub">{previewOnly && page === 'know' ? '按设备与事件核查缺陷、工单和检修报告' : subtitle}</span>
          </div>
          <div>
            {batchId && <Tag color="blue">当前批次 #{batchId}</Tag>}
            {previewOnly ? <Tag color="blue">R01 · 演示数据 · 仅预览 · 未入库</Tag> : <Button
              type={agentOpen ? 'primary' : 'default'}
              icon={<RobotOutlined />}
              onClick={() => setAgentOpen(!agentOpen)}
            >
              智能体
            </Button>}
          </div>
        </Header>

        <Layout>
          <Content className="app-content">
            <ErrorBoundary key={page}>{renderPage()}</ErrorBoundary>
          </Content>
          {agentOpen && (
            <Sider width={400} theme="light" className="agent-sider">
              <AgentPanel
                currentBatchId={batchId}
                onBatchChanged={setBatchId}
                currentTemplateCode={currentTemplateCode}
                onTemplateUpdated={() => setPoolRefresh((value) => value + 1)}
              />
            </Sider>
          )}
        </Layout>
      </Layout>

      {/* 资料上传弹窗：常驻挂载（不随关闭销毁），所以上传结果/压缩包清单在再次打开时还在 */}
      {!previewOnly && <UploadModal open={uploadOpen} onClose={closeUpload} busy={uploadBusy}>
        <UploadPage
          open={uploadOpen}
          onBusyChange={setUploadBusy}
          onUploaded={(id) => setBatchId(id)}
          onGo={goFromUpload}
        />
      </UploadModal>}
    </Layout>
  );
}
