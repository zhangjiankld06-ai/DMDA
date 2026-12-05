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
@Table(name = "knowledge_document", indexes = {
        @Index(name = "idx_knowledge_document_equipment", columnList = "equipment_id,review_status"),
        @Index(name = "idx_knowledge_document_attachment", columnList = "attachment_id")
})
public class KnowledgeDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "attachment_id")
    private Long attachmentId;

    @Column(name = "equipment_id")
    private Long equipmentId;

    @Column(name = "doc_type", length = 64)
    private String docType;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private Integer version = 1;

    @Column(length = 128)
    private String source;

    @Column(name = "applicable_scope")
    private String applicableScope;

    @Column(name = "permission_scope")
    private String permissionScope;

    @Column(name = "review_status", nullable = false, length = 32)
    private String reviewStatus = "PENDING";

    @Column(name = "reviewer_id", length = 64)
    private String reviewerId;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Column(name = "parse_status", nullable = false, length = 32)
    private String parseStatus = "PENDING";

    @Column(name = "parse_error", columnDefinition = "TEXT")
    private String parseError;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
