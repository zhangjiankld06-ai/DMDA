package com.example.equipment.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "business_draft", uniqueConstraints = {
        @UniqueConstraint(name = "uk_business_draft_advice", columnNames = {"advice_id", "advice_version"}),
        @UniqueConstraint(name = "uk_business_draft_idempotency", columnNames = "idempotency_key")
}, indexes = @Index(name = "idx_business_draft_status", columnList = "status,id"))
public class BusinessDraft {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "advice_id", nullable = false)
    private Long adviceId;

    @Column(name = "advice_version", nullable = false)
    private Integer adviceVersion;

    @Column(name = "draft_type", nullable = false, length = 64)
    private String draftType;

    @Column(name = "content_json", nullable = false, columnDefinition = "TEXT")
    private String contentJson;

    @Column(nullable = false, length = 32)
    private String status = "DRAFT";

    @Column(name = "external_reference")
    private String externalReference;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "execution_result", columnDefinition = "TEXT")
    private String executionResult;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;
}
