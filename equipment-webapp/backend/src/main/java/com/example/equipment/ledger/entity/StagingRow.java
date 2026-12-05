package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

/** 数据池中的一行：新数据永远先进这里，校验通过后才允许写正式表 */
@Data
@Entity
@Table(name = "staging_row")
public class StagingRow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_id")
    private Long batchId;

    /** 原 Excel 行号（便于对回原始文件） */
    @Column(name = "row_no")
    private Integer rowNo;

    /** 该行数据 JSON：{字段名: 值} */
    @Column(name = "data_json", columnDefinition = "TEXT")
    private String dataJson;

    /** ok / error */
    @Column(name = "check_status")
    private String checkStatus;

    @Column(name = "issue_count")
    private Integer issueCount;
}
