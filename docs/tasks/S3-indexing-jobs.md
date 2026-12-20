# S3 持久化索引任务与故障恢复

前置为 [S2](S2-module-boundaries.md)。在单体内先用 PostgreSQL 跑通任务领取和恢复，再由 [S4](S4-indexing-worker.md) 迁移执行进程。本阶段允许新增向后兼容的迁移，先在空库与已有数据副本上验证。

## S3-01 从一个 BM25 任务开始

1. 对照 `adi_knowledge_base_chunk_set`、`adi_knowledge_base_index_build` 和 `Bm25IndexService`。已有记录继续描述切片与构建产物。增加持久化任务记录，描述谁在执行、何时可重试、任务属于哪个批次。同步增量脚本、全量 DDL 和结构校验。
2. 先接入手动触发的单文档全文索引。记录任务 ID、批次、库和文档、目标版本、索引类型、配置版本、发起主体、traceId、尝试次数、可领取时间、租约、领取代次和脱敏错误。以文档、目标版本、类型和配置去重活动任务。显式重建分配新代次，重复提交同一次请求返回已有结果。
3. 在同一个数据库事务内写入索引意图与相关业务状态，提交后才确认已入队。批量上传沿用逐文件解析和独立的入队结果，入队失败的已解析文档可手动重试。进程内消费者通过同一任务表执行，单项任务只由一个调度路径提交。

- [x] 提交前回滚看不到任务。提交后、执行前退出进程，重启仍能领取。并发重复提交只产生一次有效发布，原有 BM25 引用可查询。

## S3-02 领取、续租与恢复

依赖 S3-01。使用短事务和 `FOR UPDATE SKIP LOCKED` 领取到期任务，写入执行者、数据库时间计算的租约截止时间和递增领取代次。事务外执行模型或存储调用。续租、更新进度、完成及失败均校验当前代次与租约。

| 原状态 | 触发条件 | 目标状态 |
| --- | --- | --- |
| 待执行 / 等待重试 | 到达可领取时间，领取成功 | 执行中 |
| 执行中 | 结果发布与状态提交成功 | 成功 |
| 执行中 | 暂时失败或租约过期，仍有预算 | 等待重试，退避后领取 |
| 执行中 | 永久错误或耗尽预算 | 失败，保留原因 |
| 任一未终结状态 | 文档删除、目标版本过期或取消 | 已取消，阻止迟到发布 |

- [x] A 正在续租时启动 B，B 保留 A 的状态。暂停 A 至租约失效，B 接管并完成，再恢复 A，验证 A 的迟到写入被拒绝。
- [x] 替换 `IndexingRecoveryJob` 启动时按全局时间将 DOING 改为 FAIL 的逻辑。旧版无租约任务先停止旧提交、排空并核对遗留状态，再显式补录或重排。滚动启动时验证旧恢复器已退出。S0 已在 `CacheIntegrationTest` 复现该误判（A 写入 `graphical_status=2`，B 启动后改为 `4`）；修复时同步调整该测试的预期。

## S3-03 依次迁移向量、图和批次

依赖 S3-02。每种索引独立验证后切换，再迁移批量入口。

1. 发布前重读文档、目标版本和任务代次。数据库内将有效构建切换和任务完成放在同一事务。对向量、图等外部写入使用独立版本标识，读取只选择已发布版本。过期任务只能清理自己的临时产物。
2. 覆盖删除、重建、编辑和转移与运行中任务的竞争。图谱全库清理和单文档增量构建互斥，跨进程保护替代仅在 JVM 内有效的信号量（见 [S0 多实例风险清单](S0-safety-net.md)）。验证真实测试图存储的发布与清理。
3. 持久化批次提交结束和各子任务终态，补偿中断的批次收尾。沿用库所有者维度的并发规则，路由画像按目标代次触发一次有效刷新。Redis 计数可从持久状态恢复。

- [x] 外部写入后、发布前强制退出并重试，最终只读到一个有效版本。失败或取消后可再次索引。旧任务无法删除新产物或覆盖新状态。
- [x] 批量部分失败、多个团队成员同时提交、全文与图索引混合构建均有回归记录，已成功任务可查询。

## 验收与回退

