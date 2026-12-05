package com.example.equipment.rulepack.repository;

import com.example.equipment.rulepack.entity.RulePackSpecial;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RulePackSpecialRepository extends JpaRepository<RulePackSpecial, Long> {
    List<RulePackSpecial> findByTemplateCodeAndEnabled(String templateCode, Integer enabled);
    List<RulePackSpecial> findByTemplateCode(String templateCode);
}
