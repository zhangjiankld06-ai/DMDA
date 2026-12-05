package com.example.equipment.packageimport.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 导入包：一个压缩包 = 一个包 */
@Data
@Entity
@Table(name = "import_package")
public class ImportPackage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "package_no", unique = true)
    private String packageNo;

    @Column(name = "file_name")
    private String fileName;

    @Column(name = "dir_path")
    private String dirPath;

    @Column(name = "file_count")
    private Integer fileCount;

    @Column(name = "excel_known")
    private Integer excelKnown;

    @Column(name = "excel_unknown")
    private Integer excelUnknown;

    @Column(name = "pdf_count")
    private Integer pdfCount;

    @Column(name = "image_count")
    private Integer imageCount;

    @Column(name = "other_count")
    private Integer otherCount;

    @Column(name = "total_size")
    private Long totalSize;

    /** inspected / processing / done / failed */
    private String status;

    private String note;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
