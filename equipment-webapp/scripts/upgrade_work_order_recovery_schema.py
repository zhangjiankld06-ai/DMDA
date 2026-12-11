#!/usr/bin/env python3
"""为已执行过 51b4b39/12bce4b 建表的旧环境幂等补充恢复字段；仅由运维手动执行。

全新环境不得执行本增量脚本，只执行最新 scripts/2026-12-11_work_order_integration.sql。
"""

import os


COLUMNS = {
    "result_json": "MEDIUMTEXT NULL COMMENT '首次成功结果的完整JSON快照' AFTER payload_json",
    "write_attempted": (
        "BOOLEAN NOT NULL DEFAULT FALSE COMMENT '是否已在独立事务中标记实际写尝试' AFTER result_json"
    ),
}


def upgrade_work_order_recovery_schema(connection):
    """通过 information_schema 检查旧表，只新增缺失列，不修改或删除既有结构。"""
    cursor = connection.cursor()
    try:
        cursor.execute(
            "SELECT COLUMN_NAME FROM information_schema.COLUMNS "
            "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'integration_work_order_command'"
        )
        existing = {row[0] for row in cursor.fetchall()}
        for name, definition in COLUMNS.items():
            if name not in existing:
                cursor.execute(
                    f"ALTER TABLE integration_work_order_command ADD COLUMN {name} {definition}"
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
        upgrade_work_order_recovery_schema(connection)
    finally:
        connection.close()


if __name__ == "__main__":
    main()
