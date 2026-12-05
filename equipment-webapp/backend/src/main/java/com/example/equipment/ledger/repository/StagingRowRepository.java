package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.StagingRow;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StagingRowRepository extends JpaRepository<StagingRow, Long> {
    Page<StagingRow> findByBatchIdOrderByRowNo(Long batchId, Pageable pageable);

    Page<StagingRow> findByBatchIdAndCheckStatusOrderByRowNo(Long batchId, String checkStatus, Pageable pageable);

    List<StagingRow> findByBatchIdOrderByRowNo(Long batchId);

    StagingRow findByBatchIdAndRowNo(Long batchId, Integer rowNo);

    long countByBatchId(Long batchId);

    void deleteByBatchId(Long batchId);

    // ===== 按模板管理数据（跨批次）=====
    Page<StagingRow> findByBatchIdInOrderByBatchIdAscRowNoAsc(List<Long> batchIds, Pageable pageable);

    Page<StagingRow> findByBatchIdInAndCheckStatusOrderByBatchIdAscRowNoAsc(List<Long> batchIds, String status, Pageable pageable);

    List<StagingRow> findByBatchIdInOrderByBatchIdAscRowNoAsc(List<Long> batchIds);

    long countByBatchIdIn(List<Long> batchIds);

    long countByBatchIdInAndCheckStatus(List<Long> batchIds, String status);
}
