-- 识别字段置信度与人工核对快照：仅新增列，由运维审核后手动执行。
USE equipment_db;

ALTER TABLE recognition_result
  ADD COLUMN field_confidence_json TEXT NULL COMMENT '逐字段置信度，与fields_json对象/数组结构对齐' AFTER fields_json,
  ADD COLUMN review_json MEDIUMTEXT NULL COMMENT '人工核对原值、最终值、差异、确认人与时间快照' AFTER field_confidence_json;
