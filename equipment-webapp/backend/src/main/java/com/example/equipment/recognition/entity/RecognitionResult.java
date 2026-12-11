package com.example.equipment.recognition.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 智能识别结果：资料 → 字段 → 模板匹配（或模板建议） */
@Data
@Entity
@Table(name = "recognition_result")
public class RecognitionResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "attachment_id")
    private Long attachmentId;

    @Column(name = "file_name")
    private String fileName;

    /** vision / text */
    private String engine;

    @Column(name = "raw_text", columnDefinition = "MEDIUMTEXT")
    private String rawText;

    private Integer matched;

    @Column(name = "template_code")
    private String templateCode;

    private BigDecimal confidence;

    @Column(name = "fields_json", columnDefinition = "TEXT")
    private String fieldsJson;

    /** 与 fieldsJson 的对象/数组结构对齐的逐字段置信度。 */
    @Column(name = "field_confidence_json", columnDefinition = "TEXT")
    private String fieldConfidenceJson;

    /** 人工核对前后的值、差异、确认人与时间快照。 */
    @Column(name = "review_json", columnDefinition = "MEDIUMTEXT")
    private String reviewJson;

    @Column(name = "proposal_json", columnDefinition = "TEXT")
    private String proposalJson;

    private String reason;

    /** pending / confirmed / created / rejected / failed */
    private String status;

    @Column(name = "batch_id")
    private Long batchId;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
