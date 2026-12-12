# 设备完整性平台工单接口盘点清单

状态：阶段一盘点模板；尚未执行授权测试环境联调。

> 本文所有方法、路径、字段值、请求、响应和错误均为 **SIMULATED** 示例，只用于说明记录格式，不代表目标平台已有能力。真实端点必须在授权测试环境通过页面实际请求盘点后填写；禁止猜测地址、认证方式或参数。不得记录真实账号、密码、Cookie、Token、Authorization 或其他凭据。

## 1. 盘点记录元数据

真实盘点时，每个端点单独复制一份记录，并关联脱敏证据编号。

| 字段 | 填写要求 |
|---|---|
| 清单编号 | 稳定编号；同一端点修订时保留历史版本 |
| 业务动作 | `work_order.query/get/create/accept/progress/complete/close/sync` |
| HTTP 方法 | 以实际请求为准，不从按钮名称推断 |
| 路径 | 只记录授权测试环境实际相对路径；主机和端口存受控配置 |
| 请求样例 | 脱敏后的方法、查询参数、路径参数、请求头和请求体 |
| 响应样例 | 脱敏后的状态码、响应头和响应体 |
| 认证类型 | 会话、令牌或其他实际机制；凭据只写“受控配置，未记录” |
| 失效表现 | 状态码、响应体、跳转或重新认证表现 |
| 分页 | 页码起点、页大小参数、上限、总数和总页数字段 |
| 排序 | 排序参数、允许字段、默认方向和稳定性 |
| 限流 | 触发条件、状态码、错误码、限速响应头及恢复表现 |
| 超时 | 客户端超时预算、目标超时表现及结果未知处理 |
| 错误码 | HTTP 状态、目标业务码、标准错误分类和可读消息 |
| 操作前状态 | 写入前实际回读的远程状态与标准状态 |
| 操作后状态 | 写入后实际回读的远程状态与标准状态 |
| 远程工单 ID | 响应字段、查询条件、格式和唯一性范围 |
| 版本号 | 版本字段、并发控制方式及缺失时的处理 |
| 幂等字段 | 请求字段、去重范围、保留时长及重放响应 |
| 关联号 | 请求与响应中的关联字段，及服务端关联号映射 |
| 回读方式 | 可通过哪个查询验证写入；不能验证时明确标记“不支持” |
| 字段映射 | 标准字段到目标字段的显式映射、转换和空值规则 |
| 必填项来源 | 页面必填标记、实际校验响应或经确认的接口证据 |
| 证据与盘点人 | 脱敏请求编号、盘点时间、盘点人和复核人 |

## 2. 动作与状态清单（SIMULATED）

下表全部是 **SIMULATED** 格式示例，不是真实接口白名单。

| 业务动作 | HTTP 方法 | 路径（SIMULATED） | 操作前状态 | 操作后状态 | 回读方式（SIMULATED） |
|---|---|---|---|---|---|
| `work_order.query` | POST | `/simulated/v1/work-orders/query` | 不变更 | 不变更 | 当前请求即查询 |
| `work_order.get` | GET | `/simulated/v1/work-orders/{id}` | 不变更 | 不变更 | 当前请求即查询 |
| `work_order.sync` | GET | `/simulated/v1/work-orders/{id}` | 不变更 | 不变更 | 与本地镜像比较 |
| `work_order.create` | POST | `/simulated/v1/work-orders` | 无远程工单 | `CREATED` | 按命令号查询后按 ID 回读 |
| `work_order.accept` | POST | `/simulated/v1/work-orders/{id}/accept` | `CREATED` | `ACCEPTED` | 按远程工单 ID 回读 |
| `work_order.progress` | POST | `/simulated/v1/work-orders/{id}/progress` | `ACCEPTED` 或 `IN_PROGRESS` | `IN_PROGRESS` | 按远程工单 ID 回读 |
| `work_order.complete` | POST | `/simulated/v1/work-orders/{id}/complete` | `IN_PROGRESS` | `COMPLETED` | 按远程工单 ID 回读 |
| `work_order.close` | POST | `/simulated/v1/work-orders/{id}/close` | `COMPLETED` | `CLOSED` | 按远程工单 ID 回读 |

### 2.1 标识、幂等与关联字段（SIMULATED）

