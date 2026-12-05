package com.example.equipment.ledger.repository;

import com.example.equipment.ledger.entity.LedgerRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LedgerRuleRepository extends JpaRepository<LedgerRule, Long> {
    List<LedgerRule> findByTemplateCodeAndEnabled(String templateCode, Integer enabled);

    List<LedgerRule> findByTemplateCodeOrderByFieldNameAsc(String templateCode);
}
