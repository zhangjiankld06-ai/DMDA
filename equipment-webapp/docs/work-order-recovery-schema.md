# 工单恢复字段升级说明

- **全新环境**：只执行最新 `scripts/2026-12-11_work_order_integration.sql`，不要执行增量升级脚本。
- **已执行 51b4b39 中间建表的环境**：运行 `scripts/upgrade_work_order_recovery_schema.py`，仅新增 `result_json` 与 `write_attempted`。
- **已包含 `result_json` 的环境**：同一脚本只补 `write_attempted`；重复执行不再产生 DDL。

脚本先查询 `information_schema.COLUMNS`，只对 `integration_work_order_command` 缺失列执行 `ADD COLUMN`，不修改既有列，不删除或重建表。执行前仍需由运维审核并完成备份，本次开发验证不连接真实数据库。
