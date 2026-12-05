package com.example.equipment.rulepack.service;

import com.example.equipment.ledger.entity.StagingIssue;
import com.example.equipment.rulepack.entity.RulePackCondition;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackRelation;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuleEngineV2Test {

    @Test
    void rejectsEndDateEarlierThanStartDate() {
        RulePackService.Pack pack = pack();
        RulePackCondition condition = new RulePackCondition();
        condition.setConditionFieldName("实际检修结束日期");
        condition.setRelation("not_empty");
        condition.setTargetFieldName("实际检修结束日期");
        condition.setAction("greater_than_or_equal_field");
        condition.setComparisonFieldName("实际检修开始日期");
        condition.setDescription("实际检修结束日期不得早于实际检修开始日期");
        condition.setEnabled(1);
        pack.conditions.add(condition);
        RuleEngineV2 engine = engine(pack, mock(RefValueService.class));

        RuleEngineV2.Result result = engine.validate(99L, List.of(
                        Map.of("实际检修开始日期", "2026-11-10", "实际检修结束日期", "2026-11-09", "__row_no__", "6"),
                        Map.of("实际检修开始日期", "2026-11-10", "实际检修结束日期", "2026-11-10", "__row_no__", "7")),
                "YWJC-JX-02", List.of("实际检修开始日期", "实际检修结束日期"));

        assertEquals(1, result.issues.size());
        StagingIssue issue = result.issues.get(0);
        assertEquals(6, issue.getRowNo());
        assertEquals("cross_field", issue.getRuleType());
        assertTrue(issue.getMessage().contains("2026-11-09"));
        assertTrue(issue.getMessage().contains("2026-11-10"));
    }

    @Test
    void checksOptionalEquipmentAttributesAgainstTheSameEquipmentCode() {
        RulePackService.Pack pack = pack();
        RulePackRelation relation = new RulePackRelation();
        relation.setRelationType("equipment_consistency");
        relation.setCurrentFieldName("设备位号");
        relation.setTargetFieldName("设备位号");
        relation.setTargetTemplateCode("SBZSJ-02");
        relation.setEnabled(1);
        pack.relations.add(relation);
        RefValueService refs = mock(RefValueService.class);
        when(refs.equipmentRecord("EQ001")).thenReturn(Map.of(
                "设备编码", "EQ001", "设备位号", "TAG-A", "设备名称", "泵A", "功能位置编码", "FL-A"));
        RuleEngineV2 engine = engine(pack, refs);

        RuleEngineV2.Result result = engine.validate(100L, List.of(
                        Map.of("设备编码", "EQ001", "设备位号", "TAG-WRONG", "__row_no__", "6"),
                        Map.of("设备编码", "EQ001", "设备位号", "TAG-A", "__row_no__", "7"),
                        Map.of("设备编码", "EQ001", "设备位号", "", "__row_no__", "8")),
                "YWJC-JX-02", List.of("设备编码", "设备位号"));

        assertEquals(1, result.issues.size());
        StagingIssue issue = result.issues.get(0);
        assertEquals(6, issue.getRowNo());
        assertEquals("equipment_consistency", issue.getRuleType());
        assertTrue(issue.getMessage().contains("EQ001"));
        assertTrue(issue.getMessage().contains("TAG-A"));
    }

    private RuleEngineV2 engine(RulePackService.Pack pack, RefValueService refs) {
        RulePackService packs = mock(RulePackService.class);
        when(packs.pack("YWJC-JX-02")).thenReturn(pack);
        return new RuleEngineV2(packs, refs);
    }

    private RulePackService.Pack pack() {
        RulePackService.Pack pack = new RulePackService.Pack();
        pack.template = new RulePackTemplate();
        pack.template.setTemplateCode("YWJC-JX-02");
        pack.fields.add(field("设备编码", "code"));
        pack.fields.add(field("设备位号", "code"));
        pack.fields.add(field("实际检修开始日期", "date"));
        pack.fields.add(field("实际检修结束日期", "date"));
        pack.forbidInnerWhitespace = false;
        return pack;
    }

    private RulePackField field(String name, String type) {
        RulePackField field = new RulePackField();
        field.setName(name);
        field.setNameNorm(name);
        field.setDataType(type);
        field.setRequired(0);
        field.setUniqueFlag(0);
        field.setAllowMultiple(0);
        field.setEnabled(1);
        return field;
    }
}
