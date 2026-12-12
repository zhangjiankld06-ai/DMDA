# Work Order Integration Phase 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use subagent-driven-development (recommended) or executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在智能中枢内交付可测试的工单查询、创建、接收、反馈、完工、关闭和同步全流程，使用模拟适配器验证所有控制边界，为真实设备完整性平台接口盘点后的适配器实现提供稳定契约。

**Architecture:** 新增 `workorder` 标准模型、状态机、命令/镜像持久化和编排服务；新增 `integration.workorder` 端口及内存模拟实现。复用现有 Agent 工具权限、pending action、身份、设备范围和审计，不复制审批机制。前端通过同一服务端 pending action 确认写操作，目标平台接口不进入本阶段代码。

**Tech Stack:** Java 24、Spring Boot 3.5、Spring Data JPA、MySQL、JUnit 5、Mockito、React 19、antd 5、Vite、Node CDP。

**Spec:** `docs/superpowers/specs/2026-12-11-work-order-integration-design.md`

## Global Constraints

- 目标平台不能修改且当前没有接口文档；本阶段禁止猜测或调用真实设备完整性平台 URL。
- 目标平台是状态最终权威；本阶段模拟器也只通过适配器端口访问。
- 允许新增；删除、作废、关闭等终止效果操作必须获得用户当次明确确认。不得新增通用删除工具。
- 所有写工具使用现有 `SERVER_PENDING_ACTION`；确认时只执行服务端保存的参数。
- 外部写入超时必须进入 `UNKNOWN`，不得自动重试写操作；读操作才可有限重试。
- `ddl-auto: none`；新增表必须提交幂等迁移，执行前检查 `information_schema`。
- 不得在代码、日志或测试中写入真实账号、密码、Token、Cookie。
- 后端使用 JDK 24 + IDEA Maven，`mvn -o -q -Dmaven.repo.local=D:/maven-repo test`；前端 React 页面必须运行真实 Chrome/Edge CDP 回归。
- 每个任务先写失败测试，再实现；每个任务独立提交。

---

## File Structure

- `workorder/model`：标准状态、命令类型和纯状态机。
- `workorder/entity|repository`：工单镜像和命令持久化。
- `workorder/service`：编排、结果记录、查询和同步。
- `workorder/controller`：查询和 pending action 入口。
- `integration/workorder`：稳定适配器端口、DTO、标准异常。
- `integration/workorder/sim`：内存状态机实现，只用于本阶段。
- `agent`：注册七个工具并在暂存前绑定 `commandId`。
- `frontend/src/pages/WorkOrderPage.jsx`：工单控制页。
- `scripts`：只新增两张表的迁移。

### Task 1: 标准状态与纯状态机

**Files:**
- Create: `backend/src/main/java/com/example/equipment/workorder/model/StandardWorkOrderStatus.java`
- Create: `backend/src/main/java/com/example/equipment/workorder/model/WorkOrderCommandType.java`
- Create: `backend/src/main/java/com/example/equipment/workorder/service/WorkOrderStateMachine.java`
- Test: `backend/src/test/java/com/example/equipment/workorder/service/WorkOrderStateMachineTest.java`

**Interfaces:**
- Produces: `WorkOrderStateMachine.requireTransition(WorkOrderCommandType type, StandardWorkOrderStatus observed)` 和 `allowedCurrent(WorkOrderCommandType type)`，后者返回 `Set<StandardWorkOrderStatus>`。

- [x] **Step 1: 写失败测试**

```java
@Test
void walksTheWholeFlowAndRejectsIllegalTransitions() {
    assertEquals(Set.of(CREATED), machine.allowedCurrent(ACCEPT));
    assertDoesNotThrow(() -> machine.requireTransition(ACCEPT, CREATED));
    assertDoesNotThrow(() -> machine.requireTransition(PROGRESS, IN_PROGRESS));
    assertThrows(IllegalStateException.class,
        () -> machine.requireTransition(COMPLETE, ACCEPTED));
    assertThrows(IllegalStateException.class,
        () -> machine.requireTransition(PROGRESS, CLOSED));
}
```

- [x] **Step 2: 运行并确认失败**

