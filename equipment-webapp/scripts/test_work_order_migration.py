import re
import unittest
from pathlib import Path

import upgrade_work_order_schema as upgrade


BASE_COLUMNS = {
    "integration_work_order": {
        "id", "source_system", "external_work_order_id", "standard_status", "remote_status",
        "title", "device_external_code", "snapshot_json", "last_synced_at", "version",
        "created_at", "updated_at",
    },
    "integration_work_order_command": {
        "id", "command_id", "agent_action_id", "type", "operator_id", "external_work_order_id",
        "payload_json", "result_json", "write_attempted", "status", "remote_status_before",
        "remote_status_after", "correlation_id", "error_code", "error_message", "created_at",
        "completed_at",
    },
}


class FakeCursor:
    def __init__(self, connection):
        self.connection = connection
        self.result = []
        self.closed = False

    def execute(self, sql):
        normalized = " ".join(sql.split())
        self.connection.sql.append(normalized)
        if normalized.startswith("SELECT TABLE_NAME FROM information_schema.TABLES"):
            self.result = [(name,) for name in sorted(self.connection.schema)]
            return
        if normalized.startswith("SELECT TABLE_NAME, COLUMN_NAME FROM information_schema.COLUMNS"):
            self.result = [
                (table, column)
                for table, columns in self.connection.schema.items()
                for column in sorted(columns)
            ]
            return
        create = re.match(r"CREATE TABLE IF NOT EXISTS (\w+)", normalized)
        if create:
            table = create.group(1)
            self.connection.ddl.append(normalized)
            self.connection.schema.setdefault(table, set(BASE_COLUMNS[table]))
            if self.connection.fail_ddl:
                raise RuntimeError("simulated DDL failure")
            return
        alter = re.match(r"ALTER TABLE (\w+) ADD COLUMN (\w+)", normalized)
        if alter:
            table, column = alter.groups()
            self.connection.ddl.append(normalized)
            self.connection.schema[table].add(column)
            if self.connection.fail_ddl:
                raise RuntimeError("simulated DDL failure")
            return
        raise AssertionError("Unexpected SQL: " + normalized)

    def fetchall(self):
        return list(self.result)

    def close(self):
        self.closed = True


class FakeConnection:
    def __init__(self, schema=None, fail_ddl=False):
        self.schema = {table: set(columns) for table, columns in (schema or {}).items()}
        self.fail_ddl = fail_ddl
        self.sql = []
        self.ddl = []
        self.cursors = []
        self.commits = 0
        self.rollbacks = 0

    def cursor(self):
        cursor = FakeCursor(self)
        self.cursors.append(cursor)
        return cursor

    def commit(self):
        self.commits += 1

    def rollback(self):
        self.rollbacks += 1


