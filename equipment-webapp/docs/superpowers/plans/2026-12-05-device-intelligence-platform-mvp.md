# 设备智能中枢平台与知识驱动异常处置 MVP Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use subagent-driven-development (recommended) or executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在不重写现有智能台账的前提下，依次交付平台底座、可审核引用的知识中心、异常分析与检修建议、人工审核和内部业务草稿闭环。

**Architecture:** 保留 React 18 + antd 与 Spring Boot 模块化单体。现有台账、附件、规则和智能体能力复用；新知识、分析、审核分别进入独立包。MVP 仅处理台账与文档，不伪造振动诊断；未来通过适配器接入监测/DCS 数据。

**Tech Stack:** Java 17、Spring Boot 3.5.5、Spring Data JPA、JdbcTemplate、Apache POI、React 18、antd 5、Vite、Node 内置测试与 Edge CDP。

**Spec:** `docs/superpowers/specs/2026-12-05-device-intelligence-platform-mvp-design.md`

## Global Constraints

- 不重写现有系统，不在 MVP 阶段拆微服务，不实现多租户或通用动态插件框架。
- 当前试点以台账和文档为主，不宣称具备振动故障诊断能力。
- 所有事实性建议必须引用已审核知识；无证据时返回 `INSUFFICIENT_EVIDENCE`。
- 外部系统只读适配器后续接入；本次业务草稿只写平台内部数据库。
- 保持 `spring.jpa.hibernate.ddl-auto=none`，只编写迁移脚本，不在正式库自动执行。
- 不启动、停止或重启用户在 IDEA 中运行的 8080 后端；前端 5173 可复用现有 Vite 服务。
- 单元测试使用仓储替身；浏览器写请求全部通过 CDP 拦截，不污染正式数据库。
- 后端使用 IDEA 自带 Maven 3.9.11 和 JDK 24 运行测试；前端生产构建必须通过。
- 每个 Task 完成后运行相关测试及全量回归，并只暂存该 Task 文件创建对应 Git commit。

---

### Task 1: 平台身份上下文、审计、设备映射与智能体工具元数据

**Files:**
- Create: `backend/src/main/java/com/example/equipment/platform/identity/PlatformUser.java`
- Create: `backend/src/main/java/com/example/equipment/platform/identity/PlatformIdentityProvider.java`
- Create: `backend/src/main/java/com/example/equipment/platform/identity/ConfiguredIdentityProvider.java`
- Create: `backend/src/main/java/com/example/equipment/platform/audit/PlatformAuditLog.java`
- Create: `backend/src/main/java/com/example/equipment/platform/audit/PlatformAuditLogRepository.java`
- Create: `backend/src/main/java/com/example/equipment/platform/audit/PlatformAuditService.java`
- Create: `backend/src/main/java/com/example/equipment/platform/equipment/EquipmentExternalMapping.java`
- Create: `backend/src/main/java/com/example/equipment/platform/equipment/EquipmentExternalMappingRepository.java`
- Create: `backend/src/main/java/com/example/equipment/platform/equipment/EquipmentOverviewService.java`
- Create: `backend/src/main/java/com/example/equipment/platform/equipment/PlatformEquipmentController.java`
- Create: `backend/src/main/java/com/example/equipment/agent/AgentToolSpec.java`
- Create: `backend/src/main/java/com/example/equipment/agent/AgentToolPolicy.java`
- Create: `scripts/migration_20261205_platform_mvp.sql`
- Modify: `scripts/schema_ledger.sql`
- Test: `backend/src/test/java/com/example/equipment/platform/PlatformFoundationTest.java`

**Interfaces:**
- Produces: `PlatformUser(String userId, String displayName, Set<String> roles)`。
- Produces: `PlatformUser PlatformIdentityProvider.currentUser()`；实现从服务端配置读取，禁止读取浏览器传入的用户或角色。
- Produces: `audit(String module, String action, String targetType, String targetId, Object before, Object after, String result, String error)`。
- Produces: `EquipmentOverviewService.overview(Long equipmentId)`，返回设备主对象及外部编码映射。
- Produces: `AgentToolSpec(String name, boolean write, String permission, String confirmationPolicy)`。

- [ ] **Step 1: 写失败测试**

