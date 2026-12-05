package com.example.equipment.rulepack.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 规则包关联规则 */
@Data
@Entity
@Table(name = "rule_pack_relation")
public class RulePackRelation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "template_code")
    private String templateCode;

    @Column(name = "relation_type")
    private String relationType;

    @Column(name = "current_field_uid")
    private String currentFieldUid;

    @Column(name = "current_field_name")
    private String currentFieldName;

    @Column(name = "target_field_uid")
    private String targetFieldUid;

    @Column(name = "target_field_name")
    private String targetFieldName;

    @Column(name = "target_template_code")
    private String targetTemplateCode;

    @Column(name = "required_flag")
    private Integer requiredFlag;

    private String description;

    private Integer enabled;
}
