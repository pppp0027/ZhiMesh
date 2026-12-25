# S5 独立部署 knowledge

前置为 [S4](S4-indexing-worker.md)。完成后部署 core、knowledge、indexing-worker 三个进程。首版复用现有 `zhimesh-bootstrap` 作为 core 入口，新增 `zhimesh-knowledge` 启动模块。公网路由沿用 core，内部请求走私有地址。

## S5-01 只读检索先行

1. 将 S2 的本地检索实现装配进 knowledge，core 增加 HTTP 适配器。限定内部接口版本，显式设置连接和调用时限，传递剩余时间预算与 traceId。对两种实现运行同一套契约测试。
2. 服务间认证后，由 core 传递本次请求经验证的用户、团队角色、外部资源范围。knowledge 按所请求的库和当前归属再次授权。内部入口仅开放给授权服务，拒绝失效身份和伪造身份头。
3. 以固定样本先比较单库查询，再覆盖多库混合检索、工具、工作流和管理员评估。通过配置逐个切换调用方。对比测试只回放检索请求，使用模型 stub，核对每次真实业务请求只产生一份回答和对应的计费记录。

- [x] 同一批授权主体与语料在两种实现下的来源、排序、引用及拒绝结果一致。超时返回可识别的错误，非知识库聊天可用。
- [x] 取消调用后终止可取消的检索工作。知识库问答的生成、SSE 和成本仍由 core 负责。切回本地检索后复测历史消息。（`KnowledgeServiceEndToEndAcceptanceIntegrationTest` 已验证：调用线程中断返回 `KNOWLEDGE_CANCELLED` 并保留中断标志、KB QA SSE 与计费留在 core 且 `costCount=1`、切回 `local` 后检索与历史 `/knowledge-base/qa/search` 正常；取消用例使用慢响应 stub HTTP 服务，尚未在远程 JVM 内部中断在途 SQL/向量查询）
- [x] 解除 knowledge 与 core 共用进程状态：核对 `GraphRag` 库/文档清理的跨进程互斥、`Bm25ReadinessService` 与路由画像本地缓存；SSE 仍由 core 持有，跨节点断开取消需粘性路由或共享取消验证（记录于文末）。

## S5-02 逐批移交读写职责

依赖 S5-01。每批先核对 S2 剩余调用点，再用内部接口替换直接访问。每个资源在任意时刻只有一个写入方。下表路径均为应用收到的路径。

| 顺序 | core 保留的公开入口 | knowledge 接管的行为 | 验证 |
| --- | --- | --- | --- |
| 1 | `/knowledge-base/**` 中的管理、收藏与查询，`/admin/kb/**` | 创建、可见范围、列表、转移、删除 | 个人、团队、公司库权限，转移与索引互斥 |
| 2 | 上传、`/knowledge-base-item/**`、手动索引 | 文档、切片、索引意图和进度 | 单文件、混合批量、超时重放、删除期间任务完成 |
| 3 | `/knowledge-base-graph/**`、`/knowledge-base-embedding/**`、评估 | 来源查询、图谱和向量详情、评估检索 | 权限撤销与遗留数据回看 |
| 4 | `/ext/v1/knowledge`、Key 管理 | 知识库级 Key 的授权与撤销、库归属校验 | 旧 Key、错误资源类型、撤销后重试 |
| 5 | `/knowledge-base/qa/**`、角色消息、用量统计 | 通过检索及来源接口提供知识数据 | 问答和消息引用快照可回看，成本只记一次 |

文件使用对象标识传递。归属 core 的通用文件通过受限文件接口或短期访问凭证获取，knowledge 管理文档关联和生命周期。写操作携带操作 ID，超时后先查询原操作结果。上传成功而业务事务失败时登记孤立文件并验证清理；删除与历史引用按既有权限策略处理。

## S5-03 收回跨域数据库权限

依赖 S5-02。按[所有权清单](README.md)核对表、序列、视图、原生 SQL、向量集合、图命名空间和定时清理。先在同一 PostgreSQL 实例划分账号和授权，逐步整理 schema。逐项处理共用存储与历史数据。

