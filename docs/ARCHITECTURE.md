# ZhiMesh 后端架构与代码结构地图

> 本文以 R3 knowledge 物理独立与内部重构（路线 A：纯 Maven 模块物理独立、维持 2+1 进程拓扑）及 R4 上帝类拆解（`AbstractLLMService` 迁入 `platform.llm`、`CharacterChatService` 迁入 `chat.character`）完成后的仓库代码实测为准，记录 2+1 进程拓扑、10 个 Maven 模块、依赖方向、`zhimesh-common` 剩余顶层包登记表、`platform.llm` / `chat.character` / `zhimesh-knowledge-core` 内部结构与领域语言、服务间调用契约、数据库表归属指针、回滚模式开关及 5 套件 21 条零豁免 ArchUnit 边界守卫规则。

## 1. Maven 模块总览（R4 拆解后实测）

`server/` 下共 10 个子模块（加根 POM 共 11 个 Reactor 节点），合计 **907** 个主源码 Java 文件、**218** 个测试 Java 文件：

| 模块 | 主源码 | 测试源码 | 职责与定位 |
| --- | ---: | ---: | --- |
| `zhimesh-kernel` | 40 | 0 | 共享纯非业务内核：常量（`constant`）、枚举（`enums`）、异常（`exception`）、追踪上下文（`trace`）、基础实体/响应（`base`）、通用注解（`annotation`）、纯工具（`util`）。零 Spring、零业务依赖 |
| `zhimesh-contract` | 51 | 0 | 服务间契约：三大 Port 接口（`KnowledgeRetrievalPort`、`KnowledgeWritePort`、`IndexingTaskPort`）、`KnowledgeCatalog`、`InternalKnowledgeHeaders`、`InternalKnowledgePaths`、评估请求/响应 DTO、路由枚举与纯 DTO/模型。仅依赖 `zhimesh-kernel`，零 Spring 组件 |
| `zhimesh-platform-core` | 95 | 11 | 三进程共享运行时（`com.pppp.zhimesh.platform.*`）：基础配置（`ZhiMeshProperties`/`KnowledgeServiceProperties`/`BeanConfig` 含 SPI 扩展点）、Redis pub/sub 缓存对账（`CacheRefresh`/`Initializer`）、向量库与本地/OSS 文件基础、只读核心实体与 Mapper（`User`/`Team`/`AiModel`/`ModelPlatform`/`SysConfig`/`ZhiMeshFile`，含 `UserMapper.xml`）、`KnowledgeBaseAccessService`、轻量同步 `ChatModel` 注册表（`SyncChatModelRegistry`）、`TokenEstimatorFactory` 与共享检索重排/门控组件（`BgeReranker`/`RetrievalRelevanceGate`/`EpisodicRecencyRanker`）。零 `zhimesh-common` / `chat` / `knowledge` 依赖；另打包 `test-jar` 供下游单测复用 |
| `zhimesh-knowledge-core` | 160 | 77 | 知识库与索引领域库（`com.pppp.zhimesh.knowledge.*`）：按 7 个聚合组织（`kb`/`document`/`retrieval`/`indexing`/`routeprofile`/`graph`/`config`），含 4 个 MyBatis XML 与 2 个路由原型 JSON。仅依赖 `zhimesh-kernel`、`zhimesh-contract`、`zhimesh-platform-core`，**零 `zhimesh-common` 依赖** |
| `zhimesh-common` | 508 | 95 | core 专属业务层：仅保留 `platform` 与 `chat` 两个顶层域包（MyBatis XML 共 16 个：`platform` 1 + `chat` 15），包含 core 侧 `Http*Port`/`Routing*Port` 客户端与 `KnowledgeDocumentUploadCoordinator` 上传协调器、角色长期记忆检索器（`CharacterMemoryVectorRetriever`）、`platform.llm` LLM 适配模板与无状态循环协作者、`chat.character` 角色对话薄门面与 4 个职责协作者、工作流、OpenRouter 与计费。**编译期零依赖 `zhimesh-knowledge-core`**，`knowledge` 与 `indexing` 域代码清零 |
| `zhimesh-chat` | 32 | 2 | core 进程用户端公开控制器（27 个）与外部 API v1 控制器（5 个：`externalapi/v1`） |
| `zhimesh-admin` | 13 | 0 | core 进程管理后台控制器（用户、模型、知识库管理、工作流、MCP、统计、系统配置等） |
| `zhimesh-indexing-worker` | 1 | 2 | indexing-worker 独立进程薄入口（`IndexingWorkerApplication`，9998 仅健康检查）与装配/边界守卫测试。**零 `zhimesh-common` 依赖** |
| `zhimesh-knowledge` | 6 | 2 | knowledge 独立进程薄入口（`KnowledgeServiceApplication`，9997）、`api/` 包下内部鉴权过滤器与 4 个内部控制器及装配/边界守卫测试。**零 `zhimesh-common` 依赖** |
| `zhimesh-bootstrap` | 1 | 29 | core 进程启动入口（`BootstrapApplication`，9999）、全域 ArchUnit/POM 边界测试、全量集成测试（含 6 笔计费等价对账）与 5 个 Failsafe `packaged-service` 进程测试；仅在装配层集中引入 `zhimesh-knowledge-core` 以保留 `local` 应急回滚通道（绝不引入 `zhimesh-knowledge` 入口与内部控制器） |

