# ZhiMesh 后端架构与代码结构地图

> 本文以仓库当前代码实测为准，记录 2+1 进程拓扑、Maven 模块与包分布、域归属映射、服务间调用契约、数据库表归属指针与回滚模式开关。结构重构完成后将同步更新为重构后现状。

## 1. Maven 模块总览（当前实测）

`server/` 下共 6 个 Maven 模块，合计 861 个主源码 Java 文件、203 个测试 Java 文件：

| 模块 | 主源码 | 测试源码 | 职责与定位 |
| --- | ---: | ---: | --- |
| `zhimesh-common` | 808 | 173 | 共享业务内核、实体/Mapper、RAG、工作流、模型适配、三类 Port 定义与实现、MyBatis XML（21 个） |
| `zhimesh-chat` | 32 | 2 | 用户端公开控制器（27 个）与外部 API v1 控制器（5 个：`externalapi/v1`） |
| `zhimesh-admin` | 13 | 0 | 管理后台控制器（用户、模型、知识库管理、工作流、MCP、统计、系统配置等） |
| `zhimesh-bootstrap` | 1 | 26 | `core` 进程启动入口（`BootstrapApplication`）与全量集成测试 / `packaged-service` 进程测试 |
| `zhimesh-knowledge` | 6 | 1 | `knowledge` 进程启动入口（`KnowledgeServiceApplication`）、内部鉴权过滤器与 4 个内部控制器 |
| `zhimesh-indexing-worker` | 1 | 1 | `indexing-worker` 进程启动入口（`IndexingWorkerApplication`） |

当前模块依赖关系：

- `zhimesh-chat` → `zhimesh-common`
- `zhimesh-admin` → `zhimesh-common`
- `zhimesh-bootstrap` → `zhimesh-chat`, `zhimesh-admin`
- `zhimesh-knowledge` → `zhimesh-common`
- `zhimesh-indexing-worker` → `zhimesh-common`

## 2. 三个进程装配边界（2+1 拓扑）

三个进程共享 `zhimesh-common` 依赖，通过各进程启动类的 `@ComponentScan` 排除清单与配置开关控制装配范围。

| 进程 | 模块 / 入口类 | 默认端口 | HTTP 暴露面 | DB 组角色（051） | 装配排除 / 关闭项 |
| --- | --- | ---: | --- | --- | --- |
| **core** | `zhimesh-bootstrap` / `BootstrapApplication` | 9999 | 用户端、管理端、外部 API（`/api/v1/**`）、SSE 聊天流 | `zhimesh_core_app`（部署账号 `svc_core`） | Compose 默认 remote 模式下关闭进程内索引消费/恢复/路由画像调度 |
| **knowledge** | `zhimesh-knowledge` / `KnowledgeServiceApplication` | 9997 | 仅 `/internal/v1/knowledge/**` 与 `/actuator/health` | `zhimesh_knowledge_app`（部署账号 `svc_knowledge`） | 显式排除 `TokenFilter`、`ExtApiAuthFilter`、`WorkflowRuntimeRecoveryJob`、`OpenRouterModelSyncJob`、`PersistentIndexTaskConsumer`、`IndexingRecoveryJob`、`SpringdocConfig`、`WebMvcConfig`、`ResponseWrapper`、`GlobalExceptionHandler`；关闭 OpenRouter 同步、MCP 空闲清理、持久化索引消费 |
| **indexing-worker** | `zhimesh-indexing-worker` / `IndexingWorkerApplication` | 9998（仅健康检查） | 仅 `/actuator/health`（无业务 HTTP 接口） | `zhimesh_worker_app`（部署账号 `svc_worker`） | 显式排除 `TokenFilter`、`ExtApiAuthFilter`、`WorkflowRuntimeRecoveryJob`、`OpenRouterModelSyncJob`、`Jobs`、`SpringdocConfig`、`WebMvcConfig`、`ResponseWrapper`、`GlobalExceptionHandler`；关闭 OpenRouter 同步、MCP 空闲清理、路由画像调度 |

