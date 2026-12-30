# R3 knowledge 物理独立与内部重构

状态：已完成（分支 `refactor/r3-knowledge-independence`，路线 A——纯 Maven 模块物理独立，维持 2+1 进程拓扑）
前置：S6 联合验收关闭（PR #17，`327fbf16`），clean verify 1092/1092，
性能基线见 `S6-verification-report.md`。
目标：通过拆出共享运行时模块与知识库领域库模块，把 knowledge（含 indexing）从
“入口模块 6 个文件 + 代码寄居 `zhimesh-common`”重构为代码层真独立的模块体系，
彻底切断 `zhimesh-knowledge` / `zhimesh-indexing-worker` 对 `zhimesh-common` 的依赖；
内部按聚合组织并拆解上帝类；对外行为、内部契约、表结构、051 权限、部署形态全部不变。
执行方式：本地 AI 按本文档实施，Muse 评审。开工前先回报第 1 节完整盘点清单、
拟修改文件清单、提交拆分与歧义清单，等用户确认再动手。

## 0. 背景与边界

现状实测（R2 + S6 后）：
- **进程层已独立**：`core`（9999）、`knowledge`（9997，只暴露 `/internal/v1/knowledge/**`）、
  `indexing-worker`（9998 仅健康检查），051 三账号最小权限隔离，core 经 `zhimesh-contract`
  Port 调用。
- **代码层未独立**：`zhimesh-common` 仍是过渡混合层（731 主源码 / 173 单测），其中
  `common.knowledge`（138 主源码 / 72 单测）与 `common.indexing`（24 主源码 / 6 单测）
  存在强双向依赖（`knowledge → indexing` 11 个类、`indexing → knowledge` 14 个类），
  且 `common.knowledge` 依赖 `common.platform` 38 个类（涉及 48 个文件）及 `Initializer` /
  `CacheRefresh` 等运行期设施。`zhimesh-knowledge` 与 `zhimesh-indexing-worker` 目前都
  不得不依赖整个 `zhimesh-common`，再靠 `@ComponentScan` 排除清单剔除 `chat`/`web` 类。
- **大类分布现状**：R2（`30f8a84a`）已将 QA/评估编排迁出 `KnowledgeBaseService`，
  目前 `KnowledgeBaseService` 为 **1031 行**（已不含检索与问答引用逻辑）；
  同域（`knowledge` + `indexing`）超 600 行的类共有 10 个，其中排在前列的是
  `PersistentIndexTaskDispatcher`（1252 行）、`KnowledgeBaseItemService`（1193 行）、
  `KnowledgeBaseService`（1031 行）、`LocalKnowledgeRetrievalPort`（998 行）。

### 目标模块拓扑（路线 A：纯 Maven 模块拆界，不增新服务进程）

```text
zhimesh-kernel                      纯非业务内核（零 Spring / 零业务依赖）
  ↑
zhimesh-contract                    服务间契约 Port / DTO / Model（零 Spring 组件）
  ↑
zhimesh-platform-core               [新增] 三进程共享运行时（配置/缓存对账/DB与向量基础/
  ↑                                 只读核心实体与Mapper/权限裁决/同步ChatModel与
  │                                 Embedding/Reranker工厂；零 chat 依赖）
  ├── zhimesh-knowledge-core        [新增] 知识库与索引领域库（聚合实现、RAG、BM25、图存储、
  │     ↑                           路由画像、持久化索引任务引擎；零 zhimesh-common 依赖）
  │     ├── zhimesh-knowledge       knowledge 独立进程薄入口（9997 + 内部鉴权 + 内部控制器）
  │     └── zhimesh-indexing-worker worker 独立进程薄入口（9998 health + 消费调度装配）
  │
  └── zhimesh-common                core 专属业务层（chat 域 + core 专属 platform +
        ↑                           core 侧 knowledge HTTP 客户端与文档上传解析协调器；
        │                           编译期零依赖 zhimesh-knowledge-core）
        ├── zhimesh-chat / zhimesh-admin
        └── zhimesh-bootstrap       core 进程入口（remote 走 HTTP 客户端；仅为保留 local
                                    应急回滚通道，在装配层集中引入 zhimesh-knowledge-core，
                                    绝不引入 zhimesh-knowledge 入口与内部控制器）
```

