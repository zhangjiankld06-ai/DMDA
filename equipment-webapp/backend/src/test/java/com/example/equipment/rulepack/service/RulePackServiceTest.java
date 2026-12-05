package com.example.equipment.rulepack.service;

import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.repository.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class RulePackServiceTest {

    @Test
    void evictAlsoRefreshesTheAllFieldNamesUsedForHeaderDetection() {
        RulePackFieldRepository fields = mock(RulePackFieldRepository.class);
        when(fields.findAll()).thenReturn(
                List.of(field("旧字段")),
                List.of(field("旧字段"), field("实际检修开始日期")));
        RulePackService service = new RulePackService(
                mock(RulePackTemplateRepository.class), fields,
                mock(RulePackDictRepository.class), mock(RulePackRelationRepository.class),
                mock(RulePackConditionRepository.class), mock(RulePackSpecialRepository.class),
                mock(RulePackGlobalRepository.class));

        Set<String> before = service.allFieldNames();
        service.evict("YWJC-JX-02");
        Set<String> after = service.allFieldNames();

        assertTrue(before.contains("旧字段"));
        assertTrue(after.contains("实际检修开始日期"), "新模板字段必须立即可用于表头定位");
    }

    private RulePackField field(String name) {
        RulePackField field = new RulePackField();
        field.setName(name);
        field.setNameNorm(name);
        return field;
    }
}