| 业务动作 | 远程工单 ID | 版本号 | 幂等字段 | 关联号 |
|---|---|---|---|---|
| 查询、详情、同步 | `SIMULATED.id` | `SIMULATED.version` | 不适用 | 服务端生成并写入审计 |
| 创建 | `SIMULATED.id` | `SIMULATED.version` | `SIMULATED.commandId` | `SIMULATED.correlationId` |
| 接收、反馈、完工、关闭 | 路径中的 `SIMULATED.id` | 请求中的 `SIMULATED.expectedVersion` | `SIMULATED.commandId` | `SIMULATED.correlationId` |

真实盘点必须验证重复命令是否返回首次结果，以及 `observedAt`、关联号是否保持不变；不能因存在同名字段就认定目标平台支持幂等。

## 3. 请求与响应样例（SIMULATED）

### 3.1 查询请求与响应（SIMULATED）

```json
{
  "exampleType": "SIMULATED",
  "action": "work_order.query",
  "method": "POST",
  "path": "/simulated/v1/work-orders/query",
  "request": {
    "deviceExternalCode": "SIM-PUMP-001",
    "standardStatus": "IN_PROGRESS",
    "page": 1,
    "size": 20,
    "sort": "plannedStart,desc"
  }
}
```

```json
{
  "exampleType": "SIMULATED",
  "action": "work_order.query",
  "statusCode": 200,
  "response": {
    "content": [
      {
        "id": "SIM-000001",
        "version": 3,
        "remoteStatus": "SIM_RUNNING",
        "standardStatus": "IN_PROGRESS",
        "deviceExternalCode": "SIM-PUMP-001"
      }
    ],
    "page": 1,
    "size": 20,
    "total": 1,
    "totalPages": 1
  }
}
```

### 3.2 创建与后续命令（SIMULATED）

```json
{
  "exampleType": "SIMULATED",
  "action": "work_order.create",
  "method": "POST",
  "path": "/simulated/v1/work-orders",
  "request": {
    "commandId": "SIM-CMD-0001",
    "deviceExternalCode": "SIM-PUMP-001",
    "title": "SIMULATED 检修工单",
    "description": "SIMULATED 检查机械密封",
    "workType": "REPAIR",
    "professional": "MECHANICAL",
    "plannedStart": "2026-12-12T08:00:00",
    "plannedEnd": "2026-12-12T10:00:00",
    "attachments": ["SIM-ATTACHMENT-001"]
  }
}
```

```json
{
  "exampleType": "SIMULATED",
  "action": "work_order.accept",
  "method": "POST",
  "path": "/simulated/v1/work-orders/SIM-000001/accept",
  "request": {
    "commandId": "SIM-CMD-0002",
    "expectedRemoteStatus": "SIM_CREATED",
    "expectedVersion": 1,
    "parameters": {
      "assignee": "SIM-USER-001",
      "comment": "SIMULATED 已派工"
    }
  },
  "response": {
    "id": "SIM-000001",
    "version": 2,
    "remoteStatus": "SIM_ACCEPTED",
    "correlationId": "SIM-COR-0002",
    "observedAt": "2026-12-12T08:05:00"
  }
}
```

## 4. 认证、分页与错误盘点

### 4.1 认证与失效（SIMULATED）

| 盘点项 | SIMULATED 示例 | 真实盘点证据要求 |
|---|---|---|
| 认证类型 | 服务端受控会话；示例不包含会话值 | 实际认证流程及受控配置项名称 |
| 失效表现 | HTTP 401，业务码 `SIM_AUTH_EXPIRED` | 脱敏响应及是否发生跳转 |
| 权限不足 | HTTP 403，业务码 `SIM_PERMISSION_DENIED` | 使用授权测试角色复现，不提升权限绕过 |
| 凭据处理 | 仅记录“受控配置，未记录” | 快照必须脱敏，聊天和文档不得出现具体值 |

### 4.2 分页、排序、限流与超时（SIMULATED）

