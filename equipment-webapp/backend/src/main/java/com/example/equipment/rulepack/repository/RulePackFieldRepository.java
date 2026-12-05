package com.example.equipment.rulepack.repository;

import com.example.equipment.rulepack.entity.RulePackField;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RulePackFieldRepository extends JpaRepository<RulePackField, Long> {
    List<RulePackField> findByTemplateCodeOrderBySortNoAsc(String templateCode);
    List<RulePackField> findByTemplateCodeAndEnabled(String templateCode, Integer enabled);
}
