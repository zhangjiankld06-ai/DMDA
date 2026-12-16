package com.example.equipment.archive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import preview.ArchivePreview;
import preview.LedgerPreviewConfig;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ArchivePreview.class, args = {
    "--spring.config.name=archive-preview", "--dmda.r01.enabled=true",
    "--spring.datasource.url=jdbc:h2:mem:ledger_preview;MODE=MySQL;DATABASE_TO_LOWER=TRUE"
})
@AutoConfigureMockMvc
@Transactional
class LedgerPreviewIntegrationTest {
    private static final String PATH = "/api/archives/{id}/ledger-preview";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired ArchiveSource source;
    @Autowired PlatformAuditService audit;
    @Autowired LedgerTemplateProvider templates;

    @Test void anonymousUserCannotReadDraft() {
        var service = new ArchiveService(source, new PlatformAccessService(() -> null), audit, db, json);
        var controller = new LedgerPreviewController(service, java.util.Optional.of(templates));
        var denied = org.junit.jupiter.api.Assertions.assertThrows(ResponseStatusException.class,
            () -> controller.preview(1));
        assertThat(denied.getStatusCode().value()).isEqualTo(403);
    }

    @Test void disabledByDefaultAndNeverAcceptsSubmission() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(LedgerPreviewConfig.class,
            LedgerPreviewController.class).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(LedgerTemplateProvider.class);
                assertThat(context).doesNotHaveBean(LedgerPreviewController.class);
            });
        mvc.perform(post(PATH, 1)).andExpect(status().isMethodNotAllowed());
    }

    private JsonNode preview(long id) throws Exception {
        return json.readTree(mvc.perform(get(PATH, id)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn().getResponse().getContentAsByteArray());
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        Map<String, List<Map<String, Object>>> tables = new TreeMap<>();
        for (String table : List.of("archive_device", "archive_review", "archive_parameter", "archive_evidence",
                "archive_maintenance", "archive_consumption", "archive_file_version", "archive_document",
                "recognition_result", "platform_audit_log")) {
            tables.put(table, db.queryForList("SELECT * FROM " + table + " ORDER BY 1"));
        }
        return tables;
    }

    @Test void producesStableReadOnlyDraftWithSourceAndConfidences() throws Exception {
        var before = snapshot();
        var first = preview(1);
        assertThat(first.get("readOnly").asBoolean()).isTrue();
        assertThat(first.get("deviceCode").asText()).isEqualTo("00001231");
        assertThat(first.get("platformId").asText()).isEqualTo("0000000000000000123");
        assertThat(first.get("equipmentId").asText()).isEqualTo("101");
        var rows = first.get("fields");
        assertThat(rows.findValuesAsText("status"))
            .containsExactly("ADD","DIFFERENT","ADD","SAME","HOLD");
        assertThat(rows.at("/0/evidence/revision").asText()).isEqualTo("V2");
        assertThat(rows.at("/1/confidenceState").asText()).isEqualTo("LOW");
        assertThat(rows.at("/2/detected").asText()).isEqualTo("37");
        assertThat(rows.at("/2/evidence/rowNo").asInt()).isEqualTo(2);
        assertThat(rows.at("/2/confidenceState").asText()).isEqualTo("UNKNOWN");
        assertThat(rows.at("/4/reason").asText()).isEqualTo("NO_PARAMETER");
        assertThat(preview(1)).isEqualTo(first);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void doesNotJoinOtherDevicesByTag() throws Exception {
        var result = preview(2);
        assertThat(result.get("platformId").asText()).isEqualTo("00000000000000000000000000000123");
        assertThat(result.at("/fields/0/detected").asText()).isEqualTo("180");
        assertThat(result.at("/fields/2/reason").asText()).isEqualTo("NO_EVIDENCE");
        assertThat(result.toString()).doesNotContain("SPEC", "MOTOR", "DOC-01");
    }

    @Test void enforcesDeviceSourceAndTemplateScope() throws Exception {
        mvc.perform(get(PATH, 3)).andExpect(status().isNotFound());
        mvc.perform(get(PATH, 5).param("equipmentId", "101")).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.equipmentId").doesNotExist());
        mvc.perform(get(PATH, 6)).andExpect(status().isNotFound());
        mvc.perform(get(PATH, 101)).andExpect(status().isNotFound());
        mvc.perform(get(PATH, 0)).andExpect(status().isBadRequest());
        db.update("UPDATE equipment_external_mapping SET enabled=0 WHERE id=11");
        mvc.perform(get(PATH, 1)).andExpect(status().isNotFound());
    }

    @Test void excludesMismatchedDigestsAndUnrelatedDocuments() throws Exception {
        db.update("UPDATE archive_evidence SET version_id=25 WHERE parameter_id=51");
        db.update("UPDATE archive_file_version SET sha256=REPEAT('e',64) WHERE id=23");
        db.update("UPDATE archive_evidence SET source_unit='cm' WHERE parameter_id=52");
        var fields = preview(1).get("fields");
        assertThat(fields.at("/0/reason").asText()).isEqualTo("NO_EVIDENCE");
        assertThat(fields.at("/1/reason").asText()).isEqualTo("UNIT_MISMATCH");
        assertThat(fields.at("/2/detected").isNull()).isTrue();
        assertThat(fields.toString()).doesNotContain("DOC-03", "ACCEPT", "MOTOR");
    }

    @Test void rejectsExcessScaleBeforeNumbersCanBeRounded() throws Exception {
        for (String value : List.of("31.200000000000000001", "31.20")) {
            db.update("UPDATE recognition_result SET fields_json=? WHERE id=41",
                "{\"额定扬程\":" + value + "}");
            var field = preview(1).at("/fields/1");
            assertThat(field.get("detected").asText()).isEqualTo(value);
            assertThat(field.get("reason").asText()).isEqualTo("INVALID_VALUE");
        }
    }

    @Test void usesLiveLocalRecognitionIncludingZeroWithoutSelectingFirstSheetRow() throws Exception {
        db.update("UPDATE recognition_result SET fields_json=?,field_confidence_json=? WHERE id=41",
            "{\"额定流量\":0,\"额定扬程\":31.25}", "{\"额定流量\":0.8}");
        db.update("UPDATE archive_evidence SET excerpt='流量 0 m³/h' WHERE parameter_id=51");
        db.update("UPDATE recognition_result SET fields_json=? WHERE id=42",
            "[{\"功率\":888},{\"功率\":37,\"转速\":1480}]");
        var fields = preview(1).get("fields");
        assertThat(fields.at("/0/detected").asText()).isEqualTo("0");
        assertThat(fields.at("/0/confidenceState").asText()).isEqualTo("HIGH");
        assertThat(fields.at("/1/reason").asText()).isEqualTo("INVALID_VALUE");
        assertThat(fields.at("/2/detected").asText()).isEqualTo("37");
    }
}
