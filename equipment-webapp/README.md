# 大庆炼化设备主数据查询系统

一个用于学习的全栈项目：把 Excel 里的 19.7 万行设备主数据导入 MySQL，用前后端分离架构做查询网页。

技术栈与参考项目 `wikin-demo` 同体系（Spring Boot + JPA + React + Ant Design），采用现代版本写法。

## 一、整体架构

```
浏览器 (React + Ant Design 5, 端口 5173)
   │  HTTP /api/...（Vite 开发代理转发）
   ▼
后端 (Spring Boot 3 + JPA, 端口 8080)
   │  JDBC
   ▼
MySQL (equipment_db.equipment, 19.7万行)
   ▲
   │  scripts/import_data.py 一次性导入
Excel (SBZSJ-02设备主数据-大庆炼化8.24更新版.xlsx)
```

**一次请求的完整旅程**（以后端查询为例）：
1. 你在网页输入"泵"点查询 → 浏览器发出 `GET /api/equipments?keyword=泵&page=1`
2. Vite 开发服务器看到 `/api` 开头，转发给后端 8080
3. Spring MVC 把请求参数绑定到 `EquipmentController.list()` 的入参
4. Controller 调 Service，Service 用 JPA Specification 拼出动态 WHERE 条件
5. JPA 生成 SQL：`SELECT ... FROM equipment WHERE (name LIKE ? OR tag LIKE ? ...) LIMIT 20`
6. MySQL 返回 20 行 → JPA 把每行组装成 Equipment 对象 → JSON 返回浏览器
7. React 拿到 JSON，setState 触发重新渲染，表格更新

## 二、目录结构

```
equipment-webapp/
├── scripts/
│   ├── import_data.py          # Excel → MySQL 导入脚本（pymysql 批量插入）
│   ├── fetch_deps.py           # Maven 依赖离线补齐器（网络受限环境专用，见下）
│   ├── bootstrap_run.py        # spring-boot:run 启动引导（配合 fetch_deps）
│   ├── maven_proxy.py          # Maven 本地下载代理（8888 端口）
│   ├── npm_registry_proxy.py   # npm 本地下载代理（4873 端口）
│   └── web_server.py           # 简易开发服务器：静态页 + API 反向代理（5173）
├── backend/                    # 后端 —— 分层架构（企业开发经典四层）
│   ├── maven-settings.xml      # Maven 阿里云镜像配置（正常网络环境用）
│   ├── maven-settings-proxy.xml# 沙箱环境代理配置
│   ├── mvn.sh                  # Maven 启动包装（Git Bash 下 bin/mvn 路径转换有兼容问题）
│   ├── pom.xml                 # 依赖清单（相当于 package.json）
│   └── src/main/
│       ├── java/com/example/equipment/
│       │   ├── EquipmentApplication.java  # 启动类
│       │   ├── entity/Equipment.java       # 实体类：Java对象↔数据库表 映射
│       │   ├── repository/                 # 数据访问层：JPA 接口
│       │   ├── service/                    # 业务层：查询逻辑
│       │   ├── controller/                # 接口层：REST API
│       │   └── dto/StatsDTO.java           # 传输对象：接口返回结构
│       └── resources/application.yml       # 数据库连接等配置
├── frontend/                   # 前端 A —— React 工程版（现代企业主流写法）
│   ├── vite.config.js          # 开发服务器 + API 代理配置
│   ├── package.json
│   └── src/  (main.jsx / App.jsx / api.js / index.css)
└── frontend-standalone/        # 前端 B —— 零依赖原生前端（无构建工具）
    └── index.html              # 原生 fetch + DOM 渲染，与 React 版功能一致
```

**为什么要两套前端？** 两者调用的是同一套后端 API：
- `frontend-standalone`：不需要 npm install，直接能跑。用来理解浏览器的本质工作
  （fetch 请求 → JSON → DOM 渲染），也弄清"开发服务器 + 代理"的角色
- `frontend/`（React 版）：现代企业写法，等网络可用后 `npm install && npm run dev` 即可启用，
  与原生前端形成"原生 vs 框架"的对照学习

## 三、环境要求

- Java 17+（本机是 Java 24 ✓）
- Maven 3.9（安装在 D:\apache-maven-3.9.11，本机原 3.3.3 与新 Java 不兼容，未删除）
- Node 18+（本机是 Node 22 ✓）
- MySQL 8（本机已装 ✓，库名 equipment_db，账号 root）

## 四、启动步骤

**方式一：原生前端（现在就能跑）**

```bash
# 1. 数据导入（仅首次，约 1-2 分钟）
python scripts/import_data.py

# 2. 启动后端（Git Bash；首次会下载依赖）
cd backend && bash mvn.sh spring-boot:run
#    注意：若环境里有 SERVER__PORT 变量会覆盖端口配置，可先 unset SERVER__PORT

# 3. 启动简易开发服务器（新开终端）
python scripts/web_server.py

# 4. 浏览器访问 http://localhost:5173
```

**方式二：React 前端（已安装完成，可随时切换）**

```bash
cd frontend
npm run dev          # 访问 http://localhost:5173
# 或直接：node node_modules/vite/bin/vite.js
```

> ⚠️ 本机代理坑（2026-10-19 实录）：环境变量 `https_proxy=http://proxy3.bj.petrochina:8080`
> 是公司内网代理，在家庭网络下不可达，会导致 npm/curl 全部假性断网。
> npm/网络异常时先 `unset http_proxy https_proxy`，并加 `NODE_OPTIONS="--dns-result-order=ipv4first"`。
> 另：`C:\Users\zj\AppData\Local\npm-cache` 里有部分被系统锁死的文件会让 npm 静默崩溃，
> 可用 `--cache %TEMP%\npm-cache-2`（已备好的干净缓存副本）绕过。

