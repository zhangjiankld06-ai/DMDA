package com.example.equipment.rulepack.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 规则包模板 */
@Data
@Entity
@Table(name = "rule_pack_template")
public class RulePackTemplate {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "template_code", unique = true)
    private String templateCode;

    @Column(name = "template_name")
    private String templateName;

    private String category;

    @Column(name = "default_sheet")
    private String defaultSheet;

    @Column(name = "header_row")
    private Integer headerRow;

    @Column(name = "data_start_row")
    private Integer dataStartRow;

    @Column(name = "field_count")
    private Integer fieldCount;

    @Column(name = "dict_count")
    private Integer dictCount;

    @Column(name = "relation_count")
    private Integer relationCount;

    @Column(name = "condition_count")
    private Integer conditionCount;

    @Column(name = "special_count")
    private Integer specialCount;

    @Column(name = "source_id")
    private String sourceId;
}
