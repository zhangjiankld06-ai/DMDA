-- 当前模板双入口维护：已有 equipment_db 执行一次即可。
-- 本脚本仅提供迁移，不由应用自动执行，也不会修改任何业务数据行。
USE equipment_db;

ALTER TABLE agent_session
  ADD COLUMN current_template_code VARCHAR(64) NULL COMMENT '当前模板上下文' AFTER current_batch_id,
  ADD COLUMN pending_proposal_id VARCHAR(36) NULL COMMENT '待确认模板方案ID' AFTER current_template_code,
  ADD COLUMN pending_proposal_json TEXT NULL COMMENT '待确认模板方案与原始操作' AFTER pending_proposal_id;

CREATE TABLE IF NOT EXISTS template_change_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64) NOT NULL COMMENT '被修改的模板编码',
  source VARCHAR(16) NOT NULL COMMENT 'pool=数据池直接保存，agent=智能体确认保存',
  diff_json TEXT NOT NULL COMMENT '字段级修改前后差异',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_template_change (template_code, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板维护审计';