> 说明：Git Bash 下 `bin/mvn` 脚本路径转换有兼容问题，项目内 `backend/mvn.sh`
> 是等价的启动包装（直接用 java 调 Maven 内核）。
> 若你在 cmd / PowerShell 中使用，需先把系统环境变量 `MAVEN_HOME` 从
> `D:\maven-3.3.3` 改为 `D:\apache-maven-3.9.11`，然后直接用 `mvn` 命令即可。

**本机踩坑记录（2026-10-19 搭建实录，详见 scripts/ 里的工具）**
- Maven 3.3.3 与 Java 24 不兼容 → 下载了 Maven 3.9.11 到 D:\apache-maven-3.9.11（原版未动）
- JDK 23+ 默认禁用注解处理器 → pom.xml 显式声明了 Lombok annotationProcessorPaths
- JDBC URL 的 characterEncoding 必须写 UTF-8（Java 字符集名），驱动自动映射 utf8mb4
- 受限网络下 Maven/npm 无法自行下载 → scripts/fetch_deps.py 用"离线 mvn 报错解析 + Python 代下载"
  的方式补齐了全部 Maven 依赖（本地仓库 D:\maven-repo）
- 环境变量 SERVER__PORT=0 会覆盖 application.yml 的 server.port → 启动前 unset

## 五、接口清单

### 设备主数据
| 方法 | 路径 | 说明 |
|------|------|------|
| GET | /api/equipments | 分页查询，参数：page、size、keyword、specialty、status、grade、isSpecial、companyCode |
| GET | /api/equipments/{id} | 单台设备全字段详情 |
| GET | /api/equipments/stats | 统计：总数、特种设备、高危泵、按专业/状态/等级分布 |
| GET | /api/equipments/options | 筛选下拉选项（专业/状态/等级去重值）|

### 台账业务（智能台账生成）
| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/ledger/upload | 上传 Excel（multipart：file、可选 templateCode），自动匹配模板 → 解析 → 入数据池 |
| GET | /api/ledger/batches | 批次列表 |
| GET | /api/ledger/batches/{id} | 批次详情 |
| GET | /api/ledger/batches/{id}/rows | 数据池分页（page、size、onlyIssues）|
| POST | /api/ledger/batches/{id}/validate | 执行规则校验 |
| GET | /api/ledger/batches/{id}/issues | 问题明细（severity、page、size）|
| POST | /api/ledger/batches/{id}/report | 生成 Excel 校验报告（美化：深蓝表头/斑马纹/全表居中）|
| GET | /api/ledger/batches/{id}/report/download | 下载报告 |
| POST | /api/ledger/batches/{id}/fix | 修正字段 {rowNo, field, value} |
| POST | /api/ledger/batches/{id}/promote | **确认入库**（写设备主数据表 + 留痕）|
| GET | /api/ledger/templates | 模板列表（含字段清单 JSON）|
| GET | /api/ledger/rules | 规则库（可按 templateCode 过滤）|
| POST | /api/ledger/rules/{id}/toggle | 启停某条规则 |
| GET | /api/ledger/logs | 入库留痕 |
| GET | /api/ledger/dashboard | 驾驶舱统计 |

### 智能体
| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/agent/chat | 对话 {sessionId, message} → {reply, toolCalls, currentBatchId} |
| POST | /api/agent/session | 新建会话 |

## 五点五、智能台账智能体（v1）

**是什么**：把「上传台账 Excel → 规则校验 → 出报告 → 修正 → 确认入库 → 留痕」这条链路，
做成由智能体驱动的工作台。左侧菜单是工作台，右侧是能对话的智能体。

**怎么接通大模型（必做一步）**：
1. 打开 `backend/src/main/resources/agent-llm.properties`
2. 填 `agent.llm.api-key=sk-xxxx`（你的 DeepSeek 密钥）
3. `agent.llm.enabled=true`
4. 重启后端，网页右侧智能体即可对话

> 未配置密钥时智能体也能打开，会返回"未接通"的说明（优雅降级），其余页面功能不受影响。
> 换模型（通义/智谱/Kimi 等 OpenAI 兼容服务）只改 base-url / api-key / model 三行。

**智能体可用的工具（11 件）**：
`list_batches` `validate_batch` `list_issues` `generate_report` `fix_row` `promote_batch`
`query_equipments` `get_stats` `list_rules` `toggle_rule`

**核心设计**：
- **手写 Agent Loop**（`agent/AgentService.java`）：发消息+工具清单 → 模型返回 tool_calls → 本地执行 → 回填 → 循环，最多 6 轮
- **写操作确认闸门**：`promote_batch` 必须用户明确说"确认入库"才允许调用
- **工具返回摘要**：查询最多回 20 条样本 + 总数，避免 token 爆炸
- **会话上下文**：`agent_session.current_batch_id` 记住当前批次，支持"第 15 行改成 X"这类指代
- **数据池隔离**：新数据永远先进 `staging_row`，不直接写正式表（同你"改数据前必须备份留痕"的规矩）

**规则库 v1（43 条）**：必填 / 长度 / 格式(正则) / 字典值 / 数据类型 / 数值范围 / 重复 / 日期逻辑
（制造年 ≤ 购置日期 ≤ 投运日期），问题描述自动带上具体值与行号。

## 五点六、规则包 v2（真实业务规则资产，2026-11-11 接入）

**来源**：`数据标准化智能校验工作台正式版V1.3_修正版_设备完整性规则包.zip` 里的 `default_rules_v2.json`

**规模**：49 套模板 / 607 个字段 / 5664 个字典值 / 103 条关联规则 / 61 条条件规则 / 4 条特殊规则 / 11 条全局规则