1. 先发布兼容的读路径和迁移脚本。在测试副本上核对表行数、文档与库归属、活动索引版本、无主引用、外部 Key 映射。记录迁移前后的权限矩阵。
2. 暂停对应范围写入和任务领取，排空在途事务，校验增量后切换唯一写入方，再恢复提交与领取。涉及跨域写入的操作提供幂等补偿和可查询结果。
3. 用受限账号复跑 S0、S2、S4。验证 core 对知识库底表的直接查询失败，knowledge 和 worker 无权改用户、会话和计费数据。检查服务停止后各自独立启动能力；同时核对 `UserMcpService` 连接缓存、图谱清理与进程内统计/熔断状态在 knowledge 拆分后的归属，不能依赖单进程假设。

## 验收与回退

- [x] 用户端、管理端和外部 API 经原路径跑通。验证存量账号、文档、问答、团队权限、外部 Key 和历史引用。（用户端、管理端 `/admin/kb/**` 与 `/admin/rag-evaluation/ask/{kbUuid}`、外部 API `/ext/v1/knowledge`（含有效 Key、错误类型 Key、轮换旧 Key 重放）以及团队撤权已在真实 `zhimesh-knowledge` OS 进程 + 受限 `zhimesh_knowledge_app` 登录账号下全远程跑通；`zhimesh_worker_app` 受限登录 JDBC 冒烟亦已通过；S5.1 C1 已将 `ExtApiService` 的知识库 Key 生成、轮换、掩码查询与校验迁入内部接口，core 不再直写 `adi_knowledge_base.api_key`；`MultipartFile` 上传仍留 core）
- [x] 暂停 knowledge 时，普通聊天和登录可用，依赖知识的请求在约定时限内返回明确结果。恢复后新请求正常。（真实 OS 进程停机实测：登录与普通 `/chat/process` SSE 正常，远程检索 `2ms` 内返回 `KNOWLEDGE_UNAVAILABLE`，重启后恢复 `HIT`）
- [x] 写入切换前可按调用方回退。切换后先停写、排空、核对切换后新增数据，再恢复兼容写入方及授权。若已迁移物理数据，先反向同步并校验。演练期间创建的新文档和任务在回退后仍可查。（逻辑切回演练已通过：全远程创建文档/索引/问答后，切回 `mode`/`indexingMode`/`writeMode=local`，检索与历史 QA 均可查；当前尚未拆分物理库，物理同步步骤仅在分库后适用）

遇到权限越界、重复计费、数据核对差异或回退丢失新数据，保持单一写入方，暂停下一批。完成后进入 [S6](S6-verification.md)。

---

## S5-01 实施与验证记录

- **基线提交**：`e599cbb4`（`feat/s5-indexing-worker`），分支 `feat/s5-knowledge-service`
- **环境**：Linux WSL2，OpenJDK 17.0.21.1，Docker 29.8.2，Testcontainers `pgvector/pgvector:pg16` + `redis:7.4-alpine`

### 改动摘要

1. **内部 HTTP 契约、认证与调用方逐个切换（`zhimesh-common`）**
   - 新增 `InternalKnowledgeHeaders`（契约版本 `v1`、`X-Internal-Service-Token` 常量时间校验、`X-Caller-User-Id`/`X-Caller-User-Uuid`/`X-Caller-Admin`、`X-Remaining-Budget-Ms`、`X-Trace-Id`）。
   - 新增 `KnowledgeServiceProperties`（`zhimesh.knowledge.mode` 默认 `local`，支持 `retrieval-callers.character-chat/tool/workflow/qa/evaluation` 逐调用方覆盖）。
   - 新增 `HttpKnowledgeRetrievalPort`：基于 JDK `HttpClient` 调用 `/internal/v1/knowledge/retrieve` 与 `/evaluate`，传播认证头/身份/剩余预算/traceId，超时返回 `KNOWLEDGE_TIMEOUT`、不可达返回 `KNOWLEDGE_UNAVAILABLE`、拒绝返回 `UNAUTHORIZED`、中断取消调用 `future.cancel(true)` 并返回 `KNOWLEDGE_CANCELLED`；读取端忽略未知字段以兼容滚动升级。
   - 新增 `@Primary` `RoutingKnowledgeRetrievalPort` 与 `KnowledgeRetrievalPort.call(port, caller, req)`，并将 `CharacterChatService`、`SearchKnowledgeTool`、`KnowledgeRetrievalNode`、`KnowledgeBaseService` 接入逐调用方路由（保留 `mock(KnowledgeRetrievalPort.class)` 兼容）。
   - 修复 `KnowledgeTypedReferences.GraphReference` 与 `Bm25Reference` 的 `isEmpty()` 被 Jackson 序列化导致反序列化失败的问题（`@JsonIgnore` + `@JsonIgnoreProperties(ignoreUnknown = true)`）。
