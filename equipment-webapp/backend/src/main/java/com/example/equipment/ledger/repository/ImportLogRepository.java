package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.ImportLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ImportLogRepository extends JpaRepository<ImportLog, Long> {
    List<ImportLog> findTop200ByOrderByIdDesc();

    List<ImportLog> findByBatchIdOrderByIdAsc(Long batchId);

    Page<ImportLog> findByBatchIdAndActionOrderByIdAsc(Long batchId, String action, Pageable pageable);

    long countByBatchId(Long batchId);
}
