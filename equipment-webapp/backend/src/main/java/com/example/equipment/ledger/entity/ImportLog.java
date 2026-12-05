package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 导入留痕：每条入库/更新操作都可追溯 */
@Data
@Entity
@Table(name = "import_log")
public class ImportLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_id")
    private Long batchId;

    @Column(name = "row_no")
    private Integer rowNo;

    /** insert / update / skip */
    private String action;

    @Column(name = "equipment_code")
    private String equipmentCode;

    /** 字段级变更记录 JSON */
    @Column(name = "diff_json", columnDefinition = "TEXT")
    private String diffJson;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