```java
@Test
void identityComesFromServerConfigurationAndAuditKeepsActor() {
    ConfiguredIdentityProvider provider = new ConfiguredIdentityProvider("expert-01", "设备专家", Set.of("EXPERT"));
    PlatformAuditService service = new PlatformAuditService(provider, auditRepo, new ObjectMapper());
    service.audit("knowledge", "publish", "document", "D-1", null, Map.of("status", "PUBLISHED"), "SUCCESS", null);
    assertEquals("expert-01", auditCaptor.getValue().getActorId());
    assertEquals("设备专家", auditCaptor.getValue().getActorName());
}

@Test
void writeAgentToolsDeclarePermissionAndConfirmationPolicy() {
    AgentToolSpec promote = AgentToolPolicy.of("promote_batch");
    assertTrue(promote.write());
    assertEquals("BATCH_PROMOTE", promote.permission());
    assertEquals("EXPLICIT_CONFIRM", promote.confirmationPolicy());
}
```

- [ ] **Step 2: 运行测试并确认因类不存在而失败**

Run: `JAVA_HOME="C:/Program Files/Java/jdk-24" "C:/Program Files/JetBrains/IntelliJ IDEA 2026.1.3/plugins/maven/lib/maven3/bin/mvn" -o -q -Dmaven.repo.local=D:/maven-repo -f backend/pom.xml -Dtest=PlatformFoundationTest test`
Expected: 编译失败，提示平台类不存在。

- [ ] **Step 3: 最小实现**

```java
public record PlatformUser(String userId, String displayName, Set<String> roles) {
    public boolean hasRole(String role) { return roles.contains(role); }
}

public record AgentToolSpec(String name, boolean write, String permission, String confirmationPolicy) {}

public final class AgentToolPolicy {
    public static AgentToolSpec of(String name) {
        return switch (name) {
            case "promote_batch", "execute_package", "fix_row" ->
                new AgentToolSpec(name, true, "BATCH_WRITE", "EXPLICIT_CONFIRM");
            default -> new AgentToolSpec(name, false, "READ", "NONE");
        };
    }
}
```

`ConfiguredIdentityProvider` 从 `platform.identity.user-id/display-name/roles` 读取服务端配置，缺省为明确标识的 `local-expert`，不接受请求参数。`PlatformAuditService.audit()` 在一个事务中保存操作者、模块、动作、前后值 JSON、结果和错误。

迁移脚本创建 `platform_audit_log`、`equipment_external_mapping` 及后续任务所需的知识、异常、审核、草稿表；唯一约束和索引与下方实体一致。`schema_ledger.sql` 同步完整定义，便于新环境初始化。

- [ ] **Step 4: 运行测试和全量后端回归**

Run: 同一 Maven 命令先运行 `PlatformFoundationTest`，随后省略 `-Dtest` 运行全部测试。
Expected: 新测试通过，既有测试无失败。

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/equipment/platform backend/src/main/java/com/example/equipment/agent/AgentToolSpec.java backend/src/main/java/com/example/equipment/agent/AgentToolPolicy.java backend/src/test/java/com/example/equipment/platform scripts/migration_20261205_platform_mvp.sql scripts/schema_ledger.sql
git commit -m "feat: 建立平台身份审计与设备映射底座"
```

---

### Task 2: 知识文档、历史案例、引用与审核后端

**Files:**
- Create: `backend/src/main/java/com/example/equipment/knowledge/entity/KnowledgeDocument.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/entity/KnowledgeChunk.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/entity/KnowledgeCase.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/repository/KnowledgeDocumentRepository.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/repository/KnowledgeChunkRepository.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/repository/KnowledgeCaseRepository.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/service/KnowledgeContentExtractor.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/service/KnowledgeDocumentService.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/service/KnowledgeCaseService.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/service/KnowledgeSearchService.java`
- Create: `backend/src/main/java/com/example/equipment/knowledge/controller/KnowledgeController.java`
- Test: `backend/src/test/java/com/example/equipment/knowledge/KnowledgeServiceTest.java`

**Interfaces:**
- Consumes: Task 1 的 `PlatformIdentityProvider` 和 `PlatformAuditService`。
- Produces: `KnowledgeDocumentService.register(Long attachmentId, Long equipmentId, String docType, String title)`。
- Produces: `publish(Long documentId)`，仅 `REVIEWED` 文档可发布为 `PUBLISHED`。
- Produces: `KnowledgeCaseService.saveCase(KnowledgeCase value)`，新案例默认 `PENDING`。
- Produces: `KnowledgeSearchService.search(Long equipmentId, String query, int limit)`，只搜索 `PUBLISHED` 文档和案例，返回稳定 `citationId/documentId/pageNo/excerpt/score`。
- Produces: `KnowledgeContentExtractor.extract(Attachment attachment)`，支持 txt、docx、PDF；其他格式明确拒绝索引但保留附件。

- [ ] **Step 1: 写失败测试**

```java
@Test
void pendingKnowledgeNeverAppearsInCitationSearch() {
    KnowledgeCase pending = caseWithStatus("PENDING", "泵振动升高");
    KnowledgeCase published = caseWithStatus("PUBLISHED", "泵振动升高");
    when(caseRepo.findByReviewStatus("PUBLISHED")).thenReturn(List.of(published));
    List<Map<String, Object>> result = searchService.search(1L, "振动", 10);
    assertEquals(1, result.size());
    assertEquals(published.getId(), result.get(0).get("citationId"));
}