2. **独立服务模块 `server/zhimesh-knowledge`**
   - 仅依赖 `zhimesh-common` 与 `spring-boot-starter-actuator`，默认端口 `9997`、独立连接池 `zhimesh-knowledge-hikari`（默认上限 `8`）。
   - `KnowledgeServiceApplication` 显式扫描 `{"com.pppp.zhimesh.knowledge", "com.pppp.zhimesh.common"}` 与 `@MapperScan("com.pppp.zhimesh.common.mapper")`，排除全部公开过滤器、MVC/Swagger、索引消费者/恢复任务与无关后台任务；仅暴露 `/internal/v1/knowledge/**` 与 `/actuator/health`。
   - `InternalServiceAuthFilter` 对 `/internal/**` fail-closed（空配置/错 Token 返回 `401`，错版本返回 `400`，匿名 admin 或非法 `userId` 返回 `401`，预算耗尽返回 `408`）；`InternalKnowledgeRetrievalController` 强制校验请求体 `principal` 与已验证头一致（越权/伪造返回 `403`）。
   - 新增 `server/Dockerfile.knowledge`，同步更新 `server/Dockerfile`、`server/Dockerfile.indexing-worker` 与 `docker/docker-compose.yml`（新增 `knowledge` 服务，`ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN` 必填无默认值，API 默认 `ZHIMESH_KNOWLEDGE_MODE=local` 保持零风险回退）。

### 共用进程状态解除核对

| 状态 | 拆分后归属 | 跨进程约束与现状 |
| --- | --- | --- |
| `GraphRag` 库/文档清理 | S5-02 迁移至 `knowledge` / `indexing-worker` | 已有 `GraphWriteLockCoordinator` PG 租约锁 + `fencing_token`；真实 AGE/Neo4j 联调仍待补测 |
| `Bm25ReadinessService` 本地缓存 | 各检索进程独立 30s TTL 只读缓存 | 短 TTL 下两个陈旧方向均安全（未就绪少走一路 BM25；失效时检索器报错被通道兜底） |
| 路由画像缓存 | Redis 共享不可变发布 + `worker` 定时构建 | `knowledge` 关闭 `knowledge-scope-gate.scheduler-enabled`，仅消费 Redis 缓存 |
| `SseManager` 与断开取消 | 仍由 `core` 持有 | 生成、SSE 与成本全部留在 `core`；跨节点断开取消待 S6 粘性路由或共享取消验证 |

### 验证命令与结果

1. 打包独立 `zhimesh-knowledge` Fat Jar：`mvn -B -ntp -f server/pom.xml -pl zhimesh-knowledge -am package -DskipTests` → **`BUILD SUCCESS`**
2. Compose 语法校验：`ZHIMESH_DB_HOST=127.0.0.1 ZHIMESH_DB_USERNAME=zhimesh ZHIMESH_DB_PASSWORD=dummy ZHIMESH_REDIS_PASSWORD=dummy ZHIMESH_ENCRYPT_AES_KEY=1234567890123456 ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN=dummy docker compose -f docker/docker-compose.yml config --quiet` → 退出码 **0**
3. 全量 7 模块回归测试：`mvn -B -ntp -f server/pom.xml test` → **`BUILD SUCCESS`（1053 / 1053 通过，失败/错误/跳过均为 0）**
   - `zhimesh-common`：993（新增 `HttpAndRoutingKnowledgeRetrievalPortTest` 3 项：Token 校验、逐调用方路由与单点回退、HTTP 传播/401/超时/不可达）
   - `zhimesh-chat`：3
   - `zhimesh-admin`：0
   - `zhimesh-indexing-worker`：2
   - `zhimesh-knowledge`：3（`KnowledgeServiceAssemblyAndContractIntegrationTest`：装配隔离、6 项认证/防伪造/预算耗尽拒绝、本地 vs 远程 HTTP 检索结果与越权拒绝一致性）
   - `zhimesh-bootstrap`：52

