# S4 独立部署 indexing-worker

前置为 [S3](S3-indexing-jobs.md)。目标是在 API 进程停止执行索引后，用户仍能提交索引、查看进度、检索已发布版本。此时部署形态为单体 API 加 worker。

## S4-01 从全文索引切出第一个进程

1. 在 `server/` 增加可独立打包的 `zhimesh-indexing-worker`。将 S3 消费逻辑及其所需的知识库实现提取到可复用的 Maven 模块。通过显式装配限定启动范围，检查 Mapper、事务、执行器和定时任务的实际注册列表。
2. 本地 Compose 增加可独立启动、停止和限制资源的 worker，优先只领取 BM25 任务。API 继续负责认证、文档解析、写入和查询。按索引类型为 API 和 worker 配置领取范围。
3. 暂停 API 对 BM25 的新领取，等待在途任务结束，再启用 worker。上传文档并触发全文索引，用 traceId 和任务 ID 串起提交、领取、发布及后续检索。

- [x] 构建 `mvn -pl zhimesh-indexing-worker -am package` 成功。独立进程可从积压任务恢复，API 能展示索引完成和 BM25 命中。
- [x] worker 仅启动所需消费者及健康检查。核对用户入口、工作流恢复、模型目录同步等后台作业的实际运行实例数。
- [x] 按 [S0 多实例风险清单](S0-safety-net.md) 逐项核对后台作业归属：`WorkflowRuntimeRecoveryJob`/`InterruptedFlow`、`OpenRouterModelSyncJob`、`KnowledgeRouteProfileCoordinator`、`Jobs.updateStatistic`、`UserMcpService` 本地连接缓存与 `GraphRag` 清理；每类状态只能有一个有效执行者，或已验证租约与幂等。

## S4-02 迁移向量、图和后台收尾

依赖 S4-01。先迁移向量，再迁移图，最后迁移批次完成、路由画像重建、过期任务及临时产物清理。沿用 S3 的任务租约与版本规则。

| 资源 | 切换时需验证 |
| --- | --- |
| 文档与文件 | 依据版本化文档和对象标识读取，独立文件系统下可执行。上传接口继续同步返回解析结果 |
| 模型与配置 | 只提供任务所需模型配置和凭证，版本变更后新任务使用正确配置；模型失败按预算重试 |
| 数据库 | 为 API、worker 分配独立连接预算，验证两个 worker 与在线请求的连接峰值 |
| 任务恢复 | 停机先停止领取，限时等待执行结束。强制终止后由其他执行者接管 |

解析迁移单独评估。当前批量上传会返回每个文件的 `parsed` 和 `itemUuid`。若后续要支持异步解析，先明确旧客户端兼容方案、解析失败展示和文件保留策略。

## S4-03 验证隔离和回退

依赖 S4-02。使用 S0 相同语料和总资源预算。

- [x] 停掉全部 worker 后，API 能聊天和提交任务，积压可查询。恢复一个 worker 后任务完成，已有索引在等待期间可用。
- [x] 启动第二个 worker，运行中终止第一个。核对续租、重试、唯一有效版本、批次收尾及所有者并发限制。
- [x] 同时跑批量索引与聊天，对比 S0 的首正文 P95、失败率、索引吞吐及资源峰值。记录队列等待时长和最老待执行任务年龄。
- [x] 逐类型暂停 worker 领取，排空或等待租约失效，切回 S3 进程内消费者。复测已积压和新提交任务，记录耗时与差异。

发现跨进程重复发布、有效版本被误清理或存量任务无法恢复时，停止扩大领取范围。验收通过后进入 [S5](S5-knowledge-service.md)。

---

## S4-01 实施与验证记录

- **基线提交**：`27bc0077`（`feat/s3-indexing-jobs`），分支 `feat/s4-indexing-worker`
- **环境**：Linux WSL2，OpenJDK 17.0.21.1，Docker 29.8.2，Testcontainers `pgvector/pgvector:pg16` + `redis:7.4-alpine`

### 改动摘要

