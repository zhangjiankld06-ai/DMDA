package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 台账模板：定义一套台账的字段清单 */
@Data
@Entity
@Table(name = "ledger_template")
public class LedgerTemplate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 模板编码，如 SBZSJ-02 */
    @Column(name = "template_code", unique = true)
    private String templateCode;

    @Column(name = "template_name")
    private String templateName;

    @Column(name = "field_count")
    private Integer fieldCount;

    /** 字段清单 JSON：[{cn:中文名, en:字段名, required:是否必填}] */
    @Column(name = "fields_json", columnDefinition = "TEXT")
    private String fieldsJson;

    private String description;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