### 遗留项与下一步

- 本次尚未覆盖：多库混合/工具/工作流/管理员评估的远程端到端回放、服务端在途检索取消与切回本地复测历史消息、容器镜像构建与真实 AGE/Neo4j 联调。
- **回退方式**：保持或设 `ZHIMESH_KNOWLEDGE_MODE=local`（或按单个调用方设 `ZHIMESH_KNOWLEDGE_CALLER_CHAT/TOOL/WORKFLOW/QA/EVALUATION=local`），即时切回 `LocalKnowledgeRetrievalPort`，无需改动数据或 schema。
- 下一步：**S5-02 逐批移交读写职责** 与 **S5-03 收回跨域数据库权限**。

---

## S5-02（首批：知识库/文档元数据写入与索引任务边界）实施与验证记录

- **基线提交**：`3a5fb2f1`（`feat/s5-knowledge-service`）
- **环境**：Linux WSL2，OpenJDK 17.0.21.1，Docker 29.8.2，Testcontainers `pgvector/pgvector:pg16` + `redis:7.4-alpine`

### 改动摘要

1. **独立切换开关（`KnowledgeServiceProperties`）**
   - 新增 `zhimesh.knowledge.indexing-mode`（`local` 默认 / `remote`）和 `zhimesh.knowledge.write-mode`（`local` 默认 / `remote`），同步加入 `server/zhimesh-bootstrap/src/main/resources/application.yml` 与 `docker/docker-compose.yml`。
   - `InternalKnowledgeHeaders` 新增 `X-Operation-Id`。
2. **远程索引提交与进度适配器（`zhimesh-common` + `zhimesh-knowledge`）**
   - 新增 `HttpIndexingTaskPort` 与 `@Primary RoutingIndexingTaskPort`：覆盖 `submitKnowledgeBase`、`submitItems`（携带 `X-Operation-Id` / `idempotencyKey`）、`checkKnowledgeBaseProgress`、`checkUserProgress`、`isOwnerIndexing`。
   - 新增 `InternalKnowledgeIndexingController`（`/internal/v1/knowledge/indexing/**`）：强制身份防伪造（请求体 `principal` 与头不一致返回 `403`），将 `X-Operation-Id` 回填为幂等键，复用 S3 持久化任务的 `uk_kb_index_task_idempotency` 实现超时安全重放。
3. **远程知识库/文档生命周期写入适配器（`zhimesh-common` + `zhimesh-knowledge`）**
   - 新增 `HttpKnowledgeWritePort` 与 `@Primary RoutingKnowledgeWritePort`：覆盖 `saveOrUpdateKnowledgeBase`、`saveOrUpdateItem`、`deleteKnowledgeBase`、`deleteItem`、`transferKnowledgeBase`，每次写操作附带 `X-Operation-Id` 审计标识。
   - 新增 `InternalKnowledgeWriteController`（`/internal/v1/knowledge/write/**`）：基于已验证 `userId` 重新加载 `User`，在严格 `try/finally ThreadContext.unload()` 作用域内执行，保证与本地完全一致的个人/团队/公司库鉴权与事务语义。
   - `uploadDocument`/`uploadDocuments`（`MultipartFile`）暂继续留在 `LocalKnowledgeWritePort`（待下一批补充受限文件对象标识契约）。

### 验证命令与结果