**数据表（8 张）**：
`rule_pack_template` `rule_pack_field` `rule_pack_dict` `rule_pack_relation`
`rule_pack_condition` `rule_pack_special` `rule_pack_global` `ref_value`

**导入**：`python scripts/import_rule_pack.py`（幂等，可重跑）

**规则类型（11 种）**：

| 类型 | 含义 | 例子 |
|------|------|------|
| required | 必填 | 设备名称不能为空 |
| unique | 唯一 | ERP设备编码全表唯一 |
| datatype | 数据类型 | 日期必须是 YYYY-MM-DD |
| length | 长度上限 | 设备名称 ≤ 200 字 |
| regex | 正则格式 | 设备等级 ^[ABC] |
| enum(字典) | 字典值严格匹配 | 重量单位只能是 G/克、吨、KG/千克… |
| multivalue | 多值字段 | 按分隔符拆分后逐项校验 |
| conditional | 条件规则 | 重量单位非空 → 重量必填；ERP编码非空 → 设备编码必须一致 |
| cross_field | 跨字段比较 | 数值/日期大小关系 |
| reference | 关联主数据 | 功能位置编码必须存在于功能位置主数据 |
| composite_unique | 组合唯一 | 同一功能位置下设备位号唯一 |

**关键实现细节（踩坑记录）**：
1. **字段名带 `*` 后缀表示必填**（如 `设备编码*`），解析时必须归一化去 `*` 再匹配表头
2. **空白等价集**：空白/空格/`-`/`/`/无/暂无/N/A/NULL 都算空（全局规则）
3. **字典严格匹配**：不做 trim 以外的归一化，`KG` ≠ `KG/千克`
4. **关联校验需要参考主数据**：`RefValueService` 自动从 `equipment` 表现有数据构建值域
   （功能位置 310 个 / 设备分类 626 个 / 成本中心 115 个 / 计划员组 112 个 / 工厂区域 65 个 / WBS 36 个），
   也可往 `ref_value` 表导入更权威的参考数据；没有值域时该条关联规则标记"未校验"，不误报
5. **严重级别**：错误 / 警告 / 提示（与旧版 严重/一般/改进建议 不同）
6. **表头预检**：缺必填列 → 错误；模板外多余列 → 警告（全局规则 error_on_missing_fields / error_on_extra_fields 控制）

**实测（SBZSJ-02 测试文件 11 行）**：72 个问题（错误 47 / 警告 25），关联校验 11 条全部有参考数据；暴露的真实口径差异：
- 必填 12 个（含设备分类编码、功能位置编码、计划员组编码、成本中心编码）
- 设备状态字典是「投用/带病运行/停用…」，**不是「在用」**
- 重量单位字典是「KG/千克」，**不是「KG」**
- 字段名是「购置金额（元）」，不是「购置金额」

## 六、学习要点导读

**后端（Spring Boot + JPA）**
- `entity/Equipment.java`：`@Entity` 注解如何把 Java 类映射成表、字段如何映射
- `repository/EquipmentRepository.java`：为什么一个空接口就能有全部 CRUD（Spring Data JPA 的代理生成原理）
- `repository` 里的 `countByIsSpecial`：方法名派生查询，JPA 按方法名生成 SQL
- `service/EquipmentService.java`：`Specification` 动态条件查询——有值才拼 WHERE，参考项目 wikin-demo 的动态查询工具是同一思想
- `controller/EquipmentController.java`：RESTful 风格，`@GetMapping @RequestParam` 参数绑定
- 分页为什么页码要 `-1`？Spring 的 Page 从 0 开始计，人类习惯从 1 开始

**智能台账（新增）**
- `ledger/service/ExcelService.java`：POI 读 Excel 时如何自动定位表头行（命中模板字段最多的一行）
- `ledger/service/RuleEngine.java`：8 类规则怎么实现；重复检测为什么要预建索引；日期比较如何统一成整数
- `ledger/service/LedgerService.java`：`promote()` 里中文列名 → 实体字段的映射与类型转换，`import_log` 留痕
- `agent/AgentService.java`：**Agent Loop 的 60 行核心**——看懂这段，你就理解了所有智能体框架
- `agent/DeepSeekClient.java`：为什么用 RestClient 而不是引入框架（零依赖、透明）

**前端（React + Ant Design）**
- `api.js`：为什么所有请求集中封装（换后端地址只改一处）
- `vite.config.js`：开发代理解决 CORS——同源策略是什么、为什么本地开发需要代理
- `App.jsx`：工作台布局（Sider 菜单 + 内容区 + 右侧智能体）
- `pages/VerifyPage.jsx`：校验 → 修正 → 重新校验 → 入库的完整交互闭环
- `components/AgentPanel.jsx`：对话消息流 + 工具调用轨迹展示（让"思考过程"可见）
- antd Table 的 `pagination` 属性：前后端分页的数据流

**数据库（MySQL）**
- `import_data.py` 里的 DDL：索引为什么建在那几个列上（查询条件的列才需要索引）
- `schema_ledger.sql`：8 张新表的设计——为什么要有 staging（数据池）与 import_log（留痕）
- 19.7 万行为什么要分页查询而不是一次全拉

## 六点五、台账专表（49 类台账全部可入库，2026-11-11 下午）

**设计**：每类台账一张正式表 `tpl_模板编码`（如 `tpl_ggjc_02`）；设备主数据（SBZSJ-02）的专表就是 `equipment`，不重复建表。

**表结构**（自动生成，无需手写 DDL）：
```
id / batch_id / row_no / biz_key / raw_json / imported_at
+ f1..fN   ← 对应模板字段，列名用 f+序号，中文名写在列注释
```

**字段类型映射**：

