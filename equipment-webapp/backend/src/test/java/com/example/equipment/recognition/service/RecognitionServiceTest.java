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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.example.equipment.recognition.service.WordTextExtractorTest.writeWord;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecognitionServiceTest {

    private final DeepSeekClient llm = mock(DeepSeekClient.class);
    private final AttachmentRepository attRepo = mock(AttachmentRepository.class);
    private final RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
    private final RulePackService rulePackService = mock(RulePackService.class);
    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final StagingRowRepository rowRepo = mock(StagingRowRepository.class);

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"docx", "doc"})
    void wordUsesDefaultTextModelAndPersistsTraceableExtraction(String ext) throws Exception {
        Path file = tempDir.resolve("pump-ledger." + ext);
        writeWord(file, ext, "原油泵 P-101 检维修台账", "设备名称", "原油泵", "设备编码", "P-101");
        Attachment attachment = attachment(41L, "pump-ledger." + ext, file);
        when(attRepo.findById(41L)).thenReturn(Optional.of(attachment));
        when(llm.configured()).thenReturn(true);
        when(llm.model()).thenReturn("deepseek-text-test");
        when(rulePackService.templates()).thenReturn(Collections.emptyList());
        when(llm.chat(anyList(), isNull(), eq("deepseek-text-test"), eq(true))).thenReturn(modelResponse("""
                {"matched":true,"templateCode":"SBZSJ-02","confidence":0.96,
                 "reason":"Word 正文与表格匹配设备主数据",
                 "fields":{"设备名称":"原油泵","设备编码":"P-101"},
                 "rows":[{"设备名称":"原油泵","设备编码":"P-101"},
                         {"设备名称":"备用泵","设备编码":"P-102"}],
                 "missingRequired":[],"extraFields":{}}
                """));
        when(recRepo.save(any(RecognitionResult.class))).thenAnswer(inv -> {
            RecognitionResult saved = inv.getArgument(0);
            saved.setId(501L);
            return saved;
        });

        Map<String, Object> result = service().recognize(41L);

        assertEquals("text", result.get("engine"));
        assertEquals("SBZSJ-02", result.get("templateCode"));
        assertTrue(String.valueOf(result.get("rawText")).contains("原油泵 P-101 检维修台账"));
        assertTrue(String.valueOf(result.get("rawText")).contains("设备编码"));
        assertEquals("P-101", ((Map<?, ?>) result.get("fields")).get("设备编码"));
        assertEquals(2, ((List<?>) result.get("rows")).size());

        ArgumentCaptor<List<Map<String, Object>>> messages = ArgumentCaptor.forClass(List.class);
        verify(llm).chat(messages.capture(), isNull(), eq("deepseek-text-test"), eq(true));
        verify(llm, never()).visionModel();
        List<Map<String, Object>> content = (List<Map<String, Object>>) messages.getValue().get(0).get("content");
        assertTrue(content.stream().map(part -> String.valueOf(part.get("text")))
                .anyMatch(text -> text.contains("模板清单")));
        assertTrue(content.stream().map(part -> String.valueOf(part.get("text")))
                .anyMatch(text -> text.contains("资料文字内容") && text.contains("P-101")));
        assertTrue(content.stream().noneMatch(part -> part.containsKey("image_url")));

        ArgumentCaptor<RecognitionResult> savedResult = ArgumentCaptor.forClass(RecognitionResult.class);
        verify(recRepo).save(savedResult.capture());
        RecognitionResult saved = savedResult.getValue();
        assertEquals(41L, saved.getAttachmentId());
        assertEquals("text", saved.getEngine());
        assertTrue(saved.getRawText().contains("原油泵 P-101 检维修台账"));
        assertTrue(saved.getRawText().contains("设备名称"));
        assertTrue(new ObjectMapper().readTree(saved.getFieldsJson()).isArray());
        assertEquals(2, new ObjectMapper().readTree(saved.getFieldsJson()).size());
        verifyNoInteractions(batchRepo, rowRepo);
    }

    @Test
    void emptyWordIsRejectedBeforeCallingModel() throws Exception {
        Path file = tempDir.resolve("empty.docx");
        writeWord(file, "docx", "", "", "", "", "");
        when(attRepo.findById(42L)).thenReturn(Optional.of(attachment(42L, "empty.docx", file)));
        when(llm.configured()).thenReturn(true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service().recognize(42L));

        assertTrue(error.getMessage().contains("未抽取到"));
        verify(llm, never()).chat(anyList(), any(), anyString(), anyBoolean());
        ArgumentCaptor<RecognitionResult> failed = ArgumentCaptor.forClass(RecognitionResult.class);
        verify(recRepo).save(failed.capture());
        assertEquals("failed", failed.getValue().getStatus());
        assertEquals("text", failed.getValue().getEngine());
        assertTrue(failed.getValue().getReason().contains("未抽取到"));
    }

    @Test
    void unconfiguredLlmStillRejectsWordRecognition() throws Exception {
        Attachment attachment = attachment(43L, "manual.docx", tempDir.resolve("not-read.docx"));
        when(attRepo.findById(43L)).thenReturn(Optional.of(attachment));
        when(llm.configured()).thenReturn(false);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service().recognize(43L));

        assertTrue(error.getMessage().contains("大模型未配置"));
        verify(llm, never()).chat(anyList(), any(), anyString(), anyBoolean());
        verify(recRepo, never()).save(any());
    }

    private RecognitionService service() {
        return new RecognitionService(llm, attRepo, recRepo, rulePackService,
                mock(RulePackTemplateRepository.class), mock(RulePackFieldRepository.class),
                mock(RulePackDictRepository.class), batchRepo, rowRepo,
                mock(com.example.equipment.platform.identity.PlatformIdentityProvider.class),
                new RecognitionFailureRecorder(recRepo));
    }

    private Attachment attachment(Long id, String name, Path file) {
        Attachment attachment = new Attachment();
        attachment.setId(id);
        attachment.setFileName(name);
        attachment.setExt(name.substring(name.lastIndexOf('.') + 1));
        attachment.setKind("word");
        attachment.setStoredPath(file.toString());
        return attachment;
    }

    private Map<String, Object> modelResponse(String json) {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", json))));
    }
}
