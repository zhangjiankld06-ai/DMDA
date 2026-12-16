package com.example.equipment.archive;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static com.example.equipment.archive.ArchiveData.*;
import static com.example.equipment.archive.LedgerTemplateProvider.*;

/** 根据模板而非单机已有参数遍历。只构造候选值，不生成核对单或导入批次。 */
public record LedgerPreview(String archiveId, String equipmentId, String source, String platformId,
                            String deviceCode, String tag, String unit, String templateId, String templateVersion,
                            double threshold, boolean readOnly, List<Row> fields) {

    public record Row(String target, String featureId, String code, String name, String sourceName,
                      String unit, String kind, int length, Integer digits, String status,
                      String original, String detected, Double confidence, String confidenceState,
                      String reason, Evidence evidence) {}

    private record Feature(String id, String code) {}

    static LedgerPreview assemble(Detail detail, Template template) {
        Device device = detail.device();
        var byFeature = detail.fields().stream().collect(Collectors.groupingBy(f -> new Feature(f.featureId(), f.code())));
        var targets = new HashSet<String>();
        var rows = new ArrayList<Row>();
        double threshold = inRange(detail.threshold()) ? detail.threshold() : 0.8;
        for (Target target : template.fields()) {
            if (blank(target.target()) || !targets.add(target.target()) ||
                    blank(target.featureId()) || blank(target.code())) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "模板目标重复或特征标识不完整");
            }
            var key = new Feature(target.featureId(), target.code());
            var matches = byFeature.getOrDefault(key, List.of());
            rows.add(match(target, matches, detail.files(), threshold));
        }
        return new LedgerPreview(device.id(), device.equipmentId(), device.source(), device.platformId(),
            device.code(), device.tag(), device.unit(), template.templateId(), template.templateVersion(),
            threshold, true, List.copyOf(rows));
    }

    private static Row match(Target t, List<Field> matches, List<FileVersion> files, double threshold) {
        if (matches.size() != 1) {
            String reason = matches.isEmpty() ? "NO_PARAMETER" : "MULTIPLE_MATCHES";
            return new Row(t.target(), t.featureId(), t.code(), t.name(), null, t.unit(), t.kind(),
                t.length(), t.digits(), "HOLD", null, null, null, "UNKNOWN", reason, null);
        }

        Field field = matches.get(0);
        int length = Math.min(t.length(), field.maxLength());
        Integer digits = stricter(t.digits(), field.digits());
        Evidence evidence = applicable(field.evidence(), files) ? field.evidence() : null;
        String original = blank(field.original()) ? null : field.original();
        String detected = evidence == null || blank(field.detected()) ? null : field.detected();
        Double score = detected != null && inRange(field.confidence()) ? field.confidence() : null;
        String confidenceState = score == null ? "UNKNOWN" : score < threshold ? "LOW" : "HIGH";
        String reason = blockedBy(t, field, evidence, detected, length, digits);
        String status;
        if (reason != null) status = "HOLD";
        else if (original == null) status = "ADD";
        else status = same(t.kind(), original, detected) ? "SAME" : "DIFFERENT";
        return new Row(t.target(), t.featureId(), t.code(), t.name(), field.name(), t.unit(), t.kind(),
            length, digits, status, original, detected, score, confidenceState, reason, evidence);
    }

    // 原查询已校验附件摘要和设备适用范围，再核对本次详情返回的版本清单。
    private static boolean applicable(Evidence e, List<FileVersion> files) {
        if (e == null || blank(e.documentId()) || blank(e.fileId()) || blank(e.revision()) ||
                blank(e.recognitionId()) || blank(e.fieldKey()) || blank(e.sha256()) ||
                !e.sha256().matches("(?i)[0-9a-f]{64}")) return false;
        return files.stream().anyMatch(file -> e.documentId().equals(file.documentId())
            && e.fileId().equals(file.fileId()) && e.revision().equals(file.revision())
            && e.sha256().equalsIgnoreCase(file.sha256()));
    }

    private static String blockedBy(Target t, Field field, Evidence e, String value, int length, Integer digits) {
        if (e == null) return "NO_EVIDENCE";
        if (blank(e.locator()) || (e.rowNo() != null && e.rowNo() < 1)) return "MISSING_LOCATOR";
        if (value == null) return "NO_VALUE";
        if (blank(t.unit()) || blank(field.unit()) || blank(e.sourceUnit())) return "UNIT_UNKNOWN";
        if (!t.unit().equals(field.unit()) || !t.unit().equals(e.sourceUnit())) return "UNIT_MISMATCH";
        if (field.hold() != null) return "SOURCE_HOLD";
        if (!Objects.equals(t.kind(), field.kind()) || value.length() > length) return "INVALID_VALUE";
        if ("text".equals(t.kind())) return null;
        if (!"number".equals(t.kind()) || !value.matches("-?[0-9]+(\\.[0-9]+)?")) return "INVALID_VALUE";
        if (digits != null && new BigDecimal(value).scale() > digits) return "INVALID_VALUE";
        return null;
    }

    private static boolean same(String kind, String original, String detected) {
        if ("text".equals(kind)) return original.equals(detected);
        if (!original.matches("-?[0-9]+(\\.[0-9]+)?")) return false;
        return new BigDecimal(original).compareTo(new BigDecimal(detected)) == 0;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean inRange(Double score) {
        return score != null && score >= 0 && score <= 1;
    }

    private static Integer stricter(Integer a, Integer b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.min(a, b);
    }
}