| 规则包 data_type | MySQL 类型 |
|-----------------|-----------|
| integer | BIGINT |
| number | DECIMAL(20,4) |
| date | DATE（解析失败留空，原值保留在 raw_json） |
| text/code/dictionary | VARCHAR(min(max_length,2000) 或 255) |

**关键字段**：
- `biz_key` 业务主键：优先「设备编码」，否则第一个含「编码」的字段
- `raw_json` 整行原始数据：类型转换失败也不丢数据，可追溯
- `batch_id` + `row_no`：可回溯到原始 Excel 的哪一行

**接口**：

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/ledger/tables/init | 为 49 类模板批量建表（幂等） |
| GET | /api/ledger/templates/{code}/table | 专表信息 |
| GET | /api/ledger/templates/{code}/records | 查专表已入库数据（列名还原中文） |

**前端**：「入库与追溯」页新增「各台账专表数据」页签，选模板即可查看已入库行。

**实测**：48 张专表一次建成；GGJC-02 计划员组台账 177 行入库 `tpl_ggjc_02`，字段类型自动正确（序号→bigint、名称→varchar(200)），查询还原中文列名。

## 六点六、压缩包导入（混合内容，2026-11-11 晚）

**场景**：一个 ZIP 里混着已知模板 Excel、未知模板 Excel、PDF、图片、其他文件。

**两步走设计**：
1. **清点**（`POST /api/ledger/packages/upload`）：解压 → 按文件头识别真实类型 → Excel 试匹配 49 套模板 → 生成处理计划，**不写任何业务数据**
2. **执行**（`POST /api/ledger/packages/{id}/execute`）：已识别模板的 Excel 逐个建批次入数据池；PDF/图片/其他归档留存；未知模板留待人工指定

**新增两张表**：`import_package`（包）、`package_file`（包内文件，含 SHA256/类型/匹配得分/批次ID/状态）

**安全与健壮性**：
- Zip Slip 防护（拒绝 `../` 越权路径）
- 解压上限：500 个文件 / 单文件 300MB / 总量 3GB
- 中文文件名编码自动识别（UTF-8 乱码自动回退 GBK）
- 类型识别按 magic number，不只看扩展名（`.xlsx` 本身是 zip 容器，`%PDF`、`JPEG FFD8`、`PNG 8950` 等）
- SHA256 记录，便于去重与追溯

**分流规则**：
| 文件类型 | 处理 |
|---------|------|
| Excel 且表头命中率 ≥ 50% | `ready` → 自动入数据池 |
| Excel 但命中率 < 50% | `unknown` → 提示最接近的模板，可人工指定后入池 |
| PDF / 图片 / 其他 | `archived` → 归档登记（v1 不做 OCR） |
| 解析失败 | `failed` → 记录原因，不影响其他文件 |

**前端**：「资料上传」页新增「压缩包导入（混合内容）」页签：清点统计卡片 + 文件明细表（类型/大小/匹配模板+得分/状态/说明）+ 未知文件可下拉指定模板 + 一键「开始处理」+ 历史导入包列表。

**智能体工具**：`list_packages`、`execute_package`（执行前需用户确认）。

**实测**（5 文件混合包）：Excel 已知→SBZSJ-02（0.5，19/38 字段）入池 11 行；Excel 未知→提示最接近 YWJC-DQ-03（9%）；PDF/图片/txt 全部归档；中文路径正常。

## 六点七、单文件上传支持文档与图片（附件库，2026-11-11 晚）

**规则**：一个上传入口，按文件类型分流

| 类型 | 去向 |
|------|------|
| `.xlsx / .xls` | 走台账链路：解析表头 → 匹配模板 → 数据池 → 校验 → 入库 |
| `.pdf` | 附件库归档（v1 不抽取内容） |
| 图片 `.png/.jpg/.jpeg/.bmp/.gif/.webp` | 附件库归档（v1 不识别内容） |
| `.doc/.docx/.txt/.csv` | 附件库归档 |

**新表**：`attachment`（文件名/扩展名/大小/SHA256/类型/落盘路径/上传时间）

**接口**：

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/ledger/attachments/upload | 上传附件（≤200MB） |
| GET | /api/ledger/attachments | 附件列表（最近 100 个） |
| GET | /api/ledger/attachments/stats | 按类型统计 |
| GET | /api/ledger/attachments/{id}/download | 下载原文件 |

**特性**：
- 类型按 **magic number** 判定（`%PDF` / `FFD8` / `8950` 等），改扩展名骗不过去
- **SHA256 去重**：同一文件重复上传直接返回旧记录，不重复占空间
- 单文件 200MB 上限
- 类型识别抽成公共工具 `common/FileTypeUtil`，压缩包导入与附件库共用同一套逻辑

**前端**：「资料上传」页——单文件上传与压缩包导入已合并为**一个「文件上传」入口**：一个拖拽区接受 Excel/zip/PDF/图片/Word，按扩展名自动分流（Excel→台账链路，zip→清点两步走，其他→附件库）；下方并排「历史批次」「附件库」两张卡片 + 「历史导入包」列表。

**指定模板可多选（2026-11-12）**：
- 选 1 个 → 该 Excel 强制按此模板解析
- 选多个 → 限定自动匹配的**候选范围**（一次上传多种台账时用）
- 不选 → 全部 49 套模板自动匹配
- 后端 `upload` 接口新增 `candidates`（逗号分隔）；匹配时先按候选过滤再取最优；候选范围内匹配不到会返回可读提示「无法匹配模板（候选范围：[xx]，可扩大范围或手动指定）」

**多文件上传**：拖拽区支持一次选多个文件，前端用 Promise 队列**顺序处理**（避免并发挤压后端），结果以表格逐行展示（文件 / 成功失败 / 匹配模板 / 行数 / 批次号 / 错误信息）。

## 六点八、模板/规则可维护 + 智能识别（2026-11-11 晚）

