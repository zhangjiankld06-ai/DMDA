package com.example.equipment.analysis.entity;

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
@Table(name = "repair_advice", uniqueConstraints =
        @UniqueConstraint(name = "uk_repair_advice_version", columnNames = {"analysis_id", "version"}),
        indexes = {
                @Index(name = "idx_repair_advice_analysis", columnList = "analysis_id,id"),
                @Index(name = "idx_repair_advice_review", columnList = "review_status,id")
        })
public class RepairAdvice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "analysis_id", nullable = false)
    private Long analysisId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "risk_note", columnDefinition = "TEXT")
    private String riskNote;

    @Column(name = "citations_json", columnDefinition = "TEXT")
    private String citationsJson;

    @Column(name = "rule_check_json", columnDefinition = "TEXT")
    private String ruleCheckJson;

    @Column(nullable = false)
    private Integer version = 1;

    @Column(name = "review_status", nullable = false, length = 32)
    private String reviewStatus = "PENDING_REVIEW";

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