- Compose 校验：`ZHIMESH_DB_HOST=127.0.0.1 ZHIMESH_DB_USERNAME=zhimesh ZHIMESH_DB_PASSWORD=dummy ZHIMESH_REDIS_PASSWORD=dummy ZHIMESH_ENCRYPT_AES_KEY=1234567890123456 ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN=dummy docker compose -f docker/docker-compose.yml config --quiet` → 退出码 **0**
- 回归测试：
  - `mvn -B -ntp -f server/pom.xml -pl zhimesh-knowledge,zhimesh-bootstrap -am test` → **`BUILD SUCCESS`**（`common` 993、`chat` 3、`admin` 0、`knowledge` 4、`bootstrap` 52；`zhimesh-indexing-worker` 2 项已在同轮 `mvn test` 通过，合计 **1054 / 1054**）
  - 新增 `remoteWriteAndIndexingSupportLifecycleIdempotentReplayAndProgressQueries`：经真实 HTTP 完成建库 → 建文档 → 提交 `FULLTEXT` 任务 → 相同 `idempotencyKey` 超时重放返回同一 `taskUuid`（`deduplicated=true`）→ 进度查询（`false` → worker 完成 → `true`、`isOwnerIndexing` `true` → `false`）→ 软删文档与知识库。

### 遗留项（S5-02 后续批次与 S5-03）

- **S5-02 剩余批次**：
  - 通用文件对象标识跨服务传递与孤立文件清理闭环（替代 `MultipartFile` 本地兜底）
  - `/knowledge-base-graph/**`、`/knowledge-base-embedding/**` 与管理员评估远程详情接口
  - `/ext/v1/knowledge` 与知识库级外部 Key 授权/撤销远程化
  - 多库混合/工具/工作流/评估远程端到端回放及在途检索取消实测
- **S5-03**：按 [所有权清单](README.md) 划分 PostgreSQL 受限账号、生成并验证授权回收脚本、核对行数/归属/活动版本并复跑受限账号回归。
- **回退方式**：将 `ZHIMESH_KNOWLEDGE_WRITE_MODE` 与 `ZHIMESH_KNOWLEDGE_INDEXING_MODE` 设回 `local` 即可立即切回进程内实现，无数据或 schema 变更。

---

## S5-02 详情/外部 Key 校验与 S5-03 数据库受限角色（实施与验证记录）

- **基线提交**：`bad50a6a`（`feat/s5-knowledge-service`）
- **环境**：Linux WSL2，OpenJDK 17.0.21.1，Docker 29.8.2，Testcontainers `pgvector/pgvector:pg16` + `redis:7.4-alpine`

### 改动摘要

1. **S5-02 批次 3 & 4 内部只读详情与外部 Key 归属校验**
   - 新增 `InternalKnowledgeDetailController`（`server/zhimesh-knowledge`）：
     - `GET /internal/v1/knowledge/graph/list/{kbItemUuid}`（验证调用者读权限，返回去重顶点与边）
     - `GET /internal/v1/knowledge/embedding/list/{kbItemUuid}`（验证调用者读权限，分页返回向量详情）
     - `GET /internal/v1/knowledge/ext-key/verify?kbUuid=...`（校验知识库存在、启用与读权限，绝不返回 API Key 明文/密文）
   - 同步在 `KnowledgeServiceAssemblyAndContractIntegrationTest` 补测：`ext-key/verify`、`embedding/list`、非管理员远程 `/evaluate` 拒绝（`UNAUTHORIZED`），以及上下文仅暴露 4 个内部控制器。
2. **S5-03 PostgreSQL 最小权限角色与授权脚本**
   - 新增幂等迁移脚本 `server/db_migration/051_split_service_db_roles.sql`（仅创建 `NOLOGIN` 组角色，仓库不存密码）：
     - `zhimesh_core_app`：用户/团队/角色/会话/消息及引用/QA 及引用/工作流/模型/成本/文件/外部 Key 读写；**禁止直连 KB 内部表**。
     - `zhimesh_knowledge_app`：知识库/文档/切片/构建/BM25/图元数据与锁/路由画像/索引批次与任务/KB 向量读写；对 `adi_user`/`adi_team*`/`adi_user_ext_api_key`/`adi_ai_model`/`adi_model_platform`/`adi_sys_config`/`adi_file` 只读；**禁止写入用户、会话、消息、工作流与计费表**。
     - `zhimesh_worker_app`：仅对索引执行与产物表读写及 `adi_knowledge_base_item` 状态更新；**禁止访问用户、会话、工作流与计费表**。
   - 实测修复：无 `id` 列主键表（如 `adi_knowledge_base_bm25_document`）在执行 `pg_get_serial_sequence` 前增加 `information_schema.columns` 存在性判断。
   - 新增 `ServiceDbRoleIsolationIntegrationTest`：重复执行两次验证幂等、运行孤儿文档/重复活动构建/孤儿外部 Key 审计查询（均为 `0`），并以真实 `SET LOCAL ROLE` 验证三个角色的允许与 `permission denied` 边界。