### 本任务做什么 / 明确不做

本任务只做四件事：剥离 core 侧残留逻辑、拆清模块物理边界（`platform-core` + `knowledge-core`）、
knowledge 内部按聚合组织、拆解上帝类。

明确不做：
- **不新增或拆分微服务进程**（严格遵守 S7 决策：暂不拆 platform 服务，维持 2+1 拓扑）。
- **不改内部契约**（`zhimesh-contract` 的 Port 接口与 DTO 语义不变；如需改，先停报告）。
- **不改表结构、不改 051 权限、不改 Compose 拓扑、三可执行 JAR 产物路径与 mode 默认值**。
- **不拆 `AbstractLLMService`（2326 行，另立任务）**：`knowledge`/`worker` 所需的同步
  `ChatModel` 与 `TokenCountEstimator` 通过 `zhimesh-platform-core` 的轻量工厂提供，
  不碰 `AbstractLLMService` 的 SSE/工具链/短期记忆逻辑。
- **不顺手重构 `chat` 业务逻辑**；core 侧只做解耦必需的 import、上传协调归位、
  角色记忆检索解耦与装配调整。
- **不引入 DDD 框架或新依赖**；聚合组织靠包结构与类职责，不靠注解堆砌。

## 1. 第一步：现状盘点（先报告，后动手）

开工前输出完整盘点清单并等用户确认：

1. **knowledge + indexing 全量清单**：
   - `common.knowledge`（138）与 `common.indexing`（24）全部文件与行数，标注每类职责
     （知识库 CRUD/鉴权/KB 级 Key、文档与条目、检索与引用组装、路由画像、图存储、
     BM25、索引任务引擎与切片、core 侧客户端/记忆适配器）。
   - 列出全部超 600 行的类（含 `KnowledgeBaseService` 1031 行、`KnowledgeBaseItemService`
     1193 行、`LocalKnowledgeRetrievalPort` 998 行、`PersistentIndexTaskDispatcher` 1252 行等），
     明确本轮哪些拆分、哪些登记延后。
2. **`common.platform` 二分清单（进 `zhimesh-platform-core` vs 留 `zhimesh-common`）**：
   - 逐项确认进入 `zhimesh-platform-core` 的类零 `common.chat` 依赖，并明确 4 个关键解耦点的具体改动：
     - `InternalKnowledge*Controller` 改用只读 `UserMapper`（不再依赖引用 `CharacterService` 的 `UserService`）；
     - `BeanConfig`（`SearchEngineRespTypeHandler`）与 `AiModelInitializer`（`GoogleSearchEngineService`）
       对 `chat` 的 2 处耦合改用 SPI 扩展点；
     - `knowledge`/`worker` 所需的同步 `ChatModel` 构建与 `TokenEstimatorFactory` 独立为
       `zhimesh-platform-core` 轻量工厂，不再依赖 `AbstractLLMService`；
     - `GraphRag` 对 `QuotaHelper` / `UserDayCostService` 的调用改经 `zhimesh-platform-core`
       受控回调接口（保持行为不变且严守 051 权限边界，不扩大 DB 授权）。
