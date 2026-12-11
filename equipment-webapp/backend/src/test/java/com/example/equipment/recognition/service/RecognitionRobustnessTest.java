package com.example.equipment.recognition.service;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.attachment.entity.Attachment;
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
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import static com.example.equipment.recognition.service.WordTextExtractorTest.writeWord;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecognitionRobustnessTest {

    private final DeepSeekClient llm = mock(DeepSeekClient.class);
    private final AttachmentRepository attRepo = mock(AttachmentRepository.class);
    private final RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
    private final RulePackService rulePackService = mock(RulePackService.class);
    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final StagingRowRepository rowRepo = mock(StagingRowRepository.class);
    private final PlatformIdentityProvider identityProvider = mock(PlatformIdentityProvider.class);

    @TempDir
    Path tempDir;

    @Test
    void consecutiveConfirmationsGenerateUniqueMillisecondAndRandomBatchNumbers() throws Exception {
        RecognitionResult result = new RecognitionResult();
        result.setId(50L);
        result.setFileName("ledger.png");
        result.setTemplateCode("SBZSJ-02");
        result.setStatus("pending");
        result.setFieldsJson("{\"设备名称\":\"原油泵\"}");
        result.setFieldConfidenceJson("{\"设备名称\":0.95}");
        when(recRepo.findById(50L)).thenReturn(Optional.of(result));
        List<String> generated = new ArrayList<>();
        when(batchRepo.save(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch batch = inv.getArgument(0);
            generated.add(batch.getBatchNo());
            batch.setId((long) generated.size());
            return batch;
        });
        RecognitionService service = service();

        for (int i = 0; i < 100; i++) {
            service.confirmAsBatch(50L, Collections.emptyMap());
        }

        assertEquals(100, generated.size());
        assertEquals(100, new HashSet<>(generated).size());
        assertTrue(generated.stream().allMatch(no -> no.length() <= 32));
        assertTrue(generated.stream().allMatch(no -> no.matches("REC-\\d{17}-[0-9a-f]{8}")));
        assertEquals("confirmed", result.getStatus());
        verify(recRepo, times(100)).save(result);
    }

    @Test
    void overLimitWordDoesNotCallModelAndPersistsTruncatedFailureTrace() throws Exception {
        Path file = tempDir.resolve("too-large.docx");
        String[] cells = new String[130];
        Random random = new Random(42);
        for (int i = 0; i < cells.length; i += 2) {
            cells[i] = "字段" + i;
            StringBuilder value = new StringBuilder();
            for (int j = 0; j < 1000; j++) {
                value.append((char) ('a' + random.nextInt(26)));
            }
            cells[i + 1] = value.toString();
        }
        writeWord(file, "docx", "超大台账", cells);
        when(attRepo.findById(51L)).thenReturn(Optional.of(attachment(51L, file, "docx")));
        when(llm.configured()).thenReturn(true);
        when(llm.model()).thenReturn("text-test");
        when(rulePackService.templates()).thenReturn(Collections.emptyList());
        when(llm.chat(anyList(), isNull(), eq("text-test"), eq(true))).thenReturn(modelResponse("""
                {"matched":true,"templateCode":"SBZSJ-02","confidence":0.96,
                 "fields":{"设备名称":"原油泵"},"fieldConfidence":{"设备名称":0.95}}
                """));
        RecognitionService service = service();

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.recognize(51L));

        assertTrue(error.getMessage().contains("50000"), error.getMessage() + " / " + error.getCause());
        assertTrue(error.getMessage().contains("拆分"));
        verify(llm, never()).chat(anyList(), any(), anyString(), anyBoolean());
        RecognitionResult failed = savedFailure();
        assertEquals("text", failed.getEngine());
        assertEquals(60000, failed.getRawText().length());
        assertTrue(failed.getReason().contains("拆分"));
        assertEquals(51L, failed.getAttachmentId());
        assertFailureRecorderRequiresNew();
    }

    @Test
    void modelFailureIsSavedOnceAndOriginalExceptionIsRethrown() throws Exception {
        Path file = tempDir.resolve("pump.png");
        Files.write(file, new byte[]{1, 2, 3});
        when(attRepo.findById(52L)).thenReturn(Optional.of(attachment(52L, file, "png")));
        when(llm.configured()).thenReturn(true);
        when(llm.visionModel()).thenReturn("vision-test");
        when(rulePackService.templates()).thenReturn(Collections.emptyList());
        IllegalStateException timeout = new IllegalStateException("模型调用超时");
        when(llm.chat(anyList(), isNull(), eq("vision-test"), eq(true))).thenThrow(timeout);
        RecognitionService service = service();

        IllegalStateException actual = assertThrows(IllegalStateException.class,
                () -> service.recognize(52L));

        assertSame(timeout, actual);
        RecognitionResult failed = savedFailure();
        assertEquals("vision", failed.getEngine());
        assertEquals("", failed.getRawText());
        assertTrue(failed.getReason().contains("模型调用超时"));
        assertFailureRecorderRequiresNew();
    }

    private RecognitionResult savedFailure() {
        ArgumentCaptor<RecognitionResult> saved = ArgumentCaptor.forClass(RecognitionResult.class);
        verify(recRepo).save(saved.capture());
        assertEquals("failed", saved.getValue().getStatus());
        return saved.getValue();
    }

    private void assertFailureRecorderRequiresNew() throws Exception {
        Class<?> recorder = Class.forName(
                "com.example.equipment.recognition.service.RecognitionFailureRecorder");
        Method record = null;
        for (Method method : recorder.getDeclaredMethods()) {
            if (method.getName().equals("record")) record = method;
        }
        assertNotNull(record);
        Transactional transactional = record.getAnnotation(Transactional.class);
        assertNotNull(transactional);
        assertEquals(Propagation.REQUIRES_NEW, transactional.propagation());
    }

    private RecognitionService service() {
        return new RecognitionService(llm, attRepo, recRepo, rulePackService,
                mock(RulePackTemplateRepository.class), mock(RulePackFieldRepository.class),
                mock(RulePackDictRepository.class), batchRepo, rowRepo, identityProvider,
                new RecognitionFailureRecorder(recRepo));
    }

    private Map<String, Object> modelResponse(String json) {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", json))));
    }

    private Attachment attachment(Long id, Path file, String ext) {
        Attachment attachment = new Attachment();
        attachment.setId(id);
        attachment.setFileName(file.getFileName().toString());
        attachment.setExt(ext);
        attachment.setStoredPath(file.toString());
        return attachment;
    }
}
