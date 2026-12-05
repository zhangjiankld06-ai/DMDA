package com.example.equipment.rulepack.repository;

import com.example.equipment.rulepack.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RulePackTemplateRepository extends JpaRepository<RulePackTemplate, Long> {
    Optional<RulePackTemplate> findByTemplateCode(String templateCode);
    List<RulePackTemplate> findAllByOrderByCategoryAscTemplateCodeAsc();
}