### 验证命令与结果

- `mvn -B -ntp -f server/pom.xml -pl zhimesh-knowledge,zhimesh-bootstrap -am -Dtest=KnowledgeServiceAssemblyAndContractIntegrationTest,ServiceDbRoleIsolationIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`（修正 `051` 后复跑 `ServiceDbRoleIsolationIntegrationTest`）：
  - `zhimesh-knowledge`：`KnowledgeServiceAssemblyAndContractIntegrationTest` → **4 / 4 通过**
  - `zhimesh-bootstrap`：`ServiceDbRoleIsolationIntegrationTest` → **1 / 1 通过**
- `mvn -B -ntp -f server/pom.xml -pl zhimesh-knowledge -am package -DskipTests` → **`BUILD SUCCESS`**

### 仍需在真实/联调环境完成的尾项

- `MultipartFile` 上传对象引用跨服务传递与孤立文件清理闭环（当前上传与文档解析仍同步留在 `core`，解析后可通过 `KbItemEditReq` + `IndexingTaskPort` 交由 `knowledge`）。
- 生产或预发部署前需为 `svc_core`/`svc_knowledge`/`svc_worker` 创建登录账号并绑定组角色，用受限账号复跑 S0/S2/S4 全量回归及 **S1（ArgusGate 网关）→ S6（联合验收）→ S7（拆分决策）**。
- 真实 Apache AGE / Neo4j 图存储联调、阿里云 OSS 真实 bucket 联调、`docker build` 镜像构建与旧默认密钥核查仍待单独执行。

---

## S5 端到端进程验收与全量回归记录

- **基线提交**：`1171eed7`（`feat/s5-knowledge-service`）
- **环境**：Linux WSL2，OpenJDK 17.0.21.1，Docker 29.8.2，Testcontainers `pgvector/pgvector:pg16` + `redis:7.4-alpine`，独立 `zhimesh-knowledge-0.0.1-SNAPSHOT.jar` OS 进程

### 新增/修复

1. 新增 `server/zhimesh-bootstrap/src/test/java/com/pppp/zhimesh/KnowledgeServiceEndToEndAcceptanceIntegrationTest.java`（修复 lambda 中 `kbProc` 变量捕获问题）：
   - `fullRemoteKnowledgeProcessSupportsPublicFlowOutageIsolationRecoveryAndLocalRollback`：全远程模式（`mode`/`indexingMode`/`writeMode=remote`）启动真实 `zhimesh-knowledge` 进程，跑通 `/knowledge-base/saveOrUpdate` → `/knowledge-base/uploadDocs/{uuid}` → 消费 `FULLTEXT` 任务 → 远程检索 `HIT` 并校验 knowledge 进程日志含 `traceId` → `/knowledge-base/qa/add/{kbUuid}` + SSE `/knowledge-base/qa/process/{qaUuid}` + `/knowledge-base/qa/search` 且 core `adi_llm_call_record` 记录 `costCount=1`；停止 knowledge 进程后验证登录与普通 `/chat/process` SSE 仍正常、依赖知识检索在 `2ms` 内返回 `KNOWLEDGE_UNAVAILABLE`；重启恢复 `HIT`；切回 `local` 模式后数据与历史 QA 仍可查。
   - `cancellingCallingThreadStopsRemoteRetrievalWithCancelledCode`：慢响应 stub HTTP 服务下中断调用线程，返回 `KNOWLEDGE_CANCELLED` 并保留中断标志。
2. 修复 `CacheIntegrationTest.java` 共享库污染：在 `finally` 中清理其插入的临时 `adi_knowledge_base_item` 行，避免后续 `ServiceDbRoleIsolationIntegrationTest` 孤儿文档审计误报（`1` → `0`）。

### 验证命令与结果

