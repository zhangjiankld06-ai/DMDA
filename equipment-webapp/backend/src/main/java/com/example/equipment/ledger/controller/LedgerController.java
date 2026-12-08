package com.example.equipment.ledger.controller;

import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.entity.ImportLog;
import com.example.equipment.ledger.entity.LedgerRule;
import com.example.equipment.ledger.entity.LedgerTemplate;
import com.example.equipment.ledger.service.BatchDeleteService;
import com.example.equipment.ledger.service.LedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** 台账业务接口 */
@RestController
@RequestMapping("/api/ledger")
@RequiredArgsConstructor
public class LedgerController {

    private final LedgerService ledgerService;
    private final BatchDeleteService batchDeleteService;
    private final com.example.equipment.ledger.service.StandardizedExportService standardizedExportService;
    private final com.example.equipment.ledger.service.StandardizedImportService standardizedImportService;
    private final com.example.equipment.common.service.ResetService resetService;
    private final com.example.equipment.ledger.service.TemplateDraftService templateDraftService;
    private final com.example.equipment.ledger.service.TemplateMaintenanceService templateMaintenanceService;

    /** 业务错误返回 400 + 明确信息，而不是 500 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> conflict(IllegalStateException e) {
        return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
    }

    /** 上传 Excel：自动匹配模板、解析、入数据池；candidates 限定自动匹配的候选范围（多选指定模板） */
    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file,
                                      @RequestParam(value = "templateCode", required = false) String templateCode,
                                      @RequestParam(value = "candidates", required = false) String candidates)
            throws Exception {
        List<String> list = (candidates == null || candidates.isBlank())
                ? null : java.util.Arrays.asList(candidates.split(","));
        return ledgerService.upload(file, templateCode, list);
    }

    @GetMapping("/batches")
    public List<ImportBatch> batches() {
        return ledgerService.batches();
    }

    @GetMapping("/batches/{id}")
    public ImportBatch batch(@PathVariable Long id) {
        return ledgerService.batch(id);
    }

    /** 确认后删除批次临时链路；已入库的正式数据不会回滚。 */
    @DeleteMapping("/batches/{id}")
    public Map<String, Object> deleteBatch(@PathVariable Long id,
                                           @RequestBody(required = false) Map<String, Object> body) {
        return batchDeleteService.delete(id, body);
    }

    @GetMapping("/batches/{id}/rows")
    public Map<String, Object> rows(@PathVariable Long id,
                                    @RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "20") int size,
                                    @RequestParam(defaultValue = "false") boolean onlyIssues) {
        return ledgerService.rows(id, page, size, onlyIssues);
    }

    @PostMapping("/batches/{id}/validate")
    public Map<String, Object> validate(@PathVariable Long id) throws Exception {
        return ledgerService.validate(id);
    }

    @GetMapping("/batches/{id}/issues")
    public Map<String, Object> issues(@PathVariable Long id,
                                      @RequestParam(required = false) String severity,
                                      @RequestParam(required = false) List<Integer> rowNos,
                                      @RequestParam(defaultValue = "1") int page,
                                      @RequestParam(defaultValue = "20") int size) {
        return ledgerService.issues(id, severity, rowNos, page, size);
    }

    /** 生成校验报告（Excel） */
    @PostMapping("/batches/{id}/report")
    public Map<String, Object> report(@PathVariable Long id) throws Exception {
        String path = ledgerService.generateReport(id);
        return Map.of("reportPath", path,
                "downloadUrl", "/api/ledger/batches/" + id + "/report/download");
    }

    /** 导出标准化数据：红色标问题 + 问题清单 + 自动修正记录，线下改完可再次上传 */
    @GetMapping("/batches/{id}/standardized.xlsx")
    public void exportStandardized(@PathVariable Long id, jakarta.servlet.http.HttpServletResponse response) throws Exception {
        String name = standardizedExportService.fileName(id);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename*=UTF-8''" + URLEncoder.encode(name, StandardCharsets.UTF_8));
        standardizedExportService.write(id, response.getOutputStream());
        response.getOutputStream().flush();
    }

    /** 将线下修改的标准化 Excel 回填到当前未入库批次，而不是另建新批次。 */
    @PostMapping("/batches/{id}/standardized-import")
    public Map<String, Object> importStandardized(@PathVariable Long id,
                                                  @RequestParam("file") MultipartFile file) throws Exception {
        return standardizedImportService.importExcel(id, file);
    }

    @GetMapping("/batches/{id}/report/download")
    public ResponseEntity<Resource> download(@PathVariable Long id) throws Exception {
        Path p = ledgerService.reportPath(id);
        if (p == null) {
            return ResponseEntity.notFound().build();
        }
        String name = URLEncoder.encode(p.getFileName().toString(), StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + name)
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(new FileSystemResource(p));
    }

    /** 修正某个字段 */
    @PostMapping("/batches/{id}/fix")
    public Map<String, Object> fix(@PathVariable Long id, @RequestBody Map<String, Object> body) throws Exception {
        int rowNo = Integer.parseInt(String.valueOf(body.get("rowNo")));
        String field = String.valueOf(body.get("field"));
        String value = body.get("value") == null ? "" : String.valueOf(body.get("value"));
        return ledgerService.fix(id, rowNo, field, value);
    }

    /** 确认入库：数据池 → 设备主数据表（带留痕） */
    @PostMapping("/batches/{id}/promote")
    public Map<String, Object> promote(@PathVariable Long id) throws Exception {
        return ledgerService.promote(id);
    }

    @GetMapping("/templates")
    public List<Map<String, Object>> templates() {
        return ledgerService.templates();
    }

    /** 某模板的完整规则包 */
    @GetMapping("/rule-pack")
    public Map<String, Object> rulePack(@RequestParam String templateCode) {
        return ledgerService.rulePack(templateCode);
    }

    /** 参考主数据域统计（关联校验可用性） */
    @GetMapping("/ref-domains")
    public Map<String, Integer> refDomains() {
        return ledgerService.refDomains();
    }

    /** 为所有模板创建专表 */
    @PostMapping("/tables/init")
    public Map<String, Object> initTables() {
        return ledgerService.initTables();
    }

    /** 专表信息 */
    @GetMapping("/templates/{code}/table")
    public Map<String, Object> tableInfo(@PathVariable String code) {
        return ledgerService.tableInfo(code);
    }

    /** 查看某模板专表已入库数据 */
    @GetMapping("/templates/{code}/records")
    public Map<String, Object> records(@PathVariable String code,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        return ledgerService.records(code, page, size);
    }

    /** 字典值查询 */
    @GetMapping("/dicts")
    public Map<String, Object> dicts(@RequestParam String templateCode,
                                     @RequestParam(required = false) String fieldName) {
        return ledgerService.dicts(templateCode, fieldName);
    }

    // ==================== 模板与规则的增删改 ====================

    @PostMapping("/templates")
    public Map<String, Object> createTemplate(@RequestBody Map<String, Object> body) {
        return ledgerService.createTemplate(body);
    }

    @PutMapping("/templates/{code}")
    public Map<String, Object> updateTemplate(@PathVariable String code, @RequestBody Map<String, Object> body) {
        return ledgerService.updateTemplate(code, body);
    }

    /** 当前模板维护：数据池直接保存与智能体确认保存共用的白名单写入口。 */
    @PutMapping("/templates/{code}/maintenance")
    public Map<String, Object> maintainTemplate(@PathVariable String code,
                                                @RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> changes = (List<Map<String, Object>>) body.get("changes");
        // 浏览器直连入口只能是数据池来源；agent 来源只能由智能体确认服务内部触发。
        return templateMaintenanceService.apply(code, changes, "pool");
    }

    @GetMapping("/templates/{code}/maintenance/rules")
    public Map<String, Object> maintenanceRules(@PathVariable String code) {
        return templateMaintenanceService.ruleConfig(code);
    }

    @GetMapping("/templates/{code}/maintenance/audit")
    public List<com.example.equipment.ledger.entity.TemplateChangeLog> maintenanceAudits(
            @PathVariable String code) {
        return templateMaintenanceService.audits(code);
    }

    @DeleteMapping("/templates/{code}")
    public Map<String, Object> deleteTemplate(@PathVariable String code) {
        return ledgerService.deleteTemplate(code);
    }

    @PostMapping("/templates/{code}/fields")
    public Map<String, Object> addField(@PathVariable String code, @RequestBody Map<String, Object> body) {
        return ledgerService.addField(code, body);
    }

    @PutMapping("/fields/{fieldId}")
    public Map<String, Object> updateField(@PathVariable Long fieldId, @RequestBody Map<String, Object> body) {
        return ledgerService.updateField(fieldId, body);
    }

    @DeleteMapping("/fields/{fieldId}")
    public Map<String, Object> deleteField(@PathVariable Long fieldId) {
        return ledgerService.deleteField(fieldId);
    }

    @PostMapping("/templates/{code}/dicts")
    public Map<String, Object> addDict(@PathVariable String code,
                                       @RequestParam String fieldName,
                                       @RequestParam String value) {
        return ledgerService.addDict(code, fieldName, value);
    }

    @DeleteMapping("/dicts/{dictId}")
    public Map<String, Object> deleteDict(@PathVariable Long dictId) {
        return ledgerService.deleteDict(dictId);
    }

    // ==================== 按模板管理数据（跨批次） ====================

    /** 各模板的数据概况（批次数/行数/问题数） */
    @GetMapping("/template-data")
    public List<Map<String, Object>> templateOverview() {
        return ledgerService.templateOverview();
    }

    /** 某模板下的数据（跨批次分页） */
    @GetMapping("/templates/{code}/rows")
    public Map<String, Object> templateRows(@PathVariable String code,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(defaultValue = "false") boolean onlyProblem) {
        return ledgerService.templateData(code, page, size, onlyProblem);
    }

    /** 校验某模板下全部数据 */
    @PostMapping("/templates/{code}/validate-all")
    public Map<String, Object> validateTemplate(@PathVariable String code) {
        return ledgerService.validateTemplate(code);
    }

    /** 某模板下的问题清单 */
    @GetMapping("/templates/{code}/issues-all")
    public Map<String, Object> templateIssues(@PathVariable String code,
                                              @RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "20") int size,
                                              @RequestParam(required = false) String severity) {
        return ledgerService.templateIssues(code, page, size, severity);
    }

    /** 修正某个数据行的字段值 */
    @PutMapping("/rows/{rowId}/field")
    public Map<String, Object> updateRowField(@PathVariable Long rowId,
                                              @RequestBody Map<String, String> body) {
        return ledgerService.updateRowField(rowId, body.get("fieldName"), body.get("value"));
    }

    /** 入库某模板下全部数据 */
    @PostMapping("/templates/{code}/promote-all")
    public Map<String, Object> promoteTemplate(@PathVariable String code) throws Exception {
        return ledgerService.promoteTemplate(code);
    }

    @GetMapping("/logs")
    public List<ImportLog> logs(@RequestParam(required = false) Long batchId) {
        return ledgerService.logs(batchId);
    }

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard() {
        return ledgerService.dashboard();
    }

    // ==================== 模板草案（匹配不上时由大模型推断） ====================

    /** 草案列表；status=pending 只看待确认的 */
    @GetMapping("/drafts")
    public List<Map<String, Object>> drafts(@RequestParam(required = false) String status) {
        return templateDraftService.list(status);
    }

    @GetMapping("/drafts/{id}")
    public Map<String, Object> draft(@PathVariable Long id) {
        return templateDraftService.detail(id);
    }

    /** 修改草案（字段、规则、名称、类别都能改） */
    @PutMapping("/drafts/{id}")
    public Map<String, Object> updateDraft(@PathVariable Long id,
                                           @RequestBody Map<String, Object> body) throws Exception {
        return templateDraftService.update(id, body);
    }

    /** 采纳草案 → 建模板 + 重新解析入库 */
    @PostMapping("/drafts/{id}/adopt")
    public Map<String, Object> adoptDraft(@PathVariable Long id) throws Exception {
        return ledgerService.adoptDraft(id);
    }

    /** 忽略草案 */
    @PostMapping("/drafts/{id}/dismiss")
    public Map<String, Object> dismissDraft(@PathVariable Long id) {
        return templateDraftService.dismiss(id);
    }

    /** 删除已处理的草案记录（adopted / dismissed），顺带清理暂存文件 */
    @DeleteMapping("/drafts/{id}")
    public Map<String, Object> deleteDraft(@PathVariable Long id) {
        templateDraftService.delete(id);
        return Map.of("ok", true, "id", id);
    }

    // ==================== 一键清空业务数据 ====================
    /** 清空前预览：各表将被删除的行数 */
    @GetMapping("/reset/preview")
    public Map<String, Object> resetPreview() {
        return resetService.stats();
    }

    /**
     * 执行清空（不可恢复）
     * @param confirm 必须传 "CLEAR-ALL" 才会执行，防止误触发
     * @param dropTplTables 是否连台账专表结构一起删（默认 false，只清行）
     * @param keepFiles 是否保留物理文件（默认 false，一并删除）
     */
    @PostMapping("/reset")
    public Map<String, Object> reset(@RequestParam(value = "confirm", required = false) String confirm,
                                     @RequestParam(value = "dropTplTables", defaultValue = "false") boolean dropTplTables,
                                     @RequestParam(value = "keepFiles", defaultValue = "false") boolean keepFiles) {
        if (!"CLEAR-ALL".equals(confirm)) {
            throw new IllegalArgumentException("确认词不正确，未执行任何删除");
        }
        return resetService.resetAll(dropTplTables, keepFiles);
    }
}
