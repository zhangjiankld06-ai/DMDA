package com.example.equipment.recognition.controller;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.attachment.entity.Attachment;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import com.example.equipment.recognition.service.RecognitionFailureRecorder;
import com.example.equipment.recognition.service.RecognitionService;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.RulePackService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RecognitionControllerErrorTest {

    @TempDir
    Path tempDir;

    @Test
    void emptyWordReturns400WithExtractionMessageOverHttp() throws Exception {
        Path file = tempDir.resolve("empty.docx");
        try (XWPFDocument document = new XWPFDocument();
             java.io.OutputStream out = Files.newOutputStream(file)) {
            document.write(out);
        }
        Attachment attachment = new Attachment();
        attachment.setId(42L);
        attachment.setFileName("empty.docx");
        attachment.setExt("docx");
        attachment.setStoredPath(file.toString());
        AttachmentRepository attRepo = mock(AttachmentRepository.class);
        RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
        DeepSeekClient llm = mock(DeepSeekClient.class);
        when(attRepo.findById(42L)).thenReturn(Optional.of(attachment));
        when(llm.configured()).thenReturn(true);
        RecognitionService service = new RecognitionService(llm, attRepo, recRepo, mock(RulePackService.class),
                mock(RulePackTemplateRepository.class), mock(RulePackFieldRepository.class),
                mock(RulePackDictRepository.class), mock(ImportBatchRepository.class),
                mock(StagingRowRepository.class), mock(PlatformIdentityProvider.class),
                new RecognitionFailureRecorder(recRepo));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new RecognitionController(service)).build();

        mvc.perform(post("/api/ledger/recognitions/42"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("未抽取到")));

        verify(llm, never()).chat(anyList(), any(), anyString(), anyBoolean());
    }

    @Test
    void illegalStateReturns400WithOriginalMessage() throws Exception {
        RecognitionService service = mock(RecognitionService.class);
        when(service.recognize(43L)).thenThrow(new IllegalStateException("模型调用超时"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new RecognitionController(service)).build();

        mvc.perform(post("/api/ledger/recognitions/43"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("模型调用超时"));
    }
}