3. **留在 core 侧的 3 块逻辑归位方案**：
   - **客户端适配器**：`Routing*Port`、`Http*Port`、`KnowledgeServiceProperties` 留在 core 侧，
     `Routing*Port` 对 `Local*Port` 改为可选注入（如 `ObjectProvider`），切断编译期强绑定；
   - **文档上传解析协调**：将原 `KnowledgeBaseService.uploadDoc/uploadDocs`（`MultipartFile`
     落盘、解析 `Document` 并回调 `KnowledgeWritePort.checkUpload/storeDocument` 与
     `IndexingTaskPort.submitItems`）抽离至 core 侧上传协调器，彻底切断
     `HttpKnowledgeWritePort → LocalKnowledgeWritePort` 的依赖；
   - **角色长期记忆检索**：将 `DefaultCharacterRagExecutor.retrieveMemory` 及
     `RagContextInitializer` 中的 `CHARACTER_MEMORY` / `CHARACTER_MEMORY_EPISODIC` 注册
     归位 core/`chat.memory`（复用 `zhimesh-platform-core` 中的向量存储配置与 `BgeReranker`）；
     `retrieveCombinedLegacy` 仅作为 `local` 回滚模式可选装配。
4. **`KnowledgeBaseService`（及确认纳入的大类）方法分组与拆分方案**（见第 3 节）。
5. **测试、资源与扫描清单**：
   - `common.knowledge`（72）、`common.indexing`（6）、跨域残留单测（QA/ExtApi/CharacterChat）、
     `zhimesh-bootstrap` 中直接引用 knowledge/indexing 的 10 个集成测试迁移与改写归属；
   - `resources/mapper/{knowledge,indexing}/*.xml`（4 个）、`resources/rag/*.json`（2 个）迁移，
     以及三个启动类 `@MapperScan` 路径调整。

## 2. 第二步：模块物理独立（先解耦，后搬家，每步全绿）

按以下顺序推进，保证**每一步提交后 `mvn -B -ntp clean verify` 均全绿**：

1. **在 `zhimesh-common` 内前置解耦**：
   - 剥离 core 侧 3 块逻辑（客户端 `Routing/Http*Port` 可选注入改造、文档上传解析协调器、
     角色长期记忆检索与记忆向量上下文注册），归位跨域残留测试；
   - 清理 `InternalKnowledge*Controller` 对 `UserService` 的依赖、为 `BeanConfig`/`AiModelInitializer`
     补上 SPI 扩展点、落地轻量同步 `ChatModel` 工厂与 `GraphRag` 配额/计费回调接口。
2. **拆出 `zhimesh-platform-core` 模块**：
   - 迁入三进程共享运行时基础设施、只读实体/Mapper、缓存对账、权限裁决、`BgeReranker` 与
     同步模型工厂；`zhimesh-common` 依赖 `zhimesh-platform-core`；
   - 确认 `zhimesh-platform-core` 编译期不依赖 `zhimesh-common` 且不含任何 `chat` / Web 公开过滤器 /
     `OpenRouterModelSyncJob` / `AbstractLLMService`。
3. **拆出 `zhimesh-knowledge-core` 模块并切断双向污染**：
   - 将 `common.knowledge` 服务端实现 + `common.indexing` 全部迁入 `zhimesh-knowledge-core`，
     包名一次定死为 `com.pppp.zhimesh.knowledge.*`（含 `indexing` 子包，不反复改名）；
   - 同步迁移 4 个 Mapper XML、2 个 `rag/*.json` 资源文件及对应单元测试；
   - `zhimesh-knowledge-core` **只依赖 `zhimesh-kernel`、`zhimesh-contract`、`zhimesh-platform-core`**
     与必要第三方库，**绝不依赖 `zhimesh-common`**；
   - `zhimesh-common`（及 `zhimesh-chat` / `zhimesh-admin`）**绝不依赖 `zhimesh-knowledge-core`**，
     编译期物理清零 core 业务代码对 knowledge 实现的引用。
4. **收口三个可执行进程装配**：
   - `zhimesh-knowledge` 改为依赖 `zhimesh-knowledge-core`（**删除对 `zhimesh-common` 的依赖**），
     更新 `@MapperScan` 与 `@ComponentScan`，剔除已不在 classpath 上的 8 个 core 专属排除项；
   - `zhimesh-indexing-worker` 改为依赖 `zhimesh-knowledge-core`（**删除对 `zhimesh-common` 的依赖**），
     更新 `@MapperScan` 与 `@ComponentScan`，精简排除清单；
   - `zhimesh-bootstrap` 仅在装配层集中引入 `zhimesh-knowledge-core`（保留 `local` 模式回滚通道，
     不引入 `zhimesh-knowledge` 入口），并在装配配置中写明原因及未来下线 `local` 模式的移除方式。
