package com.example.equipment.rulepack.repository;

import com.example.equipment.rulepack.entity.RulePackCondition;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RulePackConditionRepository extends JpaRepository<RulePackCondition, Long> {
    List<RulePackCondition> findByTemplateCodeAndEnabled(String templateCode, Integer enabled);
    List<RulePackCondition> findByTemplateCode(String templateCode);
}
