package com.example.equipment.rulepack.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 规则包特殊规则（如组合唯一） */
@Data
@Entity
@Table(name = "rule_pack_special")
public class RulePackSpecial {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "template_code")
    private String templateCode;

    @Column(name = "rule_type")
    private String ruleType;

    @Column(name = "params_json")
    private String paramsJson;

    private Integer enabled;
}
