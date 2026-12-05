package com.example.equipment.rulepack.repository;

import com.example.equipment.rulepack.entity.RulePackRelation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RulePackRelationRepository extends JpaRepository<RulePackRelation, Long> {
    List<RulePackRelation> findByTemplateCodeAndEnabled(String templateCode, Integer enabled);
    List<RulePackRelation> findByTemplateCode(String templateCode);
}
