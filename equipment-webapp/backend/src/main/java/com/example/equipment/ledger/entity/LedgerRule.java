package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 字段校验规则：模板 × 字段 × 规则类型 × 参数 */
@Data
@Entity
@Table(name = "ledger_rule")
public class LedgerRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "template_code")
    private String templateCode;

    /** 标准字段名（中文），如「设备编码」 */
    @Column(name = "field_name")
    private String fieldName;

    /** required / length / type / regex / dict / duplicate / date_order / range */
    @Column(name = "rule_type")
    private String ruleType;

    /** 规则参数：长度上限、字典值、正则表达式等 */
    @Column(name = "rule_param")
    private String ruleParam;

    /** 严重 / 一般 / 改进建议 */
    private String severity;

    /** 问题描述 */
    private String message;

    private Integer enabled;
}
