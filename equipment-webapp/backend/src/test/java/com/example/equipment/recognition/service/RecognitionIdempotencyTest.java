package com.example.equipment.recognition.service;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.recognition.entity.RecognitionResult;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.RulePackService;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class RecognitionIdempotencyTest {

    private final RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final StagingRowRepository rowRepo = mock(StagingRowRepository.class);

    @Test
    void confirmedRetryReturnsExistingBatchWithoutSavingOrOverwritingReview() throws Exception {
        RecognitionResult result = pending(70L);
        when(recRepo.findByIdForUpdate(70L)).thenReturn(Optional.of(result));
        AtomicReference<ImportBatch> firstBatch = new AtomicReference<>();
        when(batchRepo.save(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch batch = inv.getArgument(0);
            if (firstBatch.get() == null) {
                batch.setId(800L);
                firstBatch.set(batch);
            } else {
                batch.setId(801L);
            }
            return batch;
        });
        when(batchRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(firstBatch.get()));
        RecognitionService service = service();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fields", Map.of("设备名称", "原油泵"));

        Map<String, Object> first = service.confirmAsBatch(70L, body);
        String review = result.getReviewJson();
        Map<String, Object> retry = service.confirmAsBatch(70L, body);

        assertEquals(first.get("batchId"), retry.get("batchId"));
        assertEquals(first.get("batchNo"), retry.get("batchNo"));
        assertEquals(1, retry.get("totalRows"));
        assertEquals(1, retry.get("fieldCount"));
        assertEquals(false, first.get("idempotent"));
        assertEquals(true, retry.get("idempotent"));
        assertEquals(review, result.getReviewJson());
        verify(batchRepo, times(1)).save(any(ImportBatch.class));
        verify(rowRepo, times(1)).saveAll(anyList());
        verify(recRepo, times(1)).save(result);
        verify(recRepo, times(2)).findByIdForUpdate(70L);
        verify(recRepo, never()).findById(70L);
    }

    @Test
    void confirmedRecordWithoutBatchIdIsAnExplicitConflict() throws Exception {
        RecognitionResult result = pending(71L);
        result.setStatus("confirmed");
        when(recRepo.findByIdForUpdate(71L)).thenReturn(Optional.of(result));
        RecognitionService service = service();

        IllegalStateException conflict = assertThrows(IllegalStateException.class,
                () -> service.confirmAsBatch(71L, Map.of("fields", Map.of("设备名称", "原油泵"))));

        assertTrue(conflict.getMessage().contains("冲突"));
        verifyNoInteractions(batchRepo, rowRepo);
        verify(recRepo, never()).save(any());
    }

    private RecognitionResult pending(Long id) {
        RecognitionResult result = new RecognitionResult();
        result.setId(id);
        result.setFileName("ledger.png");
        result.setTemplateCode("SBZSJ-02");
        result.setStatus("pending");
        result.setFieldsJson("{\"设备名称\":\"泵\"}");
        result.setFieldConfidenceJson("{\"设备名称\":0.95}");
        return result;
    }

    private RecognitionService service() {
        return new RecognitionService(mock(DeepSeekClient.class), mock(AttachmentRepository.class), recRepo,
                mock(RulePackService.class), mock(RulePackTemplateRepository.class),
                mock(RulePackFieldRepository.class), mock(RulePackDictRepository.class),
                batchRepo, rowRepo, mock(PlatformIdentityProvider.class),
                mock(RecognitionFailureRecorder.class));
    }
}
