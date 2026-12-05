package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.LedgerRule;
import com.example.equipment.ledger.entity.LedgerTemplate;
import com.example.equipment.ledger.entity.StagingIssue;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 规则引擎：按规则库校验数据池中的每一行
 * 支持：required / length / regex / dict / type / range / duplicate / date_order
 */
@Service
@RequiredArgsConstructor
public class RuleEngine {

    private final TemplateService templateService;

    /**
     * 校验所有行，返回问题清单（未持久化）
     *
     * @param rows 每行：{中文列名: 值, __row_no__: Excel行号}
     */
    public List<StagingIssue> validate(Long batchId, List<Map<String, String>> rows,
                                       List<LedgerRule> rules, LedgerTemplate tpl) {
        List<StagingIssue> issues = new ArrayList<>();
        Map<String, String> enToCn = reverse(templateService.cnToEn(tpl));

        // 预计算重复检测索引
        Map<LedgerRule, Map<String, List<Integer>>> dupIndex = new HashMap<>();
        for (LedgerRule rule : rules) {
            if ("duplicate".equals(rule.getRuleType())) {
                Map<String, List<Integer>> idx = new LinkedHashMap<>();
                for (int i = 0; i < rows.size(); i++) {
                    Map<String, String> row = rows.get(i);
                    String v = val(row, rule.getFieldName());
                    if (v.isBlank()) continue;
                    String key = v;
                    if (rule.getRuleParam() != null && !rule.getRuleParam().isBlank()) {
                        key = v + "||" + val(row, resolveCn(rule.getRuleParam(), enToCn));
                    }
                    idx.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
                }
                dupIndex.put(rule, idx);
            }
        }

        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> row = rows.get(i);
            int rowNo = parseRowNo(row, i);
            for (LedgerRule rule : rules) {
                String value = val(row, rule.getFieldName());
                StagingIssue issue = null;
                switch (rule.getRuleType()) {
                    case "required":
                        if (value.isBlank()) {
                            issue = issue(batchId, rowNo, rule, rule.getMessage(), "（空）");
                        }
                        break;
                    case "length":
                        if (!value.isBlank() && rule.getRuleParam() != null) {
                            int max = Integer.parseInt(rule.getRuleParam().trim());
                            if (value.length() > max) {
                                issue = issue(batchId, rowNo, rule,
                                        rule.getMessage() + "（当前 " + value.length() + " 个字符：「" + brief(value) + "」）", value);
                            }
                        }
                        break;
                    case "regex":
                        if (!value.isBlank() && rule.getRuleParam() != null) {
                            try {
                                if (!Pattern.compile(rule.getRuleParam()).matcher(value).matches()) {
                                    issue = issue(batchId, rowNo, rule,
                                            rule.getMessage() + "（当前值：「" + brief(value) + "」）", value);
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        break;
                    case "dict":
                        if (!value.isBlank() && rule.getRuleParam() != null) {
                            List<String> allowed = Arrays.asList(rule.getRuleParam().split(","));
                            boolean ok = allowed.stream().anyMatch(a -> a.trim().equals(value.trim()));
                            if (!ok) {
                                issue = issue(batchId, rowNo, rule,
                                        rule.getMessage() + "（当前值：「" + brief(value) + "」）", value);
                            }
                        }
                        break;
                    case "type":
                        if (!value.isBlank() && rule.getRuleParam() != null) {
                            if (!typeOk(value, rule.getRuleParam())) {
                                issue = issue(batchId, rowNo, rule,
                                        rule.getMessage() + "（当前值：「" + brief(value) + "」）", value);
                            }
                        }
                        break;
                    case "range":
                        if (!value.isBlank() && rule.getRuleParam() != null) {
                            String[] parts = rule.getRuleParam().split(",");
                            try {
                                double v = Double.parseDouble(value.replace(",", ""));
                                double min = Double.parseDouble(parts[0].trim());
                                double max = Double.parseDouble(parts[1].trim());
                                if (v < min || v > max) {
                                    issue = issue(batchId, rowNo, rule,
                                            rule.getMessage() + "（当前值：" + brief(value) + "）", value);
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        break;
                    case "duplicate": {
                        Map<String, List<Integer>> idx = dupIndex.get(rule);
                        if (idx != null && !value.isBlank()) {
                            String key = value;
                            if (rule.getRuleParam() != null && !rule.getRuleParam().isBlank()) {
                                key = value + "||" + val(row, resolveCn(rule.getRuleParam(), enToCn));
                            }
                            List<Integer> hits = idx.get(key);
                            if (hits != null && hits.size() > 1) {
                                List<Integer> others = new ArrayList<>(hits);
                                others.remove(Integer.valueOf(i));
                                List<String> otherRows = new ArrayList<>();
                                for (Integer o : others) otherRows.add(String.valueOf(parseRowNo(rows.get(o), o)));
                                issue = issue(batchId, rowNo, rule,
                                        rule.getMessage() + "（「" + brief(value) + "」与第 "
                                                + String.join("、", otherRows) + " 行重复）", value);
                            }
                        }
                        break;
                    }
                    case "date_order": {
                        if (!value.isBlank() && rule.getRuleParam() != null) {
                            String otherCn = resolveCn(rule.getRuleParam(), enToCn);
                            String otherVal = val(row, otherCn);
                            if (!otherVal.isBlank()) {
                                Integer a = asComparable(value);
                                Integer b = asComparable(otherVal);
                                if (a != null && b != null && a > b) {
                                    issue = issue(batchId, rowNo, rule,
                                            rule.getMessage() + "（" + rule.getFieldName() + "=" + brief(value)
                                                    + "，" + otherCn + "=" + brief(otherVal) + "）", value);
                                }
                            }
                        }
                        break;
                    }
                    default:
                        break;
                }
                if (issue != null) issues.add(issue);
            }
        }
        return issues;
    }

    private StagingIssue issue(Long batchId, int rowNo, LedgerRule rule, String msg, String current) {
        StagingIssue i = new StagingIssue();
        i.setBatchId(batchId);
        i.setRowNo(rowNo);
        i.setFieldName(rule.getFieldName());
        i.setRuleType(rule.getRuleType());
        i.setSeverity(rule.getSeverity());
        i.setMessage(msg);
        i.setCurrentValue(current);
        return i;
    }

    private String val(Map<String, String> row, String field) {
        String v = row.get(field);
        return v == null ? "" : v.trim();
    }

    private int parseRowNo(Map<String, String> row, int idx) {
        try {
            return Integer.parseInt(row.getOrDefault("__row_no__", String.valueOf(idx + 1)));
        } catch (NumberFormatException e) {
            return idx + 1;
        }
    }

    private boolean typeOk(String v, String type) {
        switch (type.trim()) {
            case "integer":
                return v.matches("^-?\\d+$");
            case "number":
                try {
                    Double.parseDouble(v.replace(",", ""));
                    return true;
                } catch (NumberFormatException e) {
                    return false;
                }
            case "date":
                return parseDate(v) != null;
            default:
                return true;
        }
    }

    private LocalDate parseDate(String v) {
        String s = v.trim().replace("/", "-").replace(".", "-");
        String[] pats = {"yyyy-M-d", "yyyy-M", "yyyyMMdd"};
        for (String p : pats) {
            try {
                DateTimeFormatter f = DateTimeFormatter.ofPattern(p);
                if (p.equals("yyyy-M-d")) {
                    String[] parts = s.split("-");
                    if (parts.length != 3) continue;
                    return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                }
                if (p.equals("yyyy-M") && s.matches("^\\d{4}-\\d{1,2}$")) {
                    String[] parts = s.split("-");
                    return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), 1);
                }
                if (p.equals("yyyyMMdd") && s.matches("^\\d{8}$")) {
                    return LocalDate.of(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(4, 6)), Integer.parseInt(s.substring(6, 8)));
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** 统一成可比较的整数：日期→yyyyMMdd，年份→yyyy0101 */
    private Integer asComparable(String v) {
        String s = v.trim();
        if (s.matches("^\\d{4}$")) return Integer.parseInt(s) * 10000 + 101;
        LocalDate d = parseDate(s);
        if (d != null) return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
        return null;
    }

    private String resolveCn(String fieldOrEn, Map<String, String> enToCn) {
        return enToCn.getOrDefault(fieldOrEn, fieldOrEn);
    }

    private Map<String, String> reverse(Map<String, String> m) {
        Map<String, String> r = new LinkedHashMap<>();
        m.forEach((cn, en) -> r.put(en, cn));
        return r;
    }

    private String brief(String v) {
        return v.length() > 40 ? v.substring(0, 40) + "…" : v;
    }
}