### 模块依赖方向（单向无环，`mvn dependency:tree -Dincludes=com.pppp:*` 实测）

```text
zhimesh-kernel
  ↑
zhimesh-contract
  ↑
zhimesh-platform-core (also -> zhimesh-kernel)
  ↑
  ├── zhimesh-knowledge-core (zero zhimesh-common dep)
  │     ↑
  │     ├── zhimesh-knowledge            (knowledge 进程，零 zhimesh-common 依赖)
  │     ├── zhimesh-indexing-worker      (worker 进程，零 zhimesh-common 依赖)
  │     └── zhimesh-bootstrap            (仅装配层引入，专用于 local 应急回滚)
  │
  └── zhimesh-common (zero zhimesh-knowledge-core dep)
        ↑
        └── zhimesh-chat / zhimesh-admin -> zhimesh-bootstrap (core 进程)
```

各模块内部依赖树实测：
- `zhimesh-kernel`：无任何 `com.pppp:*` 依赖
- `zhimesh-contract` → `zhimesh-kernel`
- `zhimesh-platform-core` → `zhimesh-kernel`, `zhimesh-contract`
- `zhimesh-knowledge-core` → `zhimesh-kernel`, `zhimesh-contract`, `zhimesh-platform-core`
- `zhimesh-common` → `zhimesh-kernel`, `zhimesh-contract`, `zhimesh-platform-core`
- `zhimesh-chat` / `zhimesh-admin` → `zhimesh-contract`, `zhimesh-common`
- `zhimesh-knowledge` / `zhimesh-indexing-worker` → `zhimesh-contract`, `zhimesh-knowledge-core`
- `zhimesh-bootstrap` → `zhimesh-contract`, `zhimesh-chat`, `zhimesh-admin`, `zhimesh-knowledge-core`（仅作 `local` 回滚装配，若未来正式下线 `local` 模式，直接移除该 POM 依赖与 `Local*Port` 可选装配即可）

## 2. 三个进程装配边界（2+1 拓扑）

R3 物理切断 `zhimesh-knowledge` / `zhimesh-indexing-worker` 对 `zhimesh-common` 的依赖后，core 专属的 Web 过滤器、控制器、OpenRouter、工作流等类在编译与打包阶段已完全从两进程 classpath 消失，装配排除清单大幅收敛：

| 进程 | 模块 / 入口类 | 默认端口 | HTTP 暴露面 | DB 组角色（051） | 扫描范围与装配排除 / 关闭项 |
| --- | --- | ---: | --- | --- | --- |
| **core** | `zhimesh-bootstrap` / `BootstrapApplication` | 9999 | 用户端、管理端、外部 API（`/ext/v1/**`）、SSE 聊天流 | `zhimesh_core_app`（部署账号 `svc_core`） | 扫描 `com.pppp.zhimesh.{platform,common,chat,admin,knowledge}`（含 `knowledge-core` 供 `local` 回滚）；Compose 默认 remote 模式下关闭进程内索引消费/恢复/路由画像调度 |
| **knowledge** | `zhimesh-knowledge` / `KnowledgeServiceApplication` | 9997 | 仅 `/internal/v1/knowledge/**` 与 `/actuator/health` | `zhimesh_knowledge_app`（部署账号 `svc_knowledge`） | 仅扫描 `com.pppp.zhimesh.{platform,knowledge}` 与 `@MapperScan` 对应包；**仅需排除 `{PersistentIndexTaskConsumer, IndexingRecoveryJob}`**（原 8 项 core 排除项已因 classpath 隔离彻底移除，并由 `ClassNotFoundException` 集成测试断言守卫） |
| **indexing-worker** | `zhimesh-indexing-worker` / `IndexingWorkerApplication` | 9998（仅健康检查） | 仅 `/actuator/health`（无业务 HTTP 接口） | `zhimesh_worker_app`（部署账号 `svc_worker`） | 仅扫描 `com.pppp.zhimesh.{platform,knowledge,worker}` 与 `@MapperScan` 对应包；**仅需排除 `{Jobs}`**，关闭路由画像调度（原 8 项 core 排除项已彻底移除并由 `ClassNotFoundException` 守卫） |

### 进程内 `@Scheduled` 定时任务清单（实测）