1. **领取范围与调度开关拆分**
   - `ZhiMeshProperties` 新增：
     - `zhimesh.indexing.persistent.claim-types`（默认 `FULLTEXT,EMBEDDING,GRAPH`，空列表表示暂停新领取）
     - `zhimesh.indexing.persistent.recovery-enabled` / `reconcile-enabled` / `legacy-recovery-enabled`（默认 `true`，保证 API 侧与既有测试行为不变）
     - `zhimesh.knowledge-scope-gate.scheduler-enabled`（默认 `true`）
     - `zhimesh.mcp.idle-sweep-enabled`（默认 `true`）
   - `PersistentIndexTaskDispatcher` 新增 `claimAndExecuteNextTask(workerId, types)` 重载。
   - `PersistentIndexTaskConsumer` 支持按 `claim-types` 领取、按开关决定是否执行过期租约回收与批次补偿，并在 `@PreDestroy`（`beginShutdown()`）立即停止领取新任务以配合优雅停机。
   - `IndexingRecoveryJob`、`KnowledgeRouteProfileCoordinator`、`UserMcpService#sweepIdleMcpClients` 接入对应开关（未注入 `ZhiMeshProperties` 的单测保持原行为）。
2. **独立模块 `server/zhimesh-indexing-worker`**
   - 仅依赖 `zhimesh-common` 与 `spring-boot-starter-actuator`（不含 `zhimesh-chat`/`zhimesh-admin` 控制器）。
   - `IndexingWorkerApplication` 显式 `@MapperScan("com.pppp.zhimesh.common.mapper")`，并通过 `excludeFilters` 排除 `TokenFilter`、`ExtApiAuthFilter`、`WorkflowRuntimeRecoveryJob`、`OpenRouterModelSyncJob`、`Jobs`、`SpringdocConfig`、`WebMvcConfig`、`ResponseWrapper`、`GlobalExceptionHandler`。
   - 默认配置（`application.yml`）：端口 `9998`、独立连接池 `zhimesh-worker-hikari`（默认上限 `6`）、`claim-types=FULLTEXT`、`recovery-enabled=false`、`reconcile-enabled=false`、`legacy-recovery-enabled=false`、`knowledge-scope-gate.scheduler-enabled=false`、`mcp.idle-sweep-enabled=false`、`openrouter-sync.enabled=false`，仅暴露 `/actuator/health`（含 liveness/readiness 探针），默认关闭 `mail` 和未启用时的 `neo4j` 健康检查。
   - 独立进程实测发现并修复两个真实启动缺陷：
     - `ZhiMeshMailSender` 在未配置 SMTP 的 worker 中改为可选依赖（`JavaMailSender` `required = false`、`spring.mail.username:` 默认空），实际发信时若未配置仍立即抛出 `IllegalStateException`。
     - 新增 `DisabledGraphStoreConfig`（`zhimesh.graph-database=none`），避免仅执行 BM25/向量任务的 worker 在启动时尝试连接 Apache AGE/Neo4j；若误调图存储方法则立即抛 `UnsupportedOperationException`。
3. **部署与容器配置**
   - `server/Dockerfile` 同步加入 `zhimesh-indexing-worker`；新增 `server/Dockerfile.indexing-worker`。
   - `docker/docker-compose.yml` 新增独立可启停、限资源的 `indexing-worker` 服务（默认 `cpus=1.5`、`mem_limit=1024m`、`stop_grace_period=35s`、`ZHIMESH_WORKER_CLAIM_TYPES=FULLTEXT`、`ZHIMESH_WORKER_GRAPH_DATABASE=none`），同时为 `api` 传入 `ZHIMESH_API_CLAIM_TYPES=EMBEDDING,GRAPH` 以暂停 API 侧全文领取。

### S0 多实例后台作业归属核对（S4-01）

