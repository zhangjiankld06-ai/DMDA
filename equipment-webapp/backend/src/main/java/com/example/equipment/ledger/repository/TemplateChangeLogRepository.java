package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.TemplateChangeLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TemplateChangeLogRepository extends JpaRepository<TemplateChangeLog, Long> {
    List<TemplateChangeLog> findByTemplateCodeOrderByIdDesc(String templateCode);
}