| 任务类 | 所在模块 / 包 | 用途 | core | knowledge | worker |
| --- | --- | --- | :---: | :---: | :---: |
| `Jobs` | `zhimesh-knowledge-core` / `knowledge.config` | 周期统计重算（S6 L2 已升级为原子 Redis `SPOP`；remote write 下在 core 空转） | 运行（remote 空转） | 运行 | 排除 |
| `CacheRefresh` | `zhimesh-platform-core` / `platform.service` | Redis pub/sub 缓存对账（`zhimesh.cache.reconcile-ms`） | 运行 | 运行 | 运行 |
| `UserMcpService` | `zhimesh-common` / `common.chat.service` | MCP 空闲连接清理（`zhimesh.mcp.idle-sweep-enabled`） | 运行 | 不在 classpath | 不在 classpath |
| `OpenRouterModelSyncJob` | `zhimesh-common` / `common.platform.openrouter` | OpenRouter 模型目录同步与健康探测 | 运行 | 不在 classpath | 不在 classpath |
| `WorkflowRuntimeRecoveryJob` | `zhimesh-common` / `common.chat.workflow` | 工作流运行时恢复 | 运行 | 不在 classpath | 不在 classpath |
| `KnowledgeRouteProfileCoordinator` | `zhimesh-knowledge-core` / `knowledge.routeprofile` | 知识库路由画像生成/刷新（`zhimesh.knowledge-scope-gate.scheduler-enabled`） | Compose 关闭 | 运行 | 配置关闭 |
| `IndexingRecoveryJob` | `zhimesh-knowledge-core` / `knowledge.indexing.service` | 索引过期租约回收与待重试图清理 | Compose 关闭 | 排除 | 运行 |
| `PersistentIndexTaskConsumer` | `zhimesh-knowledge-core` / `knowledge.indexing.persistent` | 持久化索引任务拉取与执行 | Compose 关闭 | 排除+关闭 | 运行 |

## 3. 包结构与域登记表（实测）

### 已登记的 `zhimesh-common` 顶层域包（ArchUnit 强校验）

`com.pppp.zhimesh.common` 顶层只允许以下两个 core 专属域包，任何新增顶层包必须先在此表登记并通过 `ArchitectureBoundaryTest`：

| 顶层域包 | 主源码 | 单测 | MyBatis XML | 职责范围 |
| --- | ---: | ---: | ---: | --- |
| `com.pppp.zhimesh.common.platform` | 177 | 40 | 1 | core 专属平台能力：用户/团队/认证过滤器/外部 API Key（`adi_user_ext_api_key`）、LLM 适配模板与无状态多轮执行协作者（`platform.llm`）、图像/ASR/TTS 适配器（`languagemodel`）、OpenRouter 同步、成本/配额、Web/AOP 及 knowledge HTTP/Routing 客户端与文档上传解析协调器（`knowledgeclient`） |
| `com.pppp.zhimesh.common.chat` | 331 | 55 | 15 | 角色对话编排（`chat.character`）、角色与预设管理、会话、消息与引用快照、Agent 与检查点、短期/长期记忆（`memory`，含 core 自有 `CharacterMemoryVectorRetriever`）、知识库问答及评估编排（`adi_knowledge_base_qa*`、`KnowledgeBaseQaAskService`）、工作流（`workflow`）、绘图、提示词、MCP、搜索引擎（`searchengine`）、SSE |

### `zhimesh-common` 域内拆分结构：`platform.llm` 与 `chat.character`（R4 实测）

`com.pppp.zhimesh.common.platform.llm` 共 **15** 个主源码文件（2379 行）、**12** 个测试文件，受 ArchUnit 规则约束零依赖 `common.chat.service`、`common.chat.mapper` 及公开控制器：

| 类别 / 文件 | 行数 | 职责范围 |
| --- | ---: | --- |
| `AbstractLLMService` | 302 | 薄模板基类（`extends CommonModelService`）：模型配置/代理/健康上报、网关 429 配额识别、供应商模型构建抽象与 `chat`/`streamingChat` 入口编排 |
| 6 个供应商子类 + `McpToolRegistry` | 589 | `OpenAiLLMService`(227)、`DashScopeLLMService`(136)、`DeepSeekLLMService`(101)、`OllamaLLMService`(53)、`McpToolRegistry`(37)、`SiliconflowLLMService`(18)、`OpenAiCompatibleLLMService`(17) |
| `LlmToolAssembler` | 203 | 工具发现（内置 + MCP）、`ArgScopeDecorator` / `ApprovalRequiredDecorator` 策略装饰、工具清单注入与 MCP 客户端关闭 |
| `LlmChatRequestAssembler` | 243 | 短期记忆滑动窗口预算与裁剪、`ChatRequest` / `ChatMessage`（含多模态图片）构建及 `ToolContext` 构造 |
| `LlmDataQueryFastPathExecutor` | 124 | `data_query` 单工具快路径（T3）调用者解析、首轮直执与历史回填 |
| `LlmLoopControlCoordinator` | 354 | Agentic 循环控制（T4/F1/F2）：策略解析、指令注入、流式增量文本缓冲/冲刷/丢弃、Tier1/Tier2 验证收敛与循环统计日志 |
| `LlmSuspensionHandler` | 113 | 协作挂起（审批/追问）检查点消息快照落库与前端挂起卡片 SSE 载荷构建 |
| `LlmStreamingLoopExecutor` | 274 | 流式多轮 `StreamingChatModel` 执行、`TraceContext` 透传、客户端取消/429 配额失败处理、工具超限收尾与用量缓存 |
| `LlmBlockingLoopExecutor` | 177 | 阻塞多轮 `ChatModel` 执行、验证收敛、工具超限收尾与用量缓存 |

