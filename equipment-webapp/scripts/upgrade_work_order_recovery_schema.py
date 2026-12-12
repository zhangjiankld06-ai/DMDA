#!/usr/bin/env python3
"""为已执行过 51b4b39/12bce4b 建表的旧环境幂等升级结构与历史命令；仅由运维手动执行。

全新环境不得执行本增量脚本，只执行最新 scripts/2026-12-11_work_order_integration.sql。
历史 EXECUTING/UNKNOWN 只允许进入只读归因核查，绝不重放外部写操作。
"""

import json
import os


COLUMNS = {
    "result_json": "MEDIUMTEXT NULL COMMENT '首次成功结果的完整JSON快照' AFTER payload_json",
    "write_attempted": (
        "BOOLEAN NOT NULL DEFAULT FALSE COMMENT '是否已在独立事务中标记实际写尝试' AFTER result_json"
    ),
}

STANDARD_STATUS = {
    "CREATE": "CREATED",
    "ACCEPT": "ACCEPTED",
    "PROGRESS": "IN_PROGRESS",
    "COMPLETE": "COMPLETED",
    "CLOSE": "CLOSED",
}

EMPTY_SNAPSHOT_GUARD = "(result_json IS NULL OR TRIM(result_json) = '')"


def upgrade_work_order_recovery_schema(connection):
    """通过 information_schema 补列，再安全迁移历史命令；只写本中枢命令表。"""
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
        migrate_legacy_commands(cursor)
        connection.commit()
    except Exception:
        connection.rollback()
        raise
    finally:
        cursor.close()


def migrate_legacy_commands(cursor):
    """旧 UNKNOWN 解除卡死；旧 EXECUTING 和缺失快照均显式进入待归因状态。"""
    cursor.execute(
        "UPDATE integration_work_order_command "
        "SET write_attempted = TRUE "
        "WHERE status = 'UNKNOWN' AND (write_attempted = FALSE OR write_attempted IS NULL)"
    )
    cursor.execute(
        "UPDATE integration_work_order_command "
        "SET status = 'UNKNOWN', write_attempted = TRUE, error_code = 'LEGACY_RECOVERY_REQUIRED' "
        "WHERE status = 'EXECUTING'"
    )

    cursor.execute(
        "SELECT id, command_id, type, external_work_order_id, remote_status_after, completed_at, correlation_id "
        "FROM integration_work_order_command "
        "WHERE status = 'SUCCEEDED' AND " + EMPTY_SNAPSHOT_GUARD
    )
    rows = cursor.fetchall()
    for row in rows:
        snapshot = legacy_snapshot(row)
        if snapshot is None:
            cursor.execute(
                "UPDATE integration_work_order_command "
                "SET status = 'UNKNOWN', write_attempted = TRUE, error_code = 'LEGACY_SNAPSHOT_MISSING' "
                "WHERE id = %s AND status = 'SUCCEEDED' AND " + EMPTY_SNAPSHOT_GUARD,
                (row[0],),
            )
            continue
        cursor.execute(
            "UPDATE integration_work_order_command SET result_json = %s "
            "WHERE id = %s AND status = 'SUCCEEDED' AND " + EMPTY_SNAPSHOT_GUARD,
            (snapshot, row[0]),
        )


def legacy_snapshot(row):
    """仅字段齐全且类型可识别时生成首次结果；否则由调用方降级为 UNKNOWN。"""
    row_id, command_id, command_type, external_id, remote_status, completed_at, correlation_id = row
    del row_id
    required = (command_id, command_type, external_id, remote_status, completed_at, correlation_id)
    if any(not present(value) for value in required):
        return None
    standard_status = STANDARD_STATUS.get(str(command_type).upper())
    if standard_status is None:
        return None
    observed_at = completed_at.isoformat() if hasattr(completed_at, "isoformat") else str(completed_at)
    return json.dumps({
        "commandId": command_id,
        "externalWorkOrderId": external_id,
        "standardStatus": standard_status,
        "remoteStatus": remote_status,
        "observedAt": observed_at,
        "correlationId": correlation_id,
    }, ensure_ascii=False, separators=(",", ":"))


def present(value):
    return value is not None and (not isinstance(value, str) or bool(value.strip()))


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
        upgrade_work_order_recovery_schema(connection)
    finally:
        connection.close()


if __name__ == "__main__":
    main()
