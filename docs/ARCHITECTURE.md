# ZhiMesh 后端架构与代码结构地图

> 本文以 R2 结构优化（`zhimesh-kernel` 瘦身与冻结桥接清零）完成后的仓库代码实测为准，记录 2+1 进程拓扑、8 个 Maven 模块、依赖方向、`zhimesh-common` 四域顶层包登记表、服务间调用契约、数据库表归属指针、回滚模式开关及零豁免 ArchUnit 边界守卫规则。

## 1. Maven 模块总览（重构后实测）

`server/` 下共 8 个 Maven 模块，合计 874 个主源码 Java 文件、204 个测试 Java 文件：

| 模块 | 主源码 | 测试源码 | 职责与定位 |
| --- | ---: | ---: | --- |
| `zhimesh-kernel` | 40 | 0 | 共享纯非业务内核：常量（`constant`）、枚举（`enums`）、异常（`exception`）、追踪上下文（`trace`）、基础实体/响应（`base`）、通用注解（`annotation`）、纯工具（`util`）。零业务依赖，编译期仅依赖 `lombok`(optional)、`slf4j-api`、`commons-lang3`、`jackson-datatype-{jsr310,jdk8}`、`mybatis-plus-annotation` |
| `zhimesh-contract` | 50 | 0 | 服务间契约：三大 Port 接口（`KnowledgeRetrievalPort`、`KnowledgeWritePort`、`IndexingTaskPort`）、`KnowledgeCatalog`、`InternalKnowledgeHeaders`、契约版本常量、评估请求/响应 DTO、路由枚举与纯 DTO/模型。仅依赖 `zhimesh-kernel` 与自身直接使用的轻量契约注解/分页/上传类型，零 Spring 组件 |
| `zhimesh-common` | 731 | 173 | 过渡业务层：内部按四个顶层域分组（`platform` / `chat` / `knowledge` / `indexing`），只迁出不新增非登记顶层包；MyBatis XML（21 个）按域归入 `resources/mapper/{platform,chat,knowledge,indexing}/` |
| `zhimesh-chat` | 32 | 2 | core 进程用户端公开控制器（27 个）与外部 API v1 控制器（5 个：`externalapi/v1`） |
| `zhimesh-admin` | 13 | 0 | core 进程管理后台控制器（用户、模型、知识库管理、工作流、MCP、统计、系统配置等） |
| `zhimesh-bootstrap` | 1 | 27 | core 进程启动入口（`BootstrapApplication`）、ArchUnit 架构守卫测试、全量集成测试与 `packaged-service` 进程测试 |
| `zhimesh-knowledge` | 6 | 1 | knowledge 进程启动入口（`KnowledgeServiceApplication`）、内部鉴权过滤器与 4 个内部控制器 |
| `zhimesh-indexing-worker` | 1 | 1 | indexing-worker 进程启动入口（`IndexingWorkerApplication`）与装配边界测试 |

### 模块依赖方向（单向无环，`mvn dependency:tree -Dincludes=com.pppp:*` 实测）

```text
zhimesh-kernel
  ↑
zhimesh-contract
  ↑
zhimesh-common (also -> zhimesh-kernel)
  ↑
  ├── zhimesh-chat / zhimesh-admin -> zhimesh-bootstrap (core 进程)
  ├── zhimesh-knowledge            (knowledge 进程)
  └── zhimesh-indexing-worker      (worker 进程)
```

各模块内部依赖树实测：
- `zhimesh-kernel`：无任何 `com.pppp:*` 依赖
- `zhimesh-contract` → `zhimesh-kernel`
- `zhimesh-common` → `zhimesh-kernel`, `zhimesh-contract`
- `zhimesh-chat` / `zhimesh-admin` / `zhimesh-knowledge` / `zhimesh-indexing-worker` → `zhimesh-contract`, `zhimesh-common`
- `zhimesh-bootstrap` → `zhimesh-contract`, `zhimesh-chat`, `zhimesh-admin`

## 2. 三个进程装配边界（2+1 拓扑）

三个进程共享 `zhimesh-common` 依赖，通过各进程启动类的 `@ComponentScan` 排除清单、`@MapperScan("com.pppp.zhimesh.common.*.mapper")` 与配置开关控制装配范围。

