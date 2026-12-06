package com.example.equipment.knowledge.repository;

import com.example.equipment.knowledge.entity.KnowledgeChunk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface KnowledgeChunkRepository extends JpaRepository<KnowledgeChunk, Long> {

    List<KnowledgeChunk> findByDocumentIdOrderByChunkNoAsc(Long documentId);

    List<KnowledgeChunk> findByDocumentIdInOrderByDocumentIdAscChunkNoAsc(Collection<Long> documentIds);

    boolean existsByDocumentIdAndPageNo(Long documentId, Integer pageNo);

    List<KnowledgeChunk> findByDocumentIdAndPageNoOrderByChunkNoAsc(Long documentId, Integer pageNo);
}
