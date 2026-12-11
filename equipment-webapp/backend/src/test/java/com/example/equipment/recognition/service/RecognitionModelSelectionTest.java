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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecognitionModelSelectionTest {

    @TempDir
    Path tempDir;

    @Test
    void pdfTextLayerKeepsVisionModelSelectionWithoutAddingPageImages() throws Exception {
        DeepSeekClient llm = mock(DeepSeekClient.class);
        AttachmentRepository attRepo = mock(AttachmentRepository.class);
        RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
        RulePackService rulePackService = mock(RulePackService.class);
        Path file = tempDir.resolve("manual.pdf");
        Attachment attachment = new Attachment();
        attachment.setId(60L);
        attachment.setFileName("manual.pdf");
        attachment.setExt("pdf");
        attachment.setStoredPath(file.toString());
        when(attRepo.findById(60L)).thenReturn(Optional.of(attachment));
        when(llm.configured()).thenReturn(true);
        when(llm.visionModel()).thenReturn("vision-pdf-test");
        when(rulePackService.templates()).thenReturn(Collections.emptyList());
        when(llm.chat(anyList(), isNull(), eq("vision-pdf-test"), eq(true))).thenReturn(modelResponse("""
                {"matched":true,"templateCode":"SBZSJ-02","confidence":0.94,
                 "fields":{"设备名称":"原油泵"},"fieldConfidence":{"设备名称":0.96}}
                """));
        when(recRepo.save(any(RecognitionResult.class))).thenAnswer(inv -> inv.getArgument(0));
        RecognitionService service = spy(new RecognitionService(llm, attRepo, recRepo, rulePackService,
                mock(RulePackTemplateRepository.class), mock(RulePackFieldRepository.class),
                mock(RulePackDictRepository.class), mock(ImportBatchRepository.class),
                mock(StagingRowRepository.class), mock(PlatformIdentityProvider.class),
                mock(RecognitionFailureRecorder.class)));
        doReturn(Map.of("text", "原油泵 P-101 设备说明书正文，包含足够的文字层内容用于识别。"))
                .when(service).runExtract(file.toString());

        Map<String, Object> result = service.recognize(60L);

        assertEquals("text", result.get("engine"));
        verify(llm).chat(anyList(), isNull(), eq("vision-pdf-test"), eq(true));
        verify(llm, never()).model();
        ArgumentCaptor<List<Map<String, Object>>> messages = ArgumentCaptor.forClass(List.class);
        verify(llm).chat(messages.capture(), isNull(), eq("vision-pdf-test"), eq(true));
        List<Map<String, Object>> content = (List<Map<String, Object>>) messages.getValue().get(0).get("content");
        assertTrue(content.stream().noneMatch(part -> part.containsKey("image_url")));
        assertTrue(content.stream().map(part -> String.valueOf(part.get("text")))
                .anyMatch(text -> text.contains("P-101")));
    }

    private Map<String, Object> modelResponse(String json) {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", json))));
    }
}
