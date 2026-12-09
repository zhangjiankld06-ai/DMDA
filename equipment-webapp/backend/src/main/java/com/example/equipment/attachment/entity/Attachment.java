package com.example.equipment.attachment.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 附件：PDF / 图片 / Word 等非台账文件的归档登记 */
@Data
@Entity
@Table(name = "attachment")
public class Attachment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "file_name")
    private String fileName;

    private String ext;

    private Long size;

    private String sha256;

    /** pdf / image / word / other */
    private String kind;

    @Column(name = "stored_path")
    private String storedPath;

    private String note;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
