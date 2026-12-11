package com.example.equipment.recognition.service;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.attachment.entity.Attachment;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.recognition.entity.RecognitionResult;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.RulePackService;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecognitionTemplateConfidenceTest {

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "Infinity", "-Infinity", "1.01", "-0.01"})
    void invalidTemplateConfidenceIsUnknownAndCannotBypassMatchThreshold(String confidence) throws Exception {
        DeepSeekClient llm = mock(DeepSeekClient.class);
        AttachmentRepository attRepo = mock(AttachmentRepository.class);
        RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
        RulePackService rulePackService = mock(RulePackService.class);
        Path file = tempDir.resolve("pump.png");
        Files.write(file, new byte[]{1, 2, 3});
        Attachment attachment = new Attachment();
        attachment.setId(80L);
        attachment.setFileName("pump.png");
        attachment.setExt("png");
        attachment.setStoredPath(file.toString());
        when(attRepo.findById(80L)).thenReturn(Optional.of(attachment));
        when(llm.configured()).thenReturn(true);
        when(llm.visionModel()).thenReturn("vision-test");
        when(rulePackService.templates()).thenReturn(Collections.emptyList());
        when(llm.chat(anyList(), isNull(), eq("vision-test"), eq(true))).thenReturn(modelResponse("""
                {"matched":true,"templateCode":"SBZSJ-02","confidence":"%s",
                 "fields":{"设备名称":"原油泵"},"fieldConfidence":{"设备名称":0.96},
                 "proposedTemplate":{"code":"TMP-INVALID","name":"建议模板","fields":[]}}
                """.formatted(confidence)));
        when(recRepo.save(any(RecognitionResult.class))).thenAnswer(inv -> inv.getArgument(0));
        RecognitionService service = new RecognitionService(llm, attRepo, recRepo, rulePackService,
                mock(RulePackTemplateRepository.class), mock(RulePackFieldRepository.class),
                mock(RulePackDictRepository.class), mock(ImportBatchRepository.class),
                mock(StagingRowRepository.class), mock(PlatformIdentityProvider.class),
                mock(RecognitionFailureRecorder.class));

        Map<String, Object> result = assertDoesNotThrow(() -> service.recognize(80L));

        assertEquals(false, result.get("matched"));
        assertNull(result.get("templateCode"));
        assertNull(result.get("confidence"));
        assertTrue(String.valueOf(result.get("reason")).contains("0%"));
        ArgumentCaptor<RecognitionResult> saved = ArgumentCaptor.forClass(RecognitionResult.class);
        verify(recRepo).save(saved.capture());
        assertNull(saved.getValue().getConfidence());
        assertEquals(0, saved.getValue().getMatched());
        assertNull(saved.getValue().getTemplateCode());
        verify(llm).chat(anyList(), isNull(), eq("vision-test"), eq(true));
    }

    private Map<String, Object> modelResponse(String json) {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", json))));
    }
}
