import datetime
import json
import re
import unittest

import upgrade_work_order_recovery_schema as upgrade


class FakeCursor:
    def __init__(self, columns, history):
        self.columns = set(columns)
        self.history = history
        self.ddl = []
        self.closed = False
        self.queries = []
        self.updates = []
        self._result = []

    def execute(self, sql, params=None):
        normalized = " ".join(sql.split())
        if normalized.startswith("SELECT COLUMN_NAME"):
            self.queries.append(normalized)
            self._result = [(name,) for name in self.columns]
            return
        if normalized.startswith("SELECT id, command_id, type,"):
            self.queries.append(normalized)
            self._result = [
                (row["id"], row["command_id"], row["type"], row["external_work_order_id"],
                 row["remote_status_after"], row["completed_at"], row["correlation_id"])
                for row in self.history
                if row["status"] == "SUCCEEDED" and not str(row["result_json"] or "").strip()
            ]
            return
        if normalized.startswith("ALTER TABLE"):
            self.ddl.append(normalized)
            match = re.search(r"ADD COLUMN (\w+)", normalized)
            if match:
                self.columns.add(match.group(1))
            return
        if normalized.startswith("UPDATE"):
            self.updates.append((normalized, params))
            self._apply_update(normalized, params)
            return
        raise AssertionError("Unexpected SQL: " + normalized)

    def _apply_update(self, sql, params):
        self.assert_command_table(sql)
        if "error_code = 'LEGACY_RECOVERY_REQUIRED'" in sql:
            for row in self.history:
                if row["status"] == "EXECUTING":
                    row.update(status="UNKNOWN", write_attempted=True,
                               error_code="LEGACY_RECOVERY_REQUIRED")
            return
        if "error_code = 'LEGACY_SNAPSHOT_MISSING'" in sql:
            row = self.row(params[0])
            if row["status"] == "SUCCEEDED" and not str(row["result_json"] or "").strip():
                row.update(status="UNKNOWN", write_attempted=True,
                           error_code="LEGACY_SNAPSHOT_MISSING")
            return
        if "SET result_json = %s" in sql:
            row = self.row(params[1])
            if row["status"] == "SUCCEEDED" and not str(row["result_json"] or "").strip():
                row["result_json"] = params[0]
            return
        if "SET write_attempted = TRUE" in sql and "status = 'UNKNOWN'" in sql:
            for row in self.history:
                if row["status"] == "UNKNOWN":
                    row["write_attempted"] = True
            return
        raise AssertionError("Unexpected UPDATE: " + sql)

    @staticmethod
    def assert_command_table(sql):
        if "integration_work_order_command" not in sql:
            raise AssertionError("Write outside command table: " + sql)
        if re.search(r"\b(DELETE|DROP|TRUNCATE)\b", sql, re.IGNORECASE):
            raise AssertionError("Destructive SQL: " + sql)

    def row(self, row_id):
        return next(row for row in self.history if row["id"] == row_id)

    def fetchall(self):
        return list(self._result)

    def close(self):
        self.closed = True


class FakeConnection:
    def __init__(self, columns, history=None):
        self.fake_cursor = FakeCursor(columns, history or [])
        self.commits = 0
        self.rollbacks = 0

    def cursor(self):
        return self.fake_cursor

    def commit(self):
        self.commits += 1

    def rollback(self):
        self.rollbacks += 1


def legacy_row(row_id=1, **changes):
    row = {
        "id": row_id,
        "command_id": "cmd-" + str(row_id),
        "type": "CREATE",
        "external_work_order_id": "WO-" + str(row_id),
        "remote_status_after": "REMOTE_CREATED",
        "completed_at": datetime.datetime(2026, 12, 11, 16, 0, row_id),
        "correlation_id": "COR-" + str(row_id),
        "status": "SUCCEEDED",
        "result_json": None,
        "write_attempted": False,
        "error_code": None,
    }
    row.update(changes)
    return row


