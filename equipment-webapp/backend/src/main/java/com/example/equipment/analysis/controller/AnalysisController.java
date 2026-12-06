package com.example.equipment.analysis.controller;

import com.example.equipment.analysis.entity.AnomalyEvent;
import com.example.equipment.analysis.service.AnomalyAnalysisService;
import com.example.equipment.analysis.service.ModelGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/analysis")
@RequiredArgsConstructor
public class AnalysisController {

    private final AnomalyAnalysisService analysisService;

    @PostMapping("/anomalies")
    public AnomalyEvent register(@RequestBody Map<String, Object> body) {
        return analysisService.register(requiredLong(body, "equipmentId"),
                stringValue(body.get("description")));
    }

    @PostMapping("/anomalies/{id}/analyze")
    public Map<String, Object> analyze(@PathVariable Long id) {
        return analysisService.analyze(id);
    }

    @GetMapping("/anomalies/{id}")
    public Map<String, Object> get(@PathVariable Long id) {
        return analysisService.get(id);
    }

    @GetMapping("/anomalies/{id}/evidence")
    public List<Map<String, Object>> evidence(@PathVariable Long id) {
        return analysisService.evidence(id);
    }

    @PostMapping("/anomalies/{id}/advice")
    public Map<String, Object> advice(@PathVariable Long id) {
        return analysisService.advice(id);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> statusError(ResponseStatusException error) {
        String message = error.getReason() == null ? "异常分析操作失败" : error.getReason();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", message));
    }

    @ExceptionHandler(ModelGateway.OutputRejectedException.class)
    public ResponseEntity<Map<String, Object>> modelOutputRejected(ModelGateway.OutputRejectedException error) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(Map.of(
                "code", "MODEL_OUTPUT_REJECTED", "message", error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException error) {
        String message = error.getMessage() == null ? "请求参数不合法" : error.getMessage();
        return ResponseEntity.badRequest().body(Map.of("message", message));
    }

    private Long requiredLong(Map<String, Object> body, String name) {
        Object value = body.get(name);
        if (value == null) throw new IllegalArgumentException(name + " 不能为空");
        try {
            return new BigDecimal(String.valueOf(value)).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException(name + " 必须是数学意义上的整数", e);
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
