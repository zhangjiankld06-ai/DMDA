package com.example.equipment.workorder;

import com.example.equipment.workorder.entity.WorkOrderCommand;
import com.example.equipment.workorder.entity.WorkOrderMirror;
import com.example.equipment.workorder.repository.WorkOrderCommandRepository;
import com.example.equipment.workorder.repository.WorkOrderMirrorRepository;
import jakarta.persistence.Column;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkOrderPersistenceContractTest {

    @Test
    void entitiesDeclareExpectedTablesAndKeyColumns() throws Exception {
        assertEquals("integration_work_order", WorkOrderMirror.class.getAnnotation(Table.class).name());
        assertColumns(WorkOrderMirror.class, Map.ofEntries(
                Map.entry("id", "id"),
                Map.entry("sourceSystem", "source_system"),
                Map.entry("externalWorkOrderId", "external_work_order_id"),
                Map.entry("standardStatus", "standard_status"),
                Map.entry("remoteStatus", "remote_status"),
                Map.entry("title", "title"),
                Map.entry("deviceExternalCode", "device_external_code"),
                Map.entry("snapshotJson", "snapshot_json"),
                Map.entry("lastSyncedAt", "last_synced_at"),
                Map.entry("version", "version"),
                Map.entry("createdAt", "created_at"),
                Map.entry("updatedAt", "updated_at")
        ));

        assertEquals("integration_work_order_command",
                WorkOrderCommand.class.getAnnotation(Table.class).name());
        assertColumns(WorkOrderCommand.class, Map.ofEntries(
                Map.entry("id", "id"),
                Map.entry("commandId", "command_id"),
                Map.entry("agentActionId", "agent_action_id"),
                Map.entry("type", "type"),
                Map.entry("operatorId", "operator_id"),
                Map.entry("externalWorkOrderId", "external_work_order_id"),
                Map.entry("payloadJson", "payload_json"),
                Map.entry("resultJson", "result_json"),
                Map.entry("writeAttempted", "write_attempted"),
                Map.entry("status", "status"),
                Map.entry("remoteStatusBefore", "remote_status_before"),
                Map.entry("remoteStatusAfter", "remote_status_after"),
                Map.entry("correlationId", "correlation_id"),
                Map.entry("errorCode", "error_code"),
                Map.entry("errorMessage", "error_message"),
                Map.entry("createdAt", "created_at"),
                Map.entry("completedAt", "completed_at")
        ));
    }

    @Test
    void entitiesDeclareMirrorAndCommandUniqueConstraints() {
        assertEquals(Set.of("source_system", "external_work_order_id"),
                uniqueColumns(WorkOrderMirror.class, "uk_work_order_mirror"));
        assertEquals(Set.of("command_id"),
                uniqueColumns(WorkOrderCommand.class, "uk_work_order_command"));
    }

    @Test
    void commandPayloadUsesMediumTextForNormalizedArguments() throws Exception {
        Column payload = WorkOrderCommand.class.getDeclaredField("payloadJson")
                .getAnnotation(Column.class);

        assertNotNull(payload);
        assertEquals("MEDIUMTEXT", payload.columnDefinition());
    }

    @Test
    void resultSnapshotUsesMediumTextAndMirrorVersionUsesJpaOptimisticLocking() throws Exception {
        Column result = WorkOrderCommand.class.getDeclaredField("resultJson").getAnnotation(Column.class);
        assertNotNull(result);
        assertEquals("MEDIUMTEXT", result.columnDefinition());
        assertNotNull(WorkOrderMirror.class.getDeclaredField("version").getAnnotation(Version.class));
    }

    @Test
    void repositoriesExposeMirrorAndCommandLookups() throws Exception {
        Method mirrorLookup = WorkOrderMirrorRepository.class.getMethod(
                "findBySourceSystemAndExternalWorkOrderId", String.class, String.class);
        Method commandLookup = WorkOrderCommandRepository.class.getMethod("findByCommandId", String.class);

        assertEquals(Optional.class, mirrorLookup.getReturnType());
        assertEquals(Optional.class, commandLookup.getReturnType());
        assertEquals(List.class, WorkOrderCommandRepository.class
                .getMethod("findByStatusInOrderByCreatedAtAsc", Collection.class).getReturnType());
    }

    @Test
    void mirrorLookupDeclaresPessimisticWriteLock() throws Exception {
        Method lookup = WorkOrderMirrorRepository.class.getMethod(
                "findBySourceSystemAndExternalWorkOrderIdForUpdate", String.class, String.class);
        Lock lock = lookup.getAnnotation(Lock.class);
        assertNotNull(lock);
        assertEquals(LockModeType.PESSIMISTIC_WRITE, lock.value());
        assertNotNull(lookup.getAnnotation(Query.class));
    }

    @Test
    void commandLookupDeclaresPessimisticWriteLock() throws Exception {
        Method lookup = WorkOrderCommandRepository.class.getMethod("findByIdForUpdate", Long.class);
        Lock lock = lookup.getAnnotation(Lock.class);

        assertNotNull(lock);
        assertEquals(LockModeType.PESSIMISTIC_WRITE, lock.value());
        assertNotNull(lookup.getAnnotation(Query.class));
    }

    @Test
    void migrationAndLedgerContainOnlyTheSameAdditiveWorkOrderTables() throws Exception {
        String migration = script("2026-12-11_work_order_integration.sql");
        String ledger = script("schema_ledger.sql");
        String mirror = createStatement(migration, "integration_work_order");
        String command = createStatement(migration, "integration_work_order_command");

        assertNotNull(mirror);
        assertNotNull(command);
        assertEquals(canonical(mirror), canonical(createStatement(ledger, "integration_work_order")));
        assertEquals(canonical(command), canonical(createStatement(ledger, "integration_work_order_command")));
        assertTrue(canonical(mirror).contains(
                "UNIQUE KEY uk_work_order_mirror (source_system, external_work_order_id)"));
        assertTrue(canonical(command).contains("UNIQUE KEY uk_work_order_command (command_id)"));
        assertTrue(canonical(command).contains("payload_json MEDIUMTEXT"));
        assertTrue(canonical(command).contains("result_json MEDIUMTEXT"));
        assertTrue(canonical(command).contains("write_attempted BOOLEAN NOT NULL DEFAULT FALSE"));

        String withoutComments = migration.replaceAll("(?m)^\\s*--.*$", "");
        assertFalse(Pattern.compile("\\b(DROP|DELETE|TRUNCATE|ALTER)\\b", Pattern.CASE_INSENSITIVE)
                .matcher(withoutComments).find());
        assertTrue(Arrays.stream(withoutComments.split(";"))
                .map(String::strip)
                .filter(statement -> !statement.isEmpty())
                .allMatch(statement -> statement.matches("(?is)USE\\s+equipment_db")
                        || statement.matches("(?is)CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+.*")));
    }

    private static void assertColumns(Class<?> entityType, Map<String, String> expected) throws Exception {
        for (Map.Entry<String, String> field : expected.entrySet()) {
            Column column = entityType.getDeclaredField(field.getKey()).getAnnotation(Column.class);
            assertNotNull(column, entityType.getSimpleName() + "." + field.getKey() + " 缺少 @Column");
            assertEquals(field.getValue(), column.name());
        }
    }

    private static Set<String> uniqueColumns(Class<?> entityType, String constraintName) {
        return Arrays.stream(entityType.getAnnotation(Table.class).uniqueConstraints())
                .filter(constraint -> constraint.name().equals(constraintName))
                .map(UniqueConstraint::columnNames)
                .map(Set::of)
                .findFirst()
                .orElse(null);
    }

    private static String script(String name) throws Exception {
        return Files.readString(Path.of("..", "scripts", name));
    }

    private static String createStatement(String sql, String table) {
        Matcher matcher = Pattern.compile(
                        "CREATE TABLE IF NOT EXISTS\\s+" + table + "\\s*\\((.*?)\\)\\s*ENGINE=",
                        Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                .matcher(sql);
        assertTrue(matcher.find(), "缺少 " + table + " 的幂等 CREATE TABLE");
        return matcher.group(1);
    }

    private static String canonical(String sql) {
        return sql == null ? null : sql.replaceAll("\\s+", " ").strip();
    }
}
