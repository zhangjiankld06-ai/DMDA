package com.example.equipment.rulepack.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 规则包字典值 */
@Data
@Entity
@Table(name = "rule_pack_dict")
public class RulePackDict {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "template_code")
    private String templateCode;

    @Column(name = "field_uid")
    private String fieldUid;

    @Column(name = "field_name")
    private String fieldName;

    @Column(name = "allowed_value")
    private String allowedValue;

    private String note;

    private Integer enabled;
}