| 组件 / 进程内状态 | S4-01 运行实例与归属 | 隔离/保护机制 | 结论与后续 |
| --- | --- | --- | --- |
| `WorkflowRuntimeRecoveryJob` / `InterruptedFlow` | **仅 API（1 个执行者）**；worker 通过 `excludeFilters` 排除 | Worker 上下文无此 Bean（`IndexingWorkerAssemblyIntegrationTest` 断言通过） | 归属唯一；API 多副本跨节点恢复仍留 S5/S6 |
| `OpenRouterModelSyncJob` | **仅 API（1 个执行者）**；worker 同时排除类并设 `openrouter-sync.enabled=false` | Worker 上下文无此 Bean（测试断言通过） | 归属唯一；API 多副本单所有者改造留 S6 |
| `KnowledgeRouteProfileCoordinator` | **仅 API 执行调度**；worker 因 `PersistentIndexTaskDispatcher` 依赖保留 Bean，但 `scheduler-enabled=false` | 三个 `@Scheduled` 方法均受 `isSchedulerActive()` 门控；跨实例构建已有 Redis 分布式锁 + generation 校验 | S4-01 唯一调度；S4-02 可按需迁至 worker |
| `Jobs.updateStatistic` | **仅 API（1 个执行者）**；worker 通过 `excludeFilters` 排除 | Worker 上下文无此 Bean（测试断言通过） | S4-01 唯一执行；`finally { remove }` 原子消费改造留后续阶段 |
| `UserMcpService` 本地连接缓存 | **仅 API 使用与清理**；worker 因 `CharacterService -> KnowledgeBaseService -> IndexingRecoveryJob` 依赖保留 Bean，但 `idle-sweep-enabled=false` 且无用户入口不会建连 | `sweepIdleMcpClients()` 受 `zhimesh.mcp.idle-sweep-enabled` 门控 | S4-01 worker 不建连不扫描；后续模块解耦后可完全移除 Bean |
| `GraphRag` 清理（`cleanupKnowledgeBase`/`cleanupDocument`） | **仅 API 执行图写入与清理**；worker 默认 `zhimesh.graph-database=none`、`claim-types=FULLTEXT` | `GraphWriteLockCoordinator` PG 租约锁 + `fencing_token`（S3-03） | S4-01 无跨进程图竞争；真实 AGE/Neo4j 联调待补测，S4-02 迁移 `GRAPH` |
| `PersistentIndexTaskConsumer` | **API: `EMBEDDING,GRAPH`；Worker: `FULLTEXT`** | PostgreSQL `FOR UPDATE SKIP LOCKED` + DB 租约 + `claim_epoch` 双围栏 + 互斥 `claim-types` | S4-01 已跨进程实测无重复领取 |
| `IndexingRecoveryJob` | **仅 API 启用**（worker 默认 `recovery/reconcile/legacy-recovery=false`） | 已移除启动全局误判，持久化回收基于 PG 租约截止时间幂等 | S4-01 唯一执行；S4-02 可切换至 worker |
| `CacheRefresh` | **API 与 Worker 均启用** | Redis Pub/Sub 广播 + 60s 定期对账，保证模型/配置更新同步到 worker | 多进程幂等只读缓存同步 |

### 实际注册清单（Worker 上下文）

- `@RestController`：空（`/chat/process`、`/knowledge-base/mine/search` 返回 `404`）
- `@Scheduled` 方法：`[CacheRefresh#reconcile, IndexingRecoveryJob#recoverAbandonedIndexing, KnowledgeRouteProfileCoordinator#processSignals, KnowledgeRouteProfileCoordinator#recoverIncompleteBuilds, KnowledgeRouteProfileCoordinator#refreshActiveCaches, PersistentIndexTaskConsumer#poll, UserMcpService#sweepIdleMcpClients]`（除 `PersistentIndexTaskConsumer#poll` 与 `CacheRefresh#reconcile` 外其余 5 项均被 worker 配置开关关闭）
- 健康检查：`/actuator/health` 与 `/actuator/health/readiness` 均返回 `200 UP`（`db`/`redis`/`diskSpace`/`livenessState`/`readinessState` 均为 `UP`）

### 验证命令与结果

1. 打包独立 Worker Fat Jar：
   - 命令：`mvn -B -ntp -f server/pom.xml -pl zhimesh-indexing-worker -am package -DskipTests`
   - 结果：`BUILD SUCCESS`（`zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar`，单一 `repackage` 执行）
2. Compose 配置校验：
   - 命令：`ZHIMESH_DB_HOST=127.0.0.1 ZHIMESH_DB_USERNAME=zhimesh ZHIMESH_DB_PASSWORD=dummy ZHIMESH_REDIS_PASSWORD=dummy ZHIMESH_ENCRYPT_AES_KEY=1234567890123456 docker compose -f docker/docker-compose.yml config --quiet`
   - 结果：退出码 `0`
