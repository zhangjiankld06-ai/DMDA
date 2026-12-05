package com.example.equipment.rulepack.service;

import com.example.equipment.ledger.entity.StagingIssue;
import com.example.equipment.rulepack.entity.RulePackCondition;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackRelation;
import com.example.equipment.rulepack.entity.RulePackSpecial;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 规则包校验引擎 v2
 * 支持：required / unique / datatype / length / regex / enum(字典) / multivalue /
 *       conditional(条件) / cross_field(跨字段比较) / reference(关联) / composite_unique(组合唯一)
 * 严重级别：错误 / 警告 / 提示
 */
@Service
@RequiredArgsConstructor
public class RuleEngineV2 {

    private final RulePackService rulePackService;
    private final RefValueService refValueService;
    private final ObjectMapper mapper = new ObjectMapper();

    public static class Result {
        public List<StagingIssue> issues = new ArrayList<>();
        public int checkedRelations;
        public int uncheckedRelations;
        public List<String> notes = new ArrayList<>();
    }

    public Result validate(Long batchId, List<Map<String, String>> rows,
                           String templateCode, List<String> headers) {
        RulePackService.Pack pack = rulePackService.pack(templateCode);
        Result res = new Result();

        // ============ 预检：表头字段完整性 ============
        Set<String> headerSet = new LinkedHashSet<>();
        if (headers != null) {
            for (String h : headers) {
                if (h != null && !h.isBlank()) headerSet.add(norm(h));
            }
        }
        Set<String> tplFieldNames = new LinkedHashSet<>();
        for (RulePackField f : pack.fields) {
            if (f.getNameNorm() == null) continue;
            tplFieldNames.add(f.getNameNorm());
            boolean required = f.getRequired() != null && f.getRequired() == 1;
            if (required && !headerSet.isEmpty() && !headerSet.contains(f.getNameNorm())) {
                res.issues.add(issue(batchId, 0, f.getNameNorm(), "preflight",
                        pack.errorOnMissingFields ? "错误" : "警告",
                        "表头缺少必填字段「" + f.getNameNorm() + "」，该列所有行都会判为必填缺失", "（缺列）"));
            }
        }
        if (!headerSet.isEmpty()) {
            for (String h : headerSet) {
                if (!tplFieldNames.contains(h)) {
                    res.issues.add(issue(batchId, 0, h, "preflight",
                            pack.errorOnExtraFields ? "错误" : "警告",
                            "表头字段「" + h + "」不在模板「" + templateCode + "」的字段清单中，该列不会参与校验与入库", "（多余列）"));
                }
            }
        }

        // ============ 预计算：唯一索引 ============
        Map<String, List<Integer>> uniqueIndex = new LinkedHashMap<>();
        for (RulePackField f : pack.fields) {
            if (f.getUniqueFlag() == null || f.getUniqueFlag() != 1) continue;
            List<Integer> idx = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                if (!blank(rows.get(i).get(f.getNameNorm()), pack, f)) idx.add(i);
            }
            uniqueIndex.put(f.getNameNorm(), idx);
        }
        Map<String, Map<String, List<Integer>>> uniqueValueIndex = new LinkedHashMap<>();
        for (RulePackField f : pack.fields) {
            if (f.getUniqueFlag() == null || f.getUniqueFlag() != 1) continue;
            Map<String, List<Integer>> m = new LinkedHashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                String v = clean(rows.get(i).get(f.getNameNorm()), pack);
                if (v.isEmpty() || blank(v, pack, f)) continue;
                m.computeIfAbsent(v, k -> new ArrayList<>()).add(i);
            }
            uniqueValueIndex.put(f.getNameNorm(), m);
        }

        // ============ 预计算：组合唯一 ============
        List<Map<String, List<Integer>>> compositeIndex = new ArrayList<>();
        List<RulePackSpecial> compositeRules = new ArrayList<>();
        for (RulePackSpecial s : pack.specials) {
            if (!"composite_unique".equals(s.getRuleType())) continue;
            Map<String, Object> params = parseParams(s.getParamsJson());
            String groupUid = str(params.get("group_field_id"));
            String uniqueUid = str(params.get("unique_field_id"));
            RulePackField gf = pack.fieldByUid(groupUid);
            RulePackField uf = pack.fieldByUid(uniqueUid);
            if (gf == null || uf == null) continue;
            compositeRules.add(s);
            Map<String, List<Integer>> m = new LinkedHashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                String g = clean(rows.get(i).get(gf.getNameNorm()), pack);
                String u = clean(rows.get(i).get(uf.getNameNorm()), pack);
                if (u.isEmpty()) continue;
                m.computeIfAbsent(g + "||" + u, k -> new ArrayList<>()).add(i);
            }
            compositeIndex.add(m);
        }

        // ============ 逐行校验 ============
        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> row = rows.get(i);
            int rowNo = rowNo(row, i);

            for (RulePackField f : pack.fields) {
                String name = f.getNameNorm();
                if (name == null) continue;
                String raw = row.get(name);
                String value = clean(raw, pack);
                boolean isBlank = blank(raw, pack, f);

                // 必填
                if (f.getRequired() != null && f.getRequired() == 1 && isBlank) {
                    res.issues.add(issue(batchId, rowNo, name, "required", "错误",
                            "「" + name + "」为必填项，当前为空", "（空）"));
                    continue;
                }
                if (isBlank) continue;

                // 长度
                if (f.getMaxLength() != null && f.getMaxLength() > 0 && value.length() > f.getMaxLength()) {
                    res.issues.add(issue(batchId, rowNo, name, "length", "警告",
                            "「" + name + "」长度 " + value.length() + " 超过上限 " + f.getMaxLength()
                                    + "（当前值：" + brief(value) + "）", value));
                }

                // 数据类型
                if (!typeOk(value, f.getDataType())) {
                    res.issues.add(issue(batchId, rowNo, name, "datatype", "警告",
                            "「" + name + "」数据类型应为 " + typeCn(f.getDataType())
                                    + "（当前值：" + brief(value) + "）", value));
                }

                // 正则
                if (f.getRegex() != null && !f.getRegex().isBlank()) {
                    try {
                        if (!Pattern.compile(f.getRegex()).matcher(value).matches()) {
                            res.issues.add(issue(batchId, rowNo, name, "regex", "警告",
                                    "「" + name + "」格式不符（当前值：" + brief(value) + "，要求："
                                            + (f.getFormatRule() == null ? f.getRegex() : brief(f.getFormatRule())) + "）", value));
                        }
                    } catch (Exception ignored) {
                    }
                }

                // 内部空格
                if (pack.forbidInnerWhitespace && value.chars().anyMatch(Character::isWhitespace)) {
                    res.issues.add(issue(batchId, rowNo, name, "whitespace", "警告",
                            "「" + name + "」包含空格或换行（当前值：" + brief(value) + "）", value));
                }

                // 字典值（严格匹配）
                Set<String> allowed = pack.dictByField.get(name);
                if (allowed != null && !allowed.isEmpty()) {
                    if (!allowed.contains(value)) {
                        res.issues.add(issue(batchId, rowNo, name, "enum", "警告",
                                "「" + name + "」取值不在字典中（当前值：" + brief(value)
                                        + "，允许 " + allowed.size() + " 个值，如：" + sample(allowed, 3) + "）", value));
                    }
                }

                // 多值字段
                if (f.getAllowMultiple() != null && f.getAllowMultiple() == 1) {
                    for (String part : splitMulti(value, f)) {
                        String p = part.trim();
                        if (p.isEmpty()) continue;
                        if (f.getMaxLength() != null && f.getMaxLength() > 0 && p.length() > f.getMaxLength()) {
                            res.issues.add(issue(batchId, rowNo, name, "multivalue", "警告",
                                    "「" + name + "」多值项超长：" + brief(p), p));
                        }
                        if (f.getRegex() != null && !f.getRegex().isBlank()) {
                            try {
                                if (!Pattern.compile(f.getRegex()).matcher(p).matches()) {
                                    res.issues.add(issue(batchId, rowNo, name, "multivalue", "警告",
                                            "「" + name + "」多值项格式不符：" + brief(p), p));
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        if (allowed != null && !allowed.isEmpty() && !allowed.contains(p)) {
                            res.issues.add(issue(batchId, rowNo, name, "multivalue", "警告",
                                    "「" + name + "」多值项不在字典中：" + brief(p), p));
                        }
                    }
                }
            }

            // 唯一
            for (Map.Entry<String, Map<String, List<Integer>>> e : uniqueValueIndex.entrySet()) {
                String v = clean(row.get(e.getKey()), pack);
                if (v.isEmpty()) continue;
                List<Integer> hits = e.getValue().get(v);
                if (hits != null && hits.size() > 1) {
                    List<String> others = new ArrayList<>();
                    for (Integer o : hits) if (o != i) others.add(String.valueOf(rowNo(rows.get(o), o)));
                    if (!others.isEmpty()) {
                        res.issues.add(issue(batchId, rowNo, e.getKey(), "unique", "错误",
                                "「" + e.getKey() + "」必须唯一（当前值：" + brief(v)
                                        + "，与第 " + String.join("、", others) + " 行重复）", v));
                    }
                }
            }

            // 组合唯一
            for (int k = 0; k < compositeRules.size(); k++) {
                Map<String, Object> params = parseParams(compositeRules.get(k).getParamsJson());
                RulePackField gf = pack.fieldByUid(str(params.get("group_field_id")));
                RulePackField uf = pack.fieldByUid(str(params.get("unique_field_id")));
                if (gf == null || uf == null) continue;
                String g = clean(row.get(gf.getNameNorm()), pack);
                String u = clean(row.get(uf.getNameNorm()), pack);
                if (u.isEmpty()) continue;
                List<Integer> hits = compositeIndex.get(k).get(g + "||" + u);
                if (hits != null && hits.size() > 1) {
                    List<String> others = new ArrayList<>();
                    for (Integer o : hits) if (o != i) others.add(String.valueOf(rowNo(rows.get(o), o)));
                    if (!others.isEmpty()) {
                        res.issues.add(issue(batchId, rowNo, uf.getNameNorm(), "composite_unique", "错误",
                                "同一「" + gf.getNameNorm() + "」下「" + uf.getNameNorm() + "」必须唯一（当前值："
                                        + brief(u) + "，分组：" + brief(g) + "，与第 " + String.join("、", others) + " 行重复）", u));
                    }
                }
            }

            // 条件规则
            for (RulePackCondition c : pack.conditions) {
                String condField = c.getConditionFieldName();
                if (condField == null) continue;
                String condVal = clean(row.get(condField), pack);
                if (!relationMet(condVal, c.getRelation(), c.getConditionValue())) continue;

                String target = c.getTargetFieldName();
                if (target == null) continue;
                String tv = clean(row.get(target), pack);
                String action = c.getAction() == null ? "" : c.getAction();

                switch (action) {
                    case "required" -> {
                        if (tv.isEmpty()) {
                            res.issues.add(issue(batchId, rowNo, target, "conditional", "错误",
                                    "「" + target + "」为条件必填：当「" + condField + "」=" + brief(condVal)
                                            + " 时必须填写（规则：" + safe(c.getDescription()) + "）", "（空）"));
                        }
                    }
                    case "forbidden" -> {
                        if (!tv.isEmpty()) {
                            res.issues.add(issue(batchId, rowNo, target, "conditional", "错误",
                                    "「" + target + "」为条件禁填：当「" + condField + "」=" + brief(condVal)
                                            + " 时不能填写（当前值：" + brief(tv) + "）", tv));
                        }
                    }
                    case "same_as_field", "equals" -> {
                        String expected = c.getComparisonFieldName() != null
                                ? clean(row.get(c.getComparisonFieldName()), pack)
                                : safe(c.getComparisonValue());
                        if (!tv.isEmpty() && !expected.isEmpty() && !tv.equals(expected)) {
                            res.issues.add(issue(batchId, rowNo, target, "conditional", "错误",
                                    "「" + target + "」应与「" + safe(c.getComparisonFieldName()) + "」一致（当前值："
                                            + brief(tv) + "，对方：" + brief(expected) + "）", tv));
                        }
                    }
                    case "not_equals", "different_from_field" -> {
                        String other = c.getComparisonFieldName() != null
                                ? clean(row.get(c.getComparisonFieldName()), pack)
                                : safe(c.getComparisonValue());
                        if (!tv.isEmpty() && tv.equals(other)) {
                            res.issues.add(issue(batchId, rowNo, target, "conditional", "警告",
                                    "「" + target + "」不能与「" + safe(c.getComparisonFieldName())
                                            + "」相同（当前值：" + brief(tv) + "）", tv));
                        }
                    }
                    case "less_than_field", "less_than_or_equal_field",
                         "greater_than_field", "greater_than_or_equal_field" -> {
                        String other = c.getComparisonFieldName() != null
                                ? clean(row.get(c.getComparisonFieldName()), pack) : "";
                        Double a = num(tv);
                        Double b = num(other);
                        Integer comparison = null;
                        if (a != null && b != null) {
                            comparison = Double.compare(a, b);
                        } else {
                            LocalDate da = date(tv);
                            LocalDate db = date(other);
                            if (da != null && db != null) comparison = da.compareTo(db);
                        }
                        if (comparison != null) {
                            boolean bad = switch (action) {
                                case "less_than_field" -> comparison >= 0;
                                case "less_than_or_equal_field" -> comparison > 0;
                                case "greater_than_field" -> comparison <= 0;
                                default -> comparison < 0;
                            };
                            if (bad) {
                                res.issues.add(issue(batchId, rowNo, target, "cross_field", "警告",
                                        "「" + target + "」(" + brief(tv) + ") 与「"
                                                + safe(c.getComparisonFieldName()) + "」(" + brief(other) + ") 的大小关系不符（"
                                                + safe(c.getDescription()) + "）", tv));
                            }
                        }
                    }
                    default -> { }
                }
            }

            // 关联规则
            for (RulePackRelation r : pack.relations) {
                String cur = r.getCurrentFieldName();
                if (cur == null) continue;
                String v = clean(row.get(cur), pack);
                if (v.isEmpty()) continue;
                if ("equipment_consistency".equals(r.getRelationType())) {
                    String equipmentCode = clean(row.get("设备编码"), pack);
                    if (equipmentCode.isEmpty()) continue;
                    Map<String, String> master = refValueService.equipmentRecord(equipmentCode);
                    if (master == null) {
                        res.uncheckedRelations++;
                        continue;
                    }
                    res.checkedRelations++;
                    String expected = clean(master.get(cur), pack);
                    if (!v.equals(expected)) {
                        res.issues.add(issue(batchId, rowNo, cur, "equipment_consistency", "警告",
                                "「" + cur + "」与设备编码「" + equipmentCode + "」对应的设备主数据不一致（当前值："
                                        + brief(v) + "，主数据值：" + brief(expected) + "）", v));
                    }
                    continue;
                }
                String domainKey = r.getTargetFieldName() != null && !r.getTargetFieldName().isBlank()
                        ? r.getTargetFieldName() : cur;
                Set<String> domain = refValueService.domain(domainKey);
                if (domain == null) {
                    res.uncheckedRelations++;
                    continue;
                }
                res.checkedRelations++;
                if (!domain.contains(v)) {
                    res.issues.add(issue(batchId, rowNo, cur, "reference", "警告",
                            "「" + cur + "」不存在于参考主数据（当前值：" + brief(v) + "，参考域：「"
                                    + domainKey + "」共 " + domain.size() + " 个值）", v));
                }
            }
        }

        if (res.uncheckedRelations > 0) {
            res.notes.add("有 " + res.uncheckedRelations + " 条关联校验因缺少参考主数据被跳过");
        }
        return res;
    }

    // ==================== 基础工具 ====================

    private StagingIssue issue(Long batchId, int rowNo, String field, String ruleType,
                               String severity, String message, String current) {
        StagingIssue i = new StagingIssue();
        i.setBatchId(batchId);
        i.setRowNo(rowNo);
        i.setFieldName(truncate(field, 64));
        i.setRuleType(ruleType);
        i.setSeverity(severity);
        i.setMessage(truncate(message, 500));
        i.setCurrentValue(truncate(current, 255));
        return i;
    }

    /** 入库前截断，避免超长值导致 Data truncation */
    private String truncate(String s, int max) {
        if (s == null) return null;
        if (s.length() <= max) return s;
        return s.substring(0, max - 1) + "…";
    }

    private String norm(String s) {
        if (s == null) return "";
        String t = s.trim();
        while (t.endsWith("*")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    private String clean(String raw, RulePackService.Pack pack) {
        if (raw == null) return "";
        return pack.trimText ? raw.trim() : raw;
    }

    private boolean blank(String raw, RulePackService.Pack pack, RulePackField f) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) return true;
        Set<String> eq = pack.blankEquivalents;
        if (f != null && f.getBlankEquivalents() != null && !f.getBlankEquivalents().isBlank()) {
            eq = new LinkedHashSet<>(Arrays.asList(f.getBlankEquivalents().split(",")));
        }
        for (String e : eq) {
            if (e == null || e.isEmpty()) continue;
            if (e.equalsIgnoreCase(v)) return true;
        }
        return false;
    }

    private int rowNo(Map<String, String> row, int idx) {
        try {
            return Integer.parseInt(row.getOrDefault("__row_no__", String.valueOf(idx + 1)));
        } catch (NumberFormatException e) {
            return idx + 1;
        }
    }

    private boolean typeOk(String v, String type) {
        if (type == null) return true;
        switch (type) {
            case "integer":
                return v.matches("^-?\\d+$");
            case "number":
                return num(v) != null;
            case "date":
                return date(v) != null;
            default:
                return true;
        }
    }

    private Double num(String v) {
        if (v == null || v.isBlank()) return null;
        try {
            return Double.parseDouble(v.replace(",", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private LocalDate date(String v) {
        if (v == null) return null;
        String s = v.trim().replace("/", "-").replace(".", "-");
        String[] p = s.split("-");
        try {
            if (p.length == 3) {
                return LocalDate.of(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            }
            if (s.matches("^\\d{8}$")) {
                return LocalDate.of(Integer.parseInt(s.substring(0, 4)),
                        Integer.parseInt(s.substring(4, 6)), Integer.parseInt(s.substring(6, 8)));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean relationMet(String value, String relation, String conditionValue) {
        if (relation == null) return false;
        String v = value == null ? "" : value.trim();
        switch (relation) {
            case "not_empty":
                return !v.isEmpty();
            case "is_empty":
                return v.isEmpty();
            case "equals":
                return v.equals(safe(conditionValue));
            case "not_equals":
                return !v.equals(safe(conditionValue));
            case "contains":
                return v.contains(safe(conditionValue));
            case "not_contains":
                return !v.contains(safe(conditionValue));
            case "matches_regex":
                try {
                    return Pattern.compile(safe(conditionValue)).matcher(v).matches();
                } catch (Exception e) {
                    return false;
                }
            default:
                return false;
        }
    }

    private List<String> splitMulti(String value, RulePackField f) {
        String seps = f.getMultipleSeparators();
        List<String> list = new ArrayList<>();
        if (seps == null || seps.isBlank()) {
            seps = "、,，;；/";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : value.toCharArray()) {
            if (seps.indexOf(c) >= 0) {
                list.add(sb.toString());
                sb.setLength(0);
            } else {
                sb.append(c);
            }
        }
        list.add(sb.toString());
        return list;
    }

    private Map<String, Object> parseParams(String json) {
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    private String typeCn(String t) {
        if (t == null) return "";
        return switch (t) {
            case "integer" -> "整数";
            case "number" -> "数值";
            case "date" -> "日期（YYYY-MM-DD）";
            case "code" -> "编码";
            case "dictionary" -> "字典值";
            default -> "文本";
        };
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }

    private String brief(String s) {
        if (s == null) return "";
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    private String sample(Set<String> set, int n) {
        List<String> list = new ArrayList<>(set);
        List<String> out = list.subList(0, Math.min(n, list.size()));
        return String.join("、", out);
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
