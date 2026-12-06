package com.example.equipment.platform;

import com.example.equipment.agent.AgentToolPolicy;
import com.example.equipment.agent.AgentToolSpec;
import com.example.equipment.entity.Equipment;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditLog;
import com.example.equipment.platform.audit.PlatformAuditLogRepository;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.audit.PlatformRequestContext;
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
import org.springframework.core.env.MapPropertySource;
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
    void productionIdentityDefaultsToAnonymous() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(ConfiguredIdentityProvider.class);
            context.refresh();

            assertNull(context.getBean(ConfiguredIdentityProvider.class).currentUser());
        }
    }

    @Test
    void developmentIdentityRequiresExplicitOptIn() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "test", Map.of("platform.identity.dev-enabled", "true",
                            "platform.identity.equipment-ids", "7, 11")));
            context.register(ConfiguredIdentityProvider.class);
            context.refresh();

            PlatformUser user = context.getBean(ConfiguredIdentityProvider.class).currentUser();
            assertNotNull(user);
            assertEquals("local-expert", user.userId());
            assertTrue(user.displayName().contains("开发"));
            assertEquals(Set.of("EXPERT"), user.roles());
            assertEquals(Set.of(7L, 11L), user.equipmentIds());
            assertTrue(user.hasRole("EXPERT"));
        }
    }

    @Test
    void auditKeepsConfiguredActorAndSerializesChanges() throws Exception {
        ConfiguredIdentityProvider provider = new ConfiguredIdentityProvider(
                "expert-01", "设备专家", Set.of("EXPERT"));
        PlatformAuditLogRepository repository = mock(PlatformAuditLogRepository.class);
        PlatformAuditService service = new PlatformAuditService(provider, repository, mapper,
                new PlatformRequestContext());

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
        Map<String, String> confirmations = new LinkedHashMap<>();
        confirmations.put("promote_batch", "SERVER_PENDING_ACTION");
        confirmations.put("execute_package", "SERVER_PENDING_ACTION");
        confirmations.put("fix_row", "SERVER_PENDING_ACTION");
        confirmations.put("validate_batch", "SERVER_PENDING_ACTION");
        confirmations.put("generate_report", "SERVER_PENDING_ACTION");
        confirmations.put("propose_template_patch", "SERVER_PROPOSAL");
        confirmations.forEach((name, confirmation) -> {
            AgentToolSpec spec = AgentToolPolicy.of(name);
            assertTrue(spec.write(), name + " 必须声明为状态改变工具");
            assertFalse(spec.permission().isBlank());
            assertEquals(confirmation, spec.confirmationPolicy());
        });

        for (String name : List.of("list_packages", "list_batches", "list_issues",
                "query_equipments", "get_stats", "list_dict_values", "list_rules")) {
            AgentToolSpec spec = AgentToolPolicy.of(name);
            assertFalse(spec.write(), name + " 不应声明为写工具");
            assertEquals("READ_ALL", spec.permission());
            assertEquals("NONE", spec.confirmationPolicy());
        }
        assertThrows(IllegalArgumentException.class, () -> AgentToolPolicy.of("unknown_write_tool"));
    }

    @Test
    void everyAgentToolDeclaresPurposeInputSchemaAndAuditPolicy() {
        List<String> names = List.of("list_packages", "execute_package", "list_batches", "validate_batch",
                "list_issues", "generate_report", "fix_row", "promote_batch", "query_equipments",
                "get_stats", "list_dict_values", "list_rules", "propose_template_patch");

        for (String name : names) {
            AgentToolSpec spec = AgentToolPolicy.of(name);
            assertFalse(spec.purpose().isBlank(), name + " 缺少用途");
            assertEquals("object", spec.inputSchema().get("type"), name + " 缺少对象输入结构");
            assertTrue(spec.inputSchema().get("properties") instanceof Map, name + " 缺少输入属性");
            assertEquals(spec.write() ? "SUCCESS_AND_FAILURE" : "READ_ONLY", spec.auditPolicy());
        }
        AgentToolSpec fix = AgentToolPolicy.of("fix_row");
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) fix.inputSchema().get("properties");
        assertEquals(Set.of("batchId", "rowNo", "field", "value"), properties.keySet());
    }

    @Test
    void overviewApiReturnsEquipmentAndExternalMappings() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        Equipment equipment = new Equipment();
        equipment.setId(7L);
        equipment.setEquipmentCode("P-101");
        equipment.setEquipmentName("原油泵");
        equipment.setErpCode("SENSITIVE-ERP");
        equipment.setCompanyCode("SENSITIVE-COMPANY");
        equipment.setCostCenterCode("SENSITIVE-COST");
        EquipmentExternalMapping mapping = new EquipmentExternalMapping();
        mapping.setId(11L);
        mapping.setEquipmentId(7L);
        mapping.setSourceSystem("ERP");
        mapping.setExternalEquipmentCode("ERP-P-101");
        mapping.setMappingMetadataJson("{\"plant\":\"A\"}");
        mapping.setEnabled(true);
        when(equipmentRepository.findById(7L)).thenReturn(Optional.of(equipment));
        when(mappingRepository.findByEquipmentIdOrderByIdAsc(7L)).thenReturn(List.of(mapping));
        EquipmentOverviewService service = overviewService(equipmentRepository, mappingRepository,
                new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/7/overview")
                        .header("X-User-Id", "attacker")
                        .header("X-Roles", "VIEWER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipment.id").value(7))
                .andExpect(jsonPath("$.equipment.equipmentCode").value("P-101"))
                .andExpect(jsonPath("$.equipment.equipmentName").value("原油泵"))
                .andExpect(jsonPath("$.equipment.erpCode").doesNotExist())
                .andExpect(jsonPath("$.equipment.companyCode").doesNotExist())
                .andExpect(jsonPath("$.equipment.costCenterCode").doesNotExist())
                .andExpect(jsonPath("$.externalMappings.length()").value(1))
                .andExpect(jsonPath("$.externalMappings[0].sourceSystem").value("ERP"))
                .andExpect(jsonPath("$.externalMappings[0].externalEquipmentCode").value("ERP-P-101"));
    }

    @Test
    void overviewReturnsNotFoundForMissingExpertEquipment() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        when(equipmentRepository.findById(99L)).thenReturn(Optional.empty());
        EquipmentOverviewService service = overviewService(equipmentRepository, mappingRepository,
                new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(99L)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/99/overview"))
                .andExpect(status().isNotFound());

        verify(mappingRepository, never()).findByEquipmentIdOrderByIdAsc(any());
    }

    @Test
    void overviewRejectsEmptyRolesEvenWithForgedExpertHeaders() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        EquipmentOverviewService service = overviewService(equipmentRepository, mappingRepository,
                new PlatformUser("user-01", "无角色用户", Set.of()));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/7/overview")
                        .header("X-User-Id", "expert-01")
                        .header("X-Roles", "EXPERT"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(equipmentRepository, mappingRepository);
    }

    @Test
    void overviewRejectsAnonymousIdentity() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        EquipmentOverviewService service = overviewService(equipmentRepository, mappingRepository, null);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/7/overview"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(equipmentRepository, mappingRepository);
    }

    @Test
    void overviewRejectsExpertOutsideAuthorizedEquipmentScope() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        EquipmentOverviewService service = overviewService(equipmentRepository, mappingRepository,
                new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/8/overview"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(equipmentRepository, mappingRepository);
    }

    @Test
    void overviewEmptyEquipmentScopeFailsClosed() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        EquipmentOverviewService service = overviewService(equipmentRepository, mappingRepository,
                new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of()));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/7/overview"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(equipmentRepository, mappingRepository);
    }

    @Test
    void overviewRejectsMalformedEquipmentId() throws Exception {
        EquipmentRepository equipmentRepository = mock(EquipmentRepository.class);
        EquipmentExternalMappingRepository mappingRepository = mock(EquipmentExternalMappingRepository.class);
        EquipmentOverviewService service = overviewService(equipmentRepository, mappingRepository,
                new PlatformUser("expert-01", "设备专家", Set.of("EXPERT")));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlatformEquipmentController(service)).build();

        mvc.perform(get("/api/platform/equipment/not-a-number/overview"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(equipmentRepository, mappingRepository);
    }

    private EquipmentOverviewService overviewService(EquipmentRepository equipmentRepository,
                                                      EquipmentExternalMappingRepository mappingRepository,
                                                      PlatformUser user) {
        return new EquipmentOverviewService(equipmentRepository, mappingRepository,
                new PlatformAccessService(() -> user));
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
        assertForeignKey(migration, "knowledge_chunk", "document_id", "knowledge_document");
        assertForeignKey(migration, "analysis_report", "anomaly_id", "anomaly_event");
        assertForeignKey(migration, "business_draft", "advice_id", "repair_advice");
        assertForeignKey(migration, "repair_advice", "analysis_id", "analysis_report");
        assertForeignKey(migration, "equipment_external_mapping", "equipment_id", "equipment");
        assertForeignKey(migration, "anomaly_event", "equipment_id", "equipment");
        assertForeignKey(migration, "knowledge_document", "attachment_id", "attachment");
        assertForeignKey(migration, "knowledge_document", "equipment_id", "equipment");
        assertForeignKey(migration, "knowledge_case", "source_document_id", "knowledge_document");
        assertForeignKey(migration, "knowledge_case", "source_anomaly_id", "anomaly_event");
        assertForeignKey(migration, "knowledge_case", "source_draft_id", "business_draft");
        assertForeignKey(migration, "knowledge_case", "equipment_id", "equipment");
    }

    @Test
    void legacyKnowledgeCaseUpgradeAddsSourceColumnsWithCurrentSchemaTypes() throws Exception {
        String legacyTable = """
                CREATE TABLE knowledge_case (
                  id BIGINT PRIMARY KEY,
                  source_document_id BIGINT,
                  source_anomaly_id BIGINT
                )
                """;
        Set<String> legacyColumns = columnsOf(legacyTable);
        assertFalse(legacyColumns.contains("source_page_no"));
        assertFalse(legacyColumns.contains("source_version"));

        Path upgradePath = Path.of("..", "scripts", "migration_20261206_knowledge_case_source.sql");
        assertTrue(Files.exists(upgradePath), "缺少旧版 knowledge_case 独立升级脚本");
        String upgrade = Files.readString(upgradePath);
        Matcher alter = Pattern.compile("ALTER\\s+TABLE\\s+knowledge_case\\b(.*?);",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(upgrade);
        assertTrue(alter.find(), "升级脚本必须 ALTER 旧 knowledge_case 表");
        Matcher addColumn = Pattern.compile(
                "ADD\\s+COLUMN\\s+(source_page_no|source_version)\\s+(INT)\\s+NULL",
                Pattern.CASE_INSENSITIVE).matcher(alter.group(1));
        Map<String, String> addedTypes = new LinkedHashMap<>();
        while (addColumn.find()) {
            addedTypes.put(addColumn.group(1).toLowerCase(), addColumn.group(2).toUpperCase());
        }
        Set<String> upgradedColumns = new java.util.HashSet<>(legacyColumns);
        upgradedColumns.addAll(addedTypes.keySet());

        assertEquals(Map.of("source_page_no", "INT", "source_version", "INT"), addedTypes);
        assertTrue(upgradedColumns.containsAll(Set.of("source_page_no", "source_version")));
        String currentSchema = createStatements(script("schema_ledger.sql")).get("knowledge_case");
        assertTrue(canonical(currentSchema).contains("source_page_no INT"));
        assertTrue(canonical(currentSchema).contains("source_version INT"));
        assertFalse(upgrade.toUpperCase().contains("CREATE TABLE"), "升级脚本不得重复建新表");
        assertTrue(upgrade.contains("仅适用于已存在旧版 knowledge_case 表"));
        assertTrue(upgrade.contains("不得对新库重复执行"));
    }

    private void assertForeignKey(Map<String, String> statements, String table, String column,
                                  String referencedTable) {
        String constraintName = switch (table) {
            case "knowledge_chunk" -> "fk_knowledge_chunk_document";
            case "analysis_report" -> "fk_analysis_report_anomaly";
            case "business_draft" -> "fk_business_draft_advice";
            case "repair_advice" -> "fk_repair_advice_analysis";
            case "equipment_external_mapping" -> "fk_equipment_mapping_equipment";
            case "anomaly_event" -> "fk_anomaly_event_equipment";
            case "knowledge_document" -> switch (column) {
                case "attachment_id" -> "fk_knowledge_document_attachment";
                case "equipment_id" -> "fk_knowledge_document_equipment";
                default -> throw new IllegalArgumentException("未知文档关联：" + column);
            };
            case "knowledge_case" -> switch (column) {
                case "equipment_id" -> "fk_knowledge_case_equipment";
                case "source_document_id" -> "fk_knowledge_case_document";
                case "source_anomaly_id" -> "fk_knowledge_case_anomaly";
                case "source_draft_id" -> "fk_knowledge_case_draft";
                default -> throw new IllegalArgumentException("未知案例关联：" + column);
            };
            default -> throw new IllegalArgumentException("未知测试表：" + table);
        };
        assertTrue(canonical(statements.get(table)).contains(
                "CONSTRAINT " + constraintName + " FOREIGN KEY (" + column + ") REFERENCES "
                        + referencedTable + " (id)"));
        assertTrue(canonical(statements.get(table)).contains(column + " BIGINT"),
                table + "." + column + " 必须为 BIGINT");
        if (statements.containsKey(referencedTable)) {
            assertTrue(canonical(statements.get(referencedTable)).contains("id BIGINT"),
                    referencedTable + ".id 必须为 BIGINT");
        } else {
            assertTrue(Set.of("equipment", "attachment").contains(referencedTable),
                    "缺少外部主表类型说明：" + referencedTable);
        }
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
        tables.put("agent_pending_action", Set.of("id", "session_id", "user_id", "tool_name",
                "args_json", "args_hash", "summary", "status", "created_at", "expires_at", "consumed_at"));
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
                "fault_part", "cause", "inspection_process", "action", "repair_result", "permission_scope",
                "source_document_id", "source_page_no", "source_version", "source_anomaly_id", "source_draft_id",
                "review_status", "reviewer_id",
                "reviewed_at", "created_by", "created_at", "updated_at"));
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