@Test
void publishedDocumentCitationContainsPageAndOriginalText() {
    Map<String, Object> citation = searchService.citation(chunk("D-1", 12, "转子不对中需检查联轴器"));
    assertEquals(12, citation.get("pageNo"));
    assertTrue(String.valueOf(citation.get("excerpt")).contains("联轴器"));
}
```

- [ ] **Step 2: 运行测试并确认失败**

Run: Maven `-Dtest=KnowledgeServiceTest test`。
Expected: 编译失败，知识类不存在。

- [ ] **Step 3: 最小实现**

使用 JPA 实体和仓储。`KnowledgeSearchService` 采用确定性结构化过滤加关键词评分：设备精确匹配优先，标题/现象/原因/措施包含关键词计分；无匹配返回空列表。引用包含原文片段、文档、页码和审核版本，不调用模型编造内容。

```java
private int score(String query, KnowledgeCase value) {
    String text = String.join(" ", value.getTitle(), value.getSymptom(), value.getCause(), value.getAction());
    return Arrays.stream(query.trim().split("\\s+"))
        .filter(Objects::nonNull).mapToInt(k -> text.contains(k) ? 1 : 0).sum();
}
```

`KnowledgeContentExtractor` 对 docx 使用 POI `XWPFWordExtractor`，txt 使用 UTF-8，PDF 复用项目 `scripts/extract_text.py`；解析失败时文档状态为 `PARSE_FAILED`，不能发布。发布和审核写操作调用 `PlatformAuditService`。

Controller 实现：

```text
POST /api/knowledge/documents
POST /api/knowledge/documents/{id}/review
POST /api/knowledge/documents/{id}/publish
GET  /api/knowledge/documents/{id}/citations
POST /api/knowledge/cases
POST /api/knowledge/cases/{id}/review
GET  /api/knowledge/cases/search
```

- [ ] **Step 4: 测试**

Run: `KnowledgeServiceTest` 和全量后端测试。
Expected: 待审核内容不可检索、发布内容可追溯、解析失败不可发布，全部通过。

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/equipment/knowledge backend/src/test/java/com/example/equipment/knowledge
git commit -m "feat: 增加可审核引用的设备知识中心"
```

---

### Task 3: 设备全景与知识中心页面、资料入口复用

**Files:**
- Create: `frontend/src/pages/EquipmentOverviewPage.jsx`
- Create: `frontend/src/pages/KnowledgeCenterPage.jsx`
- Create: `frontend/src/components/KnowledgeCaseEditor.jsx`
- Create: `frontend/src/components/CitationList.jsx`
- Modify: `frontend/src/pages/KnowPage.jsx`
- Modify: `frontend/src/App.jsx`
- Modify: `frontend/src/api.js`
- Test: `frontend/tests/knowledge-center-ui-smoke.mjs`
- Modify: `frontend/tests/menu-smoke.mjs`

**Interfaces:**
- Consumes: Task 1 的设备全景 API、Task 2 的知识文档、案例、审核和检索 API，以及现有 `uploadAttachment`。
- Produces: `EquipmentOverviewPage` 展示设备主对象和外部编码映射。
- Produces: `KnowledgeCenterPage` 支持文档上传登记、文档/案例列表、案例新增、审核发布、关键词检索和引用抽屉。

- [ ] **Step 1: 写失败浏览器测试**

测试通过 CDP 返回一个待审核案例和一个已发布案例；点击“知识沉淀”后应看到两个状态，点击检索只允许已发布内容进入结果，点击引用显示原文页码。所有 POST 写请求拦截并回假响应。

```js
assert.equal(await page.evaluate(`document.body.innerText.includes('待审核')`), true);
await page.evaluate(`document.querySelector('.knowledge-search-button').click()`);
await until(`document.querySelectorAll('.citation-item').length === 1`, '只应检索已发布知识');
assert.equal(importCallsToFormalSystem, 0);
```

