# 工单恢复字段与历史命令升级说明

## 适用范围

- **全新环境**：只执行最新 `scripts/2026-12-11_work_order_integration.sql`，不要执行增量升级脚本。
- **已执行 51b4b39 中间建表的环境**：运行 `scripts/upgrade_work_order_recovery_schema.py`，新增 `result_json` 与 `write_attempted` 并迁移历史命令。
- **已包含部分新列的环境**：同一脚本只补缺失列；重复执行不重复产生 DDL，也不覆盖已有结果快照。

## 历史数据策略

- 旧 `UNKNOWN`：仅把 `write_attempted` 置为 `true`，使其进入只读归因核查，保留原错误分类。
- 旧 `EXECUTING`：改为 `UNKNOWN`、`write_attempted=true`，并标记 `LEGACY_RECOVERY_REQUIRED`。
- 旧 `SUCCEEDED` 且 `result_json` 为空：
  - `commandId`、外部工单 ID、远程后置状态、完成时间和关联号全部齐全时，按命令类型映射标准状态，以 `completedAt` 作为 `observedAt` 回填完整 `WorkOrderResult` JSON。
  - 缺少任一必要字段或命令类型无法识别时，改为 `UNKNOWN`、`write_attempted=true`，标记 `LEGACY_SNAPSHOT_MISSING`，不生成伪造快照。
- 所有历史行后续仍须通过 `commandId`、`correlationId`、来源系统和设备的一致性核查才能恢复成功；升级脚本不会也不应触发任何外部写重放。

## 运维执行要求

先审核脚本、完成备份并安排受控变更窗口，再执行升级。脚本通过 `information_schema.COLUMNS` 检查结构，只写本中枢 `integration_work_order_command` 表；不删除数据、不修改其他业务表。快照回填 SQL 带有状态及空快照条件，确保重跑不会覆盖首次快照。

升级后检查 `LEGACY_RECOVERY_REQUIRED` 和 `LEGACY_SNAPSHOT_MISSING` 标记，再允许默认开启的只读恢复任务处理。核查不到唯一远程记录或归因不一致时保持 `UNKNOWN`，由人工决定后续操作。本次开发验证不连接真实数据库，也不执行实际迁移。