5. **双边 ArchUnit 守卫同步**：
   - 因 `zhimesh-bootstrap` 不再扫描 `zhimesh-knowledge` 入口字节码，边界规则按模块双边落地：
     - `zhimesh-platform-core`：不得依赖 `common` / `chat` / `knowledge` / `worker`；
     - `zhimesh-knowledge-core` 与 `zhimesh-knowledge`：不得依赖 `zhimesh-common` / `chat` / `admin`；
     - `zhimesh-bootstrap`：保持既有全域与 core 边界守卫，同步更新 `common` 顶层包登记表校验
       （仅剩 `platform` / `chat`），保持**零豁免**；
   - 保留“故意违规红 / 修复后绿”的验证记录。

每阶段完成后跑 `mvn -B -ntp clean verify`（≥1092），物理搬家收口后执行
**local / remote 双模式冒烟各一轮**（登录、建库、上传解析、索引、问答、角色长期记忆、ext 调用）。

## 3. 第三步：内部按聚合组织 + 拆上帝类

目标包结构（盘点后可微调，调整需在 PR 描述说明）：

```text
zhimesh-knowledge-core/src/main/java/com/pppp/zhimesh/knowledge/
  kb/            知识库聚合：KnowledgeBase 仓储/查询、生命周期与转移、权限封装、收藏、统计、KB 级 API Key
  document/      文档聚合：KnowledgeBaseItem 生命周期、删除清理协调、解析落库
  retrieval/     检索服务：LocalKnowledgeRetrievalPort、向量/BM25/混合召回、去重重排、引用与目录组装
  indexing/      索引聚合：持久化批次与任务引擎（租约/围栏/分发/消费/恢复）、规范切片、IndexingTaskPort 本地实现
  routeprofile/  路由画像构建、候选采集与调度协调
  graph/         图存储适配（AGE / Neo4j）、图谱抽取/清理与 GraphWriteLock 协调
  config/        向量/图存储与 RAG 上下文装配、定时统计任务

zhimesh-knowledge/src/main/java/com/pppp/zhimesh/knowledge/
  KnowledgeServiceApplication.java
  api/           InternalServiceAuthFilter 与 4 个内部控制器 + DTO 转换（只做适配，不含业务规则）
```

> 注：用户级外部 API Key（`adi_user_ext_api_key`、`ExtApiService`、`ExtApiAuthFilter`）
> 归属 core/platform，不在 knowledge 模块内；knowledge 侧仅保留知识库级 `apiKey` 映射
> （原 `LocalKnowledgeWritePort` 中的 `rotateKey`/`validateKey`/`keyState`），归入 `kb/` 避免概念混淆。

`KnowledgeBaseService`（当前 1031 行）拆分参考（以第 1 节方法分组为准）：
- 知识库创建/更新/转移/权限校验/KB 级 API Key → `kb` 生命周期与 Key 服务；
- 知识库搜索/目录列表/系统库过滤 → `kb` 查询服务；
- 收藏与统计重算 → `kb` 辅助服务，并顺带评估 S6 遗留 **L2**
  （`Jobs.updateStatistic` 的非原子 `SMEMBERS + finally SREM`）：低风险可修则修并补测，否则登记不强改；
- 级联软删与物理清理（向量/BM25/切片/图/文件）→ 协作 `document` / `graph` 清理服务，
  并顺带评估 S6 遗留 **L4**（`KnowledgeBaseService.softDelete` 与 `KnowledgeBaseItemService.softDelete`
  图清理未持 `GraphWriteLockCoordinator`）：低风险可补锁就补并加测试，不能则登记不强改；