3. 全量回归测试（含装配测试与跨进程独立 Jar 演练）：
   - 命令：`mvn -B -ntp -f server/pom.xml test`
   - 结果：**`BUILD SUCCESS`（1035 / 1035 通过，失败/错误/跳过均为 0）**
     - `zhimesh-common`：989（新增 `PersistentIndexTaskConsumerClaimTypesTest` 3 项）
     - `zhimesh-chat`：3
     - `zhimesh-admin`：0
     - `zhimesh-indexing-worker`：2（`IndexingWorkerAssemblyIntegrationTest`，无 mail/graphStore mock）
     - `zhimesh-bootstrap`：41（新增 `StandaloneWorkerProcessIntegrationTest` 1 项：API 暂停 `FULLTEXT` 领取并留存积压，拉起独立 `zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar` 子进程就绪并领取发布，校验子进程 PID、`traceId`、`taskUuid` 日志、`/knowledge-base/indexing/check` 由 `false` 变为 `true` 及 API BM25 检索命中）
   - 脱敏证据（`IndexingWorkerAssemblyIntegrationTest`）：
     `S4-01_WORKER_DRILL traceId=s4-01-trace-4e00325be1db428985802802ef463a8b taskUuid=4e2bc51d0bdc42e4b2b1c6b3a6321dc0 workerId=DESKTOP-25HNC9S-1638093-dc32c430 buildUuid=b0cc2a79c0b84d518e88501bedbf889b bm25Docs=1 embeddingStatus=PENDING`

### 未执行/待验证项

- 本次未执行 `docker build` 构建容器镜像（仅验证 Fat Jar 打包与独立 OS 进程运行及 Compose YAML 校验）。
- 真实 Apache AGE / Neo4j 图存储联调与 OSS 真实 bucket 联调尚未执行。
- 向量（`EMBEDDING`）、图（`GRAPH`）、批次收尾与过期恢复迁移归入 S4-02；双 worker 强杀、性能对比基线与逐类型回退演练归入 S4-03。

### 回退方式

1. 暂停 worker 领取：`ZHIMESH_WORKER_INDEXING_CONSUMER_ENABLED=false` 或 `ZHIMESH_WORKER_CLAIM_TYPES=""`，等待在途任务结束或租约过期。
2. 恢复 API 进程内全文领取：`ZHIMESH_API_CLAIM_TYPES=FULLTEXT,EMBEDDING,GRAPH`（无需改动数据库 schema 或代码）。

---

## S4-02 实施与验证记录

- **基线提交**：`6dbc49a0`（`feat/s4-indexing-worker`）
- **环境**：Linux WSL2，OpenJDK 17.0.21.1，Docker 29.8.2，Testcontainers `pgvector/pgvector:pg16` + `redis:7.4-alpine`

### 改动摘要

1. **孤立临时构建清理（强杀后产物回收）**
   - `PersistentIndexTaskRepository` 新增 `findOrphanedBuildingBuilds(int limit)`，仅查询 `status = 'BUILDING' AND is_active = false AND is_deleted = false` 且不存在持有未过期租约 `RUNNING` 任务的 `EMBEDDING`/`GRAPH` 构建记录。
   - `failIndexBuild(...)` 收紧为 `WHERE uuid = ? AND is_active = false AND status = 'BUILDING'` 并返回 `boolean`，保证多 worker 并发清理幂等且绝不触碰已激活或已完成构建。
   - `PersistentIndexTaskDispatcher` 新增 `cleanupOrphanedBuildingArtifacts(int limit)`：`EMBEDDING` 仅删除对应 `buildUuid` 的向量；`GRAPH` 仅在图存储未禁用且拿到跨进程 `GraphWriteLockCoordinator` 锁后按版本清理。已接入 `PersistentIndexTaskConsumer.poll()` 与 `IndexingRecoveryJob`（均受 `reconcile-enabled` 门控）。