- [ ] **Step 2: 运行并确认失败**

Run: `node frontend/tests/knowledge-center-ui-smoke.mjs`
Expected: 找不到知识中心内容或检索控件。

- [ ] **Step 3: 最小实现**

`KnowPage` 改为承载 `KnowledgeCenterPage`，保留菜单 key `know`，避免破坏既有导航。新增 `EquipmentOverviewPage` 和稳定菜单入口，展示设备主对象及外部编码映射。知识文档上传复用 `uploadAttachment`，上传成功后调用文档登记接口，原附件不被修改。

知识页面使用 antd `Tabs/Table/Form/Modal/Drawer`，显示文档来源、审核状态、版本、页码和原文。新增案例默认待审核；审核按钮弹出明确确认，不自动将用户修改直接发布。

API 增加 `fetchEquipmentOverview`、`registerKnowledgeDocument`、`searchKnowledgeCases`、`createKnowledgeCase`、`reviewKnowledgeCase`、`publishKnowledgeDocument` 等函数。页面写操作成功后刷新列表，失败显示后端 `message`。

- [ ] **Step 4: 验证**

Run: 新浏览器测试、既有 `menu-smoke.mjs`、前端 `npm run build` 和全量后端测试。
Expected: 页面操作通过，既有菜单无回归，构建通过。

- [ ] **Step 5: Commit**

```bash
git add frontend/src/pages/EquipmentOverviewPage.jsx frontend/src/pages/KnowledgeCenterPage.jsx frontend/src/components/KnowledgeCaseEditor.jsx frontend/src/components/CitationList.jsx frontend/src/pages/KnowPage.jsx frontend/src/App.jsx frontend/src/api.js frontend/tests/knowledge-center-ui-smoke.mjs frontend/tests/menu-smoke.mjs
git commit -m "feat: 实现知识检索审核与引用页面"
```

---

### Task 4: 异常登记、证据组装、案例匹配与检修建议

**Files:**
- Create: `backend/src/main/java/com/example/equipment/analysis/entity/AnomalyEvent.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/entity/AnalysisReport.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/entity/RepairAdvice.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/repository/AnomalyEventRepository.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/repository/AnalysisReportRepository.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/repository/RepairAdviceRepository.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/service/ModelGateway.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/service/DeepSeekModelGateway.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/service/AnomalyAnalysisService.java`
- Create: `backend/src/main/java/com/example/equipment/analysis/controller/AnalysisController.java`
- Test: `backend/src/test/java/com/example/equipment/analysis/AnomalyAnalysisServiceTest.java`

**Interfaces:**
- Consumes: `KnowledgeSearchService.search()`、Task 1 身份与审计。
- Produces: `register(Long equipmentId, String description)`，生成 `ANOM-...` 编号。
- Produces: `analyze(Long anomalyId)`，返回 `AnalysisReport` 和可选 `RepairAdvice`。
- Produces: `ModelGateway.generateAdvice(String prompt)`，返回结构化 `summary/checkItems/riskNote/citationIds`。
- Produces: 无证据状态 `INSUFFICIENT_EVIDENCE`；模型不可用时可读降级结果 `CASE_SEARCH_ONLY`。

- [ ] **Step 1: 写失败测试**

```java
@Test
void noPublishedEvidenceReturnsInsufficientInsteadOfDiagnosis() {
    when(knowledgeSearch.search(1L, "振动升高", 8)).thenReturn(List.of());
    Map<String, Object> result = service.analyze(10L);
    assertEquals("INSUFFICIENT_EVIDENCE", result.get("status"));
    assertNull(result.get("advice"));
}

@Test
void modelCannotInventCitationOutsideEvidenceSet() {
    when(knowledgeSearch.search(any(), any(), eq(8))).thenReturn(List.of(citation("CASE-1")));
    when(modelGateway.generateAdvice(any())).thenReturn(Map.of(
        "summary", "建议检查", "checkItems", List.of("检查联轴器"),
        "riskNote", "需审核", "citationIds", List.of("CASE-FAKE")));
    assertThrows(IllegalStateException.class, () -> service.analyze(10L));
}
```

- [ ] **Step 2: 运行并确认失败**

Run: Maven `-Dtest=AnomalyAnalysisServiceTest test`。
Expected: 编译失败，分析类不存在。

- [ ] **Step 3: 最小实现**