- 文档上传落盘与解析协调（`uploadDoc`/`uploadDocs`）→ 已在第二步剥离至 core 侧；
- 原类删除或降为薄门面（二选一写明理由），不留双份逻辑。
- `KnowledgeBaseItemService`（1193 行）与 `LocalKnowledgeRetrievalPort`（998 行）：
  在第 1 节盘点中明确是否在本任务同步拆解；若纳入，沿用同等拆分纪律，若不纳入则在 PR 描述中登记后续任务。

拆分纪律：
- **只搬职责不改语义**：方法签名、异常类型、错误码、事务边界保持不变；
  事务边界如需调整，先停报告。
- **每拆一个职责一个提交**，测试随迁并保持全绿；
  新增类有对应单元测试，或明确说明由哪些既有集成测试覆盖。
- **单类行数目标**：新拆出的服务类 ≤600 行；超限需在 PR 描述说明原因。

## 4. 第四步：文档收口

- `docs/ARCHITECTURE.md` 更新：新的 Maven 模块总览与依赖树、三进程装配表与精简后的排除清单、
  `zhimesh-common` 剩余顶层包登记表（`platform` / `chat`）、knowledge 聚合与职责表、
  双边 ArchUnit 规则清单。
- 补“领域语言”小节（knowledge + indexing 部分）：知识库、文档条目、规范切片、索引批次/任务、
  构建版本（`ACTIVE` / 租约围栏）、路由画像、KB 级 API Key 的定义、属主与生命周期。
- `docs/tasks/README.md` 状态更新；本文件验收勾选与实施记录回填。
- S6 遗留 **L4 / L2** 若在本任务处理，更新 `S6-verification-report.md` 遗留清单状态；
  未处理保持登记（注：L5 为 ONNX CPU/预热运维调优项，不属于本代码重构范围，保持登记）。

## 5. 停止点（遇到先停，报告用户）

1. 需要改 `zhimesh-contract` 接口语义、表结构或 051 权限才能完成模块拆分。
2. 拆出 `zhimesh-platform-core` 时发现无法用 SPI/轻量同步工厂解开的 `AbstractLLMService` 或 `chat` 强耦合。
3. 拆上帝类需要改变事务边界、错误码或对外行为。
4. 测试出现非搬家原因的失败且定位不清：先停，不靠改测试期望蒙混。
5. 性能抽测明显退化（见第 6 节）且原因不明。

## 6. 验收标准

- [x] **物理依赖达标（pom + ArchUnit 双重证明）**：
      `zhimesh-knowledge`、`zhimesh-knowledge-core`、`zhimesh-indexing-worker` 均零依赖 `zhimesh-common`；
      `zhimesh-platform-core` 零依赖 `zhimesh-common` / `chat`；
      `zhimesh-common` / `zhimesh-chat` / `zhimesh-admin` 零依赖 `zhimesh-knowledge-core`；
      `zhimesh-common` 中 `knowledge` 与 `indexing` 域代码清零（`mvn dependency:tree -Dincludes=com.pppp:*` + 5 套 18 条 ArchUnit/POM 规则实证）。
- [x] **core 装配收口**：core 业务代码对 knowledge 实现类零直接引用（`grep` 0 命中 + Maven 编译证明），
      `local` 回滚所需装配集中于 `zhimesh-bootstrap` 且不含 `zhimesh-knowledge` 内部控制器。
