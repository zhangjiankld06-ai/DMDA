import React from 'react';
import KnowledgeCenterPage from './KnowledgeCenterPage';

/** 保留既有 know 菜单入口，由知识中心承接文档、案例、审核与引用。 */
export default function KnowPage({ agentOpen, equipmentId, onEquipmentChange }) {
  return <KnowledgeCenterPage agentOpen={agentOpen} equipmentId={equipmentId} onEquipmentChange={onEquipmentChange} />;
}