在 `server/` 跑 `mvn test`，另记录双执行者故障演练的任务 ID、每次领取代次、时间线、最终有效构建和残留清理结果。回退时暂停新提交与领取，等待在途任务结束或租约失效，核对未完成清单，按类型恢复旧调度并补交未完成项。保留新增表和已发布版本供核对。若旧调度无法识别新产物，暂停切换，先验证兼容读取。

## S3-01 实施与验证记录

- **基线版本**：`39572d5a`（分支 `feat/s3-indexing-jobs`，切自 S2-04 验收点 `feat/s2-module-boundaries`）
- **环境**：Linux、OpenJDK 17.0.21.1、Docker（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）
- **核心改动**：
  - **数据库增量迁移、全量 DDL 与校验**：新增 `server/db_migration/049_add_indexing_task_schema.sql`，同步 `all_ddl.sql` 与 `verify_schema.sql`，引入 `adi_knowledge_base_index_batch`（批次与路由画像收尾账目）与 `adi_knowledge_base_index_task`（持久化任务表，记录任务 ID、批次、库/文档、目标版本、显式重建代次 `rebuild_generation`、索引类型、配置版本、发起主体、traceId、尝试次数、可领取时间、DB 时间租约、递增领取代次 `claim_epoch` 及脱敏错误），建立活动任务去重部分唯一索引 `uk_kb_index_task_active_dedup(kb_item_uuid, target_version, index_type, config_version) WHERE status IN ('PENDING','RUNNING','RETRY_WAIT')` 与请求幂等唯一索引 `uk_kb_index_task_idempotency`。
  - **持久化仓库、分发器与进程内消费者**：在 `com.pppp.zhimesh.common.knowledge.indexing.persistent` 新增 `PersistentIndexTaskRepository`（`ON CONFLICT DO NOTHING` 去重、`FOR UPDATE SKIP LOCKED` + PostgreSQL `CURRENT_TIMESTAMP + make_interval` 领取、`(uuid, worker_id, claim_epoch)` 围栏更新与批次终态对账）、`PersistentIndexTaskDispatcher`（同事务写入批次/任务/业务状态意图并在 `afterCommit` 唤醒消费者；事务外执行 canonical chunk + `Bm25IndexService.rebuild`，并在单事务内按 `claim_epoch` 围栏激活构建、置 `fulltext_status=DONE` 与对账批次）、`PersistentIndexTaskConsumer`（`@Scheduled` 轮询 + 提交后即时唤醒，支持 `zhimesh.indexing.persistent.consumer-enabled` 启停）。
  - **单调度路径收口**：在 `LocalIndexingTaskPort.submitItems` 中将手动触发的单文档全文索引（`itemUuids.size()==1` 且仅含 `fulltext`）独占路由至 `PersistentIndexTaskDispatcher.enqueueManualFulltextTask`（不再进入旧 `KnowledgeBaseItemService.checkAndIndexing`）；`isOwnerIndexing` 与进度检查同时纳入持久化活动任务。新增可回退开关 `zhimesh.indexing.persistent.bm25-single-doc-enabled`（默认 `true`）。
- **验证命令与结果**：
  1. S3-01 单元测试：`mvn -pl zhimesh-common -Dtest=PersistentIndexTaskRoutingTest,LocalIndexingTaskPortTest test` → **8/8 通过**（验证单文档全文独占持久化路径、回退开关切回旧调度、错误脱敏与截断）。
  2. S3-01 持久化 BM25 集成测试：`mvn -pl zhimesh-bootstrap -am -Dtest=PersistentBm25IndexingIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` → **4/4 通过**（16.89s），实测覆盖：
     - `049_add_indexing_task_schema.sql` 重复执行幂等及新增表/索引校验；
     - 提交前回滚：任务表 0 行、批次表 0 行、`fulltext_status` 与 `route_profile_generation` 均未变化；
     - 提交后停用消费者模拟执行前退出进程：任务持久保留为 `PENDING`（含 `trace_id`/`requested_by_user_id`/`target_version`/`config_version`），重启由新 worker 领取（`claim_epoch=1`、`attempt=1`）并完成 BM25 发布，`KnowledgeRetrievalPort` BM25 检索命中且返回 BM25 引用；
     - 6 线程并发重复提交：全部返回同一 `taskUuid`、仅生成 1 条活动任务与 1 个 ACTIVE `FULLTEXT` 构建；相同 `idempotencyKey` 返回已有任务；完成后显式重建分配 `rebuild_generation=2/3`。
  3. 全量回归：`mvn -B -ntp -f server/pom.xml test` → **1023/1023 通过**（0 失败/错误/跳过，1m02s；`zhimesh-common` 986、`zhimesh-chat` 3、`zhimesh-admin` 0、`zhimesh-bootstrap` 34）。