### A. 模板与规则增删改

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/ledger/templates | 新建模板（可带字段与字典值） |
| PUT | /api/ledger/templates/{code} | 改模板名称/类别 |
| DELETE | /api/ledger/templates/{code} | 删模板（连带字段与字典） |
| POST | /api/ledger/templates/{code}/fields | 新增字段 |
| PUT | /api/ledger/fields/{id} | 修改字段（名称/类型/必填/长度/正则） |
| DELETE | /api/ledger/fields/{id} | 删除字段 |
| POST | /api/ledger/templates/{code}/dicts | 加字典值 |
| DELETE | /api/ledger/dicts/{id} | 删字典值 |

前端「规则库」：新建模板（含字段列表编辑器）、字段行内编辑/删除、字典值追加，改完立即生效（规则包缓存自动失效）。

### B. 智能识别（图片 / PDF → 字段 → 模板）

**关键事实**：DeepSeek 的 `deepseek-flash` 模型输入模态是 `["text","image"]`——**能直接读图**，不需要本地 OCR。
（早期版本 `deepseek-chat` 只能读文本；用 `GET /models` 可确认当前账号可用模型与模态）

**流程**：
```
图片 ──────────────→ base64 → deepseek-flash 视觉识别 ─┐
PDF（有文字层）→ PyMuPDF 抽文本 ──────────────────────┤→ 字段 + 模板匹配
PDF（扫描件）  → 渲染成图片 → 视觉识别 ───────────────┘
```

**匹配规则**：
- 置信度 **≥ 75%** → `matched=true`，返回模板编码 + 提取字段 + 缺失必填项
- 置信度 **< 75%** → 判为不匹配，由模型生成 `proposedTemplate`（字段 + 类型 + 字典值 + 规则），用户确认后一键建模板

**接口**：

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/ledger/recognitions/{attachmentId} | 识别附件（图片/PDF） |
| GET | /api/ledger/recognitions | 识别历史 |
| GET | /api/ledger/recognitions/{id} | 识别详情 |
| POST | /api/ledger/recognitions/{id}/confirm | 确认字段 → 生成批次进数据池 |
| POST | /api/ledger/recognitions/{id}/create-template | 采用建议 → 创建模板 |

**前端**：「识别与抽取」页新增「智能识别（图片/PDF）」页签：待识别资料列表 → 一键识别 → 匹配结果（字段可改）/ 模板建议（字段表 + 规则列表）→ 确认生成批次 或 创建模板。

**实测**：
- 铭牌图 → 匹配 SBZSJ-02，置信度 96%，提取 6 字段（设备名称=原油泵、规格型号、制造商、出厂编号、制造年/月）全部正确
- 阀门台账图 → 判为不匹配（理由：现有模板只有装置级统计，无单体阀门明细），生成 TMP-VALVE-01 建议模板（25 字段 / 23 字典值 / 7 条规则）
- 采用建议 → 一键创建成功，模板总数 49 → 50

**辅助脚本**：
- `scripts/extract_text.py`：PDF 抽文字层 / 扫描件渲染成图 / 本地 Windows OCR 兜底
- `scripts/ocr_win.ps1`：Windows 内置 OCR（免安装，中文可用；注意脚本必须纯 ASCII + 结果写文件，避免 PowerShell 5.1 编码坑）



## 六点九、按模板管理数据（跨批次，2026-11-11 晚）

**改动**：「补齐与确认」从"按批次"改为"**按模板**"——同一类台账多次上传的数据合并处理。

**为什么**：同一模板可能分多次上传（不同装置/不同月份），按批次管会出现"同一类台账分散在 10 个批次里，看不到全貌、要校验 10 次"的问题。

**新接口**：

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | /api/ledger/template-data | 各模板概况（批次数/行数/问题数），只列有数据的 |
| GET | /api/ledger/templates/{code}/rows | 该模板下全部数据（跨批次分页，含批次号/行号） |
| POST | /api/ledger/templates/{code}/validate-all | 校验该模板下全部数据（逐批次跑引擎，汇总统计） |
| GET | /api/ledger/templates/{code}/issues-all | 该模板下的问题清单（跨批次，可按级别过滤，带 rowId） |
| PUT | /api/ledger/rows/{rowId}/field | 按行 ID 修正字段（不再依赖批次+行号） |
| POST | /api/ledger/templates/{code}/promote-all | 该模板下全部数据入库（专表按行保留各自 batch_id） |

**关键实现**：
- `StagingRowRepository` 增加 `findByBatchIdIn...` 系列；`StagingIssueRepository` 同理
- 入库时每行携带 `__batch_id__`，`LedgerTableService.importRows` 优先用它，实现"一次入库、多批次来源"
- 问题清单返回 `rowId`（通过 batchId#rowNo 反查），前端修正不再需要批次上下文

**前端「补齐与确认」**：
- 顶部：模板选择器（直接显示 `行数 / 批次数 / 问题数`）+「校验该模板全部数据」+「一键入库」
- 统计卡片：数据行数 / 涉及批次 / 问题总数 / 错误 / 警告 / 有问题行数
- 「数据」页签：跨批次合并表格（批次 + 行号可回溯），支持"只看有问题行"，展开行看全部字段
- 「问题清单」页签：批次/行号/字段/规则/级别/说明/当前值，点「修正」直接改值

**实测**：
- 模板概况：SBZSJ-02 显示 **408 行 / 10 批次 / 2407 问题**（以前要翻 10 个批次才能看全）
- GGJC-05：30 行 / 2 批次，校验汇总正确（15+15）
- 一键入库：30 行写入 `tpl_ggjc_05`，`batch_id` 分别保留 8 和 9，来源可追溯
- 修正：按 rowId 改字段成功



