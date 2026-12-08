package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.platform.audit.PlatformAuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/** 数据池批次删除：只清理临时链路，不回滚已写入的正式数据。 */
@Service
@RequiredArgsConstructor
public class BatchDeleteService {

    private static final String PACKAGE_FILE_NOTE = "原入池批次已删除，模板和原文件已保留，可重新入池";

    private final ImportBatchRepository batchRepo;
    private final JdbcTemplate jdbc;
    private final PlatformAuditService auditService;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> delete(Long batchId, Map<String, Object> body) {
        try {
            return deleteInternal(batchId, body);
        } catch (RuntimeException original) {
            try {
                auditService.auditFailure("ledger", "batch.delete", "import_batch", String.valueOf(batchId),
                        null, body, original.getMessage());
            } catch (RuntimeException auditError) {
                original.addSuppressed(auditError);
            }
            throw original;
        }
    }

    private Map<String, Object> deleteInternal(Long batchId, Map<String, Object> body) {
        if (body == null || !Boolean.TRUE.equals(body.get("confirm"))) {
            throw new IllegalArgumentException("必须明确传入 confirm:true 才能删除批次");
        }
        Object requestedBatchNo = body.get("batchNo");
        if (requestedBatchNo == null || String.valueOf(requestedBatchNo).isBlank()) {
            throw new IllegalArgumentException("必须传入 batchNo 以确认删除目标");
        }
        String batchNo = String.valueOf(requestedBatchNo);
        ImportBatch batch = batchRepo.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        if (!batchNo.equals(batch.getBatchNo())) {
            throw new IllegalArgumentException("批次号不匹配，未执行任何删除");
        }

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("batchId", batch.getId());
        before.put("batchNo", batch.getBatchNo());
        before.put("fileName", batch.getFileName());
        before.put("totalRows", batch.getTotalRows());
        before.put("status", batch.getStatus());

        int recognitionResults = jdbc.update(
                "UPDATE recognition_result SET batch_id = NULL, status = 'pending' WHERE batch_id = ?", batchId);
        int packageFiles = jdbc.update(
                "UPDATE package_file SET batch_id = NULL, status = 'ready', note = ? WHERE batch_id = ?",
                PACKAGE_FILE_NOTE, batchId);
        int agentSessions = jdbc.update(
                "UPDATE agent_session SET current_batch_id = NULL WHERE current_batch_id = ?", batchId);
        int issues = jdbc.update("DELETE FROM staging_issue WHERE batch_id = ?", batchId);
        int rows = jdbc.update("DELETE FROM staging_row WHERE batch_id = ?", batchId);
        int logs = jdbc.update("DELETE FROM import_log WHERE batch_id = ?", batchId);
        int batches = jdbc.update("DELETE FROM import_batch WHERE id = ? AND batch_no = ?", batchId, batchNo);
        if (batches != 1) {
            throw new IllegalStateException("批次删除数量异常，已回滚全部清理操作");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batchId);
        result.put("batchNo", batchNo);
        result.put("batchStatus", batch.getStatus());
        result.put("deletedStagingIssues", issues);
        result.put("deletedStagingRows", rows);
        result.put("deletedImportLogs", logs);
        result.put("deletedImportBatches", batches);
        result.put("resetRecognitionResults", recognitionResults);
        result.put("resetPackageFiles", packageFiles);
        result.put("resetAgentSessions", agentSessions);
        result.put("message", "批次临时数据已删除；附件、物理文件及正式设备/专表数据均保留");
        auditService.audit("ledger", "batch.delete", "import_batch", String.valueOf(batchId),
                before, result, "SUCCESS", null);
        return result;
    }
}
