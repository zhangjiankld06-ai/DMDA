-- 重置业务数据（保留：设备主数据 equipment、规则包 rule_pack_*）
-- 备份：backups/20261112_reset/01_staging_and_logs.sql、02_tpl_tables.sql

DELETE FROM staging_issue;
DELETE FROM staging_row;
DELETE FROM import_log;
DELETE FROM package_file;
DELETE FROM import_package;
DELETE FROM recognition_result;
DELETE FROM import_batch;
DELETE FROM attachment;

-- 清空有数据的专表
TRUNCATE TABLE tpl_ggjc_02;
TRUNCATE TABLE tpl_ggjc_05;
TRUNCATE TABLE tpl_ggjc_08;