## 六点十、模板选择器统一为"按类别分组点选"（2026-11-12）

**改动**：「补齐与确认」「数据池」的选择方式与「字段标准库」统一——按类别分组的模板标签，**点击标签查看对应数据**。

**共享组件**：`components/TemplateGroupSelect.jsx`
- 拉取全部模板（含类别）+ 各模板数据行数
- 按类别分组渲染标签：`GGJC-02（177 行）`，无数据的显示 `CODE（无数据）` 且半透明
- 点击即选中，父页面通过 `onChange(code)` 响应；`refreshKey` 变化时重新拉行数（校验/入库后刷新）

**两个页面的变化**：
- **补齐与确认**：选择器卡片 → 选中模板后出现"当前模板 + 校验全部 + 一键入库"操作条 → 统计卡片 → 数据/问题清单页签
- **数据池**：选择器卡片 → 只看有问题行开关 → 跨批次合并表格（批次+行号+校验状态，可展开看全字段）+ "去补齐与确认"入口

**好处**：49 套模板一目了然，哪类台账有多少数据、有没有问题直接看标签；不用在下拉框里猜。



## 六点十一、入库与追溯同款改版（2026-11-12）

「入库与追溯」也换成 TemplateGroupSelect 分组点选：
- 点模板标签 → 「已入库数据」页签直接展示该模板专表的数据（表名 Tag / 总行数 / 分页 / 可展开）
- SBZSJ-02 特殊提示：设备主数据的专表是 equipment 主表，引导去「设备主数据」菜单
- 没入库过的模板提示"入库时会自动创建专表"
- 「导入留痕」页签保留，仍支持按批次筛选

至此数据查看类页面（字段标准库 / 数据池 / 补齐与确认 / 入库与追溯）全部统一为"按类别分组 → 点模板 → 看数据"的交互。



## 六点十二、一键清空业务数据（2026-11-16）

在「运行日志」页顶部加了一块**数据维护**面板，把散落在各处的清理动作收成一个按钮。

**清空范围（业务数据）**：

| 类别 | 表 / 目录 | 说明 |
|---|---|---|
| 校验问题 | `staging_issue` | 全部校验问题行 |
| 数据池 | `staging_row` | 全部暂存行（跨批次） |
| 导入留痕 | `import_log` | 入库/修正轨迹 |
| 压缩包 | `import_package` / `package_file` | 包批次与包内文件 |
| 智能识别 | `recognition_result` | 识别结果 |
| 导入批次 | `import_batch` | 批次主记录 |
| 附件 | `attachment` | 附件记录 |
| 台账专表 | `tpl_*` | 行数据（默认保留表结构，可勾选连表一起 DROP） |
| 物理文件 | `uploads/`、`reports/` | 原始上传件与生成的校验报告 |

**绝不清空（保护清单）**：`equipment` 设备主数据、`rule_pack_template` 模板、`rule_pack_field` 字段、`rule_pack_dict` 字典、规则包其余表。

**交互设计（三道闸）**：
1. 弹窗先调 `GET /api/ledger/reset/preview`，逐表列出"将删除多少行"，并把保护清单用绿色 Tag 明示，做到删之前心里有数
2. 必须手工输入「清空」两个字，确认按钮才从禁用变可用
3. 后端再校验一次 `confirm` 参数必须等于 `CLEAR-ALL`，缺失或错误直接 400 且不执行任何删除（防止绕过前端直接调接口）

**两个可选开关**：
- `连台账专表结构一起删除`：勾选后 `tpl_*` 表会被 DROP，下次入库时按模板自动重建（适合表结构改了要重来）
- `只清数据库记录，保留物理文件`：适合只想重置业务、留下原始档案的场景

**接口**：
```
GET  /api/ledger/reset/preview                      # 各表待删行数 + 保护项快照
POST /api/ledger/reset?confirm=CLEAR-ALL            # 执行清空
     &dropTplTables=false&keepFiles=false            # 两个可选开关
```

**实现要点**：
- 业务表用 `DELETE` 而非 `TRUNCATE`：`TRUNCATE` 是 DDL 会隐式提交，破坏 `@Transactional` 的原子性
- 物理目录用 `resolveDir()` 解析绝对路径：`uploads/`、`reports/` 是相对 JVM 工作目录的，重启后 CWD 可能漂移，先找 CWD 再回溯 jar/classes 所在目录
- 专表遍历时跳过 SBZSJ-02（它的专表就是 `equipment` 主表，DROPP 等于删主数据）



## 六点十三、模板自动匹配加最低命中门槛（2026-11-16）

**问题**：用一份 ERP 导出格式的设备主数据（表头全是英文 `EQP_NO`/`TAG_NO`）测试时，所有模板命中都是 0，但系统仍然把文件交给了 YWJC-YB-01 联锁台账（因为候选列表按分排序后直接取 `matches.get(0)`，0 分时排第一的只是任意一个模板）。

**修复**：`LedgerService` 新增 `MIN_MATCH_HIT = 3`，自动匹配时必须**至少命中 3 个字段**才认；否则抛 `IllegalStateException` → 400，提示"无法匹配模板（最高命中 N 个字段，低于最低要求 3 个），请手动指定 templateCode 或先为该格式新建模板"。

| 场景 | 修复前 | 修复后 |
|---|---|---|
| ERP 格式设备主数据（0 命中） | 硬塞给 YWJC-YB-01 | 400 拒绝，提示无法匹配 |
| 法兰台账（18/18 命中） | 正常 | 正常（无回归） |

> 与 `RecognitionService.MATCH_THRESHOLD = 0.75`（智能识别走置信度百分比）配套：普通上传按"命中字段数"兜底，智能识别按"置信度"兜底，两条路径都不允许模糊匹配。