1. 全量 7 模块回归：`mvn -B -ntp -f server/pom.xml test`
   - `zhimesh-common`：**993 / 993** 通过
   - `zhimesh-chat`：**3 / 3** 通过
   - `zhimesh-admin`：**0**（无测试）
   - `zhimesh-indexing-worker`：**2 / 2** 通过
   - `zhimesh-knowledge`：**4 / 4** 通过
   - `zhimesh-bootstrap`：60 / 61（唯一失败 `ServiceDbRoleIsolationIntegrationTest` 因 `CacheIntegrationTest` 未清理临时 `adi_knowledge_base_item` 行）
2. 清理修复后复跑：`mvn -B -ntp -f server/pom.xml -pl zhimesh-bootstrap -am test` → **`BUILD SUCCESS`**
   - `zhimesh-common`：**993 / 993** 通过
   - `zhimesh-chat`：**3 / 3** 通过
   - `zhimesh-admin`：**0**（无测试）
   - `zhimesh-bootstrap`：**61 / 61** 通过（含 `S5_ACCEPT_OK kbUuid=0bf14345c83243eebd35ae562c91d127 itemUuid=3b90067471194327a5c7b48484a48811 outageFailMs=2 traceId=s5-accept-qa-d33151e6e8 costCount=1`）
   - 7 模块最新有效汇总：**1063 / 1063 通过，0 失败 / 错误 / 跳过**。

---

## S5 收口：管理端/外部 API 全远程回放与受限账号实测记录

- **基线提交**：`a3d71d55`（`feat/s5-knowledge-service`）
- **环境**：Linux WSL2，OpenJDK 17.0.21.1，Docker 29.8.2，Testcontainers `pgvector/pgvector:pg16` + `redis:7.4-alpine`，独立 `zhimesh-knowledge-0.0.1-SNAPSHOT.jar` OS 进程（**以受限账号 `zhimesh_knowledge_app` 登录 PostgreSQL**）

### 发现并修复的真实最小权限缺陷

1. **`PgVectorEmbeddingStoreConfig` 硬编码建表导致无 DDL 账号启动失败**：`zhimesh-knowledge` 以无 `CREATE` 权限的 `zhimesh_knowledge_app` 登录时启动报 `ERROR: permission denied for schema public`。
   - 修复：[PgVectorEmbeddingStoreConfig.java](../../server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/config/embeddingstore/PgVectorEmbeddingStoreConfig.java) 新增 `zhimesh.vector-store.auto-create-table`（默认 `true` 保持兼容），[application.yml](../../server/zhimesh-knowledge/src/main/resources/application.yml) 默认设 `false`；独立空库契约测试 `KnowledgeServiceAssemblyAndContractIntegrationTest` 显式开启 `true`。
2. **`051_split_service_db_roles.sql` 漏授带维度后缀的 KB 向量表**：动态遍历 `tablename LIKE 'adi_knowledge_base_embedding%'` 授予 `zhimesh_knowledge_app` 与 `zhimesh_worker_app` 读写权限。
3. **`adi_team` 的 `SELECT ... FOR UPDATE` 需 `UPDATE` 权限**：`KnowledgeBaseService#getTeamOrThrow` 串行化建团队库与删团队时使用 `FOR UPDATE`（PostgreSQL 对 `FOR SHARE`/`FOR UPDATE` 均要求至少一列 `UPDATE`）。
   - 修复：[051_split_service_db_roles.sql](../../server/db_migration/051_split_service_db_roles.sql) 仅授予 `adi_team(update_time)` 列级 `UPDATE`，保持 `name`/`creator_id`/`uuid`/`id`/`remark` 不可改，并在 `ServiceDbRoleIsolationIntegrationTest` 增加正反断言。

### 新增验收与全量验证

