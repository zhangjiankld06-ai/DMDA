package com.example.equipment.recognition.service;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.attachment.entity.Attachment;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.recognition.entity.RecognitionResult;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecognitionFieldConfidenceTest {

    private final DeepSeekClient llm = mock(DeepSeekClient.class);
    private final AttachmentRepository attRepo = mock(AttachmentRepository.class);
    private final RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
    private final RulePackService rulePackService = mock(RulePackService.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void singleRowParsesOnlyValidFieldConfidenceAndMarksLowAndUnknown() throws Exception {
        Path image = image("single.png");
        when(attRepo.findById(11L)).thenReturn(Optional.of(attachment(11L, image)));
        when(llm.configured()).thenReturn(true);
        when(llm.visionModel()).thenReturn("vision-test");
        when(rulePackService.templates()).thenReturn(Collections.emptyList());
        when(llm.chat(anyList(), isNull(), eq("vision-test"), eq(true))).thenReturn(modelResponse("""
                {"matched":true,"templateCode":"SBZSJ-02","confidence":0.96,
                 "fields":{"设备名称":"原油泵","设备编码":"P-101","安装位置":"泵房"},
                 "fieldConfidence":{"设备名称":0.95,"设备编码":0.4,"安装位置":"bad","不存在字段":0.1}}
                """));
        when(recRepo.save(any(RecognitionResult.class))).thenAnswer(inv -> {
            RecognitionResult saved = inv.getArgument(0);
            saved.setId(101L);
            return saved;
        });

        Map<String, Object> result = service().recognize(11L);

        assertEquals(new BigDecimal("0.96"), result.get("confidence"));
        assertEquals(Double.valueOf(0.80), result.get("lowConfidenceThreshold"));
        assertEquals(Map.of("设备名称", 0.95, "设备编码", 0.4), result.get("fieldConfidence"));
        assertEquals(Collections.emptyList(), result.get("rowConfidences"));
        assertEquals(List.of(Map.of("field", "设备编码")), result.get("lowConfidenceFields"));
        assertEquals(List.of(Map.of("field", "安装位置")), result.get("unevaluatedFields"));

        ArgumentCaptor<RecognitionResult> saved = ArgumentCaptor.forClass(RecognitionResult.class);
        verify(recRepo).save(saved.capture());
        String confidenceJson = saved.getValue().getFieldConfidenceJson();
        assertNotNull(confidenceJson);
        assertEquals(mapper.readTree("{\"设备名称\":0.95,\"设备编码\":0.4}"), mapper.readTree(confidenceJson));

        ArgumentCaptor<List<Map<String, Object>>> messages = ArgumentCaptor.forClass(List.class);
        verify(llm).chat(messages.capture(), isNull(), eq("vision-test"), eq(true));
        String prompt = String.valueOf(((List<?>) messages.getValue().get(0).get("content")).get(0));
        assertTrue(prompt.contains("fieldConfidence"));
        assertTrue(prompt.contains("rowConfidences"));
        assertTrue(prompt.contains("逐字段"));
    }

    @Test
    void multiRowKeepsConfidenceAlignedAndUsesRowIndexAndFieldPaths() throws Exception {
        Path image = image("rows.png");
        when(attRepo.findById(12L)).thenReturn(Optional.of(attachment(12L, image)));
        when(llm.configured()).thenReturn(true);
        when(llm.visionModel()).thenReturn("vision-test");
        when(rulePackService.templates()).thenReturn(Collections.emptyList());
        when(llm.chat(anyList(), isNull(), eq("vision-test"), eq(true))).thenReturn(modelResponse("""
                {"matched":true,"templateCode":"SBZSJ-02","confidence":0.91,
                 "fields":{"设备名称":"原油泵","设备编码":"P-101"},
                 "rows":[{"设备名称":"原油泵","设备编码":"P-101"},
                         {"设备名称":"备用泵","设备编码":"P-102"}],
                 "rowConfidences":[{"设备名称":0.9,"设备编码":"illegal"},{"设备名称":0.3}]}
                """));
        when(recRepo.save(any(RecognitionResult.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service().recognize(12L);

        assertEquals(Collections.emptyMap(), result.get("fieldConfidence"));
        assertEquals(List.of(Map.of("设备名称", 0.9), Map.of("设备名称", 0.3)),
                result.get("rowConfidences"));
        assertEquals(List.of(
                Map.of("rowIndex", 1, "field", "设备名称")), result.get("lowConfidenceFields"));
        assertEquals(List.of(
                Map.of("rowIndex", 0, "field", "设备编码"),
                Map.of("rowIndex", 1, "field", "设备编码")), result.get("unevaluatedFields"));

        ArgumentCaptor<RecognitionResult> saved = ArgumentCaptor.forClass(RecognitionResult.class);
        verify(recRepo).save(saved.capture());
        String confidenceJson = saved.getValue().getFieldConfidenceJson();
        assertNotNull(confidenceJson);
        assertEquals(mapper.readTree("[{\"设备名称\":0.9},{\"设备名称\":0.3}]"),
                mapper.readTree(confidenceJson));
    }

    @Test
    void legacyDetailWithoutConfidenceMarksEveryFieldAsUnevaluated() throws Exception {
        RecognitionResult legacy = new RecognitionResult();
        legacy.setId(13L);
        legacy.setFieldsJson("{\"设备名称\":\"原油泵\",\"设备编码\":\"P-101\"}");
        when(recRepo.findById(13L)).thenReturn(Optional.of(legacy));

        Map<String, Object> detail = service().detail(13L);

        assertEquals(Collections.emptyMap(), detail.get("fieldConfidence"));
        assertEquals(Collections.emptyList(), detail.get("rowConfidences"));
        assertEquals(Double.valueOf(0.80), detail.get("lowConfidenceThreshold"));
        assertEquals(List.of(Map.of("field", "设备名称"), Map.of("field", "设备编码")),
                detail.get("unevaluatedFields"));
        assertEquals(Collections.emptyList(), detail.get("lowConfidenceFields"));
        assertNull(detail.get("review"));
    }

    @Test
    void malformedStoredConfidenceIsAlsoTreatedAsUnknown() {
        RecognitionResult legacy = new RecognitionResult();
        legacy.setId(14L);
        legacy.setFieldsJson("{\"设备名称\":\"原油泵\"}");
        legacy.setFieldConfidenceJson("{not-json");
        when(recRepo.findById(14L)).thenReturn(Optional.of(legacy));

        Map<String, Object> detail = assertDoesNotThrow(() -> service().detail(14L));

        assertEquals(Collections.emptyMap(), detail.get("fieldConfidence"));
        assertEquals(List.of(Map.of("field", "设备名称")), detail.get("unevaluatedFields"));
    }

    private RecognitionService service() {
        return new RecognitionService(llm, attRepo, recRepo, rulePackService,
                mock(RulePackTemplateRepository.class), mock(RulePackFieldRepository.class),
                mock(RulePackDictRepository.class), mock(ImportBatchRepository.class),
                mock(StagingRowRepository.class),
                mock(com.example.equipment.platform.identity.PlatformIdentityProvider.class),
                mock(RecognitionFailureRecorder.class));
    }

    private Path image(String name) throws Exception {
        Path path = tempDir.resolve(name);
        Files.write(path, new byte[]{1, 2, 3});
        return path;
    }

    private Attachment attachment(Long id, Path path) {
        Attachment attachment = new Attachment();
        attachment.setId(id);
        attachment.setFileName(path.getFileName().toString());
        attachment.setExt("png");
        attachment.setKind("image");
        attachment.setStoredPath(path.toString());
        return attachment;
    }

    private Map<String, Object> modelResponse(String json) {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", json))));
    }
}
