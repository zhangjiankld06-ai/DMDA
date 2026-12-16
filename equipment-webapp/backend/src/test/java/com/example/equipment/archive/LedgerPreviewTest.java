package com.example.equipment.archive;

import static com.example.equipment.archive.ArchiveData.*;
import static com.example.equipment.archive.LedgerTemplateProvider.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class LedgerPreviewTest {
    private final Device device = new Device("8", "47", "TEST", "00071", "009", "泵", "P", "", "", "", "");
    private final FileVersion file = new FileVersion("doc", "", "", "", "", "", "", "file", "pump.pdf",
        "2", "a".repeat(64));
    private final Evidence evidence = new Evidence("doc", "file", "pump.pdf", "2", file.sha256(), "501",
        "flow", null, "p2", "流量", "m³/h");
    private final Target target = new Target("ID", "Q", "flow", "流量", "m³/h", "number", 20, 2);

    private Field field(String original, String detected, Double confidence) {
        return new Field("12", "ID", "Q", "现场流量", original, "m³/h", "number", 18, 1,
            detected, confidence, evidence, null);
    }

    private LedgerPreview assemble(List<Target> targets, Field... fields) {
        var template = new Template("TEST", "T", "1", List.of("47"), targets);
        var detail = new Detail(device, List.of(file), List.of(fields), List.of(), List.of(), 0.8, "", List.of());
        return LedgerPreview.assemble(detail, template);
    }

    @Test void usesTemplateOrderAndBothIdentifiersEvenIfDisplayNamesDifferOrRepeat() {
        var wrongId = new Target("OTHER", "Q", "new", "现场流量", "m³/h", "number", 5, 1);
        var wrongCode = new Target("ID", "X", "other", "现场流量", "m³/h", "number", 5, 1);
        var rows = assemble(List.of(wrongCode, target, wrongId), field(" ", "0", .8)).fields();
        assertThat(rows).extracting(LedgerPreview.Row::target).containsExactly("other", "flow", "new");
        assertThat(rows).extracting(LedgerPreview.Row::reason).containsExactly("NO_PARAMETER", null, "NO_PARAMETER");
        assertThat(rows.get(1).sourceName()).isEqualTo("现场流量");
        assertThat(rows.get(1).original()).isNull();
        assertThat(rows.get(1).detected()).isEqualTo("0");
        assertThat(rows.get(1).status()).isEqualTo("ADD");
        assertThat(rows.get(1).confidenceState()).isEqualTo("HIGH");
    }

    @Test void rejectsDuplicateTargetsAndBlocksAmbiguousSources() {
        assertThatThrownBy(() -> assemble(List.of(target, target)))
            .isInstanceOf(ResponseStatusException.class);
        var row = assemble(List.of(target), field("1", "2", .9), field("1", "3", .5)).fields().get(0);
        assertThat(row.status()).isEqualTo("HOLD");
        assertThat(row.reason()).isEqualTo("MULTIPLE_MATCHES");
        assertThat(row.evidence()).isNull();
        assertThat(row.detected()).isNull();
    }

    @Test void comparesExactDecimalsAndKeepsTextLeadingZeros() {
        var row = assemble(List.of(target), field("30", "30.0", 1.1)).fields().get(0);
        assertThat(row.status()).isEqualTo("SAME");
        assertThat(row.detected()).isEqualTo("30.0");
        assertThat(row.confidence()).isNull();
        assertThat(row.confidenceState()).isEqualTo("UNKNOWN");
        var precise = assemble(List.of(target), field("9007199254740992", "9007199254740993", .79)).fields().get(0);
        assertThat(precise.status()).isEqualTo("DIFFERENT");
        assertThat(precise.confidenceState()).isEqualTo("LOW");
        var code = new Target("ID", "Q", "text", "代码", "m³/h", "text", 6, null);
        var text = new Field("1", "ID", "Q", "代码", "7", "m³/h", "text", 6, null, "007", .9, evidence, null);
        var result = assemble(List.of(code), text).fields().get(0);
        assertThat(result.status()).isEqualTo("DIFFERENT");
        assertThat(result.detected()).isEqualTo("007");
    }

    @Test void appliesStricterLimitsFromBothSidesAndHonorsExistingHold() {
        for (String invalid : List.of("1.23", "1e3", "12,5", "1".repeat(19))) {
            var row = assemble(List.of(target), field("", invalid, .9)).fields().get(0);
            assertThat(row.reason()).isEqualTo("INVALID_VALUE");
            assertThat(row.status()).isEqualTo("HOLD");
        }
        var strict = new Target("ID", "Q", "flow", "流量", "m³/h", "number", 3, 0);
        for (String invalid : List.of("1.5", "1000")) {
            assertThat(assemble(List.of(strict), field("", invalid, null)).fields().get(0).reason())
                .isEqualTo("INVALID_VALUE");
        }
        var held = new Field("1", "ID", "Q", "流量", "0", "m³/h", "number", 9, 1, "2", 1.0, evidence, "待核查");
        assertThat(assemble(List.of(target), held).fields().get(0).reason()).isEqualTo("SOURCE_HOLD");
    }
}