Run: `mvn -o -q -Dmaven.repo.local=D:/maven-repo -Dtest=WorkOrderStateMachineTest test`
Expected: 类不存在，测试编译失败。

- [x] **Step 3: 实现枚举与状态机**

```java
public enum StandardWorkOrderStatus { CREATED, ACCEPTED, IN_PROGRESS, COMPLETED, CLOSED }
public enum WorkOrderCommandType { CREATE, ACCEPT, PROGRESS, COMPLETE, CLOSE }
```

`allowedCurrent` 固定映射：`ACCEPT→{CREATED}`、`PROGRESS→{ACCEPTED, IN_PROGRESS}`、`COMPLETE→{IN_PROGRESS}`、`CLOSE→{COMPLETED}`。`CREATE` 不允许用于已有远程工单。`requireTransition` 只比较远程观测状态，不信任调用者传入的期望状态。

- [x] **Step 4: 运行测试并提交**

Run 同 Step 2，Expected: 全部通过。

```bash
git add backend/src/main/java/com/example/equipment/workorder backend/src/test/java/com/example/equipment/workorder
git commit -m "feat: 增加标准工单状态机"
```

### Task 2: 命令与镜像持久化

**Files:**
- Create: `workorder/entity/WorkOrderMirror.java`
- Create: `workorder/entity/WorkOrderCommand.java`
- Create: `workorder/repository/WorkOrderMirrorRepository.java`
- Create: `workorder/repository/WorkOrderCommandRepository.java`
- Create: `scripts/2026-12-11_work_order_integration.sql`
- Modify: `scripts/schema_ledger.sql`
- Test: `backend/src/test/java/com/example/equipment/workorder/WorkOrderPersistenceContractTest.java`

**Interfaces:**
- Produces: `findBySourceSystemAndExternalWorkOrderId`、`findByCommandId`、`findByIdForUpdate(Long id)`。
- Command statuses: `EXECUTING/SUCCEEDED/FAILED/UNKNOWN`。

- [x] **Step 1: 写持久化契约失败测试**

测试实体表名、唯一约束和锁：

```java
assertEquals("integration_work_order_command",
    WorkOrderCommand.class.getAnnotation(Table.class).name());
assertNotNull(WorkOrderCommandRepository.class
    .getMethod("findByIdForUpdate", Long.class).getAnnotation(Lock.class));
```

读取迁移文本，断言包含两张表和 `UNIQUE KEY uk_work_order_command (command_id)`，并断言不含 `DROP`、`DELETE`、`TRUNCATE`。

- [x] **Step 2: 运行并确认失败**

Run: `mvn -o -q -Dmaven.repo.local=D:/maven-repo -Dtest=WorkOrderPersistenceContractTest test`
Expected: 实体和仓库不存在。

- [x] **Step 3: 实现实体和迁移**

`WorkOrderMirror` 字段：`id/sourceSystem/externalWorkOrderId/standardStatus/remoteStatus/title/deviceExternalCode/snapshotJson/lastSyncedAt/version/createdAt/updatedAt`。`(source_system, external_work_order_id)` 唯一。

`WorkOrderCommand` 字段：`id/commandId/agentActionId/type/operatorId/externalWorkOrderId/payloadJson/status/remoteStatusBefore/remoteStatusAfter/correlationId/errorCode/errorMessage/createdAt/completedAt`。`command_id` 唯一；`payloadJson` 使用 `MEDIUMTEXT`。

`findByIdForUpdate` 使用 `@Lock(LockModeType.PESSIMISTIC_WRITE)` 和 `@Query`。

- [x] **Step 4: 运行测试并提交**

Run 同 Step 2，Expected: 全部通过。

```bash
git add backend/src/main/java/com/example/equipment/workorder backend/src/test/java/com/example/equipment/workorder scripts
git commit -m "feat: 增加工单命令与状态镜像"
```

### Task 3: 适配器端口与模拟实现

