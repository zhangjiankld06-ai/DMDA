package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.platform.audit.PlatformAuditService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BatchDeleteServiceTest {

    private static final long BATCH_ID = 55L;
    private static final String BATCH_NO = "IMP-DELETE-055";

    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformAuditService audit = mock(PlatformAuditService.class);
    private final BatchDeleteService service = new BatchDeleteService(batchRepo, jdbc, audit);

    @Test
    void deletesOnlyTemporaryChainAndResetsRelationsInOneSuccessfulOperation() {
        arrangeBatch("validated");
        arrangeUpdateCounts(2, 3, 4, 5, 6, 7, 1);

        Map<String, Object> result = service.delete(BATCH_ID, confirmation(BATCH_NO, true));

        assertEquals(BATCH_ID, result.get("batchId"));
        assertEquals(BATCH_NO, result.get("batchNo"));
        assertEquals("validated", result.get("batchStatus"));
        assertEquals(4, result.get("deletedStagingIssues"));
        assertEquals(5, result.get("deletedStagingRows"));
        assertEquals(6, result.get("deletedImportLogs"));
        assertEquals(1, result.get("deletedImportBatches"));
        assertEquals(2, result.get("resetRecognitionResults"));
        assertEquals(3, result.get("resetPackageFiles"));
        assertEquals(7, result.get("resetAgentSessions"));
        verify(batchRepo).findByIdForUpdate(BATCH_ID);
        verify(jdbc).update("UPDATE recognition_result SET batch_id = NULL, status = 'pending' WHERE batch_id = ?", BATCH_ID);
        verify(jdbc).update("UPDATE package_file SET batch_id = NULL, status = 'ready', note = ? WHERE batch_id = ?",
                "原入池批次已删除，模板和原文件已保留，可重新入池", BATCH_ID);
        verify(jdbc).update("UPDATE agent_session SET current_batch_id = NULL WHERE current_batch_id = ?", BATCH_ID);
        verify(jdbc).update("DELETE FROM staging_issue WHERE batch_id = ?", BATCH_ID);
        verify(jdbc).update("DELETE FROM staging_row WHERE batch_id = ?", BATCH_ID);
        verify(jdbc).update("DELETE FROM import_log WHERE batch_id = ?", BATCH_ID);
        verify(jdbc).update("DELETE FROM import_batch WHERE id = ? AND batch_no = ?", BATCH_ID, BATCH_NO);
        verify(audit).audit(eq("ledger"), eq("batch.delete"), eq("import_batch"), eq("55"),
                argThat(before -> before instanceof Map<?, ?> map && BATCH_NO.equals(map.get("batchNo"))),
                eq(result), eq("SUCCESS"), isNull());
        verify(audit, never()).auditFailure(anyString(), anyString(), anyString(), anyString(),
                any(), any(), anyString());
    }

    @Test
    void importedBatchStillDeletesOnlyTemporaryDataAndNeverFormalOrAttachmentTables() {
        arrangeBatch("imported");
        arrangeUpdateCounts(1, 1, 1, 1, 1, 1, 1);

        Map<String, Object> result = service.delete(BATCH_ID, confirmation(BATCH_NO, true));

        assertEquals("imported", result.get("batchStatus"));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(7)).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getAllValues().stream().anyMatch(s -> s.contains("DELETE FROM staging_issue")));
        assertTrue(sql.getAllValues().stream().anyMatch(s -> s.contains("DELETE FROM staging_row")));
        assertTrue(sql.getAllValues().stream().anyMatch(s -> s.contains("DELETE FROM import_log")));
        assertTrue(sql.getAllValues().stream().anyMatch(s -> s.contains("DELETE FROM import_batch")));
        assertTrue(sql.getAllValues().stream().noneMatch(s ->
                s.contains("equipment") || s.contains("tpl_") || s.contains("attachment")));
    }

    @Test
    void rejectsMismatchedBatchNumberBeforeAnyWriteAndRecordsFailure() {
        arrangeBatch("validated");
        Map<String, Object> body = confirmation("IMP-OTHER-999", true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.delete(BATCH_ID, body));

        assertTrue(error.getMessage().contains("批次号不匹配"));
        verifyNoInteractions(jdbc);
        verify(audit).auditFailure("ledger", "batch.delete", "import_batch", "55",
                null, body, error.getMessage());
        verify(audit, never()).audit(anyString(), anyString(), anyString(), anyString(),
                any(), any(), anyString(), any());
    }

    @Test
    void requiresExplicitTrueConfirmationBeforeLockingOrWritingAndRecordsFailures() {
        Map<String, Object> missingBody = Map.of("batchNo", BATCH_NO);
        Map<String, Object> falseBody = confirmation(BATCH_NO, false);

        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> service.delete(BATCH_ID, missingBody));
        IllegalArgumentException notTrue = assertThrows(IllegalArgumentException.class,
                () -> service.delete(BATCH_ID, falseBody));

        assertTrue(missing.getMessage().contains("confirm"));
        assertTrue(notTrue.getMessage().contains("confirm"));
        verifyNoInteractions(batchRepo, jdbc);
        verify(audit).auditFailure("ledger", "batch.delete", "import_batch", "55",
                null, missingBody, missing.getMessage());
        verify(audit).auditFailure("ledger", "batch.delete", "import_batch", "55",
                null, falseBody, notTrue.getMessage());
        verify(audit, never()).audit(anyString(), anyString(), anyString(), anyString(),
                any(), any(), anyString(), any());
    }

    @Test
    void missingBatchDoesNoCleanupAndRecordsFailure() {
        when(batchRepo.findByIdForUpdate(BATCH_ID)).thenReturn(Optional.empty());
        Map<String, Object> body = confirmation(BATCH_NO, true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.delete(BATCH_ID, body));

        assertTrue(error.getMessage().contains("批次不存在"));
        verifyNoInteractions(jdbc);
        verify(audit).auditFailure("ledger", "batch.delete", "import_batch", "55",
                null, body, error.getMessage());
        verify(audit, never()).audit(anyString(), anyString(), anyString(), anyString(),
                any(), any(), anyString(), any());
    }

    @Test
    void persistenceExceptionRecordsFailureAndRethrowsOriginalException() {
        arrangeBatch("validated");
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("mock delete failure");
        when(jdbc.update(anyString(), any(Object[].class))).thenThrow(failure);
        Map<String, Object> body = confirmation(BATCH_NO, true);

        DataAccessResourceFailureException thrown = assertThrows(DataAccessResourceFailureException.class,
                () -> service.delete(BATCH_ID, body));

        assertSame(failure, thrown);
        verify(audit).auditFailure("ledger", "batch.delete", "import_batch", "55",
                null, body, "mock delete failure");
        verify(audit, never()).audit(anyString(), anyString(), anyString(), anyString(),
                any(), any(), anyString(), any());
    }

    @Test
    void failureAuditExceptionDoesNotReplaceTheOriginalDeleteException() {
        arrangeBatch("validated");
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("mock delete failure");
        IllegalStateException auditFailure = new IllegalStateException("mock audit failure");
        when(jdbc.update(anyString(), any(Object[].class))).thenThrow(failure);
        doThrow(auditFailure).when(audit).auditFailure(anyString(), anyString(), anyString(), anyString(),
                any(), any(), anyString());

        DataAccessResourceFailureException thrown = assertThrows(DataAccessResourceFailureException.class,
                () -> service.delete(BATCH_ID, confirmation(BATCH_NO, true)));

        assertSame(failure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(auditFailure, thrown.getSuppressed()[0]);
    }

    @Test
    void transactionRollsBackTheWholeDeleteOnAnyException() throws Exception {
        Transactional transactional = BatchDeleteService.class
                .getMethod("delete", Long.class, Map.class)
                .getAnnotation(Transactional.class);

        assertNotNull(transactional);
        assertTrue(List.of(transactional.rollbackFor()).contains(Exception.class));
    }

    private void arrangeBatch(String status) {
        ImportBatch batch = new ImportBatch();
        batch.setId(BATCH_ID);
        batch.setBatchNo(BATCH_NO);
        batch.setFileName("delete-test.xlsx");
        batch.setTemplateCode("T-TEST");
        batch.setTotalRows(5);
        batch.setProblemCount(2);
        batch.setStatus(status);
        when(batchRepo.findByIdForUpdate(BATCH_ID)).thenReturn(Optional.of(batch));
    }

    private void arrangeUpdateCounts(int recognition, int packageFiles, int issues,
                                     int rows, int logs, int sessions, int batches) {
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("recognition_result")) return recognition;
            if (sql.contains("package_file")) return packageFiles;
            if (sql.contains("agent_session")) return sessions;
            if (sql.contains("staging_issue")) return issues;
            if (sql.contains("staging_row")) return rows;
            if (sql.contains("import_log")) return logs;
            if (sql.contains("import_batch")) return batches;
            throw new AssertionError("未预期的 SQL：" + sql);
        });
    }

    private Map<String, Object> confirmation(String batchNo, boolean confirm) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batchNo", batchNo);
        body.put("confirm", confirm);
        return body;
    }
}
