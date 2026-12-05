package com.example.equipment.rulepack.service;

import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LedgerTableServiceTest {

    @Test
    void doesNotCreateFormalColumnsForCollectionOnlyFields() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RulePackService packs = mock(RulePackService.class);
        RulePackService.Pack pack = new RulePackService.Pack();
        pack.template = new RulePackTemplate();
        pack.template.setTemplateCode("YWJC-JX-02");
        pack.template.setTemplateName("检维修历史记录（非工单版）");
        pack.fields.add(field("设备编码", "f2", 2));
        pack.fields.add(field("备注", "f13", 13));
        pack.excludedFields.add("备注");
        when(packs.pack("YWJC-JX-02")).thenReturn(pack);
        LedgerTableService service = new LedgerTableService(jdbc, packs);

        service.ensureTable("YWJC-JX-02");

        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc).execute(ddl.capture());
        assertTrue(ddl.getValue().contains("`f2`"));
        assertFalse(ddl.getValue().contains("`f13`"), "备注只作采集辅助，不得生成正式专表列");
    }

    @Test
    @SuppressWarnings("unchecked")
    void supportsWorkContentUpToFiveThousandCharactersWithoutTruncation() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RulePackService packs = mock(RulePackService.class);
        RulePackService.Pack pack = new RulePackService.Pack();
        pack.template = new RulePackTemplate();
        pack.template.setTemplateCode("YWJC-JX-02");
        pack.template.setTemplateName("检维修历史记录（非工单版）");
        RulePackField work = field("主要工作内容", "f11", 11);
        work.setMaxLength(5000);
        pack.fields.add(work);
        when(packs.pack("YWJC-JX-02")).thenReturn(pack);
        LedgerTableService service = new LedgerTableService(jdbc, packs);
        String content = "检".repeat(5000);

        int written = service.importRows(88L, "YWJC-JX-02", List.of(
                Map.of("主要工作内容", content, "__row_no__", "6")));

        assertEquals(1, written);
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc).execute(ddl.capture());
        assertTrue(ddl.getValue().contains("TEXT"), "5000字内容不能使用 VARCHAR(2000)");
        ArgumentCaptor<List<Object[]>> args = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(anyString(), args.capture());
        assertEquals(content, args.getValue().get(0)[5]);
    }

    @Test
    void recordsDoNotExposeCollectionOnlyFieldsAsBlankColumns() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RulePackService packs = mock(RulePackService.class);
        RulePackService.Pack pack = new RulePackService.Pack();
        pack.template = new RulePackTemplate();
        pack.template.setTemplateCode("YWJC-JX-02");
        pack.fields.add(field("设备编码", "f2", 2));
        pack.fields.add(field("备注", "f13", 13));
        pack.excludedFields.add("备注");
        when(packs.pack("YWJC-JX-02")).thenReturn(pack);
        when(jdbc.queryForObject(contains("information_schema.tables"), eq(Integer.class), eq("tpl_ywjc_jx_02"))).thenReturn(1);
        when(jdbc.queryForObject(contains("SELECT COUNT(*) FROM"), eq(Long.class))).thenReturn(0L);
        when(jdbc.queryForList(contains("SELECT * FROM"))).thenReturn(List.of());
        LedgerTableService service = new LedgerTableService(jdbc, packs);

        Map<String, Object> records = service.records("YWJC-JX-02", 1, 20);

        assertEquals(List.of("设备编码"), records.get("fields"));
    }

    private RulePackField field(String name, String column, int sort) {
        RulePackField field = new RulePackField();
        field.setName(name);
        field.setNameNorm(name);
        field.setColumnName(column);
        field.setSortNo(sort);
        field.setDataType("text");
        field.setMaxLength(255);
        field.setEnabled(1);
        return field;
    }
}