- **遗留问题与下一步**：
  - 下一步进入 **S3-02（领取、续租与双执行者故障恢复，替换 `IndexingRecoveryJob` 全局超时误判并更新 `CacheIntegrationTest`）**，随后进入 **S3-03（依次迁移向量、图和批次）**。
- **回退方式**：将 `zhimesh.indexing.persistent.bm25-single-doc-enabled=false` 即可将新提交切回旧调度（保留消费者排空在途持久化任务），或按提交逆序 `git revert`；保留新增表与已发布 BM25 构建供核对。

## S3-02 实施与验证记录

- **基线版本**：`ffec462d`（分支 `feat/s3-indexing-jobs`，S3-01 提交）
- **环境**：Linux、OpenJDK 17.0.21.1、Docker（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）
- **核心改动**：
  - **代次 + 租约双围栏**：在 `PersistentIndexTaskRepository` 中对 `renewLease`、`markSucceeded`、`markRetryWait`、`markFailed`、`markCancelled` 全部追加数据库时间条件 `AND lease_expires_at > CURRENT_TIMESTAMP` 与 `AND worker_id = ? AND claim_epoch = ?`；新增 `recoverExpiredLeases`（`FOR UPDATE SKIP LOCKED` 扫描 `RUNNING` 且 `lease_expires_at <= CURRENT_TIMESTAMP` 的任务：仍有预算转 `RETRY_WAIT` 并按指数退避延后 `available_at`，耗尽预算转终态 `FAILED` 并置文档 `FAIL`/对账批次）及非终结取消接口 `cancelActiveTasksForItem` / `cancelActiveTasksForKnowledgeBase`。
  - **执行期自动续租与编辑/删除取消**：在 `PersistentIndexTaskDispatcher` 接入 `lockRenewScheduler` 执行后台租约心跳（`zhimesh.indexing.persistent.lease-renew-interval-ms`），发布前检查租约是否丢失并在事务内受 `claim_epoch + lease` 围栏保护；`PersistentIndexTaskConsumer.poll()` 在领取前先扫描过期租约；在 `KnowledgeBaseItemService.saveOrUpdate`（正文变更）、`KnowledgeBaseItemService.softDelete` 与 `KnowledgeBaseService.softDelete` 中联动取消所有未终结任务以阻止迟到发布。
  - **替换 `IndexingRecoveryJob` 启动全局误判并修正 `CacheIntegrationTest`**：移除 `IndexingRecoveryJob` 在 `ApplicationReadyEvent` 时调用 `failGraphIndexingStartedBefore(LocalDateTime.now())` 按全局时间盲目将 `DOING` 置 `FAIL` 的逻辑，改为仅回收已过期的持久化租约任务（`recoverExpiredLeasesOnStartup()`）；同步更新 `IndexingRecoveryJobTest` 与两进程集成测试 `CacheIntegrationTest`（进程 A 写入 `graphical_status=2`，进程 B 启动后保留 `status=2`）。