### 进程内 `@Scheduled` 定时任务清单（实测）

| 任务类 | 用途 | core | knowledge | worker |
| --- | --- | :---: | :---: | :---: |
| `Jobs` | 用户/会话侧周期任务 | 运行 | 运行 | 排除 |
| `CacheRefresh` | Redis pub/sub 缓存对账（`zhimesh.cache.reconcile-ms`） | 运行 | 运行 | 运行 |
| `UserMcpService` | MCP 空闲连接清理（`zhimesh.mcp.idle-sweep-enabled`） | 运行 | 配置关闭 | 配置关闭 |
| `OpenRouterModelSyncJob` | OpenRouter 模型目录同步与健康探测 | 运行 | 排除+关闭 | 排除+关闭 |
| `WorkflowRuntimeRecoveryJob` | 工作流运行时恢复 | 运行 | 排除 | 排除 |
| `KnowledgeRouteProfileCoordinator` | 知识库路由画像生成/刷新（`zhimesh.knowledge-scope-gate.scheduler-enabled`） | Compose 关闭 | 运行 | 配置关闭 |
| `IndexingRecoveryJob` | 索引异常任务恢复 | Compose 关闭 | 排除 | 按配置 |
| `PersistentIndexTaskConsumer` | 持久化索引任务拉取与执行 | Compose 关闭 | 排除+关闭 | 运行 |

## 3. `zhimesh-common` 域顶层包登记表与包归属

### 已登记的 `zhimesh-common` 顶层域包（ArchUnit 强校验）

`com.pppp.zhimesh.common` 顶层只允许以下四个域包，任何新增顶层包必须先在此表登记并通过 `ArchitectureBoundaryTest`：

| 顶层域包 | 职责范围 |
| --- | --- |
| `com.pppp.zhimesh.common.platform` | 用户、团队、认证与过滤器、外部 API Key、模型目录与 OpenRouter 同步、成本/统计、系统配置、文件/OSS、Web/AOP/缓存基础设施 |
| `com.pppp.zhimesh.common.chat` | 角色、会话、消息与引用快照、预设、Agent 与检查点、短期/长期记忆、知识库问答（`adi_knowledge_base_qa*`）、工作流、绘图、提示词、MCP、搜索引擎、SSE |
| `com.pppp.zhimesh.common.knowledge` | 知识库 CRUD/授权/收藏、图谱元数据、RAG（向量/BM25/图谱/意图路由/路由画像）、向量与图存储配置、检索与写 Port 的本地/HTTP/Routing 实现 |
| `com.pppp.zhimesh.common.indexing` | 持久化索引批次与任务引擎（租约/围栏/消费/分发/图写锁）、规范切片、索引构建与恢复、`IndexingTaskPort` 本地/HTTP/Routing 实现 |

### 重构前原技术分层包到域的映射记录

原 `com.pppp.zhimesh.common` 共 808 个主源码文件（含根目录下 `CodeGenerator.java` 1 个及 25 个子包），按技术分层分布及迁移归属如下：