`com.pppp.zhimesh.common.chat.character` 共 **5** 个主源码文件（1839 行）、**7** 个测试文件，全部采用构造注入；除 `CharacterChatPersistenceService` 外均受 ArchUnit 规则约束零直连 `..mapper..`：

| 文件 | 行数 | 职责范围 |
| --- | ---: | --- |
| `CharacterChatService` | 422 | 角色对话薄编排门面：`sseAsk`（SSE 并发控制与 `@Async` 派发）、`blockingAsk`（阻塞调用与租约保护）、`executeChat`（13 步流式主链路编排、模型能力/额度校验、租约与 SSE 三路径释放、`sendComplete` 先于持久化） |
| `CharacterChatRetrievalService` | 536 | 知识库与角色记忆预检索（`KnowledgeRetrievalPort` + 兼容 fallback）、提示词与授权知识库目录拼装、以及预检索与工具检索证据合并去重及 `is_ref_*` 标志计算 |
| `CharacterChatPersistenceService` | 353 | `@Transactional saveAfterAiResponse` 响应后置持久化：消息/重生成落库、会话标题与触活、`adi_llm_call_record`、类型化知识引用/记忆引用与工具轨迹落库、日耗累计、短期记忆追加与长期记忆异步提交 |
| `CharacterChatCheckpointCoordinator` | 274 | 协作挂起检查点协调：前置作废/匹配、`PendingCheckpointService.consume` CAS 消费与短期记忆补记、快照消息链配对重建、答复截断/审批引导包装、挂起回调接线与 META 挂起载荷构建 |
| `CharacterChatAgenticAssembler` | 254 | Agentic 分支装配：兜底开关判定、用户可调用工作流 30s 目录缓存（Guava Cache）、内置工具与请求级 `ToolContext` 构造、恢复轮预算/审批凭证继承及 MCP 审批/参数域策略门控接线 |

### `zhimesh-knowledge-core` 七聚合与 `zhimesh-knowledge.api` 结构（实测）

| 聚合 / 包 | 主源码 | 测试 | 职责范围与核心服务 |
| --- | ---: | ---: | --- |
| `knowledge.kb` | 12 | 7 | 知识库聚合：`KnowledgeBaseLifecycleService`（建/改/三级归属转移/软删）、`KnowledgeBaseAuthorizationService`（三层鉴权）、`KnowledgeBaseQueryService`（个人/团队/企业/管理检索）、`KnowledgeBaseCleanupService`（删库级联清理）、`KnowledgeBaseStatisticService`（收藏与原子 `SPOP` 统计）、`KnowledgeBaseApiKeyService`（KB 级 API Key 轮换/校验）、`KnowledgeBaseStarService`、`LocalKnowledgeWritePort` |
| `knowledge.document` | 11 | 8 | 文档条目聚合：`KnowledgeBaseItemService`（CRUD/查询/权限/编辑围栏）、`KnowledgeBaseItemCleanupService`（事务删文档、跨进程锁控异步图清理与重试队列）、`KnowledgeBaseItemRecoveryService`（遗留 DOING 超时恢复）、`KnowledgeBaseLegacyIndexingService`（旧版进程内异步索引与全库图清空）、`embedding/{pgvector,neo4j}` |
| `knowledge.retrieval` | 59 | 31 | 检索与目录聚合：`LocalKnowledgeRetrievalPort`、`KnowledgeRetrievalSupport`、`KnowledgeReferenceExtractor`、`KnowledgeEvaluationExecutor`、`LocalKnowledgeCatalog`、混合检索去重融合（`DeduplicatingContentRetriever`）、BM25 倒排（`retrieval/bm25`）、意图路由与范围预检（`retrieval/intent`） |
| `knowledge.indexing` | 22 | 7 | 索引引擎聚合：`LocalIndexingTaskPort`、持久化批次与任务引擎（`PersistentIndexTaskDispatcher`/`Consumer`/`Repository`/`GraphWriteLockCoordinator`）、规范切片（`CanonicalChunkIndexService`/`QueryService`）、`IndexingRecoveryJob` |
| `knowledge.routeprofile` | 15 | 7 | 知识库路由画像构建、候选样本采集、版本激活与调度协调（`KnowledgeRouteProfileCoordinator`） |
| `knowledge.graph` | 36 | 15 | 图谱聚合：Apache AGE / Neo4j 图存储适配（`graph/neo4j`）、图抽取/检索、`KnowledgeBaseGraphCleanupService`（跨进程 `GraphWriteLockCoordinator` 串行化删库/删文档图清理） |
| `knowledge.config` | 5 | 1 | `RagContextInitializer`、图存储条件配置（`config/graphstore`）、定时统计入口 `Jobs` |
| `zhimesh-knowledge` / `knowledge.api` | 5（+入口 1） | 2 | `InternalServiceAuthFilter` 与 4 个内部控制器（仅做 HTTP 适配与鉴权，不含业务规则） |

### `zhimesh-kernel`、`zhimesh-contract`、`zhimesh-platform-core` 包分布（实测）