class WorkOrderMigrationTest(unittest.TestCase):
    def test_empty_database_executes_latest_base_and_is_idempotent_on_rerun(self):
        connection = FakeConnection()

        upgrade.upgrade_work_order_schema(connection)
        upgrade.upgrade_work_order_schema(connection)

        creates = [sql for sql in connection.ddl if sql.startswith("CREATE TABLE")]
        self.assertEqual(2, len(creates))
        self.assertIn("CREATE TABLE IF NOT EXISTS integration_work_order ", creates[0] + " ")
        self.assertIn("CREATE TABLE IF NOT EXISTS integration_work_order_command ", creates[1] + " ")
        self.assertIn("UNIQUE KEY uk_work_order_mirror (source_system, external_work_order_id)", creates[0])
        self.assertIn("UNIQUE KEY uk_work_order_command (command_id)", creates[1])
        self.assertIn("result_json MEDIUMTEXT", creates[1])
        self.assertIn("write_attempted BOOLEAN NOT NULL DEFAULT FALSE", creates[1])
        self.assertEqual(BASE_COLUMNS, connection.schema)
        self.assertFalse(any(sql.startswith("ALTER TABLE") for sql in connection.ddl))
        self.assertTrue(all(cursor.closed for cursor in connection.cursors))

    def test_latest_existing_tables_have_no_ddl(self):
        connection = FakeConnection(BASE_COLUMNS)

        upgrade.upgrade_work_order_schema(connection)

        self.assertEqual([], connection.ddl)
        self.assertEqual(1, connection.commits)
        self.assertEqual(0, connection.rollbacks)
        self.assertTrue(any("information_schema.TABLES" in sql for sql in connection.sql))
        self.assertTrue(any("information_schema.COLUMNS" in sql for sql in connection.sql))

    def test_existing_table_adds_only_missing_columns(self):
        schema = {table: set(columns) for table, columns in BASE_COLUMNS.items()}
        schema["integration_work_order"].remove("snapshot_json")
        schema["integration_work_order_command"].remove("correlation_id")
        connection = FakeConnection(schema)

        upgrade.upgrade_work_order_schema(connection)

        self.assertEqual(2, len(connection.ddl))
        self.assertIn(
            "ALTER TABLE integration_work_order ADD COLUMN snapshot_json TEXT",
            connection.ddl[0],
        )
        self.assertIn(
            "ALTER TABLE integration_work_order_command ADD COLUMN correlation_id VARCHAR(64)",
            connection.ddl[1],
        )
        self.assertEqual(BASE_COLUMNS, connection.schema)

    def test_missing_table_is_created_without_recreating_existing_table(self):
        connection = FakeConnection({"integration_work_order": BASE_COLUMNS["integration_work_order"]})

        upgrade.upgrade_work_order_schema(connection)

        self.assertEqual(1, len(connection.ddl))
        self.assertTrue(connection.ddl[0].startswith(
            "CREATE TABLE IF NOT EXISTS integration_work_order_command"
        ))
        self.assertEqual(BASE_COLUMNS, connection.schema)

    def test_intermediate_command_schema_delegates_to_existing_recovery_upgrade(self):
        schema = {table: set(columns) for table, columns in BASE_COLUMNS.items()}
        schema["integration_work_order_command"] -= {"result_json", "write_attempted"}
        connection = FakeConnection(schema)
        recovery_calls = []

        def recovery(conn):
            recovery_calls.append(conn)
            conn.schema["integration_work_order_command"] |= {"result_json", "write_attempted"}

        upgrade.upgrade_work_order_schema(connection, recovery_upgrader=recovery)

        self.assertEqual([connection], recovery_calls)
        self.assertEqual([], connection.ddl)
        self.assertEqual(BASE_COLUMNS, connection.schema)

    def test_failed_ddl_rolls_back_and_closes_cursor(self):
        connection = FakeConnection(fail_ddl=True)

        with self.assertRaisesRegex(RuntimeError, "simulated DDL failure"):
            upgrade.upgrade_work_order_schema(connection)

        self.assertEqual(0, connection.commits)
        self.assertEqual(1, connection.rollbacks)
        self.assertTrue(all(cursor.closed for cursor in connection.cursors))

    def test_migration_never_executes_destructive_sql(self):
        for schema in ({}, BASE_COLUMNS):
            with self.subTest(tables=sorted(schema)):
                connection = FakeConnection(schema)
                upgrade.upgrade_work_order_schema(connection)
                for sql in connection.sql:
                    self.assertNotRegex(sql, r"(?i)\b(DROP|DELETE|TRUNCATE)\b")


class WorkOrderInventoryDocumentTest(unittest.TestCase):
    def test_inventory_covers_contract_and_marks_every_example_simulated(self):
        path = Path(__file__).resolve().parents[1] / "docs/integration/work-order-api-inventory.md"
        document = path.read_text(encoding="utf-8")

        required_fields = [
            "业务动作", "HTTP 方法", "路径", "请求样例", "响应样例", "认证类型", "失效表现",
            "分页", "排序", "限流", "超时", "错误码", "操作前状态", "操作后状态",
            "远程工单 ID", "版本号", "幂等字段", "关联号", "回读方式", "字段映射", "必填项来源",
        ]
        for field in required_fields:
            with self.subTest(field=field):
                self.assertIn(field, document)
        for action in ("query", "get", "create", "accept", "progress", "complete", "close", "sync"):
            with self.subTest(action=action):
                self.assertIn(f"work_order.{action}", document)

        examples = re.findall(r"```json\s*(.*?)```", document, re.DOTALL)
        self.assertGreaterEqual(len(examples), 2)
        for example in examples:
            self.assertIn('"exampleType": "SIMULATED"', example)
        self.assertNotRegex(document, r"(?i)https?://")
        self.assertNotRegex(document, r"(?i)(sk-[a-z0-9]{8,}|bearer\s+[a-z0-9._-]{8,}|cookie\s*:\s*\S+)")


if __name__ == "__main__":
    unittest.main()
