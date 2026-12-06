package com.example.equipment.analysis.repository;

import com.example.equipment.analysis.entity.AnalysisReport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AnalysisReportRepository extends JpaRepository<AnalysisReport, Long> {

    Optional<AnalysisReport> findFirstByAnomalyIdOrderByIdDesc(Long anomalyId);
}