**Files:**
- Create: `integration/workorder/WorkOrderPort.java`
- Create: `integration/workorder/dto/WorkOrderView.java`
- Create: `integration/workorder/dto/WorkOrderResult.java`
- Create: `integration/workorder/dto/CreateWorkOrderRequest.java`
- Create: `integration/workorder/dto/TransitionWorkOrderRequest.java`
- Create: `integration/workorder/IntegrationException.java`
- Create: `integration/workorder/IntegrationTimeoutException.java`
- Create: `integration/workorder/sim/SimulatedWorkOrderAdapter.java`
- Test: `backend/src/test/java/com/example/equipment/integration/workorder/sim/SimulatedWorkOrderAdapterTest.java`

**Interfaces:**
- Produces: `query/get/create/accept/progress/complete/close`。
- `WorkOrderResult(commandId, externalWorkOrderId, standardStatus, remoteStatus, observedAt, correlationId)`。

- [x] **Step 1: 写模拟全流程失败测试**

```java
WorkOrderResult created = port.create(createRequest("cmd-1"));
WorkOrderResult accepted = port.accept(transition("cmd-2", created.externalWorkOrderId()));
WorkOrderResult running = port.progress(transition("cmd-3", created.externalWorkOrderId()));
WorkOrderResult completed = port.complete(transition("cmd-4", created.externalWorkOrderId()));
WorkOrderResult closed = port.close(transition("cmd-5", created.externalWorkOrderId()));
assertEquals(CLOSED, closed.standardStatus());
assertEquals("SIM-000001", created.externalWorkOrderId());
```

另测：非法状态抛 `IntegrationException(CONFLICT)`；所有写命令按 `commandId` 全局幂等，顺序及并发重放均返回首次结果且不改变状态、`observedAt` 或 `correlationId`；一次性故障注入覆盖登录失效、权限不足、限流和超时；模拟适配器不发起 HTTP。

- [x] **Step 2: 运行并确认失败**

Run: `mvn -o -q -Dmaven.repo.local=D:/maven-repo -Dtest=SimulatedWorkOrderAdapterTest test`
Expected: 端口与实现不存在。

- [x] **Step 3: 实现端口和模拟器**

`WorkOrderPort` 只暴露标准 DTO，不暴露目标 URL。模拟器使用 `ConcurrentHashMap`、`AtomicLong` 和 `WorkOrderStateMachine`；ID 为 `SIM-%06d`，关联号为非空稳定值。`query` 支持设备编码和标准状态过滤，`get` 不存在时抛 `NOT_FOUND`。标准错误码包含 `AUTH_EXPIRED/PERMISSION_DENIED/VALIDATION/RATE_LIMIT/NOT_FOUND/CONFLICT/TIMEOUT/UNAVAILABLE`；模拟器具体类提供一次性故障注入，超时抛 `IntegrationTimeoutException`。

- [x] **Step 4: 运行测试并提交**

Run 同 Step 2，Expected: 全部通过。

```bash
git add backend/src/main/java/com/example/equipment/integration backend/src/test/java/com/example/equipment/integration
git commit -m "feat: 增加工单适配器与模拟实现"
```

### Task 4: 工单编排、幂等和结果未知

**Files:**
- Create: `workorder/service/WorkOrderService.java`
- Create: `workorder/service/WorkOrderResultRecorder.java`
- Test: `backend/src/test/java/com/example/equipment/workorder/service/WorkOrderServiceTest.java`

**Interfaces:**
- Consumes: `WorkOrderPort`、两个 repository、`PlatformAccessService`、`PlatformAuditService`。
- Produces: `create(Map<String,Object>)`、`transition(WorkOrderCommandType, Map<String,Object>)`、`query(Map<String,Object>)`、`sync(String externalId)`。

- [x] **Step 1: 写失败测试**

覆盖：

```java
@Test
void timeoutIsUnknownAndNeverRetriesCreate() {
    when(port.create(any())).thenThrow(new IntegrationTimeoutException("timeout"));
    assertThrows(IntegrationTimeoutException.class, () -> service.create(args));
    verify(port, times(1)).create(any());
    verify(resultRecorder).record(eq("cmd-1"), eq("UNKNOWN"), any(), any());
}

@Test
void sameCommandReturnsExistingResultWithoutCallingPortAgain() {
    when(commandRepo.findByCommandId("cmd-1")).thenReturn(Optional.of(successfulCommand));
    service.create(args);
    verifyNoInteractions(port);
}
```