| 进程 | 模块 / 入口类 | 默认端口 | HTTP 暴露面 | DB 组角色（051） | 装配排除 / 关闭项 |
| --- | --- | ---: | --- | --- | --- |
| **core** | `zhimesh-bootstrap` / `BootstrapApplication` | 9999 | 用户端、管理端、外部 API（`/api/v1/**`）、SSE 聊天流 | `zhimesh_core_app`（部署账号 `svc_core`） | Compose 默认 remote 模式下关闭进程内索引消费/恢复/路由画像调度 |
| **knowledge** | `zhimesh-knowledge` / `KnowledgeServiceApplication` | 9997 | 仅 `/internal/v1/knowledge/**` 与 `/actuator/health` | `zhimesh_knowledge_app`（部署账号 `svc_knowledge`） | 显式排除 `TokenFilter`、`ExtApiAuthFilter`、`WorkflowRuntimeRecoveryJob`、`OpenRouterModelSyncJob`、`PersistentIndexTaskConsumer`、`IndexingRecoveryJob`、`SpringdocConfig`、`WebMvcConfig`、`ResponseWrapper`、`GlobalExceptionHandler`；关闭 OpenRouter 同步、MCP 空闲清理、持久化索引消费 |
| **indexing-worker** | `zhimesh-indexing-worker` / `IndexingWorkerApplication` | 9998（仅健康检查） | 仅 `/actuator/health`（无业务 HTTP 接口） | `zhimesh_worker_app`（部署账号 `svc_worker`） | 显式排除 `TokenFilter`、`ExtApiAuthFilter`、`WorkflowRuntimeRecoveryJob`、`OpenRouterModelSyncJob`、`Jobs`、`SpringdocConfig`、`WebMvcConfig`、`ResponseWrapper`、`GlobalExceptionHandler`；关闭 OpenRouter 同步、MCP 空闲清理、路由画像调度 |

### 进程内 `@Scheduled` 定时任务清单（实测）

| 任务类 | 所在域包 | 用途 | core | knowledge | worker |
| --- | --- | --- | :---: | :---: | :---: |
| `Jobs` | `common.knowledge.config` | 周期统计任务（remote write 下在 core 空转） | 运行 | 运行 | 排除 |
| `CacheRefresh` | `common.platform.service` | Redis pub/sub 缓存对账（`zhimesh.cache.reconcile-ms`） | 运行 | 运行 | 运行 |
| `UserMcpService` | `common.chat.service` | MCP 空闲连接清理（`zhimesh.mcp.idle-sweep-enabled`） | 运行 | 配置关闭 | 配置关闭 |
| `OpenRouterModelSyncJob` | `common.platform.openrouter` | OpenRouter 模型目录同步与健康探测 | 运行 | 排除+关闭 | 排除+关闭 |
| `WorkflowRuntimeRecoveryJob` | `common.chat.workflow` | 工作流运行时恢复 | 运行 | 排除 | 排除 |
| `KnowledgeRouteProfileCoordinator` | `common.knowledge.rag.profile` | 知识库路由画像生成/刷新（`zhimesh.knowledge-scope-gate.scheduler-enabled`） | Compose 关闭 | 运行 | 配置关闭 |
| `IndexingRecoveryJob` | `common.indexing.service` | 索引异常任务恢复 | Compose 关闭 | 排除 | 按配置 |
| `PersistentIndexTaskConsumer` | `common.indexing.persistent` | 持久化索引任务拉取与执行 | Compose 关闭 | 排除+关闭 | 运行 |

## 3. `zhimesh-common` 域顶层包登记表与包分布

### 已登记的 `zhimesh-common` 顶层域包（ArchUnit 强校验）

`com.pppp.zhimesh.common` 顶层只允许以下四个域包，任何新增顶层包必须先在此表登记并通过 `ArchitectureBoundaryTest`：

| 顶层域包 | 主源码 | 单测 | MyBatis XML | 职责范围 |
| --- | ---: | ---: | ---: | --- |
| `com.pppp.zhimesh.common.platform` | 244 | 44 | 2 | 用户、团队、认证与过滤器、外部 API Key、模型目录（`languagemodel`）与 OpenRouter 同步、成本/统计、系统配置、文件/OSS、Web/AOP/缓存/TypeHandler/共享存储（`storage.neo4j`）与 RAG 反转接口（`rag`） |
| `com.pppp.zhimesh.common.chat` | 325 | 51 | 15 | 角色、会话、消息与引用快照、预设、Agent 与检查点、短期/长期记忆（`memory`）、知识库问答及评估编排（`adi_knowledge_base_qa*`、`KnowledgeBaseQaAskService`）、工作流（`workflow`）、绘图、提示词、MCP、搜索引擎（`searchengine`）、SSE |
| `com.pppp.zhimesh.common.knowledge` | 138 | 72 | 3 | 知识库 CRUD/收藏、图谱元数据、RAG（`rag`：向量/BM25/图谱/意图路由/路由画像）、向量与图存储配置、RAG 上下文初始化与统计调度、检索与写 Port 的本地/HTTP/Routing 实现及 `CharacterRagExecutor` 实现 |
| `com.pppp.zhimesh.common.indexing` | 24 | 6 | 1 | 持久化索引批次与任务引擎（`persistent`：租约/围栏/消费/分发/图写锁）、规范切片、索引构建与恢复、`IndexingTaskPort` 本地/HTTP/Routing 实现 |

