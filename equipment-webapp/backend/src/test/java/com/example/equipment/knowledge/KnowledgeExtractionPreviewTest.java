package com.example.equipment.knowledge;

import com.example.equipment.knowledge.extraction.KnowledgeExtractionService;
import com.example.equipment.knowledge.extraction.KnowledgeRecordSource;
import com.example.equipment.knowledge.extraction.KnowledgeRecordSource.Entry;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KnowledgeExtractionPreviewTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final PlatformAccessService access = new PlatformAccessService(
        () -> new PlatformUser("expert", "设备员", Set.of("EXPERT"), Set.of(101L)));

    private Entry entry(String type, String id, boolean visible, String fields) throws Exception {
        return new Entry("DEMO", "101", "EV-7", type, id, "001", visible, mapper.readTree(fields));
    }

    private KnowledgeExtractionService service(Entry... rows) {
        return new KnowledgeExtractionService(access, (source, equipment, event) -> List.of(rows), "DEMO");
    }

    @Test void checksUserEquipmentAndWorkOrderScopeBeforeLoadingSources() {
        KnowledgeRecordSource unreachable = (source, equipment, event) -> {
            throw new AssertionError("越权访问不可读取来源");
        };
        var noEquipment = new KnowledgeExtractionService(access, unreachable, "DEMO");
        var anonymous = new KnowledgeExtractionService(new PlatformAccessService(() -> null), unreachable, "DEMO");
        assertThat(assertThrows(ResponseStatusException.class, () -> noEquipment.preview(102L, "EV-7"))
            .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(assertThrows(ResponseStatusException.class, () -> anonymous.preview(101L, "EV-7"))
            .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test void identicalRowsAreIdempotentAndEqualValuesRetainBothCitations() throws Exception {
        Entry a = entry("REPORT", "rep-1", true, """
            {"confirmedCause":"  明确记录  ","page":8}
            """);
        Entry b = entry("REPORT", "rep-2", true, """
            {"confirmedCause":"明确记录"}
            """);
        var service = service(a, b, a);
        var view = service.preview(101L, "EV-7");
        assertThat(service.preview(101L, "EV-7")).isEqualTo(view);
        assertThat(view.recordIds()).containsExactly("rep-1", "rep-2");
        assertThat(view.cause().state()).isEqualTo("FOUND");
        assertThat(view.cause().candidates()).hasSize(2);
        var first = view.cause().candidates().get(0);
        assertThat(first.value()).isEqualTo("明确记录");
        assertThat(first.excerpt()).isEqualTo("  明确记录  ");
        assertThat(first.version()).isEqualTo("001");
        assertThat(first.page()).isEqualTo(8);
        assertThat(view.cause().candidates().get(1).page()).isNull();
        assertThat(view.result().state()).isEqualTo("MISSING");
    }

    @Test void sourceConflictIsReportedOnlyWhenBothRowsAreVisible() throws Exception {
        Entry a = entry("REPORT", "rep-1", true, """
            {"confirmedCause":"原因甲"}
            """);
        String mismatch = """
            {"confirmedCause":"原因乙"}
            """;
        var ex = assertThrows(ResponseStatusException.class, () ->
            service(a, entry("REPORT", "rep-1", true, mismatch)).preview(101L, "EV-7"));
        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ex.getReason()).doesNotContain("原因甲", "原因乙");
        var hidden = entry("REPORT", "rep-1", false, mismatch);
        var view = service(a, hidden, entry("REPORT", "rep-2", false, mismatch)).preview(101L, "EV-7");
        assertThat(view.cause().state()).isEqualTo("FOUND");
        assertThat(view.recordIds()).containsExactly("rep-1");
        assertThat(mapper.writeValueAsString(view)).doesNotContain("原因乙", "rep-2");
        assertThat(assertThrows(ResponseStatusException.class, () -> service(hidden).preview(101L, "EV-7"))
            .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test void usesActualConsumptionWithoutMergingLinesOrInventingValues() throws Exception {
        Entry order = entry("ORDER", "WO-23", true, """
            {"executed":"复核","workBillNo":"WB-123","status":"已完工","usage":[
                {"materialName":"垫片","materialCode":"00005","consumption":3,"unit":"件"},
                {"materialName":"垫片","consumption":0},
                {"materialName":"垫片","consumption":null}
            ]}
            """);
        var view = service(order, order).preview(101L, "EV-7");
        assertThat(view.parts()).hasSize(3);
        assertThat(view.parts().get(0).consumption()).isEqualTo("3");
        assertThat(view.parts().get(0).materialCode()).isEqualTo("00005");
        assertThat(view.parts().get(1).materialCode()).isNull();
        assertThat(view.parts().get(1).consumption()).isEqualTo("0");
        assertThat(view.parts().get(1).path()).isEqualTo("fields.usage[1]");
        assertThat(view.parts().get(2).consumption()).isNull();
        assertThat(view.result().state()).isEqualTo("MISSING");
    }
}
