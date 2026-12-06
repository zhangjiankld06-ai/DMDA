package com.example.equipment.knowledge.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/** 手工案例只能提交业务正文和可验证的文档来源，不能指定内部业务来源或审核字段。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record KnowledgeCaseCreateRequest(
        String equipmentType,
        BigDecimal equipmentId,
        String title,
        String symptom,
        String faultPart,
        String cause,
        String inspectionProcess,
        String action,
        String repairResult,
        BigDecimal sourceDocumentId,
        BigDecimal sourcePageNo) {
}
