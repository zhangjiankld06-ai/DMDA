package com.example.equipment.analysis.repository;

import com.example.equipment.analysis.entity.RepairAdvice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RepairAdviceRepository extends JpaRepository<RepairAdvice, Long> {

    Optional<RepairAdvice> findFirstByAnalysisIdOrderByVersionDesc(Long analysisId);
}
