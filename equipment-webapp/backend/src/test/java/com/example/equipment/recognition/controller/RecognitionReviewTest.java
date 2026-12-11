package com.example.equipment.recognition.controller;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.entity.StagingRow;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.recognition.entity.RecognitionResult;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import com.example.equipment.recognition.service.RecognitionService;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RecognitionReviewTest {

    private final RecognitionResultRepository recRepo = mock(RecognitionResultRepository.class);
    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final StagingRowRepository rowRepo = mock(StagingRowRepository.class);
    private final PlatformIdentityProvider identityProvider = mock(PlatformIdentityProvider.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void lowConfidenceLegacyConfirmWithoutAckIsRejected() throws Exception {
        RecognitionResult result = single("{\"设备名称\":0.95,\"设备编码\":0.4}");
        when(recRepo.findById(1L)).thenReturn(Optional.of(result));
        MockMvc mvc = mvc();

        mvc.perform(post("/api/ledger/recognitions/1/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"设备名称\":\"原油泵\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("低置信度")));

        verifyNoInteractions(batchRepo, rowRepo);
        verify(recRepo, never()).save(any());
    }

    @Test
    void legacyRecordWithUnknownConfidenceRequiresExplicitAck() throws Exception {
        RecognitionResult result = single(null);
        when(recRepo.findById(2L)).thenReturn(Optional.of(result));
        MockMvc mvc = mvc();

        mvc.perform(post("/api/ledger/recognitions/2/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"设备名称\":\"原油泵\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("未知")));

        verifyNoInteractions(batchRepo, rowRepo);
    }

    @Test
    void acknowledgedSingleConfirmPersistsReviewChangesAndDetailSnapshot() throws Exception {
        when(identityProvider.currentUser()).thenReturn(
                new PlatformUser("expert-01", "设备专家", Set.of("EXPERT")));
        RecognitionResult result = single("{\"设备名称\":0.95,\"设备编码\":0.4}");
        when(recRepo.findById(3L)).thenReturn(Optional.of(result));
        when(batchRepo.save(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch batch = inv.getArgument(0);
            batch.setId(700L);
            return batch;
        });
        MockMvc mvc = mvc();

        mvc.perform(post("/api/ledger/recognitions/3/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fields":{"设备名称":"原油泵","设备编码":"P-101","安装位置":"泵房"},
                                 "lowConfidenceAcknowledged":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batchId").value(700));

        assertEquals("confirmed", result.getStatus());
        assertEquals(700L, result.getBatchId());
        JsonNode review = mapper.readTree(result.getReviewJson());
        assertEquals("泵", review.at("/originalFields/设备名称").asText());
        assertEquals("原油泵", review.at("/finalFields/设备名称").asText());
        assertTrue(review.get("lowConfidenceAcknowledged").asBoolean());
        assertTrue(review.get("ack").asBoolean());
        assertEquals("expert-01", review.get("reviewedBy").asText());
        assertFalse(review.get("reviewedAt").asText().isBlank());
        assertEquals(1, review.get("lowConfidenceFields").size());
        assertEquals(1, review.get("unevaluatedFields").size());
        assertChange(review, "fields.设备名称", "泵", "原油泵");
        assertChange(review, "fields.设备编码", "P-1", "P-101");

        mvc.perform(get("/api/ledger/recognitions/3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.review.reviewedBy").value("expert-01"))
                .andExpect(jsonPath("$.review.finalFields.设备编码").value("P-101"));
    }

    @Test
    void submittedMultiRowsGenerateStagingAndAnonymousReviewChanges() throws Exception {
        RecognitionResult result = new RecognitionResult();
        result.setId(4L);
        result.setTemplateCode("SBZSJ-02");
        result.setStatus("pending");
        result.setFieldsJson("""
                [{"设备名称":"原油泵","设备编码":"P-101"},
                 {"设备名称":"备用泵","设备编码":"P-102"}]
                """);
        result.setFieldConfidenceJson("""
                [{"设备名称":0.95,"设备编码":0.94},
                 {"设备名称":0.93,"设备编码":0.92}]
                """);
        when(recRepo.findById(4L)).thenReturn(Optional.of(result));
        when(batchRepo.save(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch batch = inv.getArgument(0);
            batch.setId(701L);
            return batch;
        });
        MockMvc mvc = mvc();

        mvc.perform(post("/api/ledger/recognitions/4/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rows":[{"设备名称":"原油泵改","设备编码":"P-101A"},
                                         {"设备名称":"备用泵","设备编码":"P-102B"}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRows").value(2));

        ArgumentCaptor<List<StagingRow>> staging = ArgumentCaptor.forClass(List.class);
        verify(rowRepo).saveAll(staging.capture());
        assertEquals(2, staging.getValue().size());
        JsonNode firstRow = mapper.readTree(staging.getValue().get(0).getDataJson());
        JsonNode secondRow = mapper.readTree(staging.getValue().get(1).getDataJson());
        assertEquals("原油泵改", firstRow.get("设备名称").asText());
        assertEquals("P-101A", firstRow.get("设备编码").asText());
        assertEquals("P-102B", secondRow.get("设备编码").asText());

        JsonNode review = mapper.readTree(result.getReviewJson());
        assertEquals("anonymous", review.get("reviewedBy").asText());
        assertFalse(review.get("ack").asBoolean());
        assertEquals("P-101", review.at("/originalRows/0/设备编码").asText());
        assertEquals("P-101A", review.at("/finalRows/0/设备编码").asText());
        assertChange(review, "rows[0].设备编码", "P-101", "P-101A");
        assertChange(review, "rows[1].设备编码", "P-102", "P-102B");
    }

    @Test
    void highConfidenceLegacyMapStillConfirmsAndCreatesReview() throws Exception {
        RecognitionResult result = single("{\"设备名称\":0.95,\"设备编码\":0.94,\"安装位置\":0.93}");
        when(recRepo.findById(5L)).thenReturn(Optional.of(result));
        when(batchRepo.save(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch batch = inv.getArgument(0);
            batch.setId(702L);
            return batch;
        });
        MockMvc mvc = mvc();

        mvc.perform(post("/api/ledger/recognitions/5/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"设备名称\":\"旧调用修改\"}"))
                .andExpect(status().isOk());

        assertNotNull(result.getReviewJson());
        JsonNode review = mapper.readTree(result.getReviewJson());
        assertEquals("旧调用修改", review.at("/finalFields/设备名称").asText());
        assertEquals("anonymous", review.get("reviewedBy").asText());
        assertFalse(review.get("ack").asBoolean());
    }

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new RecognitionController(service())).build();
    }

    private RecognitionService service() {
        return new RecognitionService(mock(DeepSeekClient.class), mock(AttachmentRepository.class), recRepo,
                mock(RulePackService.class), mock(RulePackTemplateRepository.class),
                mock(RulePackFieldRepository.class), mock(RulePackDictRepository.class),
                batchRepo, rowRepo, identityProvider,
                mock(com.example.equipment.recognition.service.RecognitionFailureRecorder.class));
    }

    private RecognitionResult single(String confidenceJson) {
        RecognitionResult result = new RecognitionResult();
        result.setId(1L);
        result.setTemplateCode("SBZSJ-02");
        result.setStatus("pending");
        result.setFieldsJson("{\"设备名称\":\"泵\",\"设备编码\":\"P-1\",\"安装位置\":\"泵房\"}");
        result.setFieldConfidenceJson(confidenceJson);
        return result;
    }

    private void assertChange(JsonNode review, String path, String before, String after) {
        for (JsonNode change : review.get("changes")) {
            if (path.equals(change.get("path").asText())) {
                assertEquals(before, change.get("before").asText());
                assertEquals(after, change.get("after").asText());
                return;
            }
        }
        fail("缺少核对差异：" + path);
    }
}
