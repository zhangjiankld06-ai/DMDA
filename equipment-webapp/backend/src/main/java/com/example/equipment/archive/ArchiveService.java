package com.example.equipment.archive;

import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static com.example.equipment.archive.ArchiveData.*;
import static com.example.equipment.platform.access.PlatformAccessService.*;

@Service
@RequiredArgsConstructor
public class ArchiveService {
    private final ArchiveSource source;
    private final PlatformAccessService access;
    private final PlatformAuditService audit;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    @Value("${recognition.low-confidence-threshold:0.80}")
    private double threshold;

    @Transactional(readOnly = true)
    public List<Device> search(String keyword, int page) {
        access.requirePermission(EQUIPMENT_READ);
        if (keyword.length() > 255 || page < 1 || page > 1000000) throw invalid("查询参数超出范围");
        return source.search(access.requireAuthenticated(), keyword.trim(), (page - 1) * 20, 21);
    }

    private Device authorized(long id, boolean lock) {
        access.requirePermission(EQUIPMENT_READ);
        Device device = source.device(id, lock);
        access.requireEquipmentRead(Long.valueOf(device.equipmentId()));
        return device;
    }

    @Transactional(readOnly = true)
    public Detail detail(long id) {
        Device device = authorized(id, false);
        access.requirePermission(WORK_ORDER_READ);
        List<Field> fields = source.fields(id);
        List<Review> reviews = db.query("""
            SELECT snapshot_json FROM archive_review WHERE device_id=? ORDER BY review_no DESC LIMIT 20
            """, (rs, index) -> decode(rs.getString(1)), id);
        long number = reviews.isEmpty() ? 0 : reviews.get(0).number();
        return new Detail(device, source.files(id), fields, source.maintenance(id), source.bom(id),
            threshold, basis(device, fields, number), reviews);
    }

    @Transactional
    public Review save(long id, Submission submission) {
        access.requirePermission(ARCHIVE_REVIEW);
        Device device = authorized(id, true);
        Long previous = db.queryForObject(
            "SELECT COALESCE(MAX(review_no),0) FROM archive_review WHERE device_id=?", Long.class, id);
        List<Field> fields = source.fields(id);
        if (submission == null || !basis(device, fields, previous).equals(submission.basis())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "参数、识别结果或核对记录已更新，请刷新后重新核对");
        }
        List<Decision> decisions = submission.decisions();
        if (fields.isEmpty() || decisions == null || decisions.size() != fields.size()) throw invalid("请逐项完成核对");
        Map<String, Decision> byId = new HashMap<>();
        for (Decision d : decisions) {
            if (d == null || d.id() == null || !Boolean.TRUE.equals(d.confirmed()) || byId.put(d.id(), d) != null)
                throw invalid("存在未确认或重复的参数");
        }
        List<ReviewedField> reviewed = new ArrayList<>();
        for (Field field : fields) {
            Decision decision = byId.get(field.id());
            if (decision == null) throw invalid("参数不属于当前设备");
            reviewed.add(new ReviewedField(field, validate(field, decision.value())));
        }
        Review review = new Review(previous + 1, access.requireAuthenticated().userId(),
            LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS), device, reviewed);
        db.update("""
            INSERT INTO archive_review(device_id,review_no,actor_id,reviewed_at,snapshot_json)
            VALUES (?,?,?,?,?)
            """, id, review.number(), review.actor(), review.time(), encode(review));
        audit.audit("ARCHIVE", "REVIEW", "ARCHIVE_DEVICE", device.id(), null,
            Map.of("reviewNo", review.number(), "fieldCount", fields.size()), "SUCCESS", null);
        return review;
    }

    private String validate(Field field, String input) {
        if (field.hold() != null) {
            if (input != null && !input.isBlank()) throw invalid(field.name() + "只能标记待补");
            return null;
        }
        String value = input == null ? "" : input.trim();
        if (value.isBlank() || value.length() > field.maxLength()) throw invalid(field.name() + "为空或超长");
        if ("number".equals(field.kind())) {
            if (!value.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?")) throw invalid(field.name() + "数值格式错误");
            int dot = value.indexOf('.');
            if (dot >= 0 && field.digits() != null && value.length()-dot-1 > field.digits())
                throw invalid(field.name() + "小数位超限");
        } else if (!"text".equals(field.kind())) throw invalid("未配置参数类型");
        return value;
    }

    private String basis(Device device, List<Field> fields, long number) {
        try {
            byte[] bytes = encode(List.of(device, fields, number, threshold)).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private String encode(Object data) {
        try { return mapper.writeValueAsString(data); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("核对记录序列化失败", ex); }
    }

    private Review decode(String json) {
        try { return mapper.readValue(json, Review.class); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("核对记录读取失败", ex); }
    }

    private ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
