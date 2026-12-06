package com.example.equipment.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "review_task", indexes = {
        @Index(name = "idx_review_task_target", columnList = "target_type,target_id,version"),
        @Index(name = "idx_review_task_status", columnList = "status,id"),
        @Index(name = "idx_review_task_reviewer", columnList = "reviewer_id,status")
})
public class ReviewTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "target_type", nullable = false, length = 64)
    private String targetType;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Column(name = "reviewer_id", length = 64)
    private String reviewerId;

    @Column(nullable = false, length = 32)
    private String status = "PENDING_REVIEW";

    @Column(columnDefinition = "TEXT")
    private String comment;

    @Column(nullable = false)
    private Integer version = 1;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Transient
    private Long equipmentId;

    @Transient
    private String createdBy;
}
