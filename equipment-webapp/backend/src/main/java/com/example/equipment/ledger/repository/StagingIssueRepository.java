package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.StagingIssue;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface StagingIssueRepository extends JpaRepository<StagingIssue, Long> {
    List<StagingIssue> findByBatchIdOrderByRowNoAsc(Long batchId);

    Page<StagingIssue> findByBatchIdOrderByRowNoAscIdAsc(Long batchId, Pageable pageable);

    List<StagingIssue> findByBatchIdAndRowNoIn(Long batchId, Collection<Integer> rowNos);

    Page<StagingIssue> findByBatchIdAndRowNoInOrderByRowNoAscIdAsc(
            Long batchId, Collection<Integer> rowNos, Pageable pageable);

    Page<StagingIssue> findByBatchIdAndRowNoInAndSeverityOrderByRowNoAscIdAsc(
            Long batchId, Collection<Integer> rowNos, String severity, Pageable pageable);

    Page<StagingIssue> findByBatchIdAndSeverityOrderByRowNoAscIdAsc(Long batchId, String severity, Pageable pageable);

    long countByBatchId(Long batchId);

    @Transactional
    void deleteByBatchId(Long batchId);

    // ===== 按模板管理数据（跨批次）=====
    Page<StagingIssue> findByBatchIdInOrderByBatchIdAscRowNoAscIdAsc(List<Long> batchIds, Pageable pageable);

    Page<StagingIssue> findByBatchIdInAndSeverityOrderByBatchIdAscRowNoAscIdAsc(List<Long> batchIds, String severity, Pageable pageable);

    List<StagingIssue> findByBatchIdIn(List<Long> batchIds);

    long countByBatchIdIn(List<Long> batchIds);

    @Transactional
    void deleteByBatchIdIn(List<Long> batchIds);
}