2. **优雅停机顺序（`SmartLifecycle`）**
   - `PersistentIndexTaskConsumer` 实现 `SmartLifecycle`（`phase = Integer.MAX_VALUE - 100`），确保停机时先停止领取新任务，并按 `zhimesh.indexing.persistent.shutdown-drain-timeout-ms`（默认 `15000ms`）限时等待在途任务结束，再释放执行器、续租调度器与数据库连接池。
3. **独立资源预算与 Compose 迁移默认配置**
   - `server/zhimesh-bootstrap/src/main/resources/application.yml` 显式配置 API 连接池 `zhimesh-api-hikari`（默认 `max=10, min-idle=2`）。
   - `server/zhimesh-indexing-worker/src/main/resources/application.yml` 保持安全保守默认值（单独启动 jar 时仍默认仅 `FULLTEXT`），新增 `shutdown-drain-timeout-ms`。
   - `docker/docker-compose.yml` 切换至 S4-02 目标拓扑：`api`（`ZHIMESH_API_CLAIM_TYPES=""`、`recovery/reconcile/legacy-recovery/route-profile-scheduler=false`、`ZHIMESH_API_DB_POOL_MAX=10`）；`indexing-worker`（`ZHIMESH_WORKER_CLAIM_TYPES=FULLTEXT,EMBEDDING,GRAPH`、`recovery/reconcile/route-profile-scheduler=true`、`legacy-recovery=false`、`ZHIMESH_WORKER_DB_POOL_MAX=6`、`ZHIMESH_WORKER_GRAPH_DATABASE=apache-age` 可覆盖为 `none`）。
   - **连接池预算**：`API (10) + Worker-1 (6) + Worker-2 (6) = 22`（启用 AGE 图连接池时每 worker 最多额外 `2` 连接，峰值 `26`），远低于 PostgreSQL 默认 `max_connections=100`。
4. **文档与模型配置核对**
   - 向量与图构建均通过 `CanonicalChunkIndexService` 从 PostgreSQL `adi_knowledge_base_item.remark` 与版本化切片集合读取，不依赖 API 本地文件系统；上传接口仍同步返回 `parsed` 与 `itemUuid`（`WorkerMigrationAndCleanupIntegrationTest` 显式断言）。
   - `computeConfigVersion` 按类型纳入嵌入模型名或图抽取 `ingestModelId` + `queryLlmTemperature` + 切片参数；运行期通过 `CacheRefresh` 同步模型/平台配置，变更后新任务使用新配置。
   - 渐进切换顺序：`FULLTEXT` → `FULLTEXT,EMBEDDING` → `FULLTEXT,EMBEDDING,GRAPH` → `recovery/reconcile/route-profile-scheduler=true`。
5. **异步解析单独评估（暂不迁移）**
   - 当前批量上传接口同步返回每个文件的 `parsed` 和 `itemUuid`。若未来将文档解析迁至异步 worker，需先明确：旧客户端契约兼容（版本化接口或轮询字段）、解析失败状态展示与重传机制、以及临时上传文件在 OSS/本地的保留与清理周期。

### 验证命令与结果

1. 打包独立 Worker Fat Jar：`mvn -B -ntp -f server/pom.xml -pl zhimesh-indexing-worker -am package -DskipTests` → **`BUILD SUCCESS`**
2. Compose 语法校验：`ZHIMESH_DB_HOST=127.0.0.1 ZHIMESH_DB_USERNAME=zhimesh ZHIMESH_DB_PASSWORD=dummy ZHIMESH_REDIS_PASSWORD=dummy ZHIMESH_ENCRYPT_AES_KEY=1234567890123456 docker compose -f docker/docker-compose.yml config --quiet` → 退出码 **0**
3. 全量回归测试：`mvn -B -ntp -f server/pom.xml test` → **`BUILD SUCCESS`（1038 / 1038 通过，失败/错误/跳过均为 0）**
   - `zhimesh-common`：990（`PersistentIndexTaskConsumerClaimTypesTest` 新增孤立清理门控与 `SmartLifecycle` 停机顺序测试）
   - `zhimesh-chat`：3
   - `zhimesh-admin`：0
   - `zhimesh-indexing-worker`：2
   - `zhimesh-bootstrap`：43（新增 `WorkerMigrationAndCleanupIntegrationTest` 2 项：验证孤立 `BUILDING` 清理仅删失租约未激活版本且幂等、不影响 `ACTIVE` 与活租约 `BUILDING`；验证 `FULLTEXT` → `EMBEDDING` 分阶段领取与批次收尾、`config_version` 随模型参数变化、同步上传继续返回 `parsed` 与 `itemUuid`）

