-- 已执行过识别字段置信度迁移的库：扩大人工核对快照容量，由运维审核后手动执行。
USE equipment_db;

ALTER TABLE recognition_result
  MODIFY COLUMN review_json MEDIUMTEXT NULL COMMENT '人工核对原值、最终值、差异、确认人与时间快照';
