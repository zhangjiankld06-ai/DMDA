package com.example.equipment.rulepack.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RefValueServiceTest {

    @Test
    void returnsOneEquipmentRecordKeyedByChineseFieldNames() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("FROM equipment"), eq("EQ001"))).thenReturn(List.of(
                Map.of("设备编码", "EQ001", "设备位号", "TAG-A", "设备名称", "泵A", "功能位置编码", "FL-A")));
        RefValueService service = new RefValueService(jdbc);

        Map<String, String> record = service.equipmentRecord("EQ001");

        assertNotNull(record);
        assertEquals("TAG-A", record.get("设备位号"));
        assertEquals("泵A", record.get("设备名称"));
        assertEquals("FL-A", record.get("功能位置编码"));
    }

    @Test
    void returnsNullWhenEquipmentCodeDoesNotExist() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq("MISSING"))).thenReturn(List.of());
        RefValueService service = new RefValueService(jdbc);

        assertNull(service.equipmentRecord("MISSING"));
    }
}
