#!/usr/bin/env python3
"""为已有 recognition_result 表补充字段置信度与人工核对列；仅由运维手动执行。"""

import os


COLUMNS = {
    "field_confidence_json": (
        "TEXT NULL COMMENT '逐字段置信度，与fields_json对象/数组结构对齐' AFTER fields_json"
    ),
    "review_json": (
        "MEDIUMTEXT NULL COMMENT '人工核对原值、最终值、差异、确认人与时间快照' "
        "AFTER field_confidence_json"
    ),
}


def upgrade_ledger_schema(connection):
    """幂等补齐缺失列；连接由调用方提供，标识符仅取内部常量。"""
    cursor = connection.cursor()
    try:
        cursor.execute(
            "SELECT COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS "
            "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'recognition_result'"
        )
        existing = {row[0]: str(row[1]).lower() for row in cursor.fetchall()}
        for name, definition in COLUMNS.items():
            if name not in existing:
                cursor.execute(f"ALTER TABLE recognition_result ADD COLUMN {name} {definition}")
        if existing.get("review_json") not in (None, "mediumtext"):
            cursor.execute(
                "ALTER TABLE recognition_result MODIFY COLUMN review_json "
                "MEDIUMTEXT NULL COMMENT '人工核对原值、最终值、差异、确认人与时间快照'"
            )
        connection.commit()
    except Exception:
        connection.rollback()
        raise
    finally:
        cursor.close()


def main():
    import mysql.connector

    connection = mysql.connector.connect(
        host=os.getenv("MYSQL_HOST", "127.0.0.1"),
        port=int(os.getenv("MYSQL_PORT", "3306")),
        user=os.getenv("MYSQL_USER", "root"),
        password=os.getenv("MYSQL_PASSWORD", ""),
        database=os.getenv("MYSQL_DATABASE", "equipment_db"),
    )
    try:
        upgrade_ledger_schema(connection)
    finally:
        connection.close()


if __name__ == "__main__":
    main()
