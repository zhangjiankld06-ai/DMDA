#!/usr/bin/env python3
"""在已选择的 equipment_db 中幂等新增工单表或补齐缺列；仅由运维手动执行。

全新环境只执行最新 base 的 CREATE TABLE，不调用历史数据迁移。仅当命令表是
缺少 result_json/write_attempted 的中间版本时，才调用已有 recovery 升级。
"""

import os
import re
from pathlib import Path

from upgrade_work_order_recovery_schema import upgrade_work_order_recovery_schema


TABLE_NAMES = ("integration_work_order", "integration_work_order_command")
RECOVERY_COLUMNS = {"result_json", "write_attempted"}


def _read_base_schema():
    sql_path = Path(__file__).with_name("2026-12-11_work_order_integration.sql")
    sql = sql_path.read_text(encoding="utf-8")
    sql = re.sub(r"(?m)^\s*--.*$", "", sql)
    creates = {}
    columns = {}
    for statement in sql.split(";"):
        statement = statement.strip()
        match = re.match(
            r"CREATE\s+TABLE\s+IF\s+NOT\s+EXISTS\s+(\w+)", statement, re.IGNORECASE
        )
        if not match:
            continue
        table = match.group(1)
        if table not in TABLE_NAMES:
            continue
        creates[table] = statement
        body = re.search(r"\((.*)\)\s*ENGINE=", statement, re.IGNORECASE | re.DOTALL).group(1)
        definitions = []
        for line in body.splitlines():
            definition = line.strip().rstrip(",")
            column = re.match(r"([a-z][a-z0-9_]*)\s+", definition, re.IGNORECASE)
            if column and column.group(1).upper() not in {"PRIMARY", "UNIQUE", "KEY", "CONSTRAINT"}:
                definitions.append((column.group(1), definition))
        columns[table] = definitions
    if set(creates) != set(TABLE_NAMES) or any(not columns[name] for name in TABLE_NAMES):
        raise RuntimeError("工单 base SQL 缺少预期的建表语句或列定义")
    return creates, columns


CREATE_STATEMENTS, COLUMN_DEFINITIONS = _read_base_schema()


def _read_schema(connection):
    """只读 information_schema，返回两张目标表及其现有列。"""
    cursor = connection.cursor()
    try:
        cursor.execute(
            "SELECT TABLE_NAME FROM information_schema.TABLES "
            "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN "
            "('integration_work_order', 'integration_work_order_command')"
        )
        schema = {row[0]: set() for row in cursor.fetchall()}
        cursor.execute(
            "SELECT TABLE_NAME, COLUMN_NAME FROM information_schema.COLUMNS "
            "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN "
            "('integration_work_order', 'integration_work_order_command')"
        )
        for table, column in cursor.fetchall():
            if table in TABLE_NAMES:
                schema.setdefault(table, set()).add(column)
        return schema
    finally:
        cursor.close()


def upgrade_work_order_schema(connection, recovery_upgrader=upgrade_work_order_recovery_schema):
    """缺表执行最新 base；已有表仅补列；中间命令表先走既有 recovery。"""
    schema = _read_schema(connection)
    command_columns = schema.get("integration_work_order_command")
    if command_columns is not None and RECOVERY_COLUMNS - command_columns:
        recovery_upgrader(connection)
        schema = _read_schema(connection)

    cursor = connection.cursor()
    try:
        for table in TABLE_NAMES:
            if table not in schema:
                cursor.execute(CREATE_STATEMENTS[table])
                continue
            existing = schema[table]
            for name, definition in COLUMN_DEFINITIONS[table]:
                if name not in existing:
                    cursor.execute(f"ALTER TABLE {table} ADD COLUMN {definition}")
        connection.commit()
    except Exception:
        connection.rollback()
        raise
    finally:
        cursor.close()


def main():
    settings = dict(
        host=os.getenv("MYSQL_HOST", "127.0.0.1"),
        port=int(os.getenv("MYSQL_PORT", "3306")),
        user=os.getenv("MYSQL_USER", "root"),
        password=os.getenv("MYSQL_PASSWORD", ""),
        database=os.getenv("MYSQL_DATABASE", "equipment_db"),
    )
    try:
        import mysql.connector
        connection = mysql.connector.connect(**settings)
    except ImportError:
        import pymysql
        connection = pymysql.connect(**settings, autocommit=False)
    try:
        upgrade_work_order_schema(connection)
    finally:
        connection.close()


if __name__ == "__main__":
    main()