- **`com.pppp.zhimesh.kernel.*`（40）**：`enums`(19)、`util`(13)、`annotation`(2)、`base`(2)、`constant`(2)、`exception`(1)、`trace`(1)。
- **`com.pppp.zhimesh.contract.knowledge.*`（51）**：`dto`(19，含 `dto.evaluation`)、`retrieval`(18)、`indexing`(5)、`model`(5)、根目录 `InternalKnowledgeHeaders`/`InternalKnowledgePaths`/`KnowledgeRetrievalCaller`(3)、`write`(1)。
- **`com.pppp.zhimesh.platform.*`（95，1 XML）**：`config`(13)、`service`(11)、`rag`(11)、`util`(11)、`languagemodel`(8)、`mapper`(7)、`dto`(6)、`entity`(6)、`file`(6)、`vo`(6)、`typehandler`(4)、`storage`(3)、`validation`(2)、`helper`(1)。

## 4. 领域语言（knowledge & indexing）

为避免跨模块术语漂移，本仓库对 `knowledge` 与 `indexing` 领域的核心概念约定如下：

| 术语 | 英文 / 代码实体 | 属主进程 & 表 | 定义与生命周期 |
| --- | --- | --- | --- |
| **知识库** | `KnowledgeBase` | `knowledge` / `adi_knowledge_base` | 知识内容的顶层隔离与授权边界，支持三级归属（`PERSONAL` / `TEAM` / `COMPANY`，其中 `COMPANY` 区分 `STAFF`/`EXECUTIVE`）及游离于三级之外的系统库（`is_system=true`，仅管理员维护且不可删）。生命周期：创建 → 编辑/归属转移（仅 `PERSONAL↔TEAM`，索引进行中禁止转移）→ 软删（行删后最佳努力级联清理条目、向量、BM25、规范切片、路由画像、在途任务及锁控图谱；不删共享去重的物理文件）。 |
| **文档条目** | `KnowledgeBaseItem` | `knowledge` 写主 / `worker` 更新状态 / `adi_knowledge_base_item` | 知识库内的单篇文档/知识点，可由上传解析（`storeDocument` 幂等落库）或手动创建。生命周期：创建 → 编辑（正文变更时同事务清空 `active_chunk_set_uuid` 围栏、取消在途任务并同步清空旧向量与 BM25，防止新旧混合召回）→ 索引 → 事务软删（取消在途任务、删 BM25/规范切片/条目/向量，并经 `GraphWriteLockCoordinator` 异步清理图贡献，锁忙则入 Redis 重试队列）。 |
| **规范切片（快照）** | `KnowledgeBaseChunkSet` / `KnowledgeBaseChunk` | `worker` 构建 / `knowledge` 查询清理 / `adi_knowledge_base_chunk_set`、`adi_knowledge_base_chunk` | 同一文档正文与切分参数生成的确定性切片快照，按 `chunk_set_uuid` 唯一标识并作为向量、BM25、图谱三路的共享基准。由 `item.active_chunk_set_uuid` 充当发布围栏：正文被改后旧快照的在途构建无法发布生效。 |
| **索引批次 / 任务** | `PersistentIndexBatch` / `PersistentIndexTask` | `knowledge` 入队 / `worker` 领跑 / `adi_knowledge_base_index_batch`、`adi_knowledge_base_index_task` | 一次全库或选定文档重建对应一个批次，按文档 × 索引类型（`EMBEDDING`/`FULLTEXT`/`GRAPH`）拆为持久化任务。任务状态机：`PENDING → RUNNING（持 PG 租约与 epoch/fencing）→ SUCCEEDED / FAILED / CANCELLED`；失联 worker 租约到期后由 `IndexingRecoveryJob` 回收并推进 `attempt/epoch` 重派，批次所有任务收敛后自动汇总完成态。 |
| **构建版本（ACTIVE / 租约围栏）** | `adi_knowledge_base_index_build` + `GraphWriteLockCoordinator` | `worker` 写主 / `knowledge` 读与清锁 / `adi_knowledge_base_index_build`、`adi_knowledge_base_graph_lock` | 每次索引执行生成独立 `index_build_uuid`（`BUILDING → ACTIVE / SUPERSEDED / FAILED`），仅 `ACTIVE` 构建对检索可见，且同文档同索引类型至多 1 条 `ACTIVE`。过期 worker 凭 `epoch`/`fencing_token` 被围栏拦截，无法覆盖或删除新版本；图谱全库清空（`FULL_WIPE`）、增量构图与删库/删文档图清理（`DOC_BUILD`）统一经 `GraphWriteLockCoordinator` 跨进程租约锁串行化。 |
| **路由画像** | `KnowledgeRouteProfile` | `knowledge` / `adi_knowledge_base_route_profile*` | 每个知识库的语义代表向量与元数据摘要集合，供 `KnowledgeScopePreflightGate` 在对话检索前快速裁剪不相关知识库。索引批次收敛或删库后按单调 `route_profile_active_generation` 触发异步重建与版本切换（`READY`），多实例下唯一 `ACTIVE` 版本收敛。 |
| **KB 级 API Key** | `KnowledgeBase.apiKey`（`KnowledgeBaseApiKeyService`） | `knowledge` 存密文与映射 / `core` 负责加解密与外部鉴权编排 | 单个知识库的外部访问凭证密文映射，由 `MANAGE` 权限者（个人库主、团队 `OWNER` 或管理员）经 `FOR UPDATE` 行锁轮换，外部调用时按密文反查 `(kbUuid, ownerId)`。注意与 `core` 属主的用户级外部 API Key（`adi_user_ext_api_key`）区分。 |

