package com.example.equipment.archive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.web.server.ResponseStatusException;
import java.util.concurrent.*;
import preview.ArchivePreview;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ArchivePreview.class, args = {
    "--spring.config.name=archive-preview",
    "--spring.datasource.url=jdbc:h2:mem:archive_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE"
})
@AutoConfigureMockMvc
@Transactional
class ArchiveIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired ArchiveService service;

    private JsonNode getJson(String path) throws Exception {
        return json.readTree(mvc.perform(get("/api/archives" + path)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsByteArray());
    }

    @Test void demoEndpointsAreAbsentOnTheNormalArchiveService() throws Exception {
        mvc.perform(get("/api/archives/1/ledger-preview")).andExpect(status().isNotFound());
        mvc.perform(get("/api/knowledge/extraction-preview").param("equipmentId", "101")
            .param("eventId", "EV-01")).andExpect(status().isNotFound());
    }

    @Test void scopesSearchAndDetailsBeforeReturningAnyData() throws Exception {
        JsonNode devices = getJson("?keyword=p-101a").get("items");
        assertThat(devices.size()).isEqualTo(2);
        assertThat(devices.get(0).get("platformId").asText()).isEqualTo("0000000000000000123");
        assertThat(devices.get(1).get("platformId").asText()).hasSize(32);
        assertThat(getJson("?keyword=00001231").at("/items/0/code").asText()).isEqualTo("00001231");
        assertThat(getJson("?keyword=循环水泵").get("items").size()).isEqualTo(2);
        assertThat(getJson("?keyword=%25").get("items").size()).isZero();
        mvc.perform(get("/api/archives/5")).andExpect(status().isForbidden());
        mvc.perform(get("/api/archives/6")).andExpect(status().isNotFound());
        db.update("UPDATE equipment_external_mapping SET enabled=0 WHERE id=11");
        mvc.perform(get("/api/archives/1")).andExpect(status().isNotFound());
    }

    @Test void mapsVersionsAndRecognitionRowsWithoutLeakingOtherDevices() throws Exception {
        JsonNode first = getJson("/1"), second = getJson("/2");
        assertThat(first.get("files").size()).isEqualTo(4);
        assertThat(second.get("files").toString()).contains("MANUAL").doesNotContain("MOTOR","SPEC");
        assertThat(first.at("/fields/0/evidence/revision").asText()).isEqualTo("V2");
        assertThat(first.at("/fields/1/confidence").asDouble()).isEqualTo(.72);
        assertThat(first.at("/fields/2/detected").asText()).isEqualTo("37");
        assertThat(first.at("/fields/2/confidence").isNull()).isTrue();
        assertThat(first.at("/fields/3/confidence").asDouble()).isEqualTo(.99);
        assertThat(first.at("/maintenance/0/materialCode").isNull()).isTrue();
        assertThat(first.at("/maintenance/0/consumption").asInt()).isEqualTo(1);
        assertThat(first.at("/bom/0/amount").asInt()).isEqualTo(2);
        assertThat(second.at("/bom").size()).isZero();
        assertThat(second.at("/fields/1/hold").asText()).contains("证据");
    }

    @Test void ignoresWrongDeviceVersionDigestAndMismatchedUnit() throws Exception {
        db.update("UPDATE archive_evidence SET version_id=25 WHERE parameter_id=51");
        db.update("UPDATE archive_file_version SET sha256=REPEAT('e',64) WHERE id=23");
        db.update("UPDATE archive_evidence SET source_unit='cm' WHERE parameter_id=52");
        JsonNode fields = getJson("/1").get("fields");
        assertThat(fields.at("/0/evidence").isNull()).isTrue();
        assertThat(fields.at("/1/hold").asText()).isEqualTo("单位不一致");
        assertThat(fields.at("/2/detected").isNull()).isTrue();
    }

    private List<ArchiveData.Decision> decisions() {
        return new ArrayList<>(List.of(new ArchiveData.Decision("51",true,"0"),
            new ArchiveData.Decision("52",true,"31.2"), new ArchiveData.Decision("53",true,"37"),
            new ArchiveData.Decision("54",true,"1480")));
    }

    private void submit(int id, String basis, List<ArchiveData.Decision> fields, int code) throws Exception {
        mvc.perform(post("/api/archives/" + id + "/reviews").contentType("application/json")
            .content(json.writeValueAsBytes(Map.of("basis",basis,"decisions",fields,"actor","fake"))))
            .andExpect(status().is(code));
    }

    @Test void snapshotsReviewedValuesAndAuditsWithoutWritingOriginals() throws Exception {
        String basis = service.detail(1).basis();
        submit(1,basis,decisions(),200);
        JsonNode record = getJson("/1").at("/reviews/0");
        assertThat(record.get("actor").asText()).isEqualTo("archive-reviewer");
        assertThat(record.at("/fields/0/value").asText()).isEqualTo("0");
        assertThat(record.at("/fields/1/field/evidence/recognitionId").asText()).isEqualTo("41");
        assertThat(db.queryForObject("SELECT original_value FROM archive_parameter WHERE id=52",String.class)).isEqualTo("30");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM platform_audit_log WHERE module='ARCHIVE' AND target_id='1'",Long.class)).isOne();
        submit(1,basis,decisions(),409);
        assertThat(getJson("/1").get("reviews").size()).isOne();
    }

    @Test void rejectsNewRecognitionAndForgedOrIncompleteSubmissions() throws Exception {
        String basis = service.detail(1).basis();
        submit(5,basis,decisions(),403);
        submit(2,basis,decisions(),409);
        submit(1,basis,decisions().subList(0,3),400);
        for (var bad : List.of(new ArchiveData.Decision("52",false,"31"),
                new ArchiveData.Decision("52",true,"31.22"), new ArchiveData.Decision("51",true,"31"),
                new ArchiveData.Decision("56",true,"31"))) {
            var changes = decisions();
            changes.set(1,bad);
            submit(1,basis,changes,400);
        }
        db.update("INSERT INTO recognition_result VALUES (88,31,'pending',?,?)","{\"额定扬程\":0}","invalid");
        submit(1,basis,decisions(),409);
        assertThat(getJson("/1").at("/fields/1/detected").asText()).isEqualTo("0");
        assertThat(getJson("/1").at("/fields/1/confidence").isNull()).isTrue();
        assertThat(getJson("/1").get("reviews").size()).isZero();
    }

    @Test void doesNotAcceptValuesWithoutEvidenceOrAnEmptySheet() throws Exception {
        var detail = service.detail(3);
        submit(3,detail.basis(),List.of(new ArchiveData.Decision("57",true,"forged")),400);
        submit(3,detail.basis(),List.of(new ArchiveData.Decision("57",true,null)),200);
        submit(4,service.detail(4).basis(),List.of(),400);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void onlyOneWindowCanSaveTheSameRevision() throws Exception {
        var detail = service.detail(2);
        var request = new ArchiveData.Submission(detail.basis(), List.of(
            new ArchiveData.Decision("55",true,"180"), new ArchiveData.Decision("56",true,null)));
        var start = new CyclicBarrier(2);
        Callable<Integer> save = () -> {
            start.await(5, TimeUnit.SECONDS);
            try {
                service.save(2,request);
                return 200;
            } catch (ResponseStatusException ex) { return ex.getStatusCode().value(); }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(save);
            var second = pool.submit(save);
            assertThat(List.of(first.get(10,TimeUnit.SECONDS), second.get(10,TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200,409);
            assertThat(service.detail(2).reviews()).hasSize(1);
        } finally { pool.shutdownNow(); }
    }
}