## 六点十四、模板草案系统：匹配不上时由大模型建模板（2026-11-16）

**背景**：六点十三只是"拒绝"，但对用户来说仍是死路——拿到一份陌生格式的表，除了自己照着规则库手搓模板别无他法。正确做法是先让大模型推断出一套模板与规则，用户改完再确认。

**流程**：

```
上传文件 → 模板匹配
             ├─ 命中 ≥3 个字段 → 按原模板入库校验（老路径）
             └─ 命中不足      → 取前 5 行样本送大模型
                                → 推断 字段/类型/字典/规则/关联
                                → 落 template_draft（status=pending）
                                → 返回 { status: NEED_TEMPLATE, draftId }
                                     ↓ 前端「规则库」页顶部草案卡片
                                → 用户改字段名/类型/必填/字典/规则
                                → 点「保存并采纳」
                                     ↓
                                → 建 rule_pack_template + field + dict
                                → 应用 required/regex 规则
                                → 原始文件按"表头→字段名"映射重新解析入库
                                → 数据池 key 全是中文字段名，可正常校验
```

**新增文件**：

| 文件 | 作用 |
|---|---|
| `ledger/entity/TemplateDraft.java` | 草案实体（headersJson / fieldsJson / rulesJson / sampleRowsJson / storedPath / status） |
| `ledger/repository/TemplateDraftRepository.java` | 按 status 查、取最近 50 条 |
| `ledger/service/TemplateDraftService.java` | `propose()` 调 LLM 推断；`normalizeFields()` 保证覆盖全部表头；`normalizeRules()` |
| `frontend/src/components/TemplateDraftPanel.jsx` | 草案列表卡 + 编辑弹窗（字段/规则/样本数据/原始表头 四个页签） |
| `scripts/schema_template_draft.sql` | 建表脚本（`ddl-auto: none`，必须手动执行） |

**接口**：`GET /api/ledger/drafts`、`GET/PUT /api/ledger/drafts/{id}`、`POST /api/ledger/drafts/{id}/adopt`、`POST /api/ledger/drafts/{id}/dismiss`

### 踩过的两个坑

**坑一：`normalizeFields()` 把字段数补成 76（应为 38）**

兜底逻辑原本拿"原始表头（`SEQ_NO`）"去比对"已有字段名（`序号`）"，两者永不相等，于是 38 个英文表头全部被当成"模型漏给的字段"又补了一遍。

修复：兜底判断改为看模型给的 `sourceHeader` 覆盖了哪些表头，而不是拿表头比字段名。

```java
Set<String> coveredHeader = new HashSet<>();
for (Map<String, Object> f : raw) {
    String srcH = str(f.get("sourceHeader"));
    if (!srcH.isEmpty()) coveredHeader.add(normHeader(srcH));
}
// 模型完全没给 sourceHeader 时才退回"按数量判断"
if (coveredHeader.isEmpty() && out.size() < hsNorm.size()) { /* 补 */ }
```

**坑二：采纳后 `matchedFields = 0/38`，数据池 key 全是英文**

模板字段是中文（`设备编码`），文件表头是英文（`EQP_NO`），解析出来的数据池 key 就是 `EQP_NO`，校验时按 `设备编码` 取值取不到。

修复分两步：

1. `remapUpload()` — 按草案字段的 `sourceHeader` 建 `headerToField` 映射，把每行的 key 重写成模板字段名；
2. **`parsed.headers` 也要一起换掉**（关键，最初漏了）——校验器开头的「表头完整性预检」是拿 `batch.headersJson` 去比字段名，表头还留着英文的话，会把所有必填列判成"缺列"，149 行数据报 67 个 error。

| 指标 | 修复前 | 修复后 |
|---|---|---|
| 数据池 key | `EQP_NO` / `TAG_NO` | `设备编码` / `位号` |
| `batch.headersJson` | 英文原始表头 | 中文字段名 |
| 校验结果（50 行） | 83 个问题（67 个错误，全是"缺列"误报） | 12 个问题，0 错误（全是源数据真实问题：出厂编号含 `~`/`#`/空格、国别写成"中国"而非"CN中国"） |

> 注意：草案编码**强制 TMP- 前缀**（`TemplateDraftService.normalizeDraftCode()`）。

### 为什么强制 TMP- 前缀

大模型会自动给草案编一个"看起来像样"的编码——实测首次给 ERP 格式文件起了 `SBZSJ-11`，采纳后直接混进了标准 `SBZSJ-01~10` 序列，事后很难分辨哪些是系统自带模板、哪些是大模型推断的。

处理方式是两道：

1. 提示词里明确写死「必须以 TMP- 开头，严禁使用 GGJC/SBZSJ/SBYX/YWJC 等标准前缀」；
2. 后端 `normalizeDraftCode()` 兜底——模型不听话时剥掉标准前缀再套 `TMP-`：

```java
if (c.startsWith("TMP-")) return c;                    // 已合规，不叠成 TMP-TMP-xxx
c = c.replaceFirst("^(GGJC|SBZSJ|SBYX|YWJC)-", "");    // 剥掉标准前缀
return "TMP-" + c;                                     // 统一加 TMP-
```

验证：同一份 ERP 文件，改前草案编码 `SBZSJ-11`，改后 `TMP-ERPEQ-01`。用户要转正，在规则库里自己改成正式编码即可。

### 草案入口：并入「补齐与确认」，菜单改名「模板草案」（2026-11-16 晚）

草案功能原先是独立菜单项，现按用户要求**集成进原「补齐与确认」页面**，该菜单项改名为**模板草案**（key 仍为 `verify`）：