另测创建、完整状态流转、远程状态冲突、失败独立记录、关闭需 `WORK_ORDER_CLOSE`、重复命令幂等和命令锁。

- [x] **Step 2: 运行并确认失败**

Run: `mvn -o -q -Dmaven.repo.local=D:/maven-repo -Dtest=WorkOrderServiceTest test`
Expected: 服务不存在。

- [x] **Step 3: 实现编排服务**

每个写命令使用调用方在审批前生成的 `commandId`。先查已有成功命令；否则锁定/创建 `EXECUTING` 记录。执行前校验权限和设备范围；创建后及每次流转后调用 `port.get` 回读并更新镜像。

`WorkOrderResultRecorder` 使用 `REQUIRES_NEW` 保存 `FAILED/UNKNOWN`，主服务继续抛出异常，让 pending action 进入失败状态。禁止任何写异常自动重试。

- [x] **Step 4: 运行测试并提交**

Run 同 Step 2，Expected: 全部通过。

```bash
git add backend/src/main/java/com/example/equipment/workorder backend/src/test/java/com/example/equipment/workorder
git commit -m "feat: 实现工单编排与外部结果核查"
```

### Task 5: Agent 工具、权限与 API

**Files:**
- Modify: `agent/AgentService.java`
- Modify: `agent/AgentToolPolicy.java`
- Modify: `platform/access/PlatformAccessService.java`
- Create: `workorder/controller/WorkOrderController.java`
- Test: `backend/src/test/java/com/example/equipment/agent/AgentToolExecutionSecurityTest.java`
- Test: `backend/src/test/java/com/example/equipment/workorder/controller/WorkOrderControllerTest.java`

**Interfaces:**
- Produces: `GET /api/work-orders`、`GET /api/work-orders/{id}`、`POST /api/work-orders/{id}/sync`、`POST /api/work-orders/actions/{tool}`。
- `tool` 只允许七个注册名；写 action 使用现有 `/api/agent/actions/confirm`。

- [x] **Step 1: 写失败测试**

验证七工具均注册，写工具均为 `SERVER_PENDING_ACTION`，关闭只有 `WORK_ORDER_CLOSE`；`commandId` 在 `createPending` 前注入且模型提供的值被服务端覆盖。Controller 对未知工具返回 400，写操作只返回 pending，不直接调用 `WorkOrderService`。

- [x] **Step 2: 运行并确认失败**

Run: `mvn -o -q -Dmaven.repo.local=D:/maven-repo -Dtest=AgentToolExecutionSecurityTest,WorkOrderControllerTest test`
Expected: 工具或路由不存在。

- [x] **Step 3: 实现工具与控制器**

新增权限：`WORK_ORDER_READ/CREATE/ACCEPT/PROGRESS/COMPLETE/CLOSE`。EXPERT 获得前五项；`WORK_ORDER_CLOSE` 仅 `PLATFORM_ADMIN`。

在 `AgentService.execute` 暂存任何工单写操作前：

```java
if (name.startsWith("work_order.") && spec.write()) {
    args.put("commandId", UUID.randomUUID().toString());
}
```

七个工具只委托 `WorkOrderService`。Controller 写入口也先覆盖 `commandId`，再调用 `pendingActionService.createPending`，保持与 Agent 完全相同的确认路径。

- [x] **Step 4: 运行测试并提交**

Run 同 Step 2，Expected: 全部通过。

```bash
git add backend/src/main/java backend/src/test/java
git commit -m "feat: 注册工单工具与确认接口"
```

### Task 6: 工单控制页与智能体入口

**Files:**
- Modify: `frontend/src/api.js`
- Create: `frontend/src/pages/WorkOrderPage.jsx`
- Modify: `frontend/src/App.jsx`
- Test: `frontend/tests/work-order-ui-smoke.mjs`

**Interfaces:**
- Consumes: Task 5 API 和现有 agent action 确认接口。
- Produces: 页面 key `work-orders`。

- [x] **Step 1: 写 CDP 失败测试**