### `zhimesh-kernel` 与 `zhimesh-contract` 包分布（实测）

- **`com.pppp.zhimesh.kernel.*`（40 个主源码）**：`enums`(19)、`util`(13)、`annotation`(2)、`base`(2)、`constant`(2，原 `cosntant` 已更名清理)、`exception`(1)、`trace`(1)。
- **`com.pppp.zhimesh.contract.knowledge.*`（50 个主源码）**：`dto`(19，含 `dto.evaluation`)、`retrieval`(18)、`indexing`(5)、`model`(5)、根目录 `InternalKnowledgeHeaders`/`KnowledgeRetrievalCaller`(2)、`write`(1)。

### 各域内部子包结构（实测）

- **`platform`（244）**：`languagemodel`(64)、`dto`(29)、`service`(19)、`vo`(19)、`config`(18)、`util`(18)、`openrouter`(13)、`mapper`(12)、`entity`(11)、`helper`(11)、`file`(6)、`rag`(6)、`filter`(4)、`typehandler`(4)、`validation`(4)、`aop`(3)、`storage`(3)
- **`chat`（325）**：`workflow`(91)、`dto`(71)、`service`(38)、`entity`(29)、`mapper`(29)、`memory`(22)、`vo`(16)、`helper`(9)、`searchengine`(9)、`validation`(6)、`config`(3)、`enums`(1)、`util`(1)
- **`knowledge`（138）**：`rag`(82)、`vo`(10)、`mapper`(9)、`service`(9)、`config`(7)、`entity`(7)、`remote`(5)、`util`(4)、`retrieval`(3)、`dto`(1)、`write`(1)
- **`indexing`（24）**：`persistent`(11)、`service`(4)、`mapper`(3)、`port`(3)、`vo`(2)、`entity`(1)

> 历史小包清理记录：`cosntant` 更名迁入 `kernel.constant`；`file`/`openrouter`/`filter`/`aop` 归入 `platform`；`memory`/`workflow`/`searchengine` 归入 `chat`；`helper`/`interfaces`/`base`/`util`/`annotation`/`validator`/`config` 已按业务归属拆入 `kernel` 或对应域，不再保留含义模糊的顶层包。

## 4. 服务间调用图与内部契约

core 访问知识库能力必须且只能经由 `zhimesh-contract` 中的三个 Port（及对应的 `Routing*Port`）：

```mermaid
flowchart LR
    Client["用户端 / 管理端 / 外部 API"] --> Core["core (zhimesh-bootstrap :9999)<br/>zhimesh-chat + zhimesh-admin"]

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

### 内部接口鉴权与契约头（`com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders`）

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

## 7. ArchUnit 架构守卫规则

[`ArchitectureBoundaryTest`](../server/zhimesh-bootstrap/src/test/java/com/pppp/zhimesh/ArchitectureBoundaryTest.java) 在每次 `mvn verify` 中强校验以下 9 条规则：

1. `zhimesh-kernel` 不得依赖 `contract` 或任何业务模块/域包。
2. `zhimesh-contract` 不得依赖任何实现包（`common` / `chat` / `admin` / `knowledge` / `worker`）。
3. `zhimesh-contract` 不得包含任何 Spring `@Component`（含 `@Service`/`@Repository`/`@Controller`/`@Configuration`）。
4. 公开控制器（`zhimesh-chat` / `zhimesh-admin`）不得绕过 Port 访问 `common.knowledge.{rag,mapper,entity,retrieval,write,remote,config,util}` 或 `common.indexing` 内部包。
5. `common.platform` 与 `common.chat` 不得依赖 `common.indexing`（零豁免）。
6. `common.indexing` 不得依赖 `common.chat`（零豁免）。
7. `common.knowledge` 不得依赖 `common.chat`（**零豁免**，R2 已清零全部 5 个历史冻结桥接）。
8. `common.platform` 与 `common.chat` 不得依赖 `common.knowledge`（**零豁免**，R2 已清零全部 15 个历史冻结桥接，交互统一经 `zhimesh-contract` Port 或 `common.platform.rag` 反转抽象）。
9. `com.pppp.zhimesh.common` 下的所有顶层包（字节码与源码目录）必须在本文件第 3 节登记表中注册，防止未登记的模糊顶层包回流。