### `platform.llm` 领域语言（core 侧模型执行链路，R4 PR1 实测）

| 术语 | 代码实体 | 职责与边界 |
| --- | --- | --- |
| **LLM 适配模板** | `AbstractLLMService` 及 6 个供应商子类 | 按 `(AiModel, ModelPlatform)` 实例化并由 `LLMContext.LLM_SERVICES` 不可变快照并发共享；仅承接供应商 SDK 构建差异、健康上报、网关 429 配额拒载识别与入口模板编排，不承载工具/循环/挂起细节。 |
| **工具装配与策略装饰** | `LlmToolAssembler` / `McpToolRegistry` | 合并请求内置工具与动态 MCP 工具，按 `ArgScopeDecorator`（参数白名单/作用域隔离）与 `ApprovalRequiredDecorator`（高危工具人工审批拦截）顺序装饰，并注入本轮可用工具清单及在请求结束时安全关闭 MCP 客户端。 |
| **请求与短期记忆窗口** | `LlmChatRequestAssembler` | 按模型最大输入 token 与会话配置计算短期记忆预算，从 Redis 短期记忆截取滑动窗口并组装文本/图片多模态 `ChatRequest`；流式/阻塞与工具回填复用同一请求构建逻辑。 |
| **data_query 快路径** | `LlmDataQueryFastPathExecutor` | 命中高置信度数据查询意图且满足单工具条件时，跳过首轮模型推理直接执行 `data_query` 工具并将结果回填为上下文进入下一轮总结。 |
| **循环控制与验证收敛** | `LlmLoopControlCoordinator` | 管理 Agentic 多轮工具循环的策略配置、首轮强制工具约束、流式回复在验证通过前的暂存缓冲以及 Tier1/Tier2 质量收敛重问。 |
| **协作挂起检查点** | `LlmSuspensionHandler` | 当工具触发人工审批或追问挂起（`ToolSuspensionException`）时，将当前完整消息快照写入 `ToolContext.suspensionSink` 并发出约定 SSE 挂起卡片载荷，中断本轮模型循环等待恢复。 |
| **多轮循环执行器** | `LlmStreamingLoopExecutor` / `LlmBlockingLoopExecutor` | 分别驱动流式与阻塞模式下的多轮“模型响应 → 工具执行/挂起 → 循环收敛 → 超限收尾 → Token 用量写入 Redis”闭环；流式回调在每个异步边界通过 `TraceContext.open` 续传 `X-Trace-Id`。 |

### `chat.character` 领域语言（core 侧角色对话链路，R4 PR2 实测）

| 术语 | 代码实体 | 职责与边界 |
| --- | --- | --- |
| **对话编排门面** | `CharacterChatService` | 统一承接 SSE 流式（`sseAsk` / `@Async asyncCheckAndChat` / `executeChat`）与阻塞（`blockingAsk`）入口；保证 HTTP 线程取 `ThreadContext` 与并发控流、短期记忆轮次租约（`TurnLease`）三路径释放，以及 `sendComplete` 先于落库的低尾延迟契约。 |
| **预检索与证据融合** | `CharacterChatRetrievalService` | 零库角色直接短路；有库角色经 `KnowledgeRetrievalPort` 执行知识库混合检索，并由 core 侧 `CharacterMemoryVectorRetriever` 召回语义/情景长期记忆；回答完成后按通道对预检索与多轮工具证据去重融合并产出 `is_ref_*` 标志。 |
| **检查点恢复协调** | `CharacterChatCheckpointCoordinator` | 承接 `PendingCheckpointService` 的会话级 `ACTIVE` 检查点生命周期：重问/切角色前置作废、恢复轮 CAS 抢占消费与短期记忆闭环补记、快照消息链配对（含超长截断与审批重调引导）及挂起回调接线。 |
| **Agentic 分支装配** | `CharacterChatAgenticAssembler` | 受全局兜底开关 `default-agentic-enabled` 与角色 `is_agentic` 双门控，按 `默认集 ∩ tool_policy ∩ 可用性` 注册内置工具（`search_knowledge`/`run_workflow`/`ask_user`/`request_human_approval`），维护按用户 30s 过期的可调用工作流目录缓存，并下传 MCP 审批门与参数域约束。 |
| **响应后置持久化** | `CharacterChatPersistenceService` | 以独立 `@Transactional` Bean 原子落库问答消息、会话标题/触活、`adi_llm_call_record`、类型化知识引用与记忆引用、工具调用轨迹与用户日耗，并追加短期记忆窗口及最佳努力异步提交长期记忆提取。 |

## 5. 服务间调用图与内部契约

core 访问知识库能力必须且只能经由 `zhimesh-contract` 中的三个 Port（及对应的 `Routing*Port`）：

