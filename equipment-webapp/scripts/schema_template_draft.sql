-- 模板草案表：表头匹配失败时由大模型推断的模板+规则，等待人工确认
-- 对应实体 com.example.equipment.ledger.entity.TemplateDraft

CREATE TABLE IF NOT EXISTS `template_draft` (
  `id`              BIGINT AUTO_INCREMENT PRIMARY KEY,
  `file_name`       VARCHAR(500)  COMMENT '来源文件名',
  `source_batch_id` BIGINT        COMMENT '来源批次（预留）',
  `code`            VARCHAR(64)   COMMENT '建议模板编码',
  `name`            VARCHAR(200)  COMMENT '建议模板名称',
  `category`        VARCHAR(100)  COMMENT '建议类别',
  `headers_json`    LONGTEXT      COMMENT '原始表头JSON数组',
  `fields_json`     LONGTEXT      COMMENT '建议字段JSON',
  `rules_json`      LONGTEXT      COMMENT '建议规则JSON',
  `relations_json`  LONGTEXT      COMMENT '跨模板关联建议JSON',
  `reason`          VARCHAR(2000) COMMENT '大模型推断说明',
  `sample_rows_json` LONGTEXT     COMMENT '样本行JSON（前5行）',
  `stored_path`     VARCHAR(1000) COMMENT '原始文件路径（采纳时重新解析）',
  `total_rows`      INT           COMMENT '总行数',
  `status`          VARCHAR(20)   COMMENT 'pending/adopted/dismissed',
  `created_at`      DATETIME,
  `updated_at`      DATETIME,
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板草案（大模型推断，待人工确认）';