class UpgradeWorkOrderRecoverySchemaTest(unittest.TestCase):
    def test_51b4b39_schema_adds_only_the_two_recovery_columns(self):
        connection = FakeConnection(set())

        upgrade.upgrade_work_order_recovery_schema(connection)

        self.assertEqual(2, len(connection.fake_cursor.ddl))
        self.assertIn("ADD COLUMN result_json MEDIUMTEXT", connection.fake_cursor.ddl[0])
        self.assertIn("ADD COLUMN write_attempted BOOLEAN", connection.fake_cursor.ddl[1])
        self.assertTrue(all("ALTER TABLE integration_work_order_command" in sql
                            for sql in connection.fake_cursor.ddl))
        self.assertIn("information_schema.COLUMNS", connection.fake_cursor.queries[0])
        self.assertEqual(1, connection.commits)
        self.assertTrue(connection.fake_cursor.closed)

    def test_intermediate_result_snapshot_schema_only_adds_write_attempted(self):
        connection = FakeConnection({"result_json"})

        upgrade.upgrade_work_order_recovery_schema(connection)

        self.assertEqual(1, len(connection.fake_cursor.ddl))
        self.assertIn("ADD COLUMN write_attempted BOOLEAN", connection.fake_cursor.ddl[0])
        self.assertNotIn("ADD COLUMN result_json", connection.fake_cursor.ddl[0])

    def test_latest_base_schema_rerun_has_no_ddl(self):
        connection = FakeConnection({"result_json", "write_attempted"})

        upgrade.upgrade_work_order_recovery_schema(connection)

        self.assertEqual([], connection.fake_cursor.ddl)
        self.assertEqual(1, connection.commits)
        self.assertEqual(0, connection.rollbacks)

    def test_failure_rolls_back_and_closes_cursor(self):
        connection = FakeConnection(set())
        connection.fake_cursor.fetchall = lambda: (_ for _ in ()).throw(RuntimeError("metadata failed"))

        with self.assertRaisesRegex(RuntimeError, "metadata failed"):
            upgrade.upgrade_work_order_recovery_schema(connection)

        self.assertEqual(1, connection.rollbacks)
        self.assertEqual(0, connection.commits)
        self.assertTrue(connection.fake_cursor.closed)

    def test_legacy_unknown_and_executing_enter_read_only_attribution_recovery(self):
        unknown = legacy_row(1, status="UNKNOWN", error_code="TIMEOUT")
        executing = legacy_row(2, status="EXECUTING")
        connection = FakeConnection({"result_json", "write_attempted"}, [unknown, executing])

        upgrade.upgrade_work_order_recovery_schema(connection)

        self.assertTrue(unknown["write_attempted"])
        self.assertEqual("TIMEOUT", unknown["error_code"])
        self.assertEqual("UNKNOWN", executing["status"])
        self.assertTrue(executing["write_attempted"])
        self.assertEqual("LEGACY_RECOVERY_REQUIRED", executing["error_code"])
        self.assertIsNone(executing["result_json"])

    def test_complete_legacy_success_rows_receive_typed_result_snapshots(self):
        expected = {
            "CREATE": "CREATED",
            "ACCEPT": "ACCEPTED",
            "PROGRESS": "IN_PROGRESS",
            "COMPLETE": "COMPLETED",
            "CLOSE": "CLOSED",
        }
        rows = [legacy_row(index, type=command_type, remote_status_after="REMOTE_" + command_type)
                for index, command_type in enumerate(expected, start=1)]
        connection = FakeConnection({"result_json", "write_attempted"}, rows)

        upgrade.upgrade_work_order_recovery_schema(connection)

        for row in rows:
            with self.subTest(command_type=row["type"]):
                snapshot = json.loads(row["result_json"])
                self.assertEqual({
                    "commandId": row["command_id"],
                    "externalWorkOrderId": row["external_work_order_id"],
                    "standardStatus": expected[row["type"]],
                    "remoteStatus": row["remote_status_after"],
                    "observedAt": row["completed_at"].isoformat(),
                    "correlationId": row["correlation_id"],
                }, snapshot)
                self.assertEqual("SUCCEEDED", row["status"])

    def test_incomplete_legacy_success_is_unknown_without_a_fabricated_snapshot(self):
        missing_values = [
            {"command_id": None},
            {"external_work_order_id": " "},
            {"remote_status_after": None},
            {"completed_at": None},
            {"correlation_id": ""},
            {"type": "UNKNOWN_TYPE"},
        ]
        rows = [legacy_row(index, **changes) for index, changes in enumerate(missing_values, start=1)]
        connection = FakeConnection({"result_json", "write_attempted"}, rows)

        upgrade.upgrade_work_order_recovery_schema(connection)

        for row in rows:
            with self.subTest(row_id=row["id"]):
                self.assertEqual("UNKNOWN", row["status"])
                self.assertTrue(row["write_attempted"])
                self.assertEqual("LEGACY_SNAPSHOT_MISSING", row["error_code"])
                self.assertIsNone(row["result_json"])

    def test_rerun_preserves_the_first_snapshot_and_migrated_statuses(self):
        complete = legacy_row(1, type="ACCEPT", remote_status_after="REMOTE_ACCEPTED")
        executing = legacy_row(2, status="EXECUTING")
        connection = FakeConnection(set(), [complete, executing])

        upgrade.upgrade_work_order_recovery_schema(connection)
        first_snapshot = complete["result_json"]
        first_ddl_count = len(connection.fake_cursor.ddl)
        upgrade.upgrade_work_order_recovery_schema(connection)

        self.assertEqual(first_snapshot, complete["result_json"])
        self.assertEqual("SUCCEEDED", complete["status"])
        self.assertEqual("UNKNOWN", executing["status"])
        self.assertEqual("LEGACY_RECOVERY_REQUIRED", executing["error_code"])
        self.assertEqual(first_ddl_count, 2)
        self.assertEqual(2, len(connection.fake_cursor.ddl))
        snapshot_writes = [sql for sql, _ in connection.fake_cursor.updates if "SET result_json = %s" in sql]
        self.assertEqual(1, len(snapshot_writes))

    def test_all_writes_stay_in_the_command_table_and_never_delete(self):
        rows = [legacy_row(1), legacy_row(2, status="EXECUTING"), legacy_row(3, status="UNKNOWN")]
        connection = FakeConnection({"result_json", "write_attempted"}, rows)

        upgrade.upgrade_work_order_recovery_schema(connection)

        for sql, _ in connection.fake_cursor.updates:
            self.assertIn("integration_work_order_command", sql)
            self.assertNotRegex(sql, r"(?i)\b(DELETE|DROP|TRUNCATE)\b")


if __name__ == "__main__":
    unittest.main()