- [x] **聚合与拆类达标**：`KnowledgeBaseService`（原 1031 行，已彻底删除）、`KnowledgeBaseItemService`（原 1192 行 → 270 行）、`LocalKnowledgeRetrievalPort`（原 992 行 → 322 行）已按职责拆解，全部新拆服务类均 `≤ 567` 行（均 `≤ 600`）；包结构与 `docs/ARCHITECTURE.md` 一致；底层存储驱动与调度引擎登记延后。
- [x] **全量回归全绿**：`cd server && mvn -B -ntp -o -s settings.xml clean verify` 全绿（**1121 / 1121**，含 5 个 Failsafe `packaged-service` 进程测试），5 套 ArchUnit 零豁免；故意违规红/绿记录保留。
- [x] **双模式冒烟通过**：`remote`（2+1 分账号）与 `local`（单进程回滚）两种模式各跑通一轮（登录、建库、上传解析、索引、KB 问答、删库、角色长期记忆召回与 `memory-embedding-ref`、外部 API `/ext/v1/knowledge` 正常与 401、零重复 ACTIVE 构建、零凭证泄露），三可执行 JAR 产物路径与启动方式不变。
- [x] **性能抽测不退化**：复跑 S6 C 列完整四阶段基准（`R3_C`），索引并行首正文 P95 **`140.9 ms`**（S6 基线 `156.2 / 166.0 ms`，优于基线 9.8%–15.1%）、检索 P95 **`227.0 ms`**（S6 基线 `239.0 / 238.0 ms`，优于基线 4.6%–5.0%），全部显著优于 `≤ max(15%, 15 ms)` 门禁。
- [x] **边界未漂移**：`server/db_migration/`、`docker/`、`deploy/` 零改动，`zhimesh-contract` 仅纯增量新增路径常量 `InternalKnowledgePaths`（原 Port 接口与 DTO 语义零变更）。
- [x] **文档收口完成**：`docs/ARCHITECTURE.md`（含领域语言）、`docs/tasks/README.md`、`docs/tasks/S6-verification-report.md`（关闭 L2/L4）与本文件回填完成。

## 7. 提交拆分建议（先解耦，后搬家，每步可编译全绿）

1. `docs: R3 knowledge 盘点清单与拆分方案`
2. `refactor(knowledge): 剥离 core 侧客户端、上传协调与角色记忆检索，解耦 platform 反向依赖`
3. `refactor(platform): 拆出 zhimesh-platform-core 共享运行时模块`
4. `refactor(knowledge): 拆出 zhimesh-knowledge-core 并切断 knowledge/worker 对 common 的依赖`
5. `test(architecture): 补齐双边 ArchUnit 边界规则并更新 common 顶层包登记`
6. `refactor(knowledge): 按聚合重组 zhimesh-knowledge-core 与 api 包结构`
7. `refactor(knowledge): 拆分 KnowledgeBaseService（及确认纳入的大类，每职责一提交）`
8. `docs: ARCHITECTURE、领域语言与任务状态收口`

分支 + PR + squash 合并；PR 描述写明验证证据（命令、结果、双模式冒烟与 S6 C 列抽测记录）。

## 8. 实施与验收记录（2026-12-29）

- **实施分支**：`refactor/r3-knowledge-independence`（基于 `main` `c78832ce`）
- **逻辑提交序列**：
  1. `633f274b` `docs: R3 路线 A 方案修订与盘点边界定稿`
  2. `a32dbeb1` `refactor(knowledge): 剥离 core 侧客户端、上传协调与角色记忆检索，解耦 platform 反向依赖`
  3. `0cbfb98e` `refactor(platform): 拆出 zhimesh-platform-core 共享运行时模块`
  4. `c992bf09` `refactor(knowledge): 拆出 zhimesh-knowledge-core 并切断 knowledge/worker 对 common 的依赖`
  5. `d69960af` `test(architecture): 补齐双边 ArchUnit 与 POM 模块边界守卫`
  6. `9fe0d59d` `refactor(knowledge): 按聚合重组 zhimesh-knowledge-core 与 zhimesh-knowledge.api 包结构`
  7. `b6b2c45a` `refactor(knowledge): 拆解 KnowledgeBaseService 并修复 S6 遗留 L2/L4`
  8. `0f2d8633` `refactor(knowledge): 拆解 KnowledgeBaseItemService 并收口删文档图清理跨进程锁`
  9. `3b588db1` `refactor(knowledge): 拆解 LocalKnowledgeRetrievalPort 检索、评估与引用提取职责`
  10. `0b452f63` `fix(platform): 只读 DB 角色启动缺失 default_locale 时优雅跳过写库`（实测发现：剥离 `zhimesh-common` 后 `knowledge`/`worker` 冷启动快于 `core`，提前执行 `Initializer.initDefaultLocale()` 在 051 只读角色下会触发首次启动退出重启；已补 `DataAccessException` 保护与 `InitializerTest`）
  11. 文档收口提交（本提交）

