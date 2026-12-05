-- ============================================================
-- 规则包 v2 数据模型（全量导入 49 套模板的真实规则资产）
-- 与旧表 ledger_template / ledger_rule 并存，旧表保留兼容
-- 执行：mysql --default-character-set=utf8mb4 < schema_rule_pack.sql
-- ============================================================
USE equipment_db;

-- 1. 模板
CREATE TABLE IF NOT EXISTS rule_pack_template (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64) NOT NULL UNIQUE COMMENT '模板编码，如 SBZSJ-02',
  template_name VARCHAR(255),
  category VARCHAR(64) COMMENT '模板类别，如 设备主数据',
  default_sheet VARCHAR(128) COMMENT '默认工作表名',
  header_row INT DEFAULT 1,
  data_start_row INT DEFAULT 2,
  field_count INT DEFAULT 0,
  dict_count INT DEFAULT 0,
  relation_count INT DEFAULT 0,
  condition_count INT DEFAULT 0,
  special_count INT DEFAULT 0,
  source_id VARCHAR(64) COMMENT '规则包内原始 id'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='规则包-模板';

-- 2. 字段（607 个）
CREATE TABLE IF NOT EXISTS rule_pack_field (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  field_uid VARCHAR(64) NOT NULL COMMENT '规则包内字段 UUID',
  template_code VARCHAR(64) NOT NULL,
  name VARCHAR(128) COMMENT '原始字段名（必填带 * 后缀）',
  name_norm VARCHAR(128) COMMENT '规范字段名（去掉尾部 *）',
  data_type VARCHAR(32) COMMENT 'text/code/number/integer/date/dictionary',
  required TINYINT DEFAULT 0,
  unique_flag TINYINT DEFAULT 0,
  max_length INT,
  regex VARCHAR(512),
  allow_multiple TINYINT DEFAULT 0,
  multiple_separators VARCHAR(64),
  blank_equivalents VARCHAR(255),
  format_rule VARCHAR(1024),
  rule_description VARCHAR(1024),
  field_description VARCHAR(1024),
  enabled TINYINT DEFAULT 1,
  sort_no INT,
  KEY idx_tpl (template_code),
  KEY idx_uid (field_uid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='规则包-字段';

-- 3. 字典值（5664 条）
CREATE TABLE IF NOT EXISTS rule_pack_dict (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64),
  field_uid VARCHAR(64),
  field_name VARCHAR(128),
  allowed_value VARCHAR(255),
  note VARCHAR(255),
  enabled TINYINT DEFAULT 1,
  KEY idx_tpl_field (template_code, field_uid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='规则包-字典值';

-- 4. 关联规则（103 条）
CREATE TABLE IF NOT EXISTS rule_pack_relation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64),
  relation_type VARCHAR(32) COMMENT 'cross_template / self',
  current_field_uid VARCHAR(64),
  current_field_name VARCHAR(128),
  target_field_uid VARCHAR(64),
  target_field_name VARCHAR(128),
  target_template_code VARCHAR(64),
  required_flag TINYINT,
  description VARCHAR(512),
  enabled TINYINT DEFAULT 1,
  KEY idx_tpl (template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='规则包-关联规则';

-- 5. 条件规则（61 条）
CREATE TABLE IF NOT EXISTS rule_pack_condition (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64),
  condition_field_uid VARCHAR(64),
  condition_field_name VARCHAR(128),
  relation VARCHAR(32) COMMENT 'not_empty/equals/is_empty/...',
  condition_value VARCHAR(255),
  action VARCHAR(32) COMMENT 'required/forbidden/same_as_field/less_than_field/...',
  target_field_uid VARCHAR(64),
  target_field_name VARCHAR(128),
  comparison_field_uid VARCHAR(64),
  comparison_field_name VARCHAR(128),
  comparison_value VARCHAR(255),
  description VARCHAR(512),
  enabled TINYINT DEFAULT 1,
  KEY idx_tpl (template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='规则包-条件规则';

-- 6. 特殊规则（4 条）
CREATE TABLE IF NOT EXISTS rule_pack_special (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64),
  rule_type VARCHAR(32) COMMENT 'composite_unique 等',
  params_json TEXT,
  enabled TINYINT DEFAULT 1,
  KEY idx_tpl (template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='规则包-特殊规则';

-- 7. 全局规则（11 条）
CREATE TABLE IF NOT EXISTS rule_pack_global (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  rule_key VARCHAR(64) NOT NULL UNIQUE,
  value_json TEXT,
  description VARCHAR(512)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='规则包-全局规则';

-- 8. 参考主数据值（供 reference 关联校验使用；无数据时标记"未校验"）
CREATE TABLE IF NOT EXISTS ref_value (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_code VARCHAR(64) COMMENT '目标模板编码',
  field_name VARCHAR(128) COMMENT '目标字段名（规范名）',
  value VARCHAR(255),
  source VARCHAR(128) COMMENT '数据来源说明',
  KEY idx_tpl_field (template_code, field_name),
  KEY idx_value (value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='参考主数据值';
