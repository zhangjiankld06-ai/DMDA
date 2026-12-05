package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 导入批次：一次上传 = 一个批次 */
@Data
@Entity
@Table(name = "import_batch")
public class ImportBatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 批次号，如 IMP-20261027-001 */
    @Column(name = "batch_no", unique = true)
    private String batchNo;

    @Column(name = "file_name")
    private String fileName;

    @Column(name = "template_code")
    private String templateCode;

    @Column(name = "total_rows")
    private Integer totalRows;

    @Column(name = "problem_count")
    private Integer problemCount;

    /** parsed / validated / confirmed / imported */
    private String status;

    @Column(name = "report_path")
    private String reportPath;

    /** 表头字段清单 JSON（用于规则包预检与前端展示） */
    @Column(name = "headers_json", columnDefinition = "TEXT")
    private String headersJson;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
