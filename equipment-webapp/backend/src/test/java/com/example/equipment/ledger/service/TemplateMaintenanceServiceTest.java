package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.TemplateChangeLog;
import com.example.equipment.ledger.repository.TemplateChangeLogRepository;
import com.example.equipment.rulepack.entity.RulePackDict;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackRelation;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import com.example.equipment.rulepack.repository.RulePackConditionRepository;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackRelationRepository;
import com.example.equipment.rulepack.repository.RulePackSpecialRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TemplateMaintenanceServiceTest {

    private final RulePackTemplateRepository templateRepo = mock(RulePackTemplateRepository.class);
    private final RulePackFieldRepository fieldRepo = mock(RulePackFieldRepository.class);
    private final RulePackDictRepository dictRepo = mock(RulePackDictRepository.class);
    private final RulePackRelationRepository relationRepo = mock(RulePackRelationRepository.class);
    private final RulePackConditionRepository conditionRepo = mock(RulePackConditionRepository.class);
    private final RulePackSpecialRepository specialRepo = mock(RulePackSpecialRepository.class);
    private final TemplateChangeLogRepository changeRepo = mock(TemplateChangeLogRepository.class);
    private final RulePackService rulePackService = mock(RulePackService.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void fieldPatchUpdatesAllowedPropertiesAndPersistsBeforeAfterAudit() throws Exception {
        RulePackTemplate template = template("T-1");
        RulePackField field = field(11L, "T-1", "设备编码");
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template));
        when(fieldRepo.findById(11L)).thenReturn(Optional.of(field));
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "field");
        patch.put("fieldId", 11L);
        patch.put("dataType", "code");
        patch.put("required", true);
        patch.put("maxLength", 50);
        patch.put("regex", "^[A-Z0-9-]+$");
        patch.put("ruleDescription", "设备编码规则");
        patch.put("fieldDescription", "企业内唯一编码");

        Map<String, Object> result = service().apply("T-1", List.of(patch), "pool");

        assertEquals(6, result.get("changeCount"), "六个字段属性分别形成一条前后差异");
        assertEquals("code", field.getDataType());
        assertEquals(1, field.getRequired());
        assertEquals("设备编码*", field.getName());
        assertEquals("设备编码", field.getNameNorm(), "维护链路不得改字段名");
        assertEquals(50, field.getMaxLength());
        ArgumentCaptor<TemplateChangeLog> audit = ArgumentCaptor.forClass(TemplateChangeLog.class);
        verify(changeRepo).save(audit.capture());
        assertEquals("T-1", audit.getValue().getTemplateCode());
        assertEquals("pool", audit.getValue().getSource());
        assertNotNull(audit.getValue().getCreatedAt());
        String diffJson = audit.getValue().getDiffJson();
        assertTrue(diffJson.contains("\"before\":false"));
        assertTrue(diffJson.contains("\"after\":true"));
        assertTrue(diffJson.contains("设备编码"));
        verify(rulePackService).evict("T-1");
    }

    @Test
    void previewHasNoWriteSideEffects() {
        RulePackTemplate template = template("T-1");
        RulePackField field = field(11L, "T-1", "设备编码");
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template));
        when(fieldRepo.findById(11L)).thenReturn(Optional.of(field));
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "field");
        patch.put("fieldId", 11L);
        patch.put("required", true);

        Map<String, Object> preview = service().preview("T-1", List.of(patch));

        assertEquals(1, preview.get("changeCount"));
        assertEquals(0, field.getRequired(), "预览不得修改实体，否则确认前可能被 JPA 自动刷新");
        verify(fieldRepo, never()).save(any());
        verify(changeRepo, never()).save(any());
        verify(rulePackService, never()).evict(any());
    }

    @Test
    void rejectsFieldOwnedByAnotherTemplateWithoutWritingAudit() {
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template("T-1")));
        when(fieldRepo.findById(11L)).thenReturn(Optional.of(field(11L, "T-2", "设备编码")));
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "field");
        patch.put("fieldId", 11L);
        patch.put("required", true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service().apply("T-1", List.of(patch), "agent"));

        assertTrue(error.getMessage().contains("不属于当前模板"));
        verify(fieldRepo, never()).save(any());
        verify(changeRepo, never()).save(any());
    }

    @Test
    void rejectsFieldRenameAndTemplateCodeMutation() {
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template("T-1")));
        when(fieldRepo.findById(11L)).thenReturn(Optional.of(field(11L, "T-1", "设备编码")));
        Map<String, Object> fieldRename = new LinkedHashMap<>();
        fieldRename.put("type", "field");
        fieldRename.put("fieldId", 11L);
        fieldRename.put("name", "新字段名");
        Map<String, Object> codeRename = new LinkedHashMap<>();
        codeRename.put("type", "template");
        codeRename.put("templateCode", "T-2");

        assertThrows(IllegalArgumentException.class,
                () -> service().preview("T-1", List.of(fieldRename)));
        assertThrows(IllegalArgumentException.class,
                () -> service().preview("T-1", List.of(codeRename)));
        verify(changeRepo, never()).save(any());
    }

    @Test
    void nullMaxLengthClearsThePreviousLimit() {
        RulePackField field = field(11L, "T-1", "设备编码");
        field.setMaxLength(30);
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template("T-1")));
        when(fieldRepo.findById(11L)).thenReturn(Optional.of(field));
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "field");
        patch.put("fieldId", 11L);
        patch.put("maxLength", null);

        service().apply("T-1", List.of(patch), "pool");

        assertNull(field.getMaxLength());
    }

    @Test
    void dictionaryAddRefreshesTemplateCountAndAudit() {
        RulePackTemplate template = template("T-1");
        template.setDictCount(2);
        RulePackField field = field(11L, "T-1", "设备状态");
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template));
        when(fieldRepo.findByTemplateCodeOrderBySortNoAsc("T-1")).thenReturn(List.of(field));
        when(dictRepo.findByTemplateCodeAndFieldName("T-1", "设备状态")).thenReturn(new ArrayList<>());
        when(dictRepo.countByTemplateCode("T-1")).thenReturn(3L);
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "dict_add");
        patch.put("fieldName", "设备状态");
        patch.put("value", "投用");

        service().apply("T-1", List.of(patch), "pool");

        ArgumentCaptor<RulePackDict> saved = ArgumentCaptor.forClass(RulePackDict.class);
        verify(dictRepo).save(saved.capture());
        assertEquals("T-1", saved.getValue().getTemplateCode());
        assertEquals("设备状态", saved.getValue().getFieldName());
        assertEquals("投用", saved.getValue().getAllowedValue());
        assertEquals(3, template.getDictCount());
        verify(changeRepo).save(any(TemplateChangeLog.class));
    }

    @Test
    void ruleConfigIncludesDisabledRulesAndToggleChecksOwnership() {
        RulePackRelation disabled = new RulePackRelation();
        disabled.setId(7L);
        disabled.setTemplateCode("T-1");
        disabled.setCurrentFieldName("设备编码");
        disabled.setEnabled(0);
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template("T-1")));
        when(relationRepo.findByTemplateCode("T-1")).thenReturn(List.of(disabled));
        when(conditionRepo.findByTemplateCode("T-1")).thenReturn(List.of());
        when(specialRepo.findByTemplateCode("T-1")).thenReturn(List.of());
        when(relationRepo.findById(7L)).thenReturn(Optional.of(disabled));

        Map<String, Object> config = service().ruleConfig("T-1");
        @SuppressWarnings("unchecked")
        List<RulePackRelation> relations = (List<RulePackRelation>) config.get("relations");
        assertEquals(1, relations.size(), "已停用规则也必须能在维护界面重新启用");
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "rule_enabled");
        patch.put("ruleType", "relation");
        patch.put("ruleId", 7L);
        patch.put("enabled", true);
        service().apply("T-1", List.of(patch), "agent");

        assertEquals(1, disabled.getEnabled());
        verify(relationRepo).save(disabled);
    }

    @Test
    void applyPersistsTheSameTrimmedDataTypeShownInPreview() {
        RulePackField field = field(11L, "T-1", "设备编码");
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template("T-1")));
        when(fieldRepo.findById(11L)).thenReturn(Optional.of(field));
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "field");
        patch.put("fieldId", 11L);
        patch.put("dataType", " code ");

        Map<String, Object> preview = service().preview("T-1", List.of(patch));
        service().apply("T-1", List.of(patch), "pool");

        assertEquals("code", field.getDataType());
        String json = mapper.valueToTree(preview.get("changes")).toString();
        assertTrue(json.contains("\"after\":\"code\""));
    }

    @Test
    void dictionaryDeleteRechecksOwnershipAtTheActualWrite() {
        RulePackDict owner = new RulePackDict();
        owner.setId(21L);
        owner.setTemplateCode("T-1");
        owner.setFieldName("设备状态");
        owner.setAllowedValue("投用");
        owner.setEnabled(1);
        RulePackDict switched = new RulePackDict();
        switched.setId(21L);
        switched.setTemplateCode("T-2");
        switched.setFieldName("设备状态");
        switched.setAllowedValue("投用");
        when(templateRepo.findByTemplateCode("T-1")).thenReturn(Optional.of(template("T-1")));
        when(dictRepo.findById(21L)).thenReturn(Optional.of(owner), Optional.of(switched));
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("type", "dict_delete");
        patch.put("dictId", 21L);

        assertThrows(IllegalArgumentException.class,
                () -> service().apply("T-1", List.of(patch), "pool"));
        verify(dictRepo, never()).delete(any());
        verify(changeRepo, never()).save(any());
    }

    private TemplateMaintenanceService service() {
        return new TemplateMaintenanceService(templateRepo, fieldRepo, dictRepo,
                relationRepo, conditionRepo, specialRepo, changeRepo, rulePackService);
    }

    private RulePackTemplate template(String code) {
        RulePackTemplate t = new RulePackTemplate();
        t.setTemplateCode(code);
        t.setTemplateName("测试模板");
        t.setCategory("测试");
        t.setDictCount(0);
        return t;
    }

    private RulePackField field(Long id, String code, String name) {
        RulePackField f = new RulePackField();
        f.setId(id);
        f.setFieldUid("uid-" + id);
        f.setTemplateCode(code);
        f.setName(name);
        f.setNameNorm(name);
        f.setDataType("text");
        f.setRequired(0);
        f.setEnabled(1);
        return f;
    }
}
