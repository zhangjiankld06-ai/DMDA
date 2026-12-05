package com.example.equipment.rulepack.repository;

import com.example.equipment.rulepack.entity.RulePackDict;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RulePackDictRepository extends JpaRepository<RulePackDict, Long> {
    List<RulePackDict> findByTemplateCodeAndEnabled(String templateCode, Integer enabled);
    List<RulePackDict> findByTemplateCodeAndFieldName(String templateCode, String fieldName);
    long countByTemplateCode(String templateCode);
}
