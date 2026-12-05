package com.example.equipment.rulepack.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 参考主数据服务：为「关联校验」（reference）提供值域
 *
 * 数据来源：
 * 1. ref_value 表（用户导入的参考数据，优先）
 * 2. 现有设备主数据表的去重值（作为兜底：功能位置、设备分类、成本中心等）
 *
 * 没有值域时，关联规则标记为「未校验」，不误报。
 */
@Service
@RequiredArgsConstructor
public class RefValueService {

    private final JdbcTemplate jdbc;

    /** 中文域 → 允许值集合 */
    private final Map<String, Set<String>> cache = new ConcurrentHashMap<>();
    private volatile long loadedAt = 0;
    private static final long TTL_MS = 10 * 60 * 1000;

    /** 域 → equipment 表列名 */
    private static final Map<String, String> EQUIPMENT_COLUMNS = Map.of(
            "功能位置编码", "func_location_code",
            "设备分类编码", "category_code",
            "成本中心编码", "cost_center_code",
            "计划员组编码", "planner_group_code",
            "工厂区域编码", "plant_area_code",
            "设备编码", "equipment_code",
            "WBS编码", "wbs_code",
            "维修单位编码", "repair_unit_code"
    );

    /** 取某个域的允许值；null 表示没有可用参考数据 */
    public Set<String> domain(String fieldName) {
        refreshIfNeeded();
        Set<String> s = cache.get(fieldName);
        return (s == null || s.isEmpty()) ? null : s;
    }

    /** 按设备编码读取同一条设备主数据，用于跨字段一致性校验。 */
    public Map<String, String> equipmentRecord(String equipmentCode) {
        if (equipmentCode == null || equipmentCode.isBlank()) return null;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT equipment_code AS `设备编码`, tag_number AS `设备位号`, " +
                        "equipment_name AS `设备名称`, func_location_code AS `功能位置编码` " +
                        "FROM equipment WHERE equipment_code = ? LIMIT 1", equipmentCode.trim());
        if (rows.isEmpty()) return null;
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : rows.get(0).entrySet()) {
            result.put(e.getKey(), e.getValue() == null ? "" : String.valueOf(e.getValue()).trim());
        }
        return result;
    }

    private void refreshIfNeeded() {
        if (System.currentTimeMillis() - loadedAt < TTL_MS && !cache.isEmpty()) return;
        synchronized (this) {
            if (System.currentTimeMillis() - loadedAt < TTL_MS && !cache.isEmpty()) return;
            cache.clear();
            // 1. ref_value 表
            try {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT field_name, value FROM ref_value WHERE value IS NOT NULL AND value <> ''");
                for (Map<String, Object> r : rows) {
                    String f = String.valueOf(r.get("field_name"));
                    String v = String.valueOf(r.get("value")).trim();
                    cache.computeIfAbsent(f, k -> new LinkedHashSet<>()).add(v);
                }
            } catch (Exception ignored) {
            }
            // 2. equipment 表兜底（只补没有的域）
            for (Map.Entry<String, String> e : EQUIPMENT_COLUMNS.entrySet()) {
                if (cache.containsKey(e.getKey())) continue;
                try {
                    List<String> vals = jdbc.queryForList(
                            "SELECT DISTINCT " + e.getValue() + " FROM equipment WHERE " + e.getValue() + " IS NOT NULL AND " + e.getValue() + " <> ''",
                            String.class);
                    if (!vals.isEmpty()) {
                        Set<String> set = new LinkedHashSet<>();
                        for (String v : vals) set.add(v.trim());
                        cache.put(e.getKey(), set);
                    }
                } catch (Exception ignored) {
                }
            }
            loadedAt = System.currentTimeMillis();
        }
    }

    /** 域统计（给前端展示"哪些关联校验有参考数据"） */
    public Map<String, Integer> domainSizes() {
        refreshIfNeeded();
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : EQUIPMENT_COLUMNS.entrySet()) {
            Set<String> s = cache.get(e.getKey());
            m.put(e.getKey(), s == null ? 0 : s.size());
        }
        return m;
    }

    public void clear() {
        cache.clear();
        loadedAt = 0;
    }
}
