package com.example.equipment.recognition.controller;

import com.example.equipment.recognition.service.RecognitionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 智能识别接口：图片/PDF → 字段 → 模板匹配 */
@RestController
@RequestMapping("/api/ledger/recognitions")
@RequiredArgsConstructor
public class RecognitionController {

    private final RecognitionService service;

    /** 识别某个附件 */
    @PostMapping("/{attachmentId}")
    public Map<String, Object> recognize(@PathVariable Long attachmentId) throws Exception {
        return service.recognize(attachmentId);
    }

    /** 识别记录列表 */
    @GetMapping
    public List<Map<String, Object>> list() {
        return service.list();
    }

    /** 识别详情 */
    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable Long id) throws Exception {
        return service.detail(id);
    }

    /** 确认字段 → 生成批次进数据池 */
    @PostMapping("/{id}/confirm")
    public Map<String, Object> confirm(@PathVariable Long id,
                                       @RequestBody(required = false) Map<String, Object> body) throws Exception {
        return service.confirmAsBatch(id, body);
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> badRequest(RuntimeException error) {
        return Map.of("message", error.getMessage() == null ? "请求处理失败" : error.getMessage());
    }

    /** 采用建议模板创建新模板 */
    @PostMapping("/{id}/create-template")
    public Map<String, Object> createTemplate(@PathVariable Long id) throws Exception {
        return service.createTemplateFromProposal(id);
    }
}
