package com.example.equipment.rulepack.service;

import com.example.equipment.rulepack.entity.RulePackField;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 台账专表服务：每类台账一张正式表（tpl_模板编码）
 *
 * 表结构：id / batch_id / row_no / biz_key / raw_json / imported_at + f1..fN（对应模板字段）
 * 列名用 f+序号，字段中文名写在列注释里；字段↔列映射来自 rule_pack_field.column_name
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LedgerTableService {

    private final JdbcTemplate jdbc;
    private final RulePackService rulePackService;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 已确认存在的表（避免重复 DDL） */
    private final Set<String> ensured = ConcurrentHashMap.newKeySet();

    /** 设备主数据的专表就是 equipment，不另建 */
    public static final String EQUIPMENT_TEMPLATE = "SBZSJ-02";

    public String tableName(String templateCode) {
        return "tpl_" + templateCode.toLowerCase().replaceAll("[^a-z0-9]+", "_");
    }

    public boolean isEquipmentTemplate(String templateCode) {
        return EQUIPMENT_TEMPLATE.equalsIgnoreCase(templateCode);
    }

    private List<RulePackField> includedFields(RulePackService.Pack pack) {
        List<RulePackField> fields = new ArrayList<>();
        for (RulePackField f : pack.fields) {
            if (!pack.excludedFields.contains(f.getNameNorm())) fields.add(f);
        }
        return fields;
    }

    // ==================== 建表 ====================

    public void ensureTable(String templateCode) {
        String table = tableName(templateCode);
        if (ensured.contains(table)) return;
        synchronized (this) {
            if (ensured.contains(table)) return;
            RulePackService.Pack pack = rulePackService.pack(templateCode);
            StringBuilder ddl = new StringBuilder();
            ddl.append("CREATE TABLE IF NOT EXISTS `").append(table).append("` (")
                    .append("`id` BIGINT AUTO_INCREMENT PRIMARY KEY,")
                    .append("`batch_id` BIGINT NOT NULL COMMENT '来源批次',")
                    .append("`row_no` INT COMMENT '原Excel行号',")
                    .append("`biz_key` VARCHAR(255) COMMENT '业务主键值（首个编码类字段）',")
                    .append("`raw_json` LONGTEXT COMMENT '整行原始数据JSON',")
                    .append("`imported_at` DATETIME DEFAULT CURRENT_TIMESTAMP,");
            for (RulePackField f : includedFields(pack)) {
                String col = f.getColumnName() != null ? f.getColumnName() : "f" + f.getSortNo();
                ddl.append("`").append(col).append("` ").append(sqlType(f))
                        .append(" COMMENT '").append(esc(f.getNameNorm())).append("',");
            }
            ddl.append("KEY `idx_batch` (`batch_id`),")
                    .append("KEY `idx_biz_key` (`biz_key`)")
                    .append(") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='")
                    .append(esc(templateCode + " " + pack.template.getTemplateName())).append("'");
            jdbc.execute(ddl.toString());
            ensured.add(table);
            log.info("台账专表已就绪: {} ({})", table, templateCode);
        }
    }

    private String sqlType(RulePackField f) {
        String t = f.getDataType() == null ? "text" : f.getDataType();
        switch (t) {
            case "integer":
                return "BIGINT";
            case "number":
                return "DECIMAL(20,4)";
            case "date":
                return "DATE";
            default:
                int len = f.getMaxLength() != null && f.getMaxLength() > 0 ? f.getMaxLength() : 255;
                return len > 2000 ? "TEXT" : "VARCHAR(" + len + ")";
        }
    }

    private String esc(String s) {
        return s == null ? "" : s.replace("'", "''").replace("\\", "\\\\");
    }

    // ==================== 入库 ====================

    /** 业务主键：优先「设备编码」，否则第一个含「编码」的字段，再否则第一个字段 */
    public String bizKeyField(RulePackService.Pack pack) {
        for (RulePackField f : pack.fields) {
            if ("设备编码".equals(f.getNameNorm())) return f.getNameNorm();
        }
        for (RulePackField f : pack.fields) {
            if (f.getNameNorm() != null && f.getNameNorm().contains("编码")) return f.getNameNorm();
        }
        return pack.fields.isEmpty() ? null : pack.fields.get(0).getNameNorm();
    }

    /**
     * 把数据池的行写入专表
     * @return 写入行数
     */
    public int importRows(Long batchId, String templateCode, List<Map<String, String>> rows) {
        ensureTable(templateCode);
        RulePackService.Pack pack = rulePackService.pack(templateCode);
        String table = tableName(templateCode);
        String bizKey = bizKeyField(pack);

        StringBuilder cols = new StringBuilder("`batch_id`,`row_no`,`biz_key`,`raw_json`,`imported_at`");
        List<RulePackField> fields = new ArrayList<>();
        for (RulePackField f : includedFields(pack)) {
            String col = f.getColumnName() != null ? f.getColumnName() : "f" + f.getSortNo();
            cols.append(",`").append(col).append("`");
            fields.add(f);
        }
        StringBuilder marks = new StringBuilder("?,?,?,?,?");
        for (int i = 0; i < fields.size(); i++) marks.append(",?");

        String sql = "INSERT INTO `" + table + "` (" + cols + ") VALUES (" + marks + ")";

        List<Object[]> batchArgs = new ArrayList<>();
        for (Map<String, String> row : rows) {
            Object[] args = new Object[5 + fields.size()];
            Object bid = row.get("__batch_id__");
            args[0] = bid != null ? Long.parseLong(String.valueOf(bid)) : batchId;
            args[1] = parseRowNo(row);
            args[2] = bizKey == null ? null : truncate(row.get(bizKey), 255);
            args[3] = toJson(row);
            args[4] = LocalDateTime.now();
            for (int i = 0; i < fields.size(); i++) {
                RulePackField f = fields.get(i);
                args[5 + i] = convert(row.get(f.getNameNorm()), f);
            }
            batchArgs.add(args);
        }
        if (batchArgs.isEmpty()) return 0;
        jdbc.batchUpdate(sql, batchArgs);
        return batchArgs.size();
    }

    /**
     * 跨批次入库：行的 batch_id 从行数据里的 __batch_id__ 取
     */
    public int importRowsAuto(String templateCode, List<Map<String, String>> rows) {
        return importRows(null, templateCode, rows);
    }

    private Object convert(String v, RulePackField f) {
        if (v == null || v.isBlank()) return null;
        String t = f.getDataType() == null ? "text" : f.getDataType();
        try {
            switch (t) {
                case "integer":
                    return Long.parseLong(v.trim().replace(".0", ""));
                case "number":
                    return new java.math.BigDecimal(v.trim().replace(",", ""));
                case "date":
                    return parseDate(v);
                default:
                    int maxLength = f.getMaxLength() != null && f.getMaxLength() > 0 ? f.getMaxLength() : 2000;
                    return maxLength > 2000 ? v : truncate(v, maxLength);
            }
        } catch (Exception e) {
            // 类型转换失败：列留空，原始值仍在 raw_json 里，不丢数据
            return null;
        }
    }

    private LocalDate parseDate(String v) {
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

    private int parseRowNo(Map<String, String> row) {
        try {
            return Integer.parseInt(row.getOrDefault("__row_no__", "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String truncate(String v, int len) {
        if (v == null) return null;
        return v.length() > len ? v.substring(0, len) : v;
    }

    private String toJson(Map<String, String> row) {
        try {
            return mapper.writeValueAsString(row);
        } catch (Exception e) {
            return "{}";
        }
    }

    // ==================== 查询 ====================

    /** 查专表数据（列名还原成中文字段名） */
    public Map<String, Object> records(String templateCode, int page, int size) {
        RulePackService.Pack pack = rulePackService.pack(templateCode);
        String table = tableName(templateCode);
        Map<String, Object> res = new LinkedHashMap<>();

        if (!tableExists(table)) {
            res.put("exists", false);
            res.put("total", 0);
            res.put("content", Collections.emptyList());
            return res;
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM `" + table + "`", Long.class);
        int offset = Math.max(0, (page - 1) * size);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM `" + table + "` ORDER BY id DESC LIMIT " + size + " OFFSET " + offset);

        List<Map<String, Object>> content = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("batchId", r.get("batch_id"));
            m.put("rowNo", r.get("row_no"));
            m.put("bizKey", r.get("biz_key"));
            m.put("importedAt", r.get("imported_at"));
            Map<String, Object> data = new LinkedHashMap<>();
            for (RulePackField f : includedFields(pack)) {
                String col = f.getColumnName() != null ? f.getColumnName() : "f" + f.getSortNo();
                data.put(f.getNameNorm(), r.get(col));
            }
            m.put("data", data);
            content.add(m);
        }
        res.put("exists", true);
        res.put("total", total == null ? 0 : total);
        res.put("content", content);
        res.put("fields", includedFields(pack).stream().map(RulePackField::getNameNorm).toList());
        return res;
    }

    public boolean tableExists(String table) {
        try {
            Integer n = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?",
                    Integer.class, table);
            return n != null && n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** 为所有模板建表（初始化用） */
    public Map<String, Object> ensureAll() {
        int ok = 0, fail = 0;
        List<String> errors = new ArrayList<>();
        for (var t : rulePackService.templates()) {
            if (isEquipmentTemplate(t.getTemplateCode())) continue;
            try {
                ensureTable(t.getTemplateCode());
                ok++;
            } catch (Exception e) {
                fail++;
                errors.add(t.getTemplateCode() + ": " + e.getMessage());
            }
        }
        return Map.of("created", ok, "failed", fail, "errors", errors);
    }
}
