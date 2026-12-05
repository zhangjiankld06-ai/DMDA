package com.example.equipment.rulepack.repository;

import com.example.equipment.rulepack.entity.RulePackGlobal;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RulePackGlobalRepository extends JpaRepository<RulePackGlobal, Long> {
    Optional<RulePackGlobal> findByRuleKey(String ruleKey);
}