- **双执行者故障演练脱敏证据（`PersistentLeaseRecoveryIntegrationTest` + `CacheIntegrationTest`）**：
  - **任务 ID**：`c43b8b70e49a4d92b7613caf890a6efc`
  - **时间线与领取代次**：
    1. `2026-12-20T06:52:47.708Z`：`worker-A` 领取任务，`claim_epoch=1`、`attempt=1`；A 续租期间 `worker-B` 扫描过期租约返回 `0`、尝试领取返回空，A 状态保持 `RUNNING`。
    2. `2026-12-20T06:52:48.744Z`：A 暂停至 DB 租约到期，`worker-B` 回收过期租约，任务 `RUNNING -> RETRY_WAIT`（`error_type=LEASE_EXPIRED`、`claim_epoch=1`）。
    3. `2026-12-20T06:52:49.118Z`：`worker-B` 接管领取，`claim_epoch=2`、`attempt=2`，发布最终有效 BM25 构建 `e149c0a6f0b04877be25e98a77fdcd27`，任务 `SUCCEEDED`、`fulltext_status=DONE`。
    4. 恢复暂停的 `worker-A`：A 的迟到续租（`epoch=1`）、迟到成功写入、迟到失败写入与 `executeClaimedFulltextTask` 均被围栏拒绝并回滚（日志 `Discarded stale persistent FULLTEXT task publish, epoch:1`），最终有效构建保持为 B 的 `e149c0a6f0b04877be25e98a77fdcd27`。
  - **预算耗尽与编辑取消**：`maxAttempts=1` 任务 `edd52ba3c70a42488c5b0584b5ad498a` 租约过期直接转 `FAILED`（`fulltext_status=FAIL`、批次 `FAILED`）；编辑文档正文立即将 `RUNNING` 任务置 `CANCELLED` 并阻断迟到发布。
  - **双 JVM 滚动启动不误判（`CacheIntegrationTest`）**：进程 A（PID `1541046`，`06:52:50.480Z`）写入 `item=f3d2810949e3462b809e856af11389c1` `status=2`；进程 B（PID `1541721`，`06:52:59.939Z`）启动就绪后仍保持 `status=2`。
- **验证命令与结果**：
  1. S3-02 单元测试：`mvn -pl zhimesh-common -Dtest=IndexingRecoveryJobTest,PersistentIndexTaskRoutingTest test` → **9/9 通过**。
  2. S3-02 双执行者与双 JVM 集成测试：`mvn -pl zhimesh-bootstrap -am -Dtest=PersistentLeaseRecoveryIntegrationTest,CacheIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` → **4/4 通过**（34.33s）。
  3. 全量回归：`mvn -B -ntp -f server/pom.xml test` → **1023/1023 通过**（0 失败/错误/跳过，1m05s；`zhimesh-common` 984、`zhimesh-chat` 3、`zhimesh-admin` 0、`zhimesh-bootstrap` 36）。
- **遗留问题与下一步**：
  - 下一步进入 **S3-03（依次迁移向量、图和批次：版本化外部产物发布与过期清理、跨进程全库图清理互斥、持久化批次与多成员并发回归）**。
- **回退方式**：按提交逆序 `git revert` 本提交（若需在滚动升级前排空旧无租约任务，先暂停新提交并等待在途旧任务完成后再切换），保留任务表与已发布构建供核对。

## S3-03 实施与验证记录

- **基线版本**：`ea882f44`（分支 `feat/s3-indexing-jobs`，S3-02 提交）
- **环境**：Linux、OpenJDK 17.0.21.1、Docker（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）、确定性 mock embedding 与 mock `kbGraphStore`
- **核心改动**：
  - **跨进程图写锁（替代 JVM 内信号量）**：新增 `server/db_migration/050_add_graph_write_lock.sql`，同步 `all_ddl.sql` 与 `verify_schema.sql`，建立 `adi_knowledge_base_graph_lock` 表与 `idx_kb_graph_lock_expiry`；实现 `GraphWriteLockCoordinator`（基于 PostgreSQL `CURRENT_TIMESTAMP` 租约与递增 `fencing_token`），在 `KnowledgeBaseItemService.cleanupKnowledgeBaseGraph`（`FULL_WIPE`）与持久化图任务执行（`DOC_BUILD`）之间强制跨进程互斥，并在锁繁忙时经 `deferClaimedTask` 无损退避重排（不消耗尝试预算）。
  - **外部产物独立版本标识与发布隔离**：
    - 在 `ZhiMeshConstant.MetadataKey` 新增 `INDEX_BUILD_UUID = "index_build_uuid"`；
    - 向量侧：在 `KnowledgeBaseEmbeddingMapper` / `IKnowledgeEmbeddingService`（`pgvector` 与 `neo4j`）新增按 `buildUuid` 与 `chunkSetUuid` 的定向清理方法；持久化 `EMBEDDING` 任务写入独立 `index_build_uuid` 与 `adi_knowledge_base_index_build(BUILDING)` 记录，发布前重读文档、目标版本与租约，原子切换 `ACTIVE` 并标记任务 `SUCCEEDED`；失败/过期/迟到任务仅清理自身 `buildUuid`，发布成功后 best-effort 清理旧版本。
    - 图谱侧：在 `KnowledgeBaseGraphSegmentService`、`KnowledgeBaseGraphElementSourceService` 与 `GraphRag` 新增 `cleanupDocumentVersion` / `cleanupDocumentExceptVersion`，仅清理当前版本或已淘汰版本（保留其他文档及其他版本共享的顶点/边并重聚合）。
    - 读取侧：新增 `PublishedIndexBuildLookup`，并在 `ZhiMeshEmbeddingStoreContentRetriever` 与 `GraphStoreContentRetriever` 中过滤未发布/过期版本（有未发布构建时自动 overfetch）；存量无版本标识的历史记录仅在对应文档尚未发布 S3 版本时保持兼容可见。
  - **统一批次迁移、收尾补偿与 Redis 计数自愈**：
    - `PersistentIndexTaskDispatcher` 统一支持 `FULLTEXT` / `EMBEDDING` / `GRAPH` 三类任务与 `enqueueBatch(...)`，`PersistentIndexTaskConsumer` 切换为消费全部三类任务；
    - 新增 `reconcileOpenBatches()`（补偿中断的 `OPEN` + `submission_finished=true` 批次收尾，路由画像信号最多触发一次）和 `reconcileOwnerIndexingRedisCounters()`（从 PostgreSQL 活动任务重建丢失的 `USER_INDEXING` 计数）；
    - `LocalIndexingTaskPort` 的 `submitKnowledgeBase` 与 `submitItems` 在开关开启（`zhimesh.indexing.persistent.embedding-enabled` / `graph-enabled` / `batch-enabled`，默认 `true`）时统一走持久化批次路径，保留团队并发提交的数据库级去重与可回退开关。