全部 API 通过 CDP mock，覆盖：查询列表、创建 pending、确认后显示 `SIM-000001`、接收、反馈、完工、关闭二次确认、状态同步、`UNKNOWN` 显示“结果待核查”、未知工具错误、删除按钮不存在。

- [x] **Step 2: 构建并确认测试失败**

Run: `npm run build -- --emptyOutDir=false && node tests/work-order-ui-smoke.mjs`
Expected: 工单菜单或页面不存在。

- [x] **Step 3: 实现页面**

`WorkOrderPage` 使用 antd Table、Drawer、Modal、Steps、Tag；提供创建、接收、反馈、完工、关闭和同步。每次写操作先请求 pending，再显示参数摘要，用户确认后调用现有 action confirm；关闭额外输入工单号核对。

在 `App.jsx` 的“智能体工作台”下新增“工单控制”，页面明确显示“模拟适配器”，避免误认为已接真实平台。

- [x] **Step 4: 运行测试并提交**

Run 同 Step 2，Expected: 全部通过。

```bash
git add frontend/src frontend/tests/work-order-ui-smoke.mjs
git commit -m "feat: 增加工单全流程控制页"
```

### Task 7: 迁移、接口盘点模板与全量验收

**Files:**
- Create: `docs/integration/work-order-api-inventory.md`
- Create: `scripts/upgrade_work_order_schema.py`
- Modify: `frontend/tests/menu-smoke.mjs`
- Modify: `frontend/tests/analysis-review-ui-smoke.mjs`
- Test: `scripts/test_work_order_migration.py`

**Interfaces:**
- Produces: 下一阶段真实适配器所需的接口盘点格式和本阶段完整验收证据。

- [x] **Step 1: 写迁移与文档检查失败测试**

验证迁移可重复规划：缺表才 `CREATE TABLE`，已有表仅对缺列执行 `ADD COLUMN`，完整表不执行 DDL；断言文档包含方法、路径、请求、响应、认证类型、错误码、状态前后、远程 ID、幂等字段、回读方式和字段映射，但不包含真实地址或凭据。

- [x] **Step 2: 运行并确认失败**

Run: `python scripts/test_work_order_migration.py`
Expected: 文档或检查逻辑不存在。

- [x] **Step 3: 完成文档并执行新增表迁移**

接口盘点文档明确所有示例均为 `SIMULATED`，真实端点在授权测试环境盘点后填写，不允许填猜测值。经用户已授权的 additive 范围执行新表迁移，并用 `information_schema` 核验表和唯一键；不执行删除或修改既有业务数据。

- [x] **Step 4: 运行全量验收**

```bash
mvn -o -q -Dmaven.repo.local=D:/maven-repo test
npm run test:recognition
APP_URL=http://127.0.0.1:5183/ node tests/menu-smoke.mjs
APP_URL=http://127.0.0.1:5183/ node tests/work-order-ui-smoke.mjs
APP_URL=http://127.0.0.1:5183/ node tests/pool-batch-delete-ui-smoke.mjs
npm run build -- --emptyOutDir=false
```

Expected: 全部通过；菜单测试包含 `work-orders`；业务 API 均由 mock 拦截，真实设备完整性平台请求为 0。

**2026-12-12 实际验收：** 后端 42 个测试类、435 项测试，0 失败/错误；Python 迁移测试 8+9 项通过；识别与人工核对、工单全流程、15 页菜单及其余 9 组前端回归通过；生产构建通过。`equipment_db` 两张工单表分别为 12/17 列，唯一键齐全且均为空表，幂等复跑无新增结构变更。

- [x] **Step 5: 提交**

```bash
git add docs/integration scripts frontend/tests
git commit -m "test: 完成工单集成阶段一验收"
```

## Completion Criteria

- 模拟工单全流程可用，所有写操作均经 pending action，关闭有独立权限和当次确认。
- 超时写入为 `UNKNOWN` 且不自动重试；重复命令不重复建单。
- 两张新表、唯一约束、状态镜像和命令历史可用。
- 没有真实目标平台 URL、认证凭据、通用删除工具或数据库直连。
- 后端全量、前端 CDP、生产构建通过。
- 下一阶段只在授权测试环境完成接口盘点后实现 `ExistingWebWorkOrderAdapter`。