| 当前包（`com.pppp.zhimesh.common.*`） | 实测文件数 | 当前内容摘要 | R1 目标归属 |
| --- | ---: | --- | --- |
| `dto` | 117 | 跨业务请求/响应 DTO（用户、模型、聊天、角色、工作流、绘图、MCP、知识库、问答） | 按域拆入 `platform` / `chat` / `knowledge`；内部契约 DTO 迁入 `zhimesh-contract` |
| `rag` | 95 | 检索编排、切片、图谱、BM25（`bm25`）、意图识别（`intent`）、Neo4j（`neo4j`）、路由画像（`profile`） | `knowledge`（含 `indexing` 恢复/执行协作类） |
| `workflow` | 89 | 工作流引擎、图编排、节点定义与执行器（`data`/`def`/`edge`/`metrics`/`node/*`） | `chat` |
| `service` | 68 | 全量业务 Service 及 `embedding/{neo4j,pgvector}` | 按域拆入 `platform` / `chat` / `knowledge` / `indexing` |
| `languagemodel` | 62 | LLM/Embedding/Image/ASR/TTS 模型工厂、工具与通义万相适配（`data`/`tool`/`wanx`） | `platform`（模型调用基础设施，S6 前保留在 common） |
| `entity` | 54 | 全量数据库实体 + `BaseEntity` | `BaseEntity` 迁入 `kernel`；其余按表归属拆入 `platform` / `chat` / `knowledge` |
| `mapper` | 53 | 全量 MyBatis-Plus Mapper 接口（对应 `resources/mapper/*.xml` 21 个） | 随实体按域拆入 `platform` / `chat` / `knowledge` |
| `vo` | 50 | 视图对象与内部值对象（聊天元数据、成本统计、图谱节点/边、检索参数等） | 按域拆入 `platform` / `chat` / `knowledge`；跨服务值对象入 `contract` |
| `knowledge` | 45 | 3 个 Port 及 local/remote/routing 实现（`retrieval` / `write` / `indexing` / `remote`）、持久化任务引擎（`indexing/persistent`） | Port 接口、内部 DTO、`InternalKnowledgeHeaders` 迁入 `zhimesh-contract`；`indexing/persistent` 归 `indexing`；实现与 routing 归 `knowledge` / `indexing` |
| `util` | 37 | 通用工具（`TraceContext`、`JsonUtil`、`AesUtil`、`UuidUtil`、`LocalDateTimeUtil` 等）及部分业务辅助工具 | 无业务依赖的工具迁入 `zhimesh-kernel`；带业务实体/依赖的工具归入对应域 |
| `config` | 23 | Spring/Web/MyBatis/TypeHandler/秘密校验、向量库（`embeddingstore`）与图库（`graphstore`）配置 | 基础 TypeHandler 与 `RequiredSecrets` 视依赖入 `kernel` 或 `platform`；向量/图存储配置归 `knowledge` |
| `memory` | 20 | 角色短期记忆（`shortterm`）、长期记忆（`longterm`）及值对象（`vo`） | `chat` |
| `enums` | 20 | 业务与错误码枚举（`BaseEnum`、`ErrorEnum`、各状态/类型枚举） | `zhimesh-kernel`（无业务类依赖的纯枚举） |
| `openrouter` | 13 | OpenRouter 模型目录同步、资格判定、探活与定时任务（含 `data`） | `platform` |
| `base` | 12 | `BaseResponse`、`ThreadContext`、`ResponseWrapper`、`Jobs`、通用 JSON/UUID/业务 TypeHandler | 无业务依赖的 `BaseResponse`/通用 TypeHandler 迁入 `zhimesh-kernel`；其余归 `platform` / `chat` |
| `helper` | 9 | `LLMContext`、`ImageModelContext`、`AsrModelContext`、`TtsModelContext`、`QuotaHelper`、`RateLimitHelper`、`SseManager`、`HttpHelper`、`ZhiMeshMailSender` | `HttpHelper` 视依赖归 `kernel`/`platform`；模型上下文/配额/限流/邮件归 `platform`；`SseManager` 归 `chat` |
| `interfaces` | 8 | `TriConsumer`、校验分组（`AiModelAddGroup`/`AiModelEditGroup`）、`IRAGService`、聊天助手接口、`AbstractSearchEngineService` | `TriConsumer` 入 `kernel`；模型分组归 `platform`；聊天/搜索接口归 `chat`；`IRAGService` 归 `knowledge` |
| `searchengine` | 6 | Google Custom Search 客户端与封装 | `chat` |
| `file` | 6 | 本地存储与阿里云 OSS 文件操作器（`IFileOperator`、`AliyunOssFileOperator`、`LocalFileOperator` 等） | `platform` |
| `annotation` | 6 | 校验注解与分布式锁/参数日志注解 | 无业务依赖的注解迁入 `zhimesh-kernel`；业务校验注解随对应校验器归域 |
| `validator` | 4 | 自定义 Bean Validation 校验器（`ElementInArrayValidator`、`NotAllFieldsNullValidator`、`AskReqValidator`、`CreateImageReqValidator`） | 通用校验器迁入 `zhimesh-kernel`；业务 DTO 校验器归 `chat` |
| `filter` | 4 | `TraceFilter`、`TokenFilter`、`ExtApiAuthFilter`、`HttpServletRequestReplacedFilter` | `platform`（Web 认证与追踪过滤器） |
| `aop` | 3 | `DistributeLockAspect`、`ParamsLogAspect`、`ControllerParamsLogAspect` | `platform` |
| `cosntant` | 2 | `RedisKeyConstant`、`ZhiMeshConstant`（拼写错误包名） | 改名为 `constant` 迁入 `zhimesh-kernel` |
| `exception` | 1 | `BaseException` | `zhimesh-kernel` |
| （包根） | 1 | `CodeGenerator.java`（MyBatis 代码生成脚本） | `platform`（或开发辅助工具） |