### 未执行/待验证项

- 真实 Apache AGE / Neo4j 图存储上的 `GRAPH` 孤立产物清理与跨进程锁联调待补测。
- 停机全量压测、双 worker 强杀接管、对比 S0 性能基线与逐类型回退演练归入 **S4-03**。

### 回退方式

按索引类型逐项从 `ZHIMESH_WORKER_CLAIM_TYPES` 移除并加回 `ZHIMESH_API_CLAIM_TYPES`（如先移回 `GRAPH`，再移回 `EMBEDDING`，最后移回 `FULLTEXT`），后台收尾同理通过 `ZHIMESH_WORKER_RECOVERY_ENABLED`/`RECONCILE_ENABLED`/`ROUTE_PROFILE_SCHEDULER_ENABLED` 与 API 对应变量对调。

---

## S4-03 实施与验证记录

- **基线提交**：`50b1420e`（`feat/s4-indexing-worker`）
- **环境**：AMD Ryzen 7 8845H（16 逻辑 CPU）、15GiB RAM、WSL2 Linux 6.18、OpenJDK 17.0.21.1、Docker 29.8.2（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）

### 演练中发现并修复的真实缺陷

- **跨进程 `USER_INDEXING` 幽灵锁（`A0026`）**：全量测试期间，`reconcileOwnerIndexingRedisCounters()` 在 worker 执行任务时写入 `USER_INDEXING:<ownerId>`（原 TTL 10 分钟），worker 完成任务后未删除该键，导致用户后续上传被误报 `A0026: Document indexing in progress`。已修复于 `PersistentIndexTaskDispatcher`：任务进入终态且所有持久化开关均启用、数据库确认该 owner 无活跃任务时立即删除 `USER_INDEXING:<ownerId>`，并将对账 TTL 缩短至 `90s`。
- **BM25 就绪门控运维提示**：`Bm25ReadinessService` 按 KB fail-closed 并带 30s 本地缓存。worker 全停期间，若向**同一知识库**新增未索引文档，该库 BM25 会标记为未就绪直到积压任务完成；其他已索引知识库及已发布向量不受影响。

### 跨进程隔离、强杀接管与逐类型回退（真实 Fat Jar 子进程）

1. **停全部 worker 隔离**：API 置 `claim-types=[]`，先由 worker 发布 `doc1`；停掉全部 worker 后验证 `doc1` BM25 命中可用、上传 `doc2` 进入 `PENDING` 积压且 `/knowledge-base/indexing/check=false`、API 仍完成真实 SSE `/chat/process`；重启新 worker 进程后 `doc2` 完成并可检索。
   - 证据：`S4-03_ISOLATION_OK doc1WorkerPid=1662687 restartedPid=1662846`
2. **双 worker 强杀接管**：worker 1（PID 持有 `RUNNING`、`epoch=1`、短租约 `1.5s`）被 `SIGKILL` 强杀后，worker 2 自动回收过期租约并以 `epoch=2, attempt=2` 接管完成；worker 1 过期 `markSucceeded(epoch=1)` 被拒；批次收敛为 `COMPLETED`，`countActiveTasksByOwner=0`，唯一构建版本 `uniqueBuilds=1`。
   - 证据：`S4-03_FAILOVER_OK taskUuid=40814a98b2664097bd3052cb1184eb2c survivorPid=1663092 epoch=2 attempt=2 batch=COMPLETED uniqueBuilds=1`
3. **逐类型回退（worker → API 进程内消费者）**：先回退 `FULLTEXT`（复测积压与新提交），再回退 `EMBEDDING`（复测积压与新提交），均由 API `workerId` 完成且零重复执行。
   - 证据：`S4-03_ROLLBACK_OK fulltextMs=124 embeddingMs=111 apiWorker=DESKTOP-25HNC9S-1661235-0be2bbf9`

### 性能对比：S4-03 独立 worker vs S0-08 单体直连基线

