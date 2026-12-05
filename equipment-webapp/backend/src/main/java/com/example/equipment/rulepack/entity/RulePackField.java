package com.example.equipment.rulepack.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 规则包字段（607 个） */
@Data
@Entity
@Table(name = "rule_pack_field")
public class RulePackField {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "field_uid")
    private String fieldUid;

    @Column(name = "template_code")
    private String templateCode;

    /** 原始字段名（必填带 * 后缀） */
    private String name;

    /** 规范字段名（去 *） */
    @Column(name = "name_norm")
    private String nameNorm;

    /** text / code / number / integer / date / dictionary */
    @Column(name = "data_type")
    private String dataType;

    private Integer required;

    @Column(name = "unique_flag")
    private Integer uniqueFlag;

    @Column(name = "max_length")
    private Integer maxLength;

    private String regex;

    @Column(name = "allow_multiple")
    private Integer allowMultiple;

    @Column(name = "multiple_separators")
    private String multipleSeparators;

    @Column(name = "blank_equivalents")
    private String blankEquivalents;

    @Column(name = "format_rule")
    private String formatRule;

    @Column(name = "rule_description")
    private String ruleDescription;

    @Column(name = "field_description")
    private String fieldDescription;

    private Integer enabled;

    @Column(name = "sort_no")
    private Integer sortNo;

    /** 专表列名（f + 序号），用于每类台账一张专表 */
    @Column(name = "column_name")
    private String columnName;
}
