-- 旧版知识案例表升级：补充文档来源页码与版本。
-- 仅适用于已存在旧版 knowledge_case 表且该表尚无这两个字段的数据库。
-- 不得对新库重复执行；新库直接使用已包含字段的 schema_ledger.sql。
-- 本脚本由运维审核后手动执行，禁止自动执行正式 DDL。
USE equipment_db;

ALTER TABLE knowledge_case
  ADD COLUMN source_page_no INT NULL COMMENT '来源文档原文页码' AFTER source_document_id,
  ADD COLUMN source_version INT NULL COMMENT '登记时来源文档版本' AFTER source_page_no;
