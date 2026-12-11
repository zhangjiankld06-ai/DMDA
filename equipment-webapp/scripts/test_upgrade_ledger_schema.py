import unittest

import upgrade_ledger_schema as upgrade


class FakeCursor:
    def __init__(self, columns):
        self.columns = columns
        self.ddl = []
        self.closed = False

    def execute(self, sql):
        if not sql.startswith("SELECT COLUMN_NAME"):
            self.ddl.append(sql)

    def fetchall(self):
        return list(self.columns.items())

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


class UpgradeLedgerSchemaTest(unittest.TestCase):
    def test_missing_review_column_is_added_as_mediumtext(self):
        connection = FakeConnection({})

        upgrade.upgrade_ledger_schema(connection)

        self.assertEqual(2, len(connection.fake_cursor.ddl))
        self.assertIn("ADD COLUMN review_json MEDIUMTEXT", connection.fake_cursor.ddl[1])
        self.assertEqual(1, connection.commits)
        self.assertTrue(connection.fake_cursor.closed)

    def test_existing_text_review_column_is_upgraded(self):
        connection = FakeConnection({
            "field_confidence_json": "text",
            "review_json": "text",
        })

        upgrade.upgrade_ledger_schema(connection)

        self.assertEqual(1, len(connection.fake_cursor.ddl))
        self.assertIn("MODIFY COLUMN review_json MEDIUMTEXT", connection.fake_cursor.ddl[0])

    def test_current_schema_rerun_has_no_ddl(self):
        connection = FakeConnection({
            "field_confidence_json": "text",
            "review_json": "mediumtext",
        })

        upgrade.upgrade_ledger_schema(connection)

        self.assertEqual([], connection.fake_cursor.ddl)
        self.assertEqual(1, connection.commits)
        self.assertEqual(0, connection.rollbacks)


if __name__ == "__main__":
    unittest.main()
