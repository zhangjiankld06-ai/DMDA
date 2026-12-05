package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.LedgerTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface LedgerTemplateRepository extends JpaRepository<LedgerTemplate, Long> {
    Optional<LedgerTemplate> findByTemplateCode(String templateCode);
}