| 位置 | 内容 |
|---|---|
| 侧边栏「智能体工作台 → 模板草案」（原「补齐与确认」） | 页面第一个页签就是「模板草案（N）」= 待确认草案 + 已处理历史；另有「数据」「问题清单」两个页签承接原校验补齐功能 |
| 有待确认草案时 | 进入页面**自动停在草案页签**（用户手动切过页签就不再抢焦点）；菜单项显示数量徽标 |
| 上传页 / 识别抽取页 | 提示块按钮统一跳 `verify`，落地即草案页签 |

> 原「知识与档案 → 模板草案」独立菜单、规则库顶部的草案面板均已移除，避免同一功能三处重复。

### 已处理草案可删除（2026-11-16 晚）

「已处理的草案」历史表支持删除：

| 操作 | 说明 |
|---|---|
| 单条删除（行尾垃圾桶图标） | `DELETE /api/ledger/drafts/{id}`，二次确认后删除该条记录 + 暂存原始文件 |
| 清空已处理（表格右上） | 批量删除全部 adopted / dismissed 记录 |
| 待确认草案 | **不允许直接删除**，接口返回 400「待确认的草案请点「忽略」」——保留推断痕迹，避免"曾经推断过什么"无据可查 |

> 删除只清历史记录和 `uploads/draft_*` 暂存文件，**已建好的模板不受影响**。验证：删除 dismissed 草案 6 → 200；删除 pending 草案 8 → 400 且记录保留。


## 六点十五、图片/PDF 上传直接走大模型识别链路（2026-11-17）

**背景**：原来图片上传只进附件库归档，用户还得去「识别与抽取 → 智能识别」手动点识别。用户要求：图片上传后就自动走「识别字段 → 匹配模板 → 校验 → 入库」这条路。

**改造**（`UploadPage.doUploadAttachment`，纯前端串联，后端接口复用）：

```
图片 / PDF 上传
   ↓ 归档到附件库（保留原文件，识别基于 attachmentId）
   ↓ recognizeAttachment(attId)          大模型读图 → 字段 + 匹配模板 + 置信度
   ├─ 匹配上（置信度 ≥ 0.75）
   │     ↓ confirmRecognition(recId, fields)   生成批次（单行入数据池）
   │     ↓ validateBatch(batchId)              自动校验
   │     → 结果行：「识别 7 个字段 · 置信度 95%，校验出 1 个问题」+ 批次号
   └─ 未匹配
         → 结果行标「待建模板」，提示去「识别与抽取 → 智能识别」看模板建议
Word / txt / csv → 仍只归档
```

**进度条新增两个阶段**：`大模型识别字段中…（读图约 10~30 秒）` → `匹配模板、写入数据池并校验中…`

**结果表**新增「说明」列（识别字段数 / 置信度 / 校验问题数），「结果」列区分 成功 / 待建模板 / 失败。

**实测**（8081，一张工单列表截图）：
| 步骤 | 结果 |
|---|---|
| 上传 | attachment id=9, kind=image |
| 识别 | matched=true, TMP-WO-01, 置信度 0.95, 7 个字段 |
| 生成批次 | batchId=36, batchNo=REC-20261117-092908 |
| 自动校验 | 1 个问题（错误 1） |

> 后端无改动，全部复用既有 `/ledger/recognitions/*` 接口。

### 表格图片多行提取（2026-11-17 追加）

用户指出：工单截图明明有 **22 条**记录，识别只返回了 1 行——原 prompt 按"一图一条"（铭牌场景）设计。

**修复**（`RecognitionService.java`）：

1. prompt 新增要求：资料是表格/清单时，每行提取成对象放进 `rows` 数组（字段名用模板字段名），单条记录不用 rows；
2. `recognize()`：`fieldsJson` 有 rows 时存数组，返回体新增 `rows`；
3. `confirmAsBatch()`：`fieldsJson` 是数组 → 逐行写 `StagingRow`（`totalRows = N`）；是对象 → 单行（兼容旧记录 + overrideFields）；
4. `detail()`：兼容数组/对象解析；
5. 前端：识别结果多行时显示只读表格（「补齐与确认」中逐行修正）；上传页提示「识别 22 条记录」。

**复测**：同一张 22 行工单截图 → 识别 22 行（首尾与截图逐字一致，置信度 0.96）→ 批次 39 共 22 行 → 校验 4 警告 0 错误 → 数据池 key 全中文。

> 后端已改动，需重启 8080 生效。



## 六点十六、工单集成阶段一（2026-12-12）

- 工单查询、创建、接收、反馈、完工、关闭和同步目前只使用**模拟适配器**；所有写操作复用服务端 pending action 确认链，关闭需要独立权限和当次确认。
- `docs/integration/work-order-api-inventory.md` 是下一阶段接口盘点模板。所有示例均标记 `SIMULATED`，真实端点只能在授权测试环境盘点后进入适配器白名单。
- `scripts/upgrade_work_order_schema.py` 通过 `information_schema` 幂等迁移：缺表时执行最新 base，已有表只补缺失列；仅中间版本命令表调用已有 recovery 升级。全新环境迁移不更新历史业务数据。
- 迁移测试：`python scripts/test_work_order_migration.py` 与 `python scripts/test_upgrade_work_order_recovery_schema.py`。完整后端和真实浏览器验收命令见 `docs/superpowers/plans/2026-12-11-work-order-integration-phase1.md`。

## 七、可以继续扩展的方向

1. 文档识别：PDF/扫描件 → OCR + 多模态抽取 67 字段（DEMO 里的完整形态）
2. 对话式改规则：目前智能体能启停规则，可扩展为"把润滑部位改成非必填"这类自然语言修改
3. 批量修正：智能体一次给出一批修正建议并批量应用
4. 登录鉴权：加 Spring Security + JWT
5. 图表：前端引入 ECharts 展示专业/状态分布饼图
6. 单元测试：RuleEngine 的规则单测（最有价值）
