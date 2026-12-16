package com.example.equipment.knowledge;

import com.example.equipment.knowledge.extraction.KnowledgeExtractionController;
import com.example.equipment.knowledge.extraction.KnowledgeExtractionService;
import com.example.equipment.knowledge.extraction.KnowledgeRecordSource.Entry;
import com.example.equipment.platform.access.PlatformAccessService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.core.io.ClassPathResource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import preview.ArchivePreview;
import preview.KnowledgePreviewConfig;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ArchivePreview.class, args = {
    "--spring.config.name=archive-preview", "--dmda.r01.enabled=true",
    "--spring.datasource.url=jdbc:h2:mem:knowledge_preview_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE"
})
@Import(KnowledgePreviewConfig.class)
@AutoConfigureMockMvc
class KnowledgeExtractionPreviewIntegrationTest {
    private static final String URL = "/api/knowledge/extraction-preview";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired PlatformAccessService access;
    @Autowired ObjectMapper mapper;

    @Test void variantUsesChangedUsageAndOnlyVisibleReportWithoutInventingAcceptance() throws Exception {
        var rows = new java.util.ArrayList<Entry>();
        try (var stream = new ClassPathResource("r01/B1-records.json").getInputStream()) {
            for (var node : mapper.readTree(stream).path("records")) {
                var record = (ObjectNode) node;
                switch (record.path("recordId").asText()) {
                    case "W-01" -> ((ObjectNode) record.at("/fields/usage/0")).put("consumption", "3");
                    case "R-01" -> ((ObjectNode) record.path("fields")).remove("acceptance");
                    case "R-03" -> record.put("visible", false);
                    default -> { }
                }
                rows.add(mapper.treeToValue(record, Entry.class));
            }
        }
        var before = snapshot();
        var service = new KnowledgeExtractionService(access, (s, d, e) -> rows, "P1_DEMO");
        var first = service.preview(101L, "EV-01");
        assertThat(first.parts()).hasSize(1);
        assertThat(first.parts().get(0).consumption()).isEqualTo("3");
        assertThat(first.result().state()).isEqualTo("MISSING");
        var second = service.preview(101L, "EV-02");
        assertThat(second.cause().state()).isEqualTo("FOUND");
        assertThat(second.cause().candidates()).extracting(c -> c.recordId()).containsExactly("R-02");
        assertThat(snapshot()).isEqualTo(before);
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var tables = new TreeMap<String, List<Map<String, Object>>>();
        for (String table : List.of("archive_device", "archive_maintenance", "archive_consumption",
                "archive_bom_component", "archive_bom_material", "archive_review", "archive_parameter",
                "recognition_result", "platform_audit_log")) {
            tables.put(table, db.queryForList("SELECT * FROM " + table));
        }
        return tables;
    }

    @Test void disabledByDefault() {
        new ApplicationContextRunner().withUserConfiguration(KnowledgePreviewConfig.class,
            KnowledgeExtractionController.class).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(KnowledgeExtractionController.class);
            });
    }

    @Test void returnsOnlyApplicableEvidenceAndActualParts() throws Exception {
        var before = snapshot();
        mvc.perform(get(URL).param("equipmentId", "101").param("eventId", "EV-01"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.readOnly").value(true))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.equipmentId").value("101"))
            .andExpect(jsonPath("$.recordIds", contains("D-01","W-01","R-01")))
            .andExpect(jsonPath("$.symptom.candidates[0].value").value("运行时有间歇异响"))
            .andExpect(jsonPath("$.cause.candidates[0].sourceType").value("REPORT"))
            .andExpect(jsonPath("$.cause.candidates[0].page").value(3))
            .andExpect(jsonPath("$.cause.candidates[0].excerpt").value("密封圈磨损"))
            .andExpect(jsonPath("$.action.candidates[0].value").value("更换密封圈"))
            .andExpect(jsonPath("$.result.candidates[0].path").value("fields.acceptance"))
            .andExpect(jsonPath("$.parts[0].materialCode").value("000017"))
            .andExpect(jsonPath("$.parts[0].consumption").value("1"))
            .andExpect(jsonPath("$.parts[0].recordId").value("W-01"))
            .andExpect(jsonPath("$.parts[0].workBillNo").value("WB-001"))
            .andExpect(content().string(not(containsString("DENY_"))))
            .andExpect(content().string(not(containsString("NO_EVENT"))));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void retainsConflictingReportsAndMissingFacts() throws Exception {
        mvc.perform(get(URL).param("equipmentId","101").param("eventId","EV-02"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.cause.state").value("CONFLICT"))
            .andExpect(jsonPath("$.cause.candidates[*].recordId", contains("R-02","R-03")))
            .andExpect(jsonPath("$.parts[0].consumption").value("0"))
            .andExpect(jsonPath("$.parts[0].materialCode").isEmpty())
            .andExpect(jsonPath("$.result.state").value("MISSING"));
        mvc.perform(get(URL).param("equipmentId","101").param("eventId","EV-03"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.recordIds", contains("D-03")))
            .andExpect(jsonPath("$.symptom.state").value("FOUND"))
            .andExpect(jsonPath("$.cause.state").value("MISSING"))
            .andExpect(jsonPath("$.action.state").value("MISSING"))
            .andExpect(jsonPath("$.parts").isEmpty());
    }

    @Test void sameEventAndWorkBillOnAnotherDeviceAreIsolated() throws Exception {
        mvc.perform(get(URL).param("equipmentId","102").param("eventId","EV-01"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.recordIds", contains("W-04")))
            .andExpect(jsonPath("$.action.candidates[0].value").value("二线复查"))
            .andExpect(jsonPath("$.result.candidates").isEmpty());
    }

    @Test void rejectsUnknownOrUnauthorizedScopesWithoutExposingData() throws Exception {
        mvc.perform(get(URL).param("equipmentId","105").param("eventId","EV-01"))
            .andExpect(status().isForbidden())
            .andExpect(content().string(not(containsString("DENY_EQUIPMENT"))));
        mvc.perform(get(URL).param("equipmentId","101").param("eventId","none"))
            .andExpect(status().isNotFound());
        mvc.perform(get(URL).param("equipmentId","101")).andExpect(status().isBadRequest());
        mvc.perform(get(URL).param("eventId","EV-01")).andExpect(status().isBadRequest());
        mvc.perform(get(URL).param("equipmentId","101").param("eventId","  "))
            .andExpect(status().isBadRequest());
        mvc.perform(get(URL).param("equipmentId","101","102").param("eventId","EV-01"))
            .andExpect(status().isBadRequest());
        mvc.perform(get(URL).param("equipmentId","101").param("eventId","EV-01").param("visible","true"))
            .andExpect(status().isBadRequest());
        mvc.perform(post(URL)).andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/api/archives/1/reviews")).andExpect(status().isMethodNotAllowed())
            .andExpect(header().string("Allow", "GET, HEAD"));
    }
}
