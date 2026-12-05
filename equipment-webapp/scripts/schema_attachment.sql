-- ============================================================
-- 附件库：单文件上传的 PDF / 图片 / Word 等归档登记
-- ============================================================
USE equipment_db;

CREATE TABLE IF NOT EXISTS attachment (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  file_name VARCHAR(255) COMMENT '原始文件名',
  ext VARCHAR(16),
  size BIGINT,
  sha256 VARCHAR(64),
  kind VARCHAR(16) COMMENT 'pdf/image/other',
  stored_path VARCHAR(500) COMMENT '落盘路径',
  note VARCHAR(500),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_kind (kind),
  KEY idx_sha (sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='附件库';
