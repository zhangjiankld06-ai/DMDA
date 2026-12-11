-- 工单命令与状态镜像：仅新增两张表，由运维审核后手动执行。
USE equipment_db;

CREATE TABLE IF NOT EXISTS integration_work_order (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  source_system VARCHAR(64) NOT NULL COMMENT '外部系统编码',
  external_work_order_id VARCHAR(128) NOT NULL COMMENT '外部工单ID',
  standard_status VARCHAR(32) NOT NULL COMMENT '标准工单状态',
  remote_status VARCHAR(128) NOT NULL COMMENT '远程原始状态',
  title VARCHAR(500) COMMENT '工单标题',
  device_external_code VARCHAR(128) COMMENT '外部设备编码',
  snapshot_json TEXT COMMENT '脱敏后的最近远程快照',
  last_synced_at DATETIME NOT NULL COMMENT '最近同步时间',
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_work_order_mirror (source_system, external_work_order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='外部工单状态镜像';

CREATE TABLE IF NOT EXISTS integration_work_order_command (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  command_id VARCHAR(36) NOT NULL COMMENT '服务端命令UUID',
  agent_action_id VARCHAR(36) COMMENT '关联待执行操作ID',
  type VARCHAR(32) NOT NULL COMMENT 'CREATE/ACCEPT/PROGRESS/COMPLETE/CLOSE',
  operator_id VARCHAR(64) NOT NULL COMMENT '操作者用户ID',
  external_work_order_id VARCHAR(128) COMMENT '外部工单ID',
  payload_json MEDIUMTEXT NOT NULL COMMENT '规范化命令参数JSON',
  result_json MEDIUMTEXT COMMENT '首次成功结果的完整JSON快照',
  write_attempted BOOLEAN NOT NULL DEFAULT FALSE COMMENT '是否已在独立事务中标记实际写尝试',
  status VARCHAR(32) NOT NULL DEFAULT 'EXECUTING' COMMENT 'EXECUTING/SUCCEEDED/FAILED/UNKNOWN',
  remote_status_before VARCHAR(128) COMMENT '执行前远程状态',
  remote_status_after VARCHAR(128) COMMENT '执行后远程状态',
  correlation_id VARCHAR(64) COMMENT '外部请求关联号',
  error_code VARCHAR(64) COMMENT '错误分类',
  error_message TEXT COMMENT '脱敏错误信息',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  completed_at DATETIME,
  UNIQUE KEY uk_work_order_command (command_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='外部工单命令执行记录';
