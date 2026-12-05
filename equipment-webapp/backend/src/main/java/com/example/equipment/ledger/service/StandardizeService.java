package com.example.equipment.ledger.service;

import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.service.RulePackService;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.*;

/**
 * 上传数据自动标准化：在模板确定后、写入数据池前执行。
 * 目标不是替用户判断业务对错，而是把"明显只是录入格式不一致"的内容先洗干净，
 * 让校验问题清单只剩真正需要人处理的问题。
 *
 * 每处改动都记录 before/after/rule，写 import_log 留痕，绝不静默修改。
 */
@Service
public class StandardizeService {

    /** 一处自动修正 */
    public static class Change {
        public int rowNo;
        public String field;
        public String before;
        public String after;
        public String rule;

        public Change(int rowNo, String field, String before, String after, String rule) {
            this.rowNo = rowNo;
            this.field = field;
            this.before = before;
            this.after = after;
            this.rule = rule;
        }
    }

    /** 标准化结果：rows 原地修改，changes 为全部留痕 */
    public static class Result {
        public final List<Change> changes = new ArrayList<>();

        public Map<String, Integer> byRule() {
            Map<String, Integer> m = new LinkedHashMap<>();
            for (Change c : changes) m.merge(c.rule, 1, Integer::sum);
            return m;
        }
    }

    private static final DateTimeFormatter OUT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter FLEX = new DateTimeFormatterBuilder()
            .appendValue(ChronoField.YEAR, 4)
            .appendLiteral('-')
            .appendValue(ChronoField.MONTH_OF_YEAR, 1, 2, java.time.format.SignStyle.NOT_NEGATIVE)
            .appendLiteral('-')
            .appendValue(ChronoField.DAY_OF_MONTH, 1, 2, java.time.format.SignStyle.NOT_NEGATIVE)
            .toFormatter()
            .withResolverStyle(ResolverStyle.STRICT);

