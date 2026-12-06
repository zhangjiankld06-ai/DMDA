package com.example.equipment.knowledge.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "knowledge_case", indexes = {
        @Index(name = "idx_knowledge_case_equipment", columnList = "equipment_id,review_status"),
        @Index(name = "idx_knowledge_case_document", columnList = "source_document_id")
})
public class KnowledgeCase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "equipment_type", length = 64)
    private String equipmentType;

    @Column(name = "equipment_id")
    private Long equipmentId;

    @Column(nullable = false)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String symptom;

    @Column(name = "fault_part")
    private String faultPart;

    @Column(columnDefinition = "TEXT")
    private String cause;

    @Column(name = "inspection_process", columnDefinition = "TEXT")
    private String inspectionProcess;

    @Column(columnDefinition = "TEXT")
    private String action;

    @Column(name = "repair_result", columnDefinition = "TEXT")
    private String repairResult;

    @Column(name = "permission_scope")
    private String permissionScope;

    @Column(name = "source_document_id")
    private Long sourceDocumentId;

    @Column(name = "source_page_no")
    private Integer sourcePageNo;

    @Column(name = "source_version")
    private Integer sourceVersion;

    @Column(name = "source_anomaly_id")
    private Long sourceAnomalyId;

    @Column(name = "source_draft_id")
    private Long sourceDraftId;

    @Column(name = "review_status", nullable = false, length = 32)
    private String reviewStatus = "PENDING";

    @Column(name = "reviewer_id", length = 64)
    private String reviewerId;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