```mermaid
flowchart LR
    Client["用户端 / 管理端 / 外部 API"] --> Core["core (zhimesh-bootstrap :9999)<br/>zhimesh-chat + zhimesh-admin + zhimesh-common"]

    subgraph Contract["zhimesh-contract (纯接口与数据类)"]
        RP["KnowledgeRetrievalPort<br/>(Routing -> Local / Http)"]
        WP["KnowledgeWritePort<br/>(Routing -> Local / Http)"]
        IP["IndexingTaskPort<br/>(Routing -> Local / Http)"]
        Cat["KnowledgeCatalog"]
    end

    Core --> RP
    Core --> WP
    Core --> IP
    Core --> Cat

    RP -->|"POST /internal/v1/knowledge/retrieve<br/>POST /internal/v1/knowledge/evaluate"| Knowledge["knowledge (zhimesh-knowledge :9997)<br/>api.InternalServiceAuthFilter"]
    WP -->|"POST/DELETE /internal/v1/knowledge/..."| Knowledge
    IP -->|"POST/GET /internal/v1/knowledge/indexing/..."| Knowledge
    Cat -->|"GET/POST /internal/v1/knowledge/catalog/..."| Knowledge

    Core -->|"zhimesh_core_app"| CoreTables[("Core 表<br/>user/team/chat/memory/qa/workflow/cost/file")]
    Knowledge -->|"zhimesh_knowledge_app"| KbTables[("Knowledge 表<br/>adi_knowledge_base*<br/>含 index_batch/task/graph_lock")]
    Knowledge -.->|"只读 SELECT"| CoreTables
    Worker["indexing-worker (:9998 health)<br/>PersistentIndexTaskConsumer"] -->|"zhimesh_worker_app<br/>领取任务 + 写切片/向量/BM25/图谱"| KbTables
    Worker -.->|"只读 SELECT"| CoreTables
```

### 内部接口鉴权与契约头（`com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders`）

`InternalServiceAuthFilter`（位于 `zhimesh-knowledge` 的 `com.pppp.zhimesh.knowledge.api`）拦截所有 `/internal/**` 请求并执行以下强约束：

- `X-Internal-Service-Token`：与配置 token 做常量时间比较（`MessageDigest.isEqual`），token 未配置或为空时 fail-closed 返回 `401`。
- `X-Internal-Contract-Version`：强校验契约版本，当前固定为 `v1`，不匹配返回 `400`。
- `X-Caller-User-Id` / `X-Caller-User-Uuid` / `X-Caller-Admin`：解析可信调用者 `KnowledgePrincipal`，禁止匿名调用者声称 admin（返回 `401`）。
- `X-Remaining-Budget-Ms`：透传剩余请求时间预算，耗尽直接返回 `408`。
- `X-Trace-Id`：透传至 `TraceContext`（MDC）与响应头；`X-Operation-Id` 用于写操作幂等追踪。

### `zhimesh-knowledge` 内部控制器清单（`com.pppp.zhimesh.knowledge.api`）

| 控制器 | 路径前缀 / 端点摘要 |
| --- | --- |
| `InternalKnowledgeRetrievalController` | `/internal/v1/knowledge/retrieve`、`/evaluate` |
| `InternalKnowledgeWriteController` | `/internal/v1/knowledge/kb`、`/item`、`/kb/transfer`、`/key/{rotate,validate,info,reveal}`、`/upload-check`、`/store-document`、`/star/toggle` |
| `InternalKnowledgeIndexingController` | `/internal/v1/knowledge/indexing/kb`、`/items`、`/progress/kb/{kbUuid}`、`/progress/user`、`/owner/{ownerId}/active` |
| `InternalKnowledgeDetailController` | 图谱/向量明细查询、外部 Key 校验及 `/internal/v1/knowledge/catalog/{detail,search,stars,items,item,chunk-sets,chunks,embeddings,graph,bm25-ready,references,bindings,system-ids,team-count,statistics}` |

## 6. 数据库表归属指针

表归属与三服务最小权限授权以 [`server/db_migration/051_split_service_db_roles.sql`](../server/db_migration/051_split_service_db_roles.sql) 为唯一事实来源：

- **`zhimesh_core_app`（core，39 张表 RW，知识库内部表零权限）**：用户、团队、角色、会话与消息及引用快照（`adi_character_message_ref_*`）、知识库问答记录及引用快照（`adi_knowledge_base_qa*`）、工作流、绘图、MCP、提示词、模型目录、OpenRouter 同步状态、成本/调用记录、文件、系统配置、外部 API Key。
- **`zhimesh_knowledge_app`（knowledge，17 张 KB 内部表 + 动态维度向量表 RW，8 张核心元数据表 RO）**：知识库、文档、切片与切片集、索引构建与持久化批次/任务、BM25 文档与倒排、图谱释放/分段/锁/来源、路由画像、收藏及 `adi_knowledge_base_embedding*`；对 `adi_user`/`adi_team`/`adi_team_member`/`adi_ai_model`/`adi_model_platform`/`adi_file`/`adi_sys_config`/`adi_user_ext_api_key` 仅只读（`adi_team.update_time` 例外列级权限用于 `SELECT ... FOR UPDATE` 并发串行化）。
- **`zhimesh_worker_app`（indexing-worker，14 张索引产物/任务表 + 动态向量表 RW，`adi_knowledge_base_item` SELECT/UPDATE，5 张配置/元数据表 RO）**：无权访问用户、团队、会话、消息、工作流与计费表。

