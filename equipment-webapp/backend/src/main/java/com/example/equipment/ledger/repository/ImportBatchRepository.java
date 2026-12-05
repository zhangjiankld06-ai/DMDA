package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.ImportBatch;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

public interface ImportBatchRepository extends JpaRepository<ImportBatch, Long> {
    List<ImportBatch> findTop50ByOrderByIdDesc();

    Optional<ImportBatch> findByBatchNo(String batchNo);

    /** 回填与确认入库共用批次行锁，防止并发下正式表与数据池分叉。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from ImportBatch b where b.id = :id")
    Optional<ImportBatch> findByIdForUpdate(@Param("id") Long id);

    /** 某模板下的所有批次（按模板管理数据时用） */
    List<ImportBatch> findByTemplateCodeOrderByIdDesc(String templateCode);

    long countByTemplateCode(String templateCode);
}
