-- 隔离测试库仅创建本场景依赖的既有表列。平台审计表由 JPA 建立。
CREATE TABLE equipment_external_mapping (
 id BIGINT PRIMARY KEY, equipment_id BIGINT NOT NULL, source_system VARCHAR(64) NOT NULL,
 external_equipment_code VARCHAR(128) NOT NULL, enabled INT NOT NULL,
 UNIQUE(source_system,external_equipment_code)
);
CREATE TABLE attachment(id BIGINT PRIMARY KEY, sha256 VARCHAR(64));
CREATE TABLE recognition_result (
 id BIGINT PRIMARY KEY, attachment_id BIGINT, status VARCHAR(30), fields_json TEXT, field_confidence_json TEXT
);
