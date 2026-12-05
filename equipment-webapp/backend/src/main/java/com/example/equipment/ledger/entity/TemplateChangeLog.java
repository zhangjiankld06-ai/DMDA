package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 模板维护审计：保存每次实际写入的字段级前后差异。 */
@Data
@Entity
@Table(name = "template_change_log")
public class TemplateChangeLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "template_code", nullable = false, length = 64)
    private String templateCode;

    @Column(name = "source", nullable = false, length = 16)
    private String source;

    @Column(name = "diff_json", columnDefinition = "TEXT", nullable = false)
    private String diffJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
