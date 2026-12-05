package com.example.equipment.rulepack.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 规则包全局规则 */
@Data
@Entity
@Table(name = "rule_pack_global")
public class RulePackGlobal {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_key", unique = true)
    private String ruleKey;

    @Column(name = "value_json")
    private String valueJson;

    private String description;
}