### 8.1 上帝类拆解结果与延后登记

| 原大类 | 原行数 | 拆后结果（全部 `≤ 600` 行） |
| --- | ---: | --- |
| `KnowledgeBaseService` | 1031（剥离上传后 918） | **原类彻底删除**；拆为 `KnowledgeBaseLifecycleService`(355)、`KnowledgeBaseQueryService`(245)、`KnowledgeBaseAuthorizationService`(124)、`KnowledgeBaseStatisticService`(127，含 S6 L2 `SPOP` 修复)、`KnowledgeBaseCleanupService`(116)、`KnowledgeBaseApiKeyService`(72)、`KnowledgeBaseGraphCleanupService`(175，含 S6 L4 跨进程锁)；原上传协调归位 `core` 侧 `KnowledgeDocumentUploadCoordinator` |
| `KnowledgeBaseItemService` | 1192 | `KnowledgeBaseItemService`(270)、`KnowledgeBaseItemCleanupService`(247，含 S6 L4 删文档锁控清理与重试)、`KnowledgeBaseItemRecoveryService`(97)、`KnowledgeBaseLegacyIndexingService`(567) |
| `LocalKnowledgeRetrievalPort` | 992 | `LocalKnowledgeRetrievalPort`(322)、`KnowledgeRetrievalSupport`(315)、`KnowledgeReferenceExtractor`(314)、`KnowledgeEvaluationExecutor`(225) |

登记延后（底层驱动/融合/持久化任务引擎，本轮刻意不拆）：`PersistentIndexTaskDispatcher`(1252)、`ApacheAgeGraphStore`(951)、`Neo4jGraphStore`(890)、`DeduplicatingContentRetriever`(845)、`GraphStoreIngestor`(720)、`PersistentIndexTaskRepository`(704)、`GraphStoreContentRetriever`(644)。

### 8.2 全量回归与故意违规红/绿记录

- **完整回归命令**：`cd server && mvn -B -ntp -o -s settings.xml clean verify`
- **最终通过数**：**1121 / 1121**（0 失败 / 0 错误 / 0 跳过；较基线 1092 新增 29 个测试）：
  - `zhimesh-platform-core`：26（含 `PlatformCoreBoundaryTest`、`InitializerTest`）
  - `zhimesh-knowledge-core`：426（含 `KnowledgeCoreBoundaryTest`、L2/L4/ApiKey/ItemCleanup 单测）
  - `zhimesh-common`：571
  - `zhimesh-chat`：3
  - `zhimesh-indexing-worker`：4（含 `WorkerBoundaryTest` 与 8 类 `ClassNotFoundException` 隔离断言）
  - `zhimesh-knowledge`：7（含 `KnowledgeServiceBoundaryTest` 与 8 类 `ClassNotFoundException` 隔离断言）
  - `zhimesh-bootstrap` Surefire：79（含 `ArchitectureBoundaryTest` 10 条规则）
  - `zhimesh-bootstrap` Failsafe（`packaged-service`）：5