`register()` 保存设备、异常描述、创建人和 `REGISTERED` 状态。`analyze()` 先检索已审核证据；没有证据立即结束，不调用模型。模型结果必须是合法结构且引用属于本次证据集合，否则分析状态为 `MODEL_OUTPUT_REJECTED`，保留原因。

无模型时使用确定性降级：只返回匹配案例及“请专业人员结合现场情况判断”，不把历史原因直接断言为当前故障。

Controller 实现：

```text
POST /api/analysis/anomalies
POST /api/analysis/anomalies/{id}/analyze
GET  /api/analysis/anomalies/{id}
GET  /api/analysis/anomalies/{id}/evidence
POST /api/analysis/anomalies/{id}/advice
```

- [ ] **Step 4: 测试**

Run: 新测试和全量后端测试。
Expected: 无证据不诊断、伪造引用被拒绝、模型断连可降级，全部通过。

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/equipment/analysis backend/src/test/java/com/example/equipment/analysis
git commit -m "feat: 实现有证据的异常分析与检修建议"
```

---

### Task 5: 人工审核、版本、幂等业务草稿与新案例沉淀

**Files:**
- Create: `backend/src/main/java/com/example/equipment/review/entity/ReviewTask.java`
- Create: `backend/src/main/java/com/example/equipment/review/entity/BusinessDraft.java`
- Create: `backend/src/main/java/com/example/equipment/review/repository/ReviewTaskRepository.java`
- Create: `backend/src/main/java/com/example/equipment/review/repository/BusinessDraftRepository.java`
- Create: `backend/src/main/java/com/example/equipment/review/service/AdviceReviewService.java`
- Create: `backend/src/main/java/com/example/equipment/review/service/BusinessDraftService.java`
- Create: `backend/src/main/java/com/example/equipment/review/controller/ReviewController.java`
- Modify: `backend/src/main/java/com/example/equipment/knowledge/service/KnowledgeCaseService.java`
- Test: `backend/src/test/java/com/example/equipment/review/AdviceReviewServiceTest.java`
- Test: `backend/src/test/java/com/example/equipment/review/BusinessDraftServiceTest.java`

**Interfaces:**
- Consumes: Task 4 的 `RepairAdvice` 和 Task 2 的 `KnowledgeCaseService`。
- Produces: `accept(Long adviceId, String comment)`、`revise(Long adviceId, String content, String comment)`、`reject(Long adviceId, String comment)`。
- Produces: `createDraft(Long adviceId)`，仅 `ACCEPTED` 建议可生成草稿；相同建议版本重复调用返回同一草稿。
- Produces: `completeDraft(Long draftId, String executionResult)`，记录结果并创建 `PENDING` 新案例，不自动发布。

- [ ] **Step 1: 写失败测试**

```java
@Test
void rejectedAdviceCannotGenerateDraft() {
    RepairAdvice advice = adviceWithStatus("REJECTED");
    assertThrows(IllegalStateException.class, () -> draftService.createDraft(advice.getId()));
    verify(draftRepo, never()).save(any());
}

@Test
void repeatedDraftRequestReturnsSameRecord() {
    when(draftRepo.findByAdviceIdAndAdviceVersion(7L, 2)).thenReturn(Optional.of(existingDraft));
    BusinessDraft first = draftService.createDraft(7L);
    BusinessDraft second = draftService.createDraft(7L);
    assertSame(first, second);
    verify(draftRepo, never()).save(any());
}
```

- [ ] **Step 2: 运行并确认失败**

Run: Maven `-Dtest=AdviceReviewServiceTest,BusinessDraftServiceTest test`。
Expected: 编译失败，审核和草稿类不存在。

- [ ] **Step 3: 最小实现**

审核状态机仅允许 `PENDING_REVIEW → ACCEPTED/REJECTED`；`revise()` 从驳回或待审核版本生成新的 `PENDING_REVIEW` 版本，旧版本只读。审核记录包含服务端当前用户，不能由请求体指定。

`BusinessDraftService.createDraft()` 使用 `(advice_id, advice_version)` 唯一约束保证幂等。`completeDraft()` 保存执行结果，并调用 `KnowledgeCaseService.saveCase()` 创建待审核案例，来源指向当前异常和草稿。

Controller 实现：

```text
POST /api/review/advice/{id}/accept
POST /api/review/advice/{id}/revise
POST /api/review/advice/{id}/reject
POST /api/review/advice/{id}/draft
GET  /api/review/tasks
POST /api/review/drafts/{id}/complete
```

- [ ] **Step 4: 测试**

Run: 新测试和全量后端测试。
Expected: 驳回不能生成草稿、重复请求幂等、执行完成只产生待审核案例，全部通过。

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/equipment/review backend/src/main/java/com/example/equipment/knowledge/service/KnowledgeCaseService.java backend/src/test/java/com/example/equipment/review
git commit -m "feat: 闭环建议审核与幂等业务草稿"
```