## 4. 服务间调用图与内部契约

core 访问知识库能力必须且只能经由三个 Port（及对应的 `Routing*Port`）：

```mermaid
flowchart LR
    Client["用户端 / 管理端 / 外部 API"] --> Core["core (zhimesh-bootstrap :9999)<br/>zhimesh-chat + zhimesh-admin"]

    subgraph Ports["core 侧知识库访问端口"]
        RP["KnowledgeRetrievalPort<br/>(Routing -> Local / Http)"]
        WP["KnowledgeWritePort<br/>(Routing -> Local / Http)"]
        IP["IndexingTaskPort<br/>(Routing -> Local / Http)"]
        Cat["KnowledgeCatalog<br/>(Local / Http detail queries)"]
    end

    Core --> RP
    Core --> WP
    Core --> IP
    Core --> Cat

    RP -->|"POST /internal/v1/knowledge/retrieve<br/>POST /internal/v1/knowledge/evaluate"| Knowledge["knowledge (zhimesh-knowledge :9997)<br/>InternalServiceAuthFilter"]
    WP -->|"POST/DELETE /internal/v1/knowledge/..."| Knowledge
    IP -->|"POST/GET /internal/v1/knowledge/indexing/..."| Knowledge
    Cat -->|"GET/POST /internal/v1/knowledge/catalog/..."| Knowledge

    Core -->|"zhimesh_core_app"| CoreTables[("Core 表<br/>user/team/chat/qa/workflow/cost/file")]
    Knowledge -->|"zhimesh_knowledge_app"| KbTables[("Knowledge 表<br/>adi_knowledge_base*<br/>含 index_batch/task")]
    Knowledge -.->|"只读 SELECT"| CoreTables
    Worker["indexing-worker (:9998 health)<br/>PersistentIndexTaskConsumer"] -->|"zhimesh_worker_app<br/>领取任务 + 写切片/向量/BM25/图谱"| KbTables
    Worker -.->|"只读 SELECT"| CoreTables
```

### 内部接口鉴权与契约头（`InternalKnowledgeHeaders`）

`InternalServiceAuthFilter` 拦截所有 `/internal/**` 请求并执行以下强约束：

- `X-Internal-Service-Token`：与配置 token 做常量时间比较（`MessageDigest.isEqual`），token 未配置或为空时 fail-closed 返回 `401`。
- `X-Internal-Contract-Version`：强校验契约版本，当前固定为 `v1`，不匹配返回 `400`。
- `X-Caller-User-Id` / `X-Caller-User-Uuid` / `X-Caller-Admin`：解析可信调用者 `KnowledgePrincipal`，禁止匿名调用者声称 admin（返回 `401`）。
- `X-Remaining-Budget-Ms`：透传剩余请求时间预算，耗尽直接返回 `408`。
- `X-Trace-Id`：透传至 `TraceContext`（MDC）与响应头；`X-Operation-Id` 用于写操作幂等追踪。

