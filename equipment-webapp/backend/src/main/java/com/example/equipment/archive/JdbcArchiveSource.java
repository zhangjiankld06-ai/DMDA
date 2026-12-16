package com.example.equipment.archive;

import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static com.example.equipment.archive.ArchiveData.*;

@Repository
public class JdbcArchiveSource implements ArchiveSource {
    private final NamedParameterJdbcTemplate db;
    private final ObjectMapper mapper;
    private final String system;

    public JdbcArchiveSource(NamedParameterJdbcTemplate db, ObjectMapper mapper,
                             @Value("${archive.source-system:}") String system) {
        this.db = db;
        this.mapper = mapper;
        this.system = system.trim();
    }

    private static final String DEVICES = """
        SELECT d.*, m.equipment_id, m.external_equipment_code
        FROM archive_device d JOIN equipment_external_mapping m
          ON d.mapping_id=m.id AND d.source_system=m.source_system
        WHERE m.enabled=1 AND d.source_system=:source
        """;
    private static final RowMapper<Device> DEVICE = (rs, n) -> new Device(rs.getString("id"),
        rs.getString("equipment_id"), rs.getString("source_system"), rs.getString("platform_id"),
        rs.getString("external_equipment_code"), rs.getString("device_name"), rs.getString("tag_no"),
        rs.getString("org_name"), rs.getString("unit_name"), rs.getString("service_period"), rs.getString("device_status"));

    private MapSqlParameterSource params() {
        if (system.isBlank()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "尚未配置档案数据源");
        return new MapSqlParameterSource("source", system);
    }

    @Override
    public List<Device> search(PlatformUser user, String keyword, int offset, int limit) {
        var args = params().addValue("keyword", keyword).addValue("offset", offset).addValue("limit", limit);
        String scope = "";
        if (!user.hasRole("PLATFORM_ADMIN")) {
            if (user.equipmentIds().isEmpty()) return List.of();
            scope = " AND m.equipment_id IN (:allowed) ";
            args.addValue("allowed", user.equipmentIds());
        }
        return db.query(DEVICES + scope + """
            AND (LOCATE(LOWER(:keyword),LOWER(m.external_equipment_code))>0
              OR LOCATE(LOWER(:keyword),LOWER(d.device_name))>0
              OR LOCATE(LOWER(:keyword),LOWER(d.tag_no))>0)
            ORDER BY d.id LIMIT :limit OFFSET :offset
            """, args, DEVICE);
    }

