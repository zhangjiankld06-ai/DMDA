package com.example.equipment.rulepack.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 规则包条件规则 */
@Data
@Entity
@Table(name = "rule_pack_condition")
public class RulePackCondition {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "template_code")
    private String templateCode;

    @Column(name = "condition_field_uid")
    private String conditionFieldUid;

    @Column(name = "condition_field_name")
    private String conditionFieldName;

    private String relation;

    @Column(name = "condition_value")
    private String conditionValue;

    private String action;

    @Column(name = "target_field_uid")
    private String targetFieldUid;

    @Column(name = "target_field_name")
    private String targetFieldName;

    @Column(name = "comparison_field_uid")
    private String comparisonFieldUid;

    @Column(name = "comparison_field_name")
    private String comparisonFieldName;

    @Column(name = "comparison_value")
    private String comparisonValue;

    private String description;

    private Integer enabled;
}