- **ArchUnit 故意违规红/绿取证**：在 `zhimesh-knowledge-core` 临时加入标注 `@RestController` 的 `_IntentionalArchViolationProbe` → 触发 `KnowledgeCoreBoundaryTest.knowledgeCoreMustNotContainRestControllers:51 Architecture Violation`（RED）；移除探针后 5 套件 18/18 全绿（GREEN）。
- **三可执行 JAR 产物路径不变且瘦身**：
  - `server/zhimesh-bootstrap/target/zhimesh-bootstrap-0.0.1-SNAPSHOT.jar`（547 MB）
  - `server/zhimesh-knowledge/target/zhimesh-knowledge-0.0.1-SNAPSHOT.jar`（520 MB，较 S6 537 MB 瘦身 17 MB）
  - `server/zhimesh-indexing-worker/target/zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar`（520 MB，较 S6 536 MB 瘦身 16 MB）

### 8.3 双模式冒烟与 S6 C 列性能复测

- **双模式隔离 Docker Compose 冒烟（零真实收费模型/OSS，均使用 stub + 本地 ONNX + pgvector）**：
  - `remote` 2+1 模式（分 DB 账号 `svc_core`/`svc_knowledge`/`svc_worker`）：登录 + 401 守卫、建库、上传解析、FULLTEXT+EMBEDDING 索引、KB QA 命中 `ORBIT729`、删库、角色长期记忆召回 `LUNAR483` + `/character/message/memory-embedding-ref`（1 条）、`/ext/v1/knowledge` 有效 200 与无效 401、重复 ACTIVE 构建 0、凭证泄露 0 → **PASS**。
  - `local` 回滚模式（单 `api` 进程 + 三 mode=`local`）：同上全部检查点 → **PASS**。
  - 注：沿用 S5.1 既有登记项（S6 L8），`docker/init-vector-tables.sql` 仅预建 KB 向量表，本冒烟在临时测试库中预建角色记忆向量表以完整验证 `core` 侧 `CharacterMemoryVectorRetriever`，未改动仓库内 `db_migration/` 或 `docker/`。
- **S6 C 列同负载性能复测（`R3_C`，`S6_ARTIFACTS_DIR=/tmp/zhimesh-r3-artifacts` 跑 `scripts/s6/bench_s6_01.py` C 列完整 5 阶段）**：

| 指标 | S6 C 列基线（首次 / 复跑） | R3 C 列实测（`R3_C`） | 门禁阈值 | 判定 |
| --- | --- | ---: | --- | :---: |
| 索引并行首正文 P95 | `156.2 / 166.0 ms` | **`140.9 ms`**（P50 `85.1 ms`） | `≤ 190.9 ms`（`max(15%, 15ms)`） | **通过（优于基线）** |
| 知识库检索 P95（24 query） | `239.0 / 238.0 ms` | **`227.0 ms`**（P50 `136.0 ms`） | `≤ 274.85 ms`（`max(15%, 15ms)`） | **通过（优于基线）** |
| 20 并发 SSE 成功率 / 峰值 | `406/406`（peak 20） | **`406/406`**（peak 20 / Redis 20） | 100% | **通过** |
| 满载登录/管理 P95（L0 / L20） | `118.8 / 194.5 ms`、`93.8 / 152.2 ms` | **`96.3 / 156.9 ms`**（`1.63×`） | `≤ 300 ms` 且 `< 3×L0` | **通过** |
| `core` 堆峰值 / GC P95 | `425–448 MiB` | **`410 MiB` / `66.94 ms`** | `< 80% Xmx` | **通过** |
| 索引吞吐 / DB 峰值连接 | — | **`43.8 docs/min`** / `core=7, knowledge=4, worker=4` | 稳定无重启、0 凭证泄露 | **通过** |

### 8.4 边界未漂移自查

- `git diff --stat main -- server/db_migration/ docker/ deploy/ server/zhimesh-contract/`：
  - `server/db_migration/`、`docker/`、`deploy/`：**0 改动**；
  - `server/zhimesh-contract/`：仅新增纯wire路径常量类 `InternalKnowledgePaths.java`（+60 行），原有 Port 接口与 DTO 零改动。
- `grep -rn "com\.pppp\.zhimesh\.knowledge\." server/zhimesh-common/src/main server/zhimesh-chat/src/main server/zhimesh-admin/src/main`：**0 命中**。