    /**
     * 对一批行执行标准化。rowNo 取 __row_no__（原 Excel 行号），没有则用列表序号。
     */
    public Result apply(List<Map<String, String>> rows, RulePackService.Pack pack) {
        Result result = new Result();
        if (rows == null || pack == null) return result;

        // 字典字段：规范化形式 → 唯一标准值（有歧义的规范化形式不自动改）
        Map<String, Map<String, List<String>>> dictIndex = buildDictIndex(pack);

        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> row = rows.get(i);
            int rowNo = parseRowNo(row.get("__row_no__"), i + 1);
            for (RulePackField f : pack.fields) {
                String field = f.getNameNorm();
                if (field == null || !row.containsKey(field)) continue;
                String before = row.get(field);
                FieldResult fr = standardizeField(before, f, pack, dictIndex.get(field));
                if (!Objects.equals(before, fr.value)) {
                    row.put(field, fr.value);
                    result.changes.add(new Change(rowNo, field, before, fr.value, fr.rule));
                }
            }
        }
        return result;
    }

    /** 单个字段的标准化结果与最后实际生效的规则名 */
    private static class FieldResult {
        String value;
        String rule = "normalize";
        FieldResult(String value) { this.value = value; }
    }

    private FieldResult standardizeField(String value, RulePackField f, RulePackService.Pack pack,
                                         Map<String, List<String>> dict) {
        if (value == null) return new FieldResult("");
        String original = value;
        String type = f.getDataType() == null ? "text" : f.getDataType().toLowerCase();
        boolean longText = isLongText(f, value);
        final String[] rule = {"normalize"};

        // 1) 不可见字符、换行、首尾空白
        String v = value.replace('\u00A0', ' ').replace('\u3000', ' ')
                .replace("\r\n", "\n").replace('\r', '\n').trim();
        if (!v.equals(original)) rule[0] = "trim";

        // 2) 空值等价物："- / 无 N/A NULL" 等统一为空
        if (isBlankEquivalent(v, pack.blankEquivalents)) {
            FieldResult empty = new FieldResult("");
            empty.rule = "blank";
            return empty;
        }

        // 3) 编码/数字/日期：全角转半角、内部空白清理
        if (Set.of("code", "number", "integer", "date").contains(type)) {
            String t = fullToHalf(v);
            // 日期时间之间的空白必须留给 normalizeDate 识别；其他结构化字段内部不应有空白。
            if (!"date".equals(type)) t = t.replaceAll("\\s+", "");
            if (!t.equals(v)) rule[0] = "fullwidth";
            v = t;
        } else if (!longText) {
            // 普通短文本：中间换行和连续空格合成一个空格，避免同一内容看着不一样
            String t = v.replaceAll("\\s+", " ").trim();
            if (!t.equals(v)) rule[0] = "whitespace";
            v = t;
        }

        // 4) 数字：千分位、全角已转，整数类型去掉无意义的 .0
        if (Set.of("number", "integer").contains(type)) {
            // 只有严格的千分位分组才去逗号；12,34 / 1,2 等可能有小数点或业务分隔含义，原样交校验。
            String t = v.matches("[+-]?\\d{1,3}(,\\d{3})+(\\.\\d+)?") ? v.replace(",", "") : v;
            if ("integer".equals(type) && t.matches("[+-]?\\d+\\.0+")) {
                t = t.substring(0, t.indexOf('.'));
            }
            if (!t.equals(v)) rule[0] = "number";
            v = t;
        }

        // 5) 日期：能明确识别的格式统一为 YYYY-MM-DD；识别不了保持原值交校验提示
        if ("date".equals(type)) {
            String t = normalizeDate(v);
            if (!t.equals(v)) rule[0] = "date";
            v = t;
        }

        // 6) 字典：精确不匹配时，忽略大小写/空格/全半角/括号差异对齐到唯一标准值
        if (dict != null && !v.isEmpty() && !dict.isEmpty()) {
            String key = dictKey(v);
            List<String> candidates = dict.get(key);
            if (candidates != null && candidates.size() == 1 && !candidates.get(0).equals(v)) {
                rule[0] = "dict";
                v = candidates.get(0);
            }
        }
        FieldResult out = new FieldResult(v);
        out.rule = rule[0];
        return out;
    }

    private boolean isLongText(RulePackField f, String value) {
        String name = f.getNameNorm() == null ? "" : f.getNameNorm();
        return value.contains("\n") || value.length() > 200
                || name.contains("内容") || name.contains("描述") || name.contains("说明") || name.contains("备注")
                || (f.getMaxLength() != null && f.getMaxLength() > 500);
    }

    private boolean isBlankEquivalent(String v, Set<String> blanks) {
        if (v.isEmpty()) return false;
        for (String b : blanks) {
            if (b != null && (b.equals(v) || b.equalsIgnoreCase(v))) return true;
        }
        // 常见大小写变体
        return Set.of("n/a", "na", "null", "none", "nil").contains(v.toLowerCase(Locale.ROOT));
    }

    private Map<String, Map<String, List<String>>> buildDictIndex(RulePackService.Pack pack) {
        Map<String, Map<String, List<String>>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : pack.dictByField.entrySet()) {
            Map<String, List<String>> index = new LinkedHashMap<>();
            for (String allowed : e.getValue()) {
                if (allowed == null) continue;
                index.computeIfAbsent(dictKey(allowed), k -> new ArrayList<>()).add(allowed);
            }
            out.put(e.getKey(), index);
        }
        return out;
    }

    /** 字典比较键：全角转半角、去所有空白、统一中英文括号、忽略大小写 */
    static String dictKey(String s) {
        return fullToHalf(s == null ? "" : s)
                .replace('（', '(').replace('）', ')')
                .replaceAll("\\s+", "")
                .toLowerCase(Locale.ROOT);
    }

    /** 全角 ASCII 字母、数字、常见标点转半角；中文不动 */
    static String fullToHalf(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '０' && c <= '９' || c >= 'Ａ' && c <= 'Ｚ' || c >= 'ａ' && c <= 'ｚ') {
                sb.append((char) (c - 0xFEE0));
            } else {
                switch (c) {
                    case '－' -> sb.append('-');
                    case '．' -> sb.append('.');
                    case '，' -> sb.append(',');
                    case '：' -> sb.append(':');
                    case '；' -> sb.append(';');
                    case '／' -> sb.append('/');
                    case '＋' -> sb.append('+');
                    case '％' -> sb.append('%');
                    default -> sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    /** 支持 YYYY/M/D、YYYY.M.D、YYYY年M月D日、YYYYMMDD、带时间部分、Excel 日期序列数 */
    static String normalizeDate(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) return v;
        if (v.matches("\\d{4}-\\d{2}-\\d{2}")) return v;   // 已标准

        // 去掉时间部分，只保留日期（本系统日期字段按天管理）
        String datePart = v;
        if (v.matches("\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}.*")) {
            datePart = v.replaceAll("(?:\\s+|[Tt]).*$", "");
        }

        LocalDate d = null;
        String normalized = datePart.replace('年', '-').replace('月', '-').replace('日', '-')
                .replace('/', '-').replace('.', '-');
        if (normalized.endsWith("-")) normalized = normalized.substring(0, normalized.length() - 1);
        if (normalized.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) {
            d = tryParse(normalized, FLEX);
        } else if (v.matches("\\d{8}")) {
            d = tryParse(v, DateTimeFormatter.BASIC_ISO_DATE);
        } else if (v.matches("\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}\\s+\\d{1,2}:\\d{1,2}(:\\d{1,2})?")) {
            d = tryParse(normalized, FLEX);
        } else if (v.matches("\\d{5}(\\.0)?")) {
            // Excel 1900 日期系统：序列数 1 = 1900-01-01；POI 的基准是 1899-12-30
            try {
                long serial = Long.parseLong(v.substring(0, 5));
                if (serial > 0 && serial < 80000) d = LocalDate.of(1899, 12, 30).plusDays(serial);
            } catch (Exception ignored) { }
        }
        return d == null ? raw : d.format(OUT);
    }

    private static LocalDate tryParse(String v, DateTimeFormatter fmt) {
        try {
            return LocalDate.parse(v, fmt);
        } catch (Exception e) {
            return null;
        }
    }

    private static int parseRowNo(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return fallback;
        }
    }
}
