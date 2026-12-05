package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 校验问题明细 */
@Data
@Entity
@Table(name = "staging_issue")
public class StagingIssue {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_id")
    private Long batchId;

    @Column(name = "row_no")
    private Integer rowNo;

    @Column(name = "field_name")
    private String fieldName;

    @Column(name = "rule_type")
    private String ruleType;

    private String severity;

    private String message;

    @Column(name = "current_value")
    private String currentValue;
}
