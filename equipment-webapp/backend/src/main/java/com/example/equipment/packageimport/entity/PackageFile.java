package com.example.equipment.packageimport.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;

/** 包内文件：Excel 走批次，PDF/图片等归档登记 */
@Data
@Entity
@Table(name = "package_file")
public class PackageFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "package_id")
    private Long packageId;

    @Column(name = "rel_path")
    private String relPath;

    @Column(name = "file_name")
    private String fileName;

    private String ext;

    private Long size;

    private String sha256;

    /** excel / pdf / image / other */
    private String kind;

    @Column(name = "template_code")
    private String templateCode;

    @Column(name = "match_score")
    private BigDecimal matchScore;

    @Column(name = "batch_id")
    private Long batchId;

    /** ready / unknown / archived / imported / skipped / failed */
    private String status;

    private String note;
}