### `zhimesh-knowledge` 内部控制器清单

| 控制器 | 路径前缀 / 端点摘要 |
| --- | --- |
| `InternalKnowledgeRetrievalController` | `/internal/v1/knowledge/retrieve`、`/evaluate` |
| `InternalKnowledgeWriteController` | `/internal/v1/knowledge/kb`、`/item`、`/kb/transfer`、`/key/{rotate,validate,info,reveal}`、`/upload-check`、`/store-document`、`/star/toggle` |
| `InternalKnowledgeIndexingController` | `/internal/v1/knowledge/indexing/kb`、`/items`、`/progress/kb/{kbUuid}`、`/progress/user`、`/owner/{ownerId}/active` |
| `InternalKnowledgeDetailController` | 图谱/向量明细查询、外部 Key 校验及 `/internal/v1/knowledge/catalog/{detail,search,stars,items,item,chunk-sets,chunks,embeddings,graph,bm25-ready,references,bindings,system-ids,team-count,statistics}` |

## 5. 数据库表归属指针

表归属与三服务最小权限授权以 [`server/db_migration/051_split_service_db_roles.sql`](../server/db_migration/051_split_service_db_roles.sql) 为唯一事实来源：

- **`zhimesh_core_app`（core，39 张表 RW，知识库内部表零权限）**：用户、团队、角色、会话与消息及引用快照（`adi_character_message_ref_*`）、知识库问答记录及引用快照（`adi_knowledge_base_qa*`）、工作流、绘图、MCP、提示词、模型目录、OpenRouter 同步状态、成本/调用记录、文件、系统配置、外部 API Key。
- **`zhimesh_knowledge_app`（knowledge，17 张 KB 内部表 + 动态维度向量表 RW，8 张核心元数据表 RO）**：知识库、文档、切片与切片集、索引构建与持久化批次/任务、BM25 文档与倒排、图谱释放/分段/锁/来源、路由画像、收藏及 `adi_knowledge_base_embedding*`；对 `adi_user`/`adi_team`/`adi_team_member`/`adi_ai_model`/`adi_model_platform`/`adi_file`/`adi_sys_config`/`adi_user_ext_api_key` 仅只读（`adi_team.update_time` 例外列级权限用于 `SELECT ... FOR UPDATE` 并发串行化）。
- **`zhimesh_worker_app`（indexing-worker，14 张索引产物/任务表 + 动态向量表 RW，`adi_knowledge_base_item` SELECT/UPDATE，5 张配置/元数据表 RO）**：无权访问用户、团队、会话、消息、工作流与计费表。

## 6. 路由模式开关（local / remote 回滚通道）

三个 mode 开关由 `KnowledgeServiceProperties`（前缀 `zhimesh.knowledge`）绑定：

| 环境变量 | 配置键 | `application.yml` 默认 | Compose 部署默认 | 作用 |
| --- | --- | --- | --- | --- |
| `ZHIMESH_KNOWLEDGE_MODE` | `zhimesh.knowledge.mode` | `local` | `remote` | 控制 `RoutingKnowledgeRetrievalPort` 及检索类调用走进程内实现还是 HTTP 调用 `knowledge` |
| `ZHIMESH_KNOWLEDGE_INDEXING_MODE` | `zhimesh.knowledge.indexing-mode` | `local` | `remote` | 控制 `RoutingIndexingTaskPort` 走本地入队/查询还是 HTTP 调用 `knowledge` |
| `ZHIMESH_KNOWLEDGE_WRITE_MODE` | `zhimesh.knowledge.write-mode` | `local` | `remote` | 控制 `RoutingKnowledgeWritePort` 走本地写库还是 HTTP 调用 `knowledge` |

另支持按调用方覆写检索模式：`zhimesh.knowledge.retrieval-callers.{character-chat,tool,workflow,qa,evaluation}`（留空继承 `mode`）。`local` 是保留的应急回滚通道，回滚操作见根目录 [`README.md`](../README.md)。