## 7. 路由模式开关（local / remote 回滚通道）

三个 mode 开关由 `KnowledgeServiceProperties`（`zhimesh-platform-core`，前缀 `zhimesh.knowledge`）绑定：

| 环境变量 | 配置键 | `application.yml` 默认 | Compose 部署默认 | 作用 |
| --- | --- | --- | --- | --- |
| `ZHIMESH_KNOWLEDGE_MODE` | `zhimesh.knowledge.mode` | `local` | `remote` | 控制 `RoutingKnowledgeRetrievalPort` 及检索类调用走进程内实现还是 HTTP 调用 `knowledge` |
| `ZHIMESH_KNOWLEDGE_INDEXING_MODE` | `zhimesh.knowledge.indexing-mode` | `local` | `remote` | 控制 `RoutingIndexingTaskPort` 走本地入队/查询还是 HTTP 调用 `knowledge` |
| `ZHIMESH_KNOWLEDGE_WRITE_MODE` | `zhimesh.knowledge.write-mode` | `local` | `remote` | 控制 `RoutingKnowledgeWritePort` 走本地写库还是 HTTP 调用 `knowledge` |

另支持按调用方覆写检索模式：`zhimesh.knowledge.retrieval-callers.{character-chat,tool,workflow,qa,evaluation}`（留空继承 `mode`）。`local` 是保留的应急回滚通道，回滚操作见根目录 [`README.md`](../README.md)。

## 8. 双边 ArchUnit 与 POM 架构守卫规则（5 套件 21 条，零豁免）

R3/R4 在 `mvn verify` 中按模块双边强制执行 5 个边界测试套件（合计 21 条规则，零豁免）：

| 测试套件 | 所在模块 | 规则数 | 守卫内容 |
| --- | --- | ---: | --- |
| [`PlatformCoreBoundaryTest`](../server/zhimesh-platform-core/src/test/java/com/pppp/zhimesh/platform/PlatformCoreBoundaryTest.java) | `zhimesh-platform-core` | 1 | `platform.*` 不得依赖 `common` / `chat` / `admin` / `knowledge` / `worker` |
| [`KnowledgeCoreBoundaryTest`](../server/zhimesh-knowledge-core/src/test/java/com/pppp/zhimesh/knowledge/KnowledgeCoreBoundaryTest.java) | `zhimesh-knowledge-core` | 3 | ① `knowledge.*` 不得依赖 `common` / `chat` / `admin` / `worker`；② 不得包含 `@RestController`/`@Controller`（HTTP 入口仅归 `zhimesh-knowledge.api`）；③ 不得依赖 `AbstractLLMService` 或 `UserService` |
| [`KnowledgeServiceBoundaryTest`](../server/zhimesh-knowledge/src/test/java/com/pppp/zhimesh/knowledge/KnowledgeServiceBoundaryTest.java) | `zhimesh-knowledge` | 2 | ① `knowledge.api` 不得依赖 `common` / `chat` / `admin`；② `zhimesh-knowledge/pom.xml` 不得声明 `zhimesh-common` 依赖 |
| [`WorkerBoundaryTest`](../server/zhimesh-indexing-worker/src/test/java/com/pppp/zhimesh/worker/WorkerBoundaryTest.java) | `zhimesh-indexing-worker` | 2 | ① `worker.*` 不得依赖 `common` / `chat` / `admin`；② `zhimesh-indexing-worker/pom.xml` 不得声明 `zhimesh-common` 依赖 |
| [`ArchitectureBoundaryTest`](../server/zhimesh-bootstrap/src/test/java/com/pppp/zhimesh/ArchitectureBoundaryTest.java) | `zhimesh-bootstrap` | 13 | ① `kernel` 零业务/契约依赖；② `contract` 零实现依赖；③ `contract` 零 Spring `@Component`；④ 公开控制器不得绕过 Port 访问 `knowledge`/`indexing`；⑤ core 域零 `indexing` 依赖；⑥ `indexing` 零 `common`/`chat`/`admin` 依赖；⑦ `knowledge` 零 `common`/`chat`/`admin` 依赖；⑧ core 域零 `knowledge` 依赖；⑨ `zhimesh-common` 顶层包与本文第 3 节登记表严格一致（仅 `platform`/`chat`）；⑩ 全仓库各模块 POM 物理依赖边界守卫（`knowledge`/`knowledge-core`/`worker`/`platform-core` 零 `common`，`common`/`chat`/`admin` 零 `knowledge-core`，`bootstrap` 零 `zhimesh-knowledge`）；⑪ 公开控制器（`chat.controller`/`admin.controller`）不得直连 `..mapper..`（R4）；⑫ `common.platform.llm` 不得依赖 `common.chat.service`/`common.chat.mapper` 或公开控制器（R4）；⑬ `CharacterChatService` 及检索/检查点/Agentic 编排协作者不得直连 `..mapper..`（R4） |