    @Override
    public Device device(long id, boolean lock) {
        return db.query(DEVICES + " AND d.id=:id" + (lock ? " FOR UPDATE" : ""),
                params().addValue("id", id), DEVICE).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "档案不存在或映射已停用"));
    }

    @Override
    public List<FileVersion> files(long id) {
        return db.query("""
            SELECT doc.*, v.platform_file_id, v.file_name, v.revision, v.sha256
            FROM archive_applicability a JOIN archive_document doc ON doc.id=a.document_id
            LEFT JOIN archive_file_version v ON v.document_id=doc.id
            WHERE a.device_id=:id AND doc.source_system=:source
            ORDER BY doc.category,doc.id,v.id
            """, params().addValue("id", id), (r,n) -> new FileVersion(r.getString("platform_id"),
            r.getString("title"),r.getString("doc_code"),r.getString("archive_no"),r.getString("catalog_id"),
            r.getString("catalog_code"),r.getString("category"),r.getString("platform_file_id"),
            r.getString("file_name"),r.getString("revision"),r.getString("sha256")));
    }

    @Override
    public List<Field> fields(long id) {
        // 仅采用适用于本机、摘要一致的本地附件。失败或驳回的结果不作为候选值。
        return db.query("""
            SELECT p.*, e.field_key, e.row_no, e.locator, e.excerpt, e.source_unit,
                   doc.platform_id, v.platform_file_id, v.file_name, v.revision, v.sha256,
                   r.id recognition_id, r.fields_json, r.field_confidence_json
            FROM archive_parameter p
            LEFT JOIN archive_evidence e ON e.parameter_id=p.id
            LEFT JOIN archive_file_version v ON v.id=e.version_id
            LEFT JOIN archive_applicability a ON a.document_id=v.document_id AND a.device_id=p.device_id
            LEFT JOIN archive_document doc ON doc.id=a.document_id AND doc.source_system=:source
            LEFT JOIN attachment f ON f.id=v.attachment_id AND f.sha256=v.sha256 AND doc.id IS NOT NULL
            LEFT JOIN recognition_result r ON r.id=(
                SELECT MAX(rr.id) FROM recognition_result rr
                WHERE rr.attachment_id=f.id AND rr.status IN ('pending','confirmed','created'))
            WHERE p.device_id=:id ORDER BY p.id
            """, params().addValue("id", id), this::field);
    }

    private Field field(ResultSet r, int index) throws SQLException {
        String unit = r.getString("unit_name");
        String key = r.getString("field_key");
        Integer row = r.getObject("row_no", Integer.class);
        String sha = r.getString("sha256");
        String detected = null;
        Double score = null;
        Evidence evidence = null;
        String hold = "缺少可核验证据";
        if (r.getString("recognition_id") != null && sha != null && sha.matches("(?i)[0-9a-f]{64}")) {
            evidence = new Evidence(r.getString("platform_id"), r.getString("platform_file_id"),
                r.getString("file_name"), r.getString("revision"), sha, r.getString("recognition_id"),
                key, row, r.getString("locator"), r.getString("excerpt"), r.getString("source_unit"));
            detected = scalar(r.getString("fields_json"), key, row);
            score = confidence(scalar(r.getString("field_confidence_json"), key, row));
            if (blank(evidence.locator())) hold = "缺少页码或单元格";
            else if (blank(detected)) hold = "未识别到该字段";
            else if (blank(unit) || blank(evidence.sourceUnit())) hold = "单位待查";
            else if (!unit.equals(evidence.sourceUnit())) hold = "单位不一致";
            else hold = null;
        }
        return new Field(r.getString("id"), r.getString("feature_id"), r.getString("feature_code"),
            r.getString("feature_name"), r.getString("original_value"), unit, r.getString("value_kind"),
            r.getInt("max_length"), r.getObject("decimal_digits", Integer.class), detected, score, evidence, hold);
    }

    // 与 RecognitionService 的单对象、表格数组两个存储形状对齐。禁止默认取首行。
    private String scalar(String json, String key, Integer row) {
        if (blank(json) || blank(key)) return null;
        try {
            JsonNode node = mapper.readTree(json);
            if (row != null) node = row > 0 && node.isArray() ? node.get(row - 1) : null;
            if (node == null || !node.isObject()) return null;
            JsonNode item = node.get(key);
            return item != null && (item.isNumber() || item.isTextual()) ? item.asText().trim() : null;
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static boolean blank(String text) { return text == null || text.isBlank(); }

    private static Double confidence(String raw) {
        if (blank(raw)) return null;
        try {
            double value = Double.parseDouble(raw);
            return value >= 0 && value <= 1 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public List<Maintenance> maintenance(long id) {
        return db.query("""
            SELECT b.work_bill_no,b.bill_status,c.material_code,c.material_name,c.consumption,c.unit_name
            FROM archive_maintenance b LEFT JOIN archive_consumption c
              ON c.device_id=b.device_id AND c.work_bill_no=b.work_bill_no
            WHERE b.device_id=:id ORDER BY b.work_bill_no,c.id
            """, Map.of("id", id), (r,n) -> new Maintenance(r.getString(1), r.getString(2), r.getString(3),
            r.getString(4),r.getBigDecimal(5),r.getString(6)));
    }

    @Override
    public List<Part> bom(long id) {
        return db.query("""
            SELECT c.bom_id,c.component_id,c.component_name,m.material_code,m.material_name,m.amount,m.unit_name
            FROM archive_bom_component c LEFT JOIN archive_bom_material m ON m.component_id=c.id
            WHERE c.device_id=:id ORDER BY c.id,m.id
            """, Map.of("id", id), (r,n) -> new Part(r.getString(1),r.getString(2),r.getString(3),
            r.getString(4),r.getString(5),r.getBigDecimal(6),r.getString(7)));
    }
}
