import unittest

import upgrade_work_order_recovery_schema as upgrade


class FakeCursor:
    def __init__(self, columns):
        self.columns = columns
        self.ddl = []
        self.closed = False
        self.queries = []

    def execute(self, sql):
        if sql.startswith("SELECT COLUMN_NAME"):
            self.queries.append(sql)
        else:
            self.ddl.append(sql)

    def fetchall(self):
        return [(name,) for name in self.columns]

    def close(self):
        self.closed = True


class FakeConnection:
    def __init__(self, columns):
        self.fake_cursor = FakeCursor(columns)
        self.commits = 0
        self.rollbacks = 0

    def cursor(self):
        return self.fake_cursor

    def commit(self):
        self.commits += 1

    def rollback(self):
        self.rollbacks += 1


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


if __name__ == "__main__":
    unittest.main()
