-- ============================================================
-- 智能台账生成智能体 · 数据库结构
-- 执行方式：mysql -u root -p < schema_ledger.sql
-- ============================================================
USE equipment_db;

-- 1. 模板定义
CREATE TABLE IF NOT EXISTS ledger_template (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(32) NOT NULL UNIQUE COMMENT '模板编码，如 SBZSJ-02',
  template_name VARCHAR(128) COMMENT '模板名称',
  field_count INT DEFAULT 0,
  fields_json TEXT COMMENT '字段清单 JSON: [{cn,en,required}]',
  description VARCHAR(255),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='台账模板';

-- 2. 规则库
CREATE TABLE IF NOT EXISTS ledger_rule (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(32) NOT NULL,
  field_name VARCHAR(64) NOT NULL COMMENT '标准字段名（中文）',
  rule_type VARCHAR(32) NOT NULL COMMENT 'required/length/type/regex/dict/duplicate/date_order/range',
  rule_param VARCHAR(255) COMMENT '规则参数',
  severity VARCHAR(16) DEFAULT '一般' COMMENT '严重/一般/改进建议',
  message VARCHAR(255) COMMENT '问题描述模板',
  enabled TINYINT DEFAULT 1,
  KEY idx_tpl (template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='字段校验规则';

-- 3. 导入批次
CREATE TABLE IF NOT EXISTS import_batch (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  batch_no VARCHAR(32) NOT NULL UNIQUE,
  file_name VARCHAR(255),
  template_code VARCHAR(32),
  total_rows INT DEFAULT 0,
  problem_count INT DEFAULT 0,
  status VARCHAR(32) DEFAULT 'parsed' COMMENT 'uploaded/parsed/validated/confirmed/imported',
  report_path VARCHAR(500),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导入批次';

-- 4. 数据池（待入库行）
CREATE TABLE IF NOT EXISTS staging_row (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  batch_id BIGINT NOT NULL,
  row_no INT NOT NULL COMMENT '原 Excel 行号',
  data_json TEXT COMMENT '该行数据 JSON',
  check_status VARCHAR(16) DEFAULT 'ok' COMMENT 'ok/error',
  issue_count INT DEFAULT 0,
  KEY idx_batch (batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据池';

-- 5. 校验问题明细
CREATE TABLE IF NOT EXISTS staging_issue (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  batch_id BIGINT NOT NULL,
  row_no INT NOT NULL,
  field_name VARCHAR(64),
  rule_type VARCHAR(32),
  severity VARCHAR(16),
  message VARCHAR(500),
  current_value VARCHAR(255),
  KEY idx_batch (batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='校验问题明细';

-- 6. 导入留痕
CREATE TABLE IF NOT EXISTS import_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  batch_id BIGINT NOT NULL,
  row_no INT,
  action VARCHAR(16) COMMENT 'insert/update/skip',
  equipment_code VARCHAR(64),
  diff_json TEXT COMMENT '字段级变更记录',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_batch (batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导入留痕';

-- 7. 智能体会话
CREATE TABLE IF NOT EXISTS agent_session (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  session_id VARCHAR(64) NOT NULL UNIQUE,
  current_batch_id BIGINT COMMENT '当前处理的批次上下文',
  current_template_code VARCHAR(64) COMMENT '当前模板上下文',
  pending_proposal_id VARCHAR(36) COMMENT '待确认模板方案ID',
  pending_proposal_json TEXT COMMENT '待确认模板方案与原始操作',
  pending_proposal_owner_id VARCHAR(64) COMMENT '待确认模板方案所有者用户ID',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体会话';

-- 8. 会话消息
CREATE TABLE IF NOT EXISTS agent_message (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  session_id VARCHAR(64) NOT NULL,
  role VARCHAR(16) COMMENT 'user/assistant/tool',
  content TEXT,
  tool_calls TEXT,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会话消息';

-- 9. 当前模板维护审计
CREATE TABLE IF NOT EXISTS template_change_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64) NOT NULL COMMENT '被修改的模板编码',
  source VARCHAR(16) NOT NULL COMMENT 'pool=数据池直接保存，agent=智能体确认保存',
  diff_json TEXT NOT NULL COMMENT '字段级修改前后差异',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_template_change (template_code, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板维护审计';

-- 10. 平台统一审计日志
CREATE TABLE IF NOT EXISTS platform_audit_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  actor_id VARCHAR(64) NOT NULL COMMENT '服务端身份用户ID',
  actor_name VARCHAR(128) NOT NULL COMMENT '操作者显示名',
  actor_roles_json TEXT COMMENT '操作者角色JSON',
  module VARCHAR(64) NOT NULL,
  action VARCHAR(64) NOT NULL,
  target_type VARCHAR(64) NOT NULL,
  target_id VARCHAR(128),
  before_json TEXT COMMENT '变更前内容JSON',
  after_json TEXT COMMENT '变更后内容JSON',
  result VARCHAR(32) NOT NULL,
  error TEXT COMMENT '失败原因',
  request_id VARCHAR(64) NOT NULL COMMENT '请求关联号',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_platform_audit_actor (actor_id, id),
  KEY idx_platform_audit_target (target_type, target_id, id),
  KEY idx_platform_audit_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台统一审计日志';

CREATE TABLE IF NOT EXISTS agent_pending_action (
  id VARCHAR(36) NOT NULL COMMENT 'UUID',
  session_id VARCHAR(64) NOT NULL,
  user_id VARCHAR(64) NOT NULL COMMENT '创建操作的服务端用户',
  tool_name VARCHAR(64) NOT NULL,
  args_json TEXT NOT NULL COMMENT '规范化工具参数JSON',
  args_hash CHAR(64) NOT NULL COMMENT '参数JSON的SHA-256',
  summary VARCHAR(500) NOT NULL COMMENT '人类可读操作摘要',
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/EXECUTING/SUCCEEDED/FAILED/CANCELLED/EXPIRED',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expires_at DATETIME NOT NULL,
  consumed_at DATETIME,
  PRIMARY KEY (id),
  KEY idx_pending_action_session (session_id, status),
  KEY idx_pending_action_user (user_id, status),
  KEY idx_pending_action_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体一次性待执行操作';

-- 11. 设备外部编码映射
CREATE TABLE IF NOT EXISTS equipment_external_mapping (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  equipment_id BIGINT NOT NULL COMMENT '平台内部设备ID',
  source_system VARCHAR(64) NOT NULL COMMENT '外部系统编码',
  external_equipment_code VARCHAR(128) NOT NULL COMMENT '外部设备编码',
  mapping_metadata_json TEXT COMMENT '映射元数据JSON',
  enabled TINYINT(1) NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_equipment_external_mapping (source_system, external_equipment_code),
  KEY idx_equipment_mapping_equipment (equipment_id),
  CONSTRAINT fk_equipment_mapping_equipment FOREIGN KEY (equipment_id) REFERENCES equipment (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备外部编码映射';

-- 12. 知识文档
CREATE TABLE IF NOT EXISTS knowledge_document (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  attachment_id BIGINT COMMENT '原始附件ID',
  equipment_id BIGINT COMMENT '关联设备ID',
  doc_type VARCHAR(64) COMMENT '文档类型',
  title VARCHAR(255) NOT NULL,
  version INT NOT NULL DEFAULT 1,
  source VARCHAR(128) COMMENT '文档来源',
  applicable_scope VARCHAR(255) COMMENT '适用范围',
  permission_scope VARCHAR(255) COMMENT '权限范围',
  review_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/REVIEWED/PUBLISHED',
  reviewer_id VARCHAR(64),
  reviewed_at DATETIME,
  parse_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PARSED/PARSE_FAILED',
  parse_error TEXT,
  created_by VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_knowledge_document_equipment (equipment_id, review_status),
  KEY idx_knowledge_document_attachment (attachment_id),
  CONSTRAINT fk_knowledge_document_attachment FOREIGN KEY (attachment_id) REFERENCES attachment (id),
  CONSTRAINT fk_knowledge_document_equipment FOREIGN KEY (equipment_id) REFERENCES equipment (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识文档';

-- 13. 知识原文分段
CREATE TABLE IF NOT EXISTS knowledge_chunk (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  document_id BIGINT NOT NULL,
  chunk_no INT NOT NULL COMMENT '文档内顺序',
  content TEXT NOT NULL COMMENT '原文分段',
  page_no INT,
  vector_ref VARCHAR(255) COMMENT '向量索引引用',
  metadata_json TEXT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_knowledge_chunk_order (document_id, chunk_no),
  KEY idx_knowledge_chunk_document (document_id, page_no),
  KEY idx_knowledge_chunk_vector (vector_ref),
  CONSTRAINT fk_knowledge_chunk_document FOREIGN KEY (document_id) REFERENCES knowledge_document (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识原文分段';

-- 15. 异常事件
CREATE TABLE IF NOT EXISTS anomaly_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  event_no VARCHAR(64) NOT NULL COMMENT '异常事件编号',
  equipment_id BIGINT NOT NULL,
  description TEXT NOT NULL COMMENT '异常描述',
  source VARCHAR(64),
  status VARCHAR(32) NOT NULL DEFAULT 'REGISTERED',
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_anomaly_event_no (event_no),
  KEY idx_anomaly_event_equipment (equipment_id, id),
  KEY idx_anomaly_event_status (status, id),
  CONSTRAINT fk_anomaly_event_equipment FOREIGN KEY (equipment_id) REFERENCES equipment (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常事件';

-- 16. 异常分析报告
CREATE TABLE IF NOT EXISTS analysis_report (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  anomaly_id BIGINT NOT NULL,
  summary TEXT COMMENT '分析摘要',
  evidence_json TEXT COMMENT '本次分析证据JSON',
  confidence_note TEXT COMMENT '有依据的置信说明',
  model_version VARCHAR(128),
  status VARCHAR(32) NOT NULL,
  failure_reason TEXT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_analysis_report_anomaly (anomaly_id, id),
  KEY idx_analysis_report_status (status, id),
  CONSTRAINT fk_analysis_report_anomaly FOREIGN KEY (anomaly_id) REFERENCES anomaly_event (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常分析报告';

-- 17. 带引用的检修建议
CREATE TABLE IF NOT EXISTS repair_advice (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  analysis_id BIGINT NOT NULL,
  content TEXT NOT NULL COMMENT '建议正文',
  risk_note TEXT,
  citations_json TEXT COMMENT '引用证据JSON',
  rule_check_json TEXT COMMENT '确定性规则校验结果JSON',
  version INT NOT NULL DEFAULT 1,
  review_status VARCHAR(32) NOT NULL DEFAULT 'PENDING_REVIEW',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_repair_advice_version (analysis_id, version),
  KEY idx_repair_advice_analysis (analysis_id, id),
  KEY idx_repair_advice_review (review_status, id),
  CONSTRAINT fk_repair_advice_analysis FOREIGN KEY (analysis_id) REFERENCES analysis_report (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='带引用的检修建议';

-- 18. 人工审核任务
CREATE TABLE IF NOT EXISTS review_task (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  target_type VARCHAR(64) NOT NULL,
  target_id BIGINT NOT NULL,
  reviewer_id VARCHAR(64),
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING_REVIEW',
  comment TEXT,
  version INT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_review_task_target (target_type, target_id, version),
  KEY idx_review_task_status (status, id),
  KEY idx_review_task_reviewer (reviewer_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人工审核任务';

-- 19. 平台内部业务草稿
CREATE TABLE IF NOT EXISTS business_draft (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  advice_id BIGINT NOT NULL,
  advice_version INT NOT NULL,
  draft_type VARCHAR(64) NOT NULL,
  content_json TEXT NOT NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
  external_reference VARCHAR(255) COMMENT '预留给后续外部适配，MVP不执行外部写入',
  idempotency_key VARCHAR(128),
  last_error TEXT,
  execution_result TEXT,
  created_by VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  completed_at DATETIME,
  UNIQUE KEY uk_business_draft_advice (advice_id, advice_version),
  UNIQUE KEY uk_business_draft_idempotency (idempotency_key),
  KEY idx_business_draft_status (status, id),
  CONSTRAINT fk_business_draft_advice FOREIGN KEY (advice_id) REFERENCES repair_advice (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台内部业务草稿';

-- 20. 设备历史缺陷与检修案例
CREATE TABLE IF NOT EXISTS knowledge_case (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  equipment_type VARCHAR(64),
  equipment_id BIGINT,
  title VARCHAR(255) NOT NULL,
  symptom TEXT COMMENT '异常现象',
  fault_part VARCHAR(255) COMMENT '故障部位',
  cause TEXT COMMENT '故障原因',
  inspection_process TEXT COMMENT '检查过程',
  action TEXT COMMENT '处置措施',
  repair_result TEXT COMMENT '维修结果',
  permission_scope VARCHAR(255) COMMENT '案例检索权限范围',
  source_document_id BIGINT,
  source_page_no INT COMMENT '来源文档原文页码',
  source_version INT COMMENT '登记时来源文档版本',
  source_anomaly_id BIGINT,
  source_draft_id BIGINT,
  review_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
  reviewer_id VARCHAR(64),
  reviewed_at DATETIME,
  created_by VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_knowledge_case_equipment (equipment_id, review_status),
  KEY idx_knowledge_case_document (source_document_id),
  CONSTRAINT fk_knowledge_case_equipment FOREIGN KEY (equipment_id) REFERENCES equipment (id),
  CONSTRAINT fk_knowledge_case_document FOREIGN KEY (source_document_id) REFERENCES knowledge_document (id),
  CONSTRAINT fk_knowledge_case_anomaly FOREIGN KEY (source_anomaly_id) REFERENCES anomaly_event (id),
  CONSTRAINT fk_knowledge_case_draft FOREIGN KEY (source_draft_id) REFERENCES business_draft (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备历史缺陷与检修案例';

-- 21. 智能识别结果与人工核对快照
CREATE TABLE IF NOT EXISTS recognition_result (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  attachment_id BIGINT,
  file_name VARCHAR(255),
  engine VARCHAR(32) COMMENT 'vision/text',
  raw_text MEDIUMTEXT,
  matched TINYINT,
  template_code VARCHAR(64),
  confidence DECIMAL(10,4) COMMENT '模板匹配置信度，不表示字段置信度',
  fields_json TEXT COMMENT '识别字段对象或多行数组',
  field_confidence_json TEXT COMMENT '逐字段置信度，与fields_json对象/数组结构对齐',
  review_json MEDIUMTEXT COMMENT '人工核对原值、最终值、差异、确认人与时间快照',
  proposal_json TEXT,
  reason VARCHAR(1000),
  status VARCHAR(32) COMMENT 'pending/confirmed/created/rejected/failed',
  batch_id BIGINT,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_recognition_attachment (attachment_id, id),
  KEY idx_recognition_batch (batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能识别结果与人工核对快照';

-- 22. 外部工单状态镜像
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

-- 23. 外部工单命令执行记录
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