| 盘点项 | SIMULATED 示例 | 必查边界 |
|---|---|---|
| 分页 | `page=1&size=20`，首页从 1 开始 | 首页、末页、空页、超大页大小 |
| 排序 | `sort=plannedStart,desc` | 默认排序、允许字段、同值时的稳定次序 |
| 限流 | HTTP 429，业务码 `SIM_RATE_LIMIT` | 不写自动重试；读操作按受限策略处理 |
| 超时 | 标准分类 `TIMEOUT` | 写请求结果未知，进入 `UNKNOWN` 和只读核查 |
| 不可用 | HTTP 503，业务码 `SIM_UNAVAILABLE` | 明确目标不可用，不伪造成功 |

### 4.3 错误码映射（SIMULATED）

```json
{
  "exampleType": "SIMULATED",
  "statusCode": 409,
  "response": {
    "code": "SIM_STATE_CONFLICT",
    "message": "SIMULATED 远程状态已变化",
    "correlationId": "SIM-COR-CONFLICT"
  },
  "standardError": "CONFLICT",
  "writeDisposition": "明确失败，不自动重试"
}
```

真实清单逐项覆盖 `AUTH_EXPIRED/PERMISSION_DENIED/VALIDATION/RATE_LIMIT/NOT_FOUND/CONFLICT/TIMEOUT/UNAVAILABLE`，并保留目标原始业务码。网络中断或超时不得直接归为明确失败。

## 5. 字段映射与必填项来源（SIMULATED）

| 标准字段 | 目标字段（SIMULATED） | 必填 | 必填项来源（SIMULATED） | 转换规则（SIMULATED） |
|---|---|---|---|---|
| `commandId` | `requestNo` | 是 | 创建请求契约 | 服务端 UUID 原值传递 |
| `deviceExternalCode` | `assetCode` | 是 | 创建页面必填校验 | 经既有设备映射后传递 |
| `title` | `summary` | 是 | 创建页面必填标记 | 去除首尾空白，不编造内容 |
| `description` | `workContent` | 是 | 创建页面必填标记 | 原值传递 |
| `workType` | `jobType` | 是 | 类型字典响应 | 显式枚举映射 |
| `professional` | `tradeCode` | 是 | 专业字典响应 | 显式枚举映射 |
| `plannedStart` | `planStartTime` | 是 | 时间校验响应 | 本地时间语义及时区需复核 |
| `plannedEnd` | `planEndTime` | 是 | 时间校验响应 | 不得早于开始时间 |
| `attachments` | `attachmentIds` | 否 | 附件实际上传契约 | 仅使用既有附件 ID |
| `expectedRemoteStatus` | `originalState` | 是 | 状态冲突校验响应 | 使用写入前回读值 |
| `version` | `revision` | 待盘点 | 尚无真实依据 | 未确认前不得进入真实白名单 |

组织、工厂、计划员组、优先级等目标字段只能在取得证据后补充；未知必填项保持“待盘点”，不得由模型编造。

## 6. 状态映射与写入回读（SIMULATED）

| 标准状态 | 远程状态（SIMULATED） | 允许命令 | 回读断言 |
|---|---|---|---|
| `CREATED` | `SIM_CREATED` | 接收 | 远程 ID、状态和版本均已变化或按契约保持 |
| `ACCEPTED` | `SIM_ACCEPTED` | 反馈 | 回读为已接收后才允许反馈 |
| `IN_PROGRESS` | `SIM_RUNNING` | 反馈、完工 | 保存反馈结果和最近观测时间 |
| `COMPLETED` | `SIM_COMPLETED` | 关闭 | 完工回读成功后才显示可关闭 |
| `CLOSED` | `SIM_CLOSED` | 无后续写命令 | 终止状态，不再开放业务写入 |

每次真实写入均记录：操作前状态、操作后状态、远程工单 ID、版本号、命令号、关联号、脱敏响应证据和回读结果。若无法通过查询验证写入结果，该动作标记“不支持自动验收”；超时或中断进入只读核查，绝不自动重放写操作。

## 7. 真实盘点完成条件

- 八个业务动作均有独立记录；缺失接口明确写“不支持”。
- 所有端点均来自授权测试环境实际请求，且未记录真实凭据。
- 请求、响应、错误、状态前后和字段映射有脱敏证据。
- 创建与后续命令均确认远程 ID、版本、幂等和关联字段语义。
- 每个写动作均确认回读方式；未知行为保持待核查，不作成功假设。
- 复核完成后，只有已盘点端点才能加入 `ExistingWebWorkOrderAdapter` 白名单。
