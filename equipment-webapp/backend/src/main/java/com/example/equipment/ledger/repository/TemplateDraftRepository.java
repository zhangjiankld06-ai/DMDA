package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.TemplateDraft;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TemplateDraftRepository extends JpaRepository<TemplateDraft, Long> {
    List<TemplateDraft> findByStatusOrderByIdDesc(String status);
    List<TemplateDraft> findTop50ByOrderByIdDesc();
}
