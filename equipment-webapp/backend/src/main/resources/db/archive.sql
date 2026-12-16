-- MySQL 8 增量建表。先安装平台映射、附件、识别、审计表。本文件不会自动执行。
-- 外部字符串的比较采用区分大小写的排序规则。仅镜像表使用内部数字主键。
CREATE TABLE IF NOT EXISTS archive_device (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  mapping_id BIGINT NOT NULL UNIQUE,
  source_system VARCHAR(64) NOT NULL,
  platform_id VARCHAR(128) NOT NULL,
  device_name VARCHAR(255) NOT NULL,
  tag_no VARCHAR(128), org_name VARCHAR(255), unit_name VARCHAR(255),
  service_period VARCHAR(100), device_status VARCHAR(64),
  UNIQUE (source_system, platform_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS archive_document (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  source_system VARCHAR(64) NOT NULL,
  platform_id VARCHAR(128) NOT NULL,
  doc_code VARCHAR(128), archive_no VARCHAR(128), title VARCHAR(255) NOT NULL,
  catalog_id VARCHAR(128) NOT NULL, catalog_code VARCHAR(128) NOT NULL, category CHAR(2) NOT NULL,
  UNIQUE (source_system, platform_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS archive_applicability (
  device_id BIGINT NOT NULL,
  document_id BIGINT NOT NULL,
  PRIMARY KEY(device_id, document_id),
  FOREIGN KEY (device_id) REFERENCES archive_device(id),
  FOREIGN KEY (document_id) REFERENCES archive_document(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS archive_file_version (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  document_id BIGINT NOT NULL,
  platform_file_id VARCHAR(128) NOT NULL, revision VARCHAR(64) NOT NULL,
  file_name VARCHAR(255) NOT NULL, attachment_id BIGINT, sha256 CHAR(64),
  UNIQUE (document_id, platform_file_id, revision),
  FOREIGN KEY (document_id) REFERENCES archive_document(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS archive_parameter (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, device_id BIGINT NOT NULL,
  feature_id VARCHAR(128) NOT NULL, feature_code VARCHAR(128) NOT NULL,
  feature_name VARCHAR(255) NOT NULL, original_value VARCHAR(1000), unit_name VARCHAR(64),
  value_kind VARCHAR(16) NOT NULL, max_length INT NOT NULL, decimal_digits INT,
  UNIQUE (device_id, feature_id, feature_code),
  FOREIGN KEY (device_id) REFERENCES archive_device(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- 仅接受服务端预先关联的版本和字段。表格行号从 1 开始，单条对象留空。
CREATE TABLE IF NOT EXISTS archive_evidence (
  parameter_id BIGINT PRIMARY KEY, version_id BIGINT NOT NULL,
  field_key VARCHAR(255) NOT NULL, row_no INT, locator VARCHAR(255), excerpt TEXT,
  source_unit VARCHAR(64),
  FOREIGN KEY (parameter_id) REFERENCES archive_parameter(id),
  FOREIGN KEY (version_id) REFERENCES archive_file_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS archive_maintenance (
  device_id BIGINT NOT NULL, work_bill_no VARCHAR(128) NOT NULL, bill_status VARCHAR(64),
  PRIMARY KEY(device_id, work_bill_no),
  FOREIGN KEY (device_id) REFERENCES archive_device(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS archive_consumption (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, device_id BIGINT NOT NULL, work_bill_no VARCHAR(128) NOT NULL,
  material_code VARCHAR(128), material_name VARCHAR(255), consumption DECIMAL(20,6), unit_name VARCHAR(64),
  FOREIGN KEY (device_id,work_bill_no) REFERENCES archive_maintenance(device_id,work_bill_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS archive_bom_component (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, device_id BIGINT NOT NULL,
  bom_id VARCHAR(128) NOT NULL, component_id VARCHAR(128) NOT NULL, component_name VARCHAR(255),
  UNIQUE(device_id,bom_id,component_id),
  FOREIGN KEY (device_id) REFERENCES archive_device(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS archive_bom_material (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, component_id BIGINT NOT NULL,
  material_code VARCHAR(128), material_name VARCHAR(255), amount DECIMAL(20,6), unit_name VARCHAR(64),
  FOREIGN KEY (component_id) REFERENCES archive_bom_component(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 只新增核对快照，绝不覆盖平台原值。
CREATE TABLE IF NOT EXISTS archive_review (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, device_id BIGINT NOT NULL, review_no BIGINT NOT NULL,
  actor_id VARCHAR(64) NOT NULL, reviewed_at DATETIME NOT NULL, snapshot_json MEDIUMTEXT NOT NULL,
  UNIQUE(device_id, review_no),
  FOREIGN KEY (device_id) REFERENCES archive_device(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
