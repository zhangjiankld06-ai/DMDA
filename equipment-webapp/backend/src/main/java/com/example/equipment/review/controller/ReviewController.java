package com.example.equipment.review.controller;

import com.example.equipment.analysis.entity.RepairAdvice;
import com.example.equipment.review.entity.BusinessDraft;
import com.example.equipment.review.entity.ReviewTask;
import com.example.equipment.review.service.AdviceReviewService;
import com.example.equipment.review.service.BusinessDraftService;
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

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/review")
@RequiredArgsConstructor
public class ReviewController {

    private final AdviceReviewService reviewService;
    private final BusinessDraftService draftService;

    @GetMapping("/advice/{id}")
    public Map<String, Object> advice(@PathVariable Long id) {
        return reviewService.get(id);
    }

    @PostMapping("/advice/{id}/accept")
    public RepairAdvice accept(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return reviewService.accept(id, stringValue(body, "comment", true));
    }

    @PostMapping("/advice/{id}/revise")
    public RepairAdvice revise(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return reviewService.revise(id, stringValue(body, "content", false),
                stringValue(body, "comment", true));
    }

    @PostMapping("/advice/{id}/reject")
    public RepairAdvice reject(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return reviewService.reject(id, stringValue(body, "comment", true));
    }

    @PostMapping("/advice/{id}/draft")
    public BusinessDraft createDraft(@PathVariable Long id) {
        return draftService.createDraft(id);
    }

    @GetMapping("/tasks")
    public List<ReviewTask> tasks() {
        return reviewService.tasks();
    }

    @GetMapping("/drafts")
    public List<BusinessDraft> drafts() {
        return draftService.list();
    }

    @PostMapping("/drafts/{id}/complete")
    public BusinessDraft completeDraft(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return draftService.completeDraft(id, stringValue(body, "executionResult", false));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> statusError(ResponseStatusException error) {
        String message = error.getReason() == null ? "审核或草稿操作失败" : error.getReason();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", message));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> conflict(IllegalStateException error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException error) {
        String message = error.getMessage() == null ? "请求参数不合法" : error.getMessage();
        return ResponseEntity.badRequest().body(Map.of("message", message));
    }

    private String stringValue(Map<String, Object> body, String field, boolean nullable) {
        Object value = body.get(field);
        if (value == null) {
            if (nullable) return null;
            throw new IllegalArgumentException(field + " 不能为空");
        }
        if (!(value instanceof String)) {
            throw new IllegalArgumentException(field + " 必须是 JSON 字符串" + (nullable ? "或 null" : ""));
        }
        return (String) value;
    }
}
