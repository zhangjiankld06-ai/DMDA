package com.example.equipment.analysis.repository;

import com.example.equipment.analysis.entity.RepairAdvice;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface RepairAdviceRepository extends JpaRepository<RepairAdvice, Long> {

    Optional<RepairAdvice> findFirstByAnalysisIdOrderByVersionDesc(Long analysisId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from RepairAdvice a where a.id = :id")
    Optional<RepairAdvice> findByIdForUpdate(@Param("id") Long id);
}
