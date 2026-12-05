package com.example.equipment.ledger.service;

import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.service.RulePackService;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 自动标准化：只修明确的格式问题，每处修改留痕，拿不准的不动 */
class StandardizeServiceTest {

    private final StandardizeService service = new StandardizeService();

    private RulePackField field(String name, String type) {
        RulePackField f = new RulePackField();
        f.setNameNorm(name);
        f.setDataType(type);
        return f;
    }

    private RulePackService.Pack pack() {
        RulePackService.Pack p = new RulePackService.Pack();
        p.fields.add(field("设备编码", "code"));
        p.fields.add(field("检修类别", "dictionary"));
        p.fields.add(field("实际检修开始日期", "date"));
        p.fields.add(field("购置金额", "number"));
        p.fields.add(field("数量", "integer"));
        p.fields.add(field("设备名称", "text"));
        p.fields.add(field("主要工作内容", "text"));
        p.dictByField.put("检修类别", new LinkedHashSet<>(List.of("预防性维修", "故障类维修", "预知性维修")));
        p.blankEquivalents.addAll(List.of("-", "/", "无", "暂无", "N/A", "NULL"));
        return p;
    }

    private Map<String, String> row() {
        Map<String, String> r = new LinkedHashMap<>();
        r.put("__row_no__", "6");
        r.put("设备编码", "１００００１４");
        r.put("检修类别", " 预防性维修 ");
        r.put("实际检修开始日期", "2026/1/2");
        r.put("购置金额", "12,345.00");
        r.put("数量", "3.0");
        r.put("设备名称", "  常压炉   F101 ");
        r.put("主要工作内容", "更换机械密封\r\n检查轴承");
        return r;
    }

    @Test
    void cleansCommonFormatsAndKeepsEveryChangeTraceable() {
        List<Map<String, String>> rows = new ArrayList<>();
        rows.add(row());
        StandardizeService.Result result = service.apply(rows, pack());
        Map<String, String> r = rows.get(0);

        assertEquals("1000014", r.get("设备编码"), "编码全角数字应转半角");
        assertEquals("预防性维修", r.get("检修类别"), "字典值首尾空格应清掉");
        assertEquals("2026-01-02", r.get("实际检修开始日期"), "斜杠日期应统一");
        assertEquals("12345.00", r.get("购置金额"), "数字千分位应去掉");
        assertEquals("3", r.get("数量"), "整数应去掉无意义的 .0");
        assertEquals("常压炉 F101", r.get("设备名称"), "短文本连续空白应合成一个空格");
        assertEquals("更换机械密封\n检查轴承", r.get("主要工作内容"), "长文本换行应保留，只统一换行符");
        assertEquals(7, result.changes.size(), "每个被修改的字段都必须有留痕");
        assertTrue(result.changes.stream().allMatch(c -> c.rowNo == 6 && c.before != null && c.after != null && c.rule != null));
    }

    @Test
    void normalizesMoreDateFormsButDoesNotInventInvalidDates() {
        assertEquals("2024-01-01", StandardizeService.normalizeDate("45292"), "Excel 日期序列数");
        assertEquals("2026-01-02", StandardizeService.normalizeDate("20260102"), "YYYYMMDD");
        assertEquals("2026-01-02", StandardizeService.normalizeDate("2026年1月2日"), "中文日期");
        assertEquals("2026-01-02", StandardizeService.normalizeDate("2026-1-2 08:30:00"), "日期时间只保留日期");
        assertEquals("2026-02-30", StandardizeService.normalizeDate("2026-02-30"), "不存在的日期不能擅自修正，应保留给校验提示");
        assertEquals("不是日期", StandardizeService.normalizeDate("不是日期"), "识别不了的原样保留");
    }

    @Test
    void alignsDictionaryOnlyWhenThereIsExactlyOneStandardValue() {
        RulePackService.Pack p = pack();
        p.dictByField.put("检修类别", new LinkedHashSet<>(List.of("吉化（揭阳）分公司", "其他")));

        Map<String, String> r = new LinkedHashMap<>();
        r.put("检修类别", "吉化(揭阳)分公司");
        List<Map<String, String>> rows = new ArrayList<>();
        rows.add(r);
        service.apply(rows, p);
        assertEquals("吉化（揭阳）分公司", r.get("检修类别"), "全半角括号差异应对齐到标准字典值");

        // 两个标准值规范化后相同：有歧义，不能替用户拍板
        p.dictByField.put("检修类别", new LinkedHashSet<>(List.of("A B", "AB")));
        r.put("检修类别", "a b");
        StandardizeService.Result result = service.apply(rows, p);
        assertEquals("a b", r.get("检修类别"), "规范化后有歧义时必须保留原值");
        assertTrue(result.changes.isEmpty());
    }

    @Test
    void convertsBlankMarkersToEmptyAndLeavesRealBusinessValuesAlone() {
        Map<String, String> r = new LinkedHashMap<>();
        r.put("设备编码", "N/A");
        r.put("设备名称", "正常设备");
        List<Map<String, String>> rows = new ArrayList<>();
        rows.add(r);
        StandardizeService.Result result = service.apply(rows, pack());
        assertEquals("", r.get("设备编码"));
        assertEquals("正常设备", r.get("设备名称"));
        assertEquals(1, result.changes.size());
        assertEquals("blank", result.changes.get(0).rule);
    }

    @Test
    void onlyRemovesCommasFromUnambiguousThousandsGroups() {
        RulePackService.Pack p = pack();
        Map<String, String> r = new LinkedHashMap<>();
        r.put("购置金额", "12,345.00");
        r.put("数量", "12,34");
        List<Map<String, String>> rows = new ArrayList<>();
        rows.add(r);
        StandardizeService.Result result = service.apply(rows, p);
        assertEquals("12345.00", r.get("购置金额"));
        assertEquals("12,34", r.get("数量"), "不规范分组有歧义，不能擅自变成 1234");
        assertEquals(1, result.changes.size());
    }

    @Test
    void spaceAndIsoDateTimesSurviveTheCompleteStandardizationPipeline() {
        Map<String, String> r = new LinkedHashMap<>();
        r.put("实际检修开始日期", "2026-1-2 08:30:00");
        r.put("__row_no__", "6");
        Map<String, String> iso = new LinkedHashMap<>();
        iso.put("实际检修开始日期", "2026-01-02T08:30:00");
        iso.put("__row_no__", "7");
        List<Map<String, String>> rows = new ArrayList<>();
        rows.add(r);
        rows.add(iso);

        StandardizeService.Result result = service.apply(rows, pack());

        assertEquals("2026-01-02", r.get("实际检修开始日期"), "空白分隔的日期时间只保留日期");
        assertEquals("2026-01-02", iso.get("实际检修开始日期"), "ISO T 分隔的日期时间同样只保留日期");
        assertTrue(result.changes.stream().anyMatch(c -> c.rowNo == 7 && "date".equals(c.rule)),
                "ISO 日期时间的自动修正必须留痕");
    }

    @Test
    void emptyRowsAndNullValuesAreSafe() {
        StandardizeService.Result result = service.apply(new ArrayList<>(), pack());
        assertTrue(result.changes.isEmpty());
        Map<String, String> r = new LinkedHashMap<>();
        r.put("设备名称", null);
        List<Map<String, String>> rows = new ArrayList<>();
        rows.add(r);
        assertDoesNotThrow(() -> service.apply(rows, pack()));
        assertEquals("", r.get("设备名称"));
    }
}
