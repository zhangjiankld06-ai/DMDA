package com.example.equipment.knowledge.extraction;

import com.example.equipment.knowledge.extraction.KnowledgeRecordSource.Entry;
import com.example.equipment.platform.access.PlatformAccessService;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** 从单次事件的授权记录中整理可追溯事实。无发布、回写或推断根因的能力。 */
@RequiredArgsConstructor
public class KnowledgeExtractionService {
    private final PlatformAccessService access;
    private final KnowledgeRecordSource records;
    private final String source;

    public record Preview(String source, String equipmentId, String eventId, boolean readOnly,
                          List<String> recordIds, Fact symptom, Fact cause, Fact action, Fact result,
                          List<Part> parts) {}
    public record Candidate(String value, String recordId, String version, String path, String sourceType,
                            Integer page, String excerpt, String workBillNo) {}
    public record Part(String recordId, String version, String path, String sourceType, Integer page,
                       String excerpt, String workBillNo, String materialCode, String materialName,
                       String consumption, String unit) {}
    public record Fact(String state, List<Candidate> candidates) {
        static Fact of(List<Candidate> values) {
            long distinct = values.stream().map(Candidate::value).distinct().count();
            String state = distinct == 0 ? "MISSING" : distinct == 1 ? "FOUND" : "CONFLICT";
            return new Fact(state, List.copyOf(values));
        }
    }

    private static final Set<String> TYPES = Set.of("DEFECT", "ORDER", "REPORT");
    private record SourceKey(String type, String id, String version) {}

    public Preview preview(long equipmentId, String eventId) {
        if (equipmentId <= 0 || eventId == null || eventId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定设备和完整事件号");
        }
        access.requirePermission(PlatformAccessService.EQUIPMENT_READ);
        access.requireEquipmentRead(equipmentId);
        access.requirePermission(PlatformAccessService.WORK_ORDER_READ);
        String equipment = Long.toString(equipmentId);
        var selected = new LinkedHashMap<SourceKey, Entry>();
        for (Entry row : records.read(source, equipment, eventId)) {
            // 在去重、计数、冲突判断之前再次校验范围，避免从提示中泄露受限记录。
            if (!row.visible() || !source.equals(row.source()) || !equipment.equals(row.equipmentId())
                || !eventId.equals(row.eventId()) || row.type() == null || !TYPES.contains(row.type())) continue;
            if (row.recordId() == null || row.recordId().isBlank() || row.version() == null
                || row.version().isBlank() || row.fields() == null || !row.fields().isObject()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "来源记录缺少标识、版本或内容，请核查原始记录");
            }
            SourceKey key = new SourceKey(row.type(), row.recordId(), row.version());
            Entry previous = selected.putIfAbsent(key, row);
            if (previous != null && !previous.fields().equals(row.fields())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "同一来源版本存在不同内容，请核查原始记录");
            }
        }
        if (selected.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该设备和事件下暂无可见记录");
        }
        List<Candidate> symptoms = new ArrayList<>();
        List<Candidate> causes = new ArrayList<>();
        List<Candidate> actions = new ArrayList<>();
        List<Candidate> results = new ArrayList<>();
        List<Part> parts = new ArrayList<>();
        for (Entry row : selected.values()) {
            switch (row.type()) {
                case "DEFECT" -> addFact(symptoms, row, "phenomenon");
                case "REPORT" -> {
                    addFact(causes, row, "confirmedCause");
                    addFact(results, row, "acceptance");
                }
                case "ORDER" -> {
                    addFact(actions, row, "executed");
                    addUsage(parts, row);
                }
            }
        }
        return new Preview(source, equipment, eventId, true, selected.values().stream().map(Entry::recordId).toList(),
            Fact.of(symptoms), Fact.of(causes), Fact.of(actions), Fact.of(results), List.copyOf(parts));
    }

    private static void addFact(List<Candidate> target, Entry row, String key) {
        JsonNode raw = row.fields().path(key);
        if (!raw.isTextual() || raw.textValue().isBlank()) return;
        target.add(new Candidate(raw.textValue().strip(), row.recordId(), row.version(), "fields." + key,
            row.type(), page(row), raw.textValue(), workBill(row)));
    }

    private static void addUsage(List<Part> parts, Entry row) {
        JsonNode lines = row.fields().path("usage");
        if (!lines.isArray()) return;
        for (int i = 0; i < lines.size(); i++) {
            JsonNode line = lines.get(i);
            if (!line.isObject()) continue;
            parts.add(new Part(row.recordId(), row.version(), "fields.usage[" + i + "]", row.type(),
                page(row), line.toString(), workBill(row), scalar(line, "materialCode"),
                scalar(line, "materialName"), scalar(line, "consumption"), scalar(line, "unit")));
        }
    }

    private static Integer page(Entry row) {
        JsonNode page = row.fields().path("page");
        return page.isIntegralNumber() && page.canConvertToInt() && page.intValue() > 0 ? page.intValue() : null;
    }

    private static String workBill(Entry row) {
        return "ORDER".equals(row.type()) ? scalar(row.fields(), "workBillNo") : null;
    }

    private static String scalar(JsonNode fields, String key) {
        JsonNode value = fields.path(key);
        if (!value.isTextual() && !value.isNumber()) return null;
        return value.asText().isBlank() ? null : value.asText();
    }
}
