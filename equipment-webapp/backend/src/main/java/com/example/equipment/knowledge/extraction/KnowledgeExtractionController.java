package com.example.equipment.knowledge.extraction;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "dmda.r01.enabled", havingValue = "true")
public class KnowledgeExtractionController {
    private final Optional<KnowledgeExtractionService> service;

    @GetMapping("/api/knowledge/extraction-preview")
    public ResponseEntity<KnowledgeExtractionService.Preview> preview(@RequestParam MultiValueMap<String, String> query) {
        if (!query.keySet().equals(Set.of("equipmentId", "eventId"))
            || query.values().stream().anyMatch(values -> values.size() != 1)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定单台设备和单个事件");
        }
        long equipmentId;
        try {
            equipmentId = Long.parseLong(query.getFirst("equipmentId"));
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 无效");
        }
        var extractor = service.orElseThrow(() -> new ResponseStatusException(
            HttpStatus.SERVICE_UNAVAILABLE, "未配置知识抽取来源"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(extractor.preview(equipmentId, query.getFirst("eventId")));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> error(ResponseStatusException ex) {
        String message = ex.getStatusCode().value() == 403 ? "没有该设备的知识读取权限" : ex.getReason();
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
            .body(Map.of("message", message));
    }
}