---

### Task 6: 异常处置与审核页面、智能体工具和端到端验收

**Files:**
- Create: `frontend/src/pages/AnalysisPage.jsx`
- Create: `frontend/src/pages/ReviewTasksPage.jsx`
- Create: `frontend/src/components/AnomalyRegisterForm.jsx`
- Create: `frontend/src/components/AdviceReviewCard.jsx`
- Modify: `frontend/src/App.jsx`
- Modify: `frontend/src/api.js`
- Modify: `frontend/src/components/AgentPanel.jsx`
- Modify: `backend/src/main/java/com/example/equipment/agent/AgentService.java`
- Test: `frontend/tests/analysis-review-ui-smoke.mjs`
- Test: `backend/src/test/java/com/example/equipment/agent/AgentToolPolicyTest.java`

**Interfaces:**
- Consumes: Task 4 分析 API、Task 5 审核与草稿 API。
- Produces: 页面闭环“登记异常 → 查看证据 → 生成建议 → 审核 → 草稿 → 执行反馈”。
- Produces: 智能体只读工具 `search_knowledge`、`get_analysis`；写入仍由明确用户动作及审核接口执行。

- [ ] **Step 1: 写失败浏览器与工具策略测试**

浏览器使用 CDP 假响应依次完成异常登记、证据展示、建议生成、采纳、生成草稿和执行反馈；断言每次确认前没有写请求，所有写请求 URL 属于当前异常/建议，未调用 `/promote` 或外部回写。

```java
@Test
void agentKnowledgeSearchIsReadOnlyAndDraftRequiresConfirmation() {
    assertFalse(AgentToolPolicy.of("search_knowledge").write());
    assertEquals("EXPLICIT_CONFIRM", AgentToolPolicy.of("create_business_draft").confirmationPolicy());
}
```

- [ ] **Step 2: 运行并确认失败**

Run: `node frontend/tests/analysis-review-ui-smoke.mjs` 和 Maven `-Dtest=AgentToolPolicyTest test`。
Expected: 页面和策略尚未实现而失败。

- [ ] **Step 3: 最小实现**

`AnalysisPage` 包含设备选择、异常描述、分析状态、案例列表、引用抽屉和建议卡片。`AdviceReviewCard` 提供采纳、修改、驳回，修改使用独立版本。`ReviewTasksPage` 展示待审核与草稿，草稿完成后录入执行结果。

菜单新增“异常处置”和“审核任务”，保留既有 key 与顺序；智能体面板可调用只读知识检索和分析查询。`AgentToolPolicy` 为知识读取和草稿写入声明明确元数据；不得让模型通过文本直接生成已审核草稿。

- [ ] **Step 4: 全量验证**

Run:
- Maven 全量测试。
- `node frontend/tests/analysis-review-ui-smoke.mjs`
- 既有知识、菜单、数据池、标准化导出/回填、模板维护和智能体浏览器回归。
- `npm --prefix frontend run build`

Expected: 全部通过；浏览器所有写请求被拦截，正式数据库无变化；最终页面无明显重叠或空白。

- [ ] **Step 5: Commit**

```bash
git add frontend/src/pages/AnalysisPage.jsx frontend/src/pages/ReviewTasksPage.jsx frontend/src/components/AnomalyRegisterForm.jsx frontend/src/components/AdviceReviewCard.jsx frontend/src/App.jsx frontend/src/api.js frontend/src/components/AgentPanel.jsx backend/src/main/java/com/example/equipment/agent/AgentService.java backend/src/test/java/com/example/equipment/agent/AgentToolPolicyTest.java frontend/tests/analysis-review-ui-smoke.mjs
git commit -m "feat: 完成异常建议审核与草稿业务闭环"
```

---

## 后续多模态扩展边界

本计划不实现振动诊断模型。未来具备原始波形/频谱、转速、相位和工艺参数后，新增 `SignalAnalysisPort` 与监测/DCS 适配器，将诊断结果作为 `AnalysisReport` 的新证据来源，继续复用异常、建议、审核和草稿状态机。该扩展需独立设计、样本回验和实施计划，不属于本 MVP 验收。
