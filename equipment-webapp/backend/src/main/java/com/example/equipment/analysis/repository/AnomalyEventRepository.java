package com.example.equipment.analysis.repository;

import com.example.equipment.analysis.entity.AnomalyEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AnomalyEventRepository extends JpaRepository<AnomalyEvent, Long> {
}
