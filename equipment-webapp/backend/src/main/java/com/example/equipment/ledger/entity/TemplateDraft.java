package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 模板草案：表头匹配失败时，由大模型推断出的模板+规则设计，等待人工确认/修改
 *
 * 生命周期：
 *   pending（待确认） → 用户改字段/规则 → adopted（已采纳，生成真模板）
 *                     → dismissed（已忽略）
 */
@Data
@Entity
@Table(name = "template_draft")
public class TemplateDraft {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 来源文件名 */
    @Column(name = "file_name", length = 500)
    private String fileName;

    /** 来源批次（解析时先不建批次，采纳后才建） */
    @Column(name = "source_batch_id")
    private Long sourceBatchId;

    /** 建议模板编码 */
    @Column(name = "code", length = 64)
    private String code;

    /** 建议模板名称 */
    @Column(name = "name", length = 200)
    private String name;

    /** 建议类别 */
    @Column(name = "category", length = 100)
    private String category;

    /** 原始表头 JSON 数组 */
    @Column(name = "headers_json", columnDefinition = "LONGTEXT")
    private String headersJson;

    /** 建议字段 JSON：[{name,dataType,required,maxLength,regex,dictValues,fieldDescription,sourceHeader}] */
    @Column(name = "fields_json", columnDefinition = "LONGTEXT")
    private String fieldsJson;

    /** 建议规则 JSON：[{field,ruleType,param,severity,message}] */
    @Column(name = "rules_json", columnDefinition = "LONGTEXT")
    private String rulesJson;

    /** 跨模板关联建议 JSON：[{field,targetTemplate,targetField,description}] */
    @Column(name = "relations_json", columnDefinition = "LONGTEXT")
    private String relationsJson;

    /** 大模型推断说明（为什么这样设计） */
    @Column(name = "reason", length = 2000)
    private String reason;

    /** 样本行 JSON（前几行，用于确认时参考/入库） */
    @Column(name = "sample_rows_json", columnDefinition = "LONGTEXT")
    private String sampleRowsJson;

    /** 原始文件路径（采纳后用它建批次） */
    @Column(name = "stored_path", length = 1000)
    private String storedPath;

    /** 总行数 */
    @Column(name = "total_rows")
    private Integer totalRows;

    /** pending / adopted / dismissed */
    @Column(name = "status", length = 20)
    private String status;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
