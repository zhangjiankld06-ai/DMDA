package com.example.equipment.knowledge.entity;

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
@Table(name = "knowledge_chunk", uniqueConstraints =
        @UniqueConstraint(name = "uk_knowledge_chunk_order", columnNames = {"document_id", "chunk_no"}),
        indexes = {
                @Index(name = "idx_knowledge_chunk_document", columnList = "document_id,page_no"),
                @Index(name = "idx_knowledge_chunk_vector", columnList = "vector_ref")
        })
public class KnowledgeChunk {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    @Column(name = "chunk_no", nullable = false)
    private Integer chunkNo;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "page_no")
    private Integer pageNo;

    @Column(name = "vector_ref")
    private String vectorRef;

    @Column(name = "metadata_json", columnDefinition = "TEXT")
    private String metadataJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