- **验证命令与结果**：
  1. S3-03 相关单元测试：`mvn -pl zhimesh-common -Dtest=LocalIndexingTaskPortTest,PersistentIndexTaskRoutingTest,IndexingRecoveryJobTest,KnowledgeBase*Test,GraphRag*Test,Bm25*Test test` → **173/173 通过**；`PublishedIndexBuildLookupTest` → **2/2 通过**。
  2. S3-03 集成测试：`mvn -pl zhimesh-bootstrap -am -Dtest=PersistentBatchAndArtifactVersioningIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` → **4/4 通过**（16.60s），覆盖：
     - `050_add_graph_write_lock.sql` 幂等执行及表/索引验证；
     - 向量未发布版本不可见：同时存在 `ACTIVE` `liveBuild` 与 `BUILDING` `staleBuild` 时，`KnowledgeRetrievalPort` 仅返回 `liveBuild`，旧任务清理仅删除 `staleBuild`；
     - 跨进程图写锁：`FULL_WIPE` 与 `DOC_BUILD` 互斥、无关库不阻塞、租约到期接管递增 `fencing_token`（1→2）、过期持有者无法续租或释放新锁；
     - 团队多成员并发提交（2 成员并发提交 2 文档 × 2 类型仅产生 4 条活动任务）、`USER_INDEXING` Redis 键丢失后从 PostgreSQL 恢复计数为 `4`、4 任务全部 `SUCCEEDED` 可查、混合 `FULLTEXT+GRAPH` 部分失败中断批次由 `reconcileOpenBatches()` 补偿收尾为 `PARTIAL_FAILED`、全库重建走持久化批次。
  3. 全量回归：`mvn -B -ntp -f server/pom.xml test` → **1029/1029 通过**（0 失败/错误/跳过，1m03s；`zhimesh-common` 986、`zhimesh-chat` 3、`zhimesh-admin` 0、`zhimesh-bootstrap` 40）。
- **遗留问题与下一步**：
  - `ApplicationIntegrationTest` 中 `kbGraphStore` 为 `@MockitoBean`，真实 Apache AGE / Neo4j 图存储上的发布与清理需在带图存储的测试环境（或 S4/S6 联调）中补充实测；
  - 下一步进入 **[S4 独立 indexing-worker](S4-indexing-worker.md)**（将 `PersistentIndexTaskConsumer` 与 `IndexingRecoveryJob` 拆出独立执行进程，验证停掉 worker 仍可聊天/入队、重启后积压完成）。
- **回退方式**：可通过 `zhimesh.indexing.persistent.batch-enabled=false`、`embedding-enabled=false`、`graph-enabled=false` 独立切回对应旧调度（保留消费者排空在途持久化任务），或按提交逆序 `git revert`；保留 `049`/`050` 新增表及已发布版本供核对。