1. 新增 `server/zhimesh-bootstrap/src/test/java/com/pppp/zhimesh/KnowledgeServiceChannelsAndRolesIntegrationTest.java`：
   - 以运行时随机密码登录账号（绑定 `zhimesh_knowledge_app`）启动真实 `zhimesh-knowledge` 进程。
   - 全远程跑通管理端：`/admin/kb/edit` → `/admin/kb/uploadDocs/{uuid}` → `/admin/kb/items/indexing-list` → `/admin/kb/indexing/check` → `/admin/rag-evaluation/ask/{kbUuid}`（`retrievalRoutes: ["bm25"]`，非管理员 `401`，管理员命中并回传 `configSnapshot`）→ `/admin/kb/del/{uuid}`。
   - 团队撤权：删除 `adi_team_member` 后远程 `knowledge` 立即返回 `UNAUTHORIZED`。
   - 外部 API：`/ext/v1/knowledge` 有效 KB Key 成功并计费一次（`costCount + 1`），错误资源类型 Key（workflow Key）返回 `401`，轮换 Key 后旧 Key 重放返回 `401`、新 Key 成功。
   - 以真实受限登录账号（绑定 `zhimesh_worker_app`）经 JDBC 验证允许/拒绝边界。
2. `mvn -B -ntp -f server/pom.xml -pl zhimesh-knowledge -am package -DskipTests` → **`BUILD SUCCESS`**
3. 全量 7 模块回归：`mvn -B -ntp -f server/pom.xml test` → **`BUILD SUCCESS`（1064 / 1064 通过，0 失败 / 错误 / 跳过）**
   - `zhimesh-common`：**993 / 993**
   - `zhimesh-chat`：**3 / 3**
   - `zhimesh-admin`：**0**（无测试）
   - `zhimesh-indexing-worker`：**2 / 2**
   - `zhimesh-knowledge`：**4 / 4**
   - `zhimesh-bootstrap`：**62 / 62**
   - 关键证据：
     - `S5_ACCEPT_OK kbUuid=881bbb30fd3e499093615938cf620951 itemUuid=44de6133f6d1434fa824d2f00539702f outageFailMs=2 traceId=s5-accept-qa-0478d62887 costCount=1`
     - `S5_CHANNELS_ROLES_OK kbRole=svc_kb_it_adee16 workerRole=svc_wk_it_f7c45e execKb=34f35233ae1340eb8fcce6a8ee3b5381 teamKb=a79cebe721c4400e876053252af52142 extKb=10e0ca2c8e3b44e0abe5f8a76cb2fef7`

### S5 遗留边界记录（供 S6 / 分库切换前处理）

- **已关闭（S5.1 C1）**：`ExtApiService` 的知识库 Key 生成、轮换、掩码查询与校验已迁入 `KnowledgeWritePort` 与内部接口，core 不再直写 `adi_knowledge_base.api_key`。无管理权限生成被拒、旧 Key 轮换后失效与新 Key 调用成功均有自动化与真实 Compose 冒烟记录。
- **已关闭（S5.1 实测）**：后端 `api`、`knowledge`、`indexing-worker` 三个镜像已通过仓库 Dockerfile 构建成功，并在分 DB 登录账号下完成 Compose 冷启动、上传、索引、问答与外部 Key 全流程冒烟。图存储设为 `none`。
- **仍保留**：`MultipartFile` 上传与文档解析继续同步留在 `core`，解析后的文档元数据与索引意图经 Port 交给 `knowledge`。后续可按对象标识迁移。
- **仍保留**：远程取消用例基于慢响应 stub HTTP 服务，尚未中断远程 `zhimesh-knowledge` JVM 内在途 SQL 或向量查询。真实 Apache AGE、Neo4j、OSS 与收费模型联调仍未覆盖。
- **未解决（需单独决策）**：长期记忆向量表权限。core 的 `PgVectorEmbeddingStoreConfig` 使用 `adi_character_memory_embedding[_suffix]` 与 `adi_character_episodic_memory_embedding[_suffix]`，`051_split_service_db_roles.sql` 未向 `zhimesh_core_app` 授权，`docker/init-vector-tables.sql` 只创建知识库向量表。`ZHIMESH_VECTOR_AUTO_CREATE_TABLE=false` 时，即使手工建表，`svc_core` 仍无表权限，长期记忆会失败。修复需要新增向量表并扩大 `051` 对 core 的授权范围。

S5.1 收口过程、审计清单与完整验证记录见 [S5.1 默认 remote 与分 DB 账号收口](S5-1-remote-default-closeout.md)。