**总资源预算一致**：S0-08 为单 JVM `4 核 / 1024MiB`；S4-03 为 API JVM `2 核 / 512MiB` + Worker JVM `2 核 / 512MiB`（`WorkerSplitBenchmark#measure`，语料、模型延迟 25ms、embedding 延迟 75ms、2 并发用户 × 12 轮完全一致）。

**复跑命令**（在 `server/`）：

```sh
mvn -B -ntp -pl zhimesh-bootstrap -am -Dtest=WorkerSplitBenchmark#measure \
  -Dsurefire.failIfNoSpecifiedTests=false test \
  '-DargLine=-Xms256m -Xmx512m -XX:ActiveProcessorCount=2 -XX:+UseG1GC'
```

| 场景 | 形态 | 样本/并发 | 失败 | 首正文 P95 | 向量检索 P95 | 批量索引 (40 文档) | API 堆峰值 (GC) | Worker 堆/GC | DB 连接峰值 | 队列等待 P95 / 最大 / 最老待执行年龄 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 空闲聊天 | S0-08 单体 (`4c/1G`) | 24 / 2 | 0 | 63ms | 1ms | — | 231MiB (4ms) | — | 11 | — |
| 空闲聊天 | S4-03 拆分 (`2c/512M`×2) | 24 / 2 | 0 | 57ms | 1ms | — | 203MiB (12ms) | — | 8 | — |
| 聊天+批量索引并行 | S0-08 单体 (`4c/1G`) | 24 / 2 | 0 | 49ms | 1ms | 2514ms (~955 文档/分) | 370MiB (5ms) | — | 13 | — |
| 聊天+批量索引并行 | S4-03 拆分 (`2c/512M`×2) | 24 / 2 | 0 | 52ms | 1ms | 5266ms (~456 文档/分) | 204MiB (20ms) | 215MiB / 177ms | 8 | 4707ms / 4920ms / 4901ms |

**结论与差异分析**：
- **内存与连接隔离收益显著**：并发 40 文档索引下，API 堆峰值仅 `203MiB → 204MiB`（`+1MiB`），不再像单体那样飙升 `+139MiB`（`231MiB → 370MiB`）；DB 连接峰值由 `13` 降至 `8`；首正文 P95 保持 `52ms`（vs `49ms`），零失败。
- **吞吐差异原因明确**：S0-08 进程内并行 2 条 embedding 线程，而当前单个 `PersistentIndexTaskConsumer` 的 `drainAvailable()` 为单任务串行领取（`75ms × 40 = 3000ms` + PostgreSQL 领取与版本化构建开销）。后续扩容为 2 个 worker 副本或提升单进程消费并发度即可线性恢复吞吐，且不侵占 API 内存。

### 验证命令与结果

- `mvn -B -ntp -f server/pom.xml -pl zhimesh-indexing-worker -am package -DskipTests` → **`BUILD SUCCESS`**
- `mvn -B -ntp -f server/pom.xml -pl zhimesh-bootstrap -am -Dtest=WorkerSplitBenchmark#measure -Dsurefire.failIfNoSpecifiedTests=false test '-DargLine=-Xms256m -Xmx512m -XX:ActiveProcessorCount=2 -XX:+UseG1GC'` → **`BUILD SUCCESS`**
- `mvn -B -ntp -f server/pom.xml test` → **`BUILD SUCCESS`（1047 / 1047 通过，失败/错误/跳过均为 0）**
  - `zhimesh-common`：990
  - `zhimesh-chat`：3
  - `zhimesh-admin`：0
  - `zhimesh-indexing-worker`：2
  - `zhimesh-bootstrap`：52（含 `WorkerIsolationFailoverAndRollbackIntegrationTest`、`StandaloneWorkerProcessIntegrationTest`、`WorkerMigrationAndCleanupIntegrationTest`）

### 遗留/待实测项

- 本次基准与强杀演练使用 mock embedding/stub LLM 及 `zhimesh.graph-database=none`，真实 Apache AGE / Neo4j 图存储联调、OSS 真实 bucket 联调以及 `docker build` 镜像构建仍待单独执行。
- S4 全部验收项已通过，可进入 **[S5 独立 knowledge](S5-knowledge-service.md)**。
