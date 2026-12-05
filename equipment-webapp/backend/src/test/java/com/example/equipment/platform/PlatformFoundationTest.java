package com.example.equipment.platform;

import com.example.equipment.agent.AgentToolPolicy;
import com.example.equipment.agent.AgentToolSpec;
import com.example.equipment.entity.Equipment;
import com.example.equipment.platform.audit.PlatformAuditLog;
import com.example.equipment.platform.audit.PlatformAuditLogRepository;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.equipment.EquipmentExternalMapping;
import com.example.equipment.platform.equipment.EquipmentExternalMappingRepository;
import com.example.equipment.platform.equipment.EquipmentOverviewService;
import com.example.equipment.platform.equipment.PlatformEquipmentController;
import com.example.equipment.platform.identity.ConfiguredIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PlatformFoundationTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void defaultIdentityIsExplicitlyForLocalDevelopment() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(ConfiguredIdentityProvider.class);
            context.refresh();

            PlatformUser user = context.getBean(ConfiguredIdentityProvider.class).currentUser();

            assertEquals("local-expert", user.userId());
            assertTrue(user.displayName().contains("开发"));
            assertEquals(Set.of("EXPERT"), user.roles());
            assertTrue(user.hasRole("EXPERT"));
        }
    }

    @Test
    void auditKeepsConfiguredActorAndSerializesChanges() throws Exception {
        ConfiguredIdentityProvider provider = new ConfiguredIdentityProvider(
                "expert-01", "设备专家", Set.of("EXPERT"));
        PlatformAuditLogRepository repository = mock(PlatformAuditLogRepository.class);
        PlatformAuditService service = new PlatformAuditService(provider, repository, mapper);

        service.audit("knowledge", "publish", "document", "D-1",
                Map.of("status", "REVIEWED"), Map.of("status", "PUBLISHED"), "SUCCESS", null);

        ArgumentCaptor<PlatformAuditLog> captor = ArgumentCaptor.forClass(PlatformAuditLog.class);
        verify(repository).save(captor.capture());
        PlatformAuditLog log = captor.getValue();
        assertEquals("expert-01", log.getActorId());
        assertEquals("设备专家", log.getActorName());
        assertEquals(Set.of("EXPERT"), mapper.readValue(log.getActorRolesJson(),
                mapper.getTypeFactory().constructCollectionType(Set.class, String.class)));
        assertEquals("knowledge", log.getModule());
        assertEquals("publish", log.getAction());
        assertEquals("document", log.getTargetType());
        assertEquals("D-1", log.getTargetId());
        assertEquals("REVIEWED", mapper.readTree(log.getBeforeJson()).get("status").asText());
        assertEquals("PUBLISHED", mapper.readTree(log.getAfterJson()).get("status").asText());
        assertEquals("SUCCESS", log.getResult());
        assertNull(log.getError());
        assertNotNull(log.getRequestId());
        assertNotNull(log.getCreatedAt());
    }

    @Test
    void writeAgentToolsRequireConfirmationAndReadOnlyToolsDoNot() {
        Map<String, String> writePermissions = Map.of(
                "promote_batch", "BATCH_PROMOTE",
                "execute_package", "BATCH_WRITE",
                "fix_row", "BATCH_WRITE");
        writePermissions.forEach((name, permission) -> {
            AgentToolSpec spec = AgentToolPolicy.of(name);
            assertTrue(spec.write(), name + " 必须声明为写工具");
            assertEquals(permission, spec.permission());
            assertEquals("EXPLICIT_CONFIRM", spec.confirmationPolicy());
        });

        for (String name : List.of("list_packages", "list_batches", "query_equipments", "get_stats")) {
            AgentToolSpec spec = AgentToolPolicy.of(name);
            assertFalse(spec.write(), name + " 不应声明为写工具");
            assertEquals("READ", spec.permission());
            assertEquals("NONE", spec.confirmationPolicy());
        }
    }

    @Test
    void overviewApiReturnsEquipmentAndExternalMappings() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        Equipment equipment = new Equipment();
        equipment.setId(7L);
        equipment.setEquipmentCode("P-101");
        equipment.setEquipmentName("原油泵");
        EquipmentExternalMapping mapping = new EquipmentExternalMapping();
        mapping.setId(11L);
        mapping.setEquipmentId(7L);
        mapping.setSourceSystem("ERP");
        mapping.setExternalEquipmentCode("ERP-P-101");
        mapping.setMappingMetadataJson("{\"plant\":\"A\"}");
        mapping.setEnabled(true);
        when(equipmentRepository.findById(7L)).thenReturn(Optional.of(equipment));
        when(mappingRepository.findByEquipmentIdOrderByIdAsc(7L)).thenReturn(List.of(mapping));
        EquipmentOverviewService service = new EquipmentOverviewService(equipmentRepository, mappingRepository);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/7/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipment.id").value(7))
                .andExpect(jsonPath("$.equipment.equipmentCode").value("P-101"))
                .andExpect(jsonPath("$.externalMappings.length()").value(1))
                .andExpect(jsonPath("$.externalMappings[0].sourceSystem").value("ERP"))
                .andExpect(jsonPath("$.externalMappings[0].externalEquipmentCode").value("ERP-P-101"));
    }

    @Test
    void overviewRejectsMissingEquipmentBeforeReadingMappings() {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        when(equipmentRepository.findById(99L)).thenReturn(Optional.empty());
        EquipmentOverviewService service = new EquipmentOverviewService(equipmentRepository, mappingRepository);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.overview(99L));

        assertEquals("设备不存在：99", error.getMessage());
        verify(mappingRepository, never()).findByEquipmentIdOrderByIdAsc(any());
    }

    @Test
    void migrationAndSchemaContainTheSameCompleteMvpTables() throws Exception {
        Map<String, String> migration = createStatements(script("migration_20261205_platform_mvp.sql"));
        Map<String, String> schema = createStatements(script("schema_ledger.sql"));
        Map<String, Set<String>> requiredColumns = requiredMvpColumns();

        assertEquals(requiredColumns.keySet(), migration.keySet());
        requiredColumns.forEach((table, columns) -> {
            assertTrue(columnsOf(migration.get(table)).containsAll(columns),
                    table + " 缺少字段 " + columns);
            assertTrue(schema.containsKey(table), "schema_ledger.sql 缺少 " + table);
            assertEquals(canonical(migration.get(table)), canonical(schema.get(table)),
                    table + " 在迁移脚本和初始化 schema 中不一致");
        });
        assertTrue(canonical(migration.get("equipment_external_mapping")).contains(
                "UNIQUE KEY uk_equipment_external_mapping (source_system, external_equipment_code)"));
        assertTrue(canonical(migration.get("business_draft")).contains(
                "UNIQUE KEY uk_business_draft_advice (advice_id, advice_version)"));
        assertTrue(canonical(migration.get("business_draft")).contains(
                "UNIQUE KEY uk_business_draft_idempotency (idempotency_key)"));
    }

    private String script(String name) throws IOException {
        return Files.readString(Path.of("..", "scripts", name));
    }

    private Map<String, String> createStatements(String sql) {
        String withoutComments = sql.replaceAll("(?m)^\\s*--.*$", "");
        Matcher matcher = Pattern.compile(
                "CREATE TABLE IF NOT EXISTS\\s+(\\w+)\\s*\\((.*?)\\)\\s*ENGINE=",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(withoutComments);
        Map<String, String> statements = new LinkedHashMap<>();
        while (matcher.find()) {
            statements.put(matcher.group(1), matcher.group(0));
        }
        return statements;
    }

    private Set<String> columnsOf(String statement) {
        String body = statement.substring(statement.indexOf('(') + 1, statement.lastIndexOf(')'));
        return Arrays.stream(body.split("\\R"))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .filter(line -> !line.matches("(?i)^(PRIMARY|UNIQUE|KEY|CONSTRAINT)\\b.*"))
                .map(line -> line.split("\\s+")[0].replace("`", "").toLowerCase())
                .collect(Collectors.toSet());
    }

    private String canonical(String statement) {
        return statement.replaceAll("\\s+", " ").trim();
    }

    private Map<String, Set<String>> requiredMvpColumns() {
        Map<String, Set<String>> tables = new LinkedHashMap<>();
        tables.put("platform_audit_log", Set.of("id", "actor_id", "actor_name", "actor_roles_json",
                "module", "action", "target_type", "target_id", "before_json", "after_json",
                "result", "error", "request_id", "created_at"));
        tables.put("equipment_external_mapping", Set.of("id", "equipment_id", "source_system",
                "external_equipment_code", "mapping_metadata_json", "enabled", "created_at", "updated_at"));
        tables.put("knowledge_document", Set.of("id", "attachment_id", "equipment_id", "doc_type",
                "title", "version", "source", "applicable_scope", "permission_scope", "review_status",
                "reviewer_id", "reviewed_at", "parse_status", "parse_error", "created_by", "created_at", "updated_at"));
        tables.put("knowledge_chunk", Set.of("id", "document_id", "chunk_no", "content", "page_no",
                "vector_ref", "metadata_json", "created_at"));
        tables.put("knowledge_case", Set.of("id", "equipment_type", "equipment_id", "title", "symptom",
                "fault_part", "cause", "inspection_process", "action", "repair_result", "source_document_id",
                "source_anomaly_id", "source_draft_id", "review_status", "reviewer_id", "reviewed_at",
                "created_by", "created_at", "updated_at"));
        tables.put("anomaly_event", Set.of("id", "event_no", "equipment_id", "description", "source",
                "status", "created_by", "created_at", "updated_at"));
        tables.put("analysis_report", Set.of("id", "anomaly_id", "summary", "evidence_json",
                "confidence_note", "model_version", "status", "failure_reason", "created_at", "updated_at"));
        tables.put("repair_advice", Set.of("id", "analysis_id", "content", "risk_note", "citations_json",
                "rule_check_json", "version", "review_status", "created_at", "updated_at"));
        tables.put("review_task", Set.of("id", "target_type", "target_id", "reviewer_id", "status",
                "comment", "version", "created_at", "updated_at"));
        tables.put("business_draft", Set.of("id", "advice_id", "advice_version", "draft_type", "content_json",
                "status", "external_reference", "idempotency_key", "last_error", "execution_result",
                "created_by", "created_at", "updated_at", "completed_at"));
        return tables;
    }
}
