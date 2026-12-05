-- ============================================================
-- 导入包（压缩包）数据模型
-- 一个 ZIP = 一个包；包内每个 Excel = 一个批次；附件归档登记
-- ============================================================
USE equipment_db;

CREATE TABLE IF NOT EXISTS import_package (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  package_no VARCHAR(32) NOT NULL UNIQUE COMMENT '包号 PKG-yyyyMMdd-HHmmss',
  file_name VARCHAR(255) COMMENT '原始压缩包名',
  dir_path VARCHAR(500) COMMENT '解压目录',
  file_count INT DEFAULT 0,
  excel_known INT DEFAULT 0 COMMENT '已知模板Excel数',
  excel_unknown INT DEFAULT 0 COMMENT '未知模板Excel数',
  pdf_count INT DEFAULT 0,
  image_count INT DEFAULT 0,
  other_count INT DEFAULT 0,
  total_size BIGINT DEFAULT 0,
  status VARCHAR(32) DEFAULT 'inspected' COMMENT 'inspected/processing/done/failed',
  note VARCHAR(1000),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导入包';

CREATE TABLE IF NOT EXISTS package_file (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  package_id BIGINT NOT NULL,
  rel_path VARCHAR(1000) COMMENT '包内相对路径',
  file_name VARCHAR(255),
  ext VARCHAR(16),
  size BIGINT,
  sha256 VARCHAR(64),
  kind VARCHAR(16) COMMENT 'excel/pdf/image/other',
  template_code VARCHAR(64) COMMENT '匹配到的模板',
  match_score DECIMAL(5,2) COMMENT '匹配得分 0-1',
  batch_id BIGINT COMMENT '生成的批次ID',
  status VARCHAR(32) COMMENT 'ready/unknown/archived/imported/skipped/failed',
  note VARCHAR(1000),
  KEY idx_pkg (package_id),
  KEY idx_sha (sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='包内文件';
