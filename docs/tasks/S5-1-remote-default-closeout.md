# S5.1 收口：默认 remote + 分 DB 账号

> 状态：C1-C5 已在分支 `feat/s5-1-remote-default` 完成本地收口与验证，尚未合并。合并前需通过 PR 复验 GitHub Actions。

## 背景与目标

S5 已把 knowledge 拆为独立进程，内部契约与 DB 最小权限角色（`051_split_service_db_roles.sql`）均已落地并有隔离测试。但默认部署仍是单体行为：

- `docker/docker-compose.yml` 中 `ZHIMESH_KNOWLEDGE_MODE` / `INDEXING_MODE` / `WRITE_MODE` 默认均为 `local`，core 本地执行知识库逻辑，knowledge 进程空转。
- 三个服务共用同一个 `ZHIMESH_DB_USERNAME`，051 只建了 NOLOGIN 组角色，最小权限在默认部署里没有生效。
- 收口前 `ExtApiService` 仍在 core 直连 `adi_knowledge_base`：`generateApiKey` 的 KNOWLEDGE 分支直接更新 `api_key`，`validateApiKey` 的 KNOWLEDGE 分支按 `api_key` 直查，`getKbOrThrow` 按 uuid 直查。core 账号一旦回收知识库表权限，这三处立即失效（S5 遗留边界记录已标注）。

目标：默认启动即真 2+1——core 经内部接口访问 knowledge、三服务各用最小权限登录账号；保留 flip 回 `local` 的回滚通道。完成后开 S1 网关接入。

## 非目标

- 不做 S1 ArgusGate 接入，不拆 platform，不改表结构与表归属。
- 上传与文档解析迁往 knowledge 不在本期（仍同步留在 core）。
- 不切换生产流量；`deploy/docker-compose.prod.yml` 目前只有 api 与两个前端，生产拓扑变更单独决策（见停止点）。

## 实施顺序

### C1 知识库外部 Key 迁内部接口

- 扩展 `KnowledgeWritePort`：新增知识库 Key 生成/轮换操作。core 生成 raw key 并加密，只把加密值经内部接口交给 knowledge 落库；管理权限校验（owner / 团队 OWNER）在 knowledge 侧复核，不能只信 core 传入的身份断言之外的结论。raw key 只在 core 内存与响应中出现，不进内部请求、不进日志。
- 新增内部校验接口：core 把加密后的 Key 交 knowledge 查询，返回 kbUuid 与 ownerId；不返回 Key 材料。`validateApiKey` 的 KNOWLEDGE 分支改走此接口，CHARACTER / WORKFLOW 分支不变。
- `getKbOrThrow` 在 KNOWLEDGE 路径上的直查一并消除（复用已有 detail/verify 内部接口或并入上述接口）。
- local 模式下同一 Port 的本地实现保持现有行为，单体回滚不受影响。
- 测试：生成→校验→轮换后旧 Key 失效、新 Key 有效；无管理权限者生成被拒；团队成员离队后 Key 仍按 owner 身份执行的现有语义不回归。

### C2 core 直连知识库表审计

- 全仓 grep core 侧（bootstrap/chat/admin 及 common 中 core 运行路径）对 `adi_knowledge_base*` 家族的直查直写，逐处列清单：已走 Port 的标注，绕过的迁 Port 或写明例外理由。
- 审计结论写回本文档末尾；不允许以“测试能过”代替清单。

### C3 默认切 remote

- `docker/docker-compose.yml` 三个 mode 默认值改 `remote`；`ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN` 在 core 与 knowledge 两侧均为必填（缺失启动失败，不给默认值）。
- 同步 `docker/.env.example` 与 README 快速开始：说明默认拓扑、如何 flip 回 `local` 回滚、回滚时 knowledge/worker 可停。
- flip 回 `local` 的回滚路径实测一次并记录。

### C4 分 DB 登录账号

- 为三服务各建登录账号并绑定 051 组角色：core→`zhimesh_core_app`、knowledge→`zhimesh_knowledge_app`、worker→`zhimesh_worker_app`。提供幂等初始化脚本或文档化 SQL，密码只走环境变量，不进仓库。
- Compose 三服务改各自的 DB 账号环境变量（如 `ZHIMESH_CORE_DB_USERNAME` 等，命名与现有风格一致即可）；保留单账号回退说明，但默认必须是分账号。
- 验证最小权限真生效：以 core 账号直查 `adi_knowledge_base` 应被拒；以 knowledge 账号写 `adi_user` 应被拒；正常业务链路（登录、聊天、知识库 CRUD、索引、外部 API Key 全流程）在分账号下全通。

### C5 回归与文档收口

- `cd server && mvn -B -ntp clean verify` 全量通过，报告写明命令与通过数。
- Compose 默认配置冷启动冒烟：三进程健康、前端经 Nginx 可用、知识库上传→索引→问答、外部 Key 调用各走一遍，记录环境与结果。
- 更新 `docs/tasks/README.md` 状态与 S5 遗留边界记录（关闭 ext Key 一条）；README 中“构建修复待 GitHub Actions 复验”确认 CI 绿后一并更新。

## 停止点（遇到先停，报告用户）

- 需要改表结构、表归属或 051 权限范围才能继续。
- 生产 Compose（`deploy/`）拓扑要不要同步加 knowledge/worker：先报告方案与影响，等用户决定，不擅自改生产编排。
- 真实 OSS / AGE / Neo4j 联调或真实收费模型调用。
- flip 回 `local` 后行为与切换前不一致且原因不明。

## 提交拆分

1. `feat(ext-key): 知识库 Key 生成与校验迁内部接口`
2. `refactor(core): 清除 core 直连知识库表路径`（含审计清单入文档）
3. `feat(deploy): 默认 remote 模式与内部 token 必填`
4. `feat(deploy): 三服务分 DB 登录账号与最小权限验证`
5. `docs: 更新拆分状态与遗留边界`

每个提交信息写明验证命令与结果。分支 + PR 合并，不直接推 `main`。

## 验收标准

- [x] 知识库 Key 生成/校验/轮换全程不直连 `adi_knowledge_base`，旧 Key 轮换后失效，无管理权限生成被拒，有自动化测试。
- [x] core 直连知识库表审计清单入文档，绕过路径为零或例外有书面理由。
- [x] Compose 默认三 mode 为 `remote`，内部 token 缺失时启动失败；flip 回 `local` 实测可用并记录。
- [x] 三服务默认使用各自最小权限登录账号；越权直查/直写被拒有实测记录；分账号下核心业务链路全通。
- [x] `mvn -B -ntp clean verify` 全量通过（写明通过数）；Compose 冷启动冒烟记录完整。
- [x] `docs/tasks/README.md` 与 S5 遗留边界更新，仓库内无真实密钥与可用默认值。

## 回滚

三个 mode flip 回 `local`、DB 账号切回单账号即可退回 S5 完成时状态；C1 的内部接口保留不用，不影响本地实现。回滚不涉及数据迁移，无需数据回退。

## 实施与验证记录

- **分支**：`feat/s5-1-remote-default`
- **基线**：`1081a8e1`
- **完成日期**：2026-12-25
- **C1**：提交 `c0138d4c feat(ext-key): 知识库 Key 生成与校验迁内部接口`
- **冒烟环境**：隔离 Compose 工程 `zhimesh-s51-smoke`，使用 `pgvector/pgvector:pg16`、Redis 7.4 Alpine、Nginx 1.27 Alpine、本地 BGE 512 嵌入模型与本地 OpenAI 兼容 stub，图存储设为 `none`，未访问真实 OSS、Apache AGE、Neo4j 或收费模型。

### C1 外部 Key 验证

- `ExtApiService` 的知识库 Key 生成、轮换、掩码查询与校验均已通过 `KnowledgeWritePort` 调用内部接口，core 不再直接读写 `adi_knowledge_base.api_key`。
- 自动化测试与真实 Compose 链路均覆盖生成 Key、阻塞问答、轮换 Key、旧 Key 返回 HTTP `401`、新 Key 调用成功。无管理权限成员调用 Key 生成接口被拒。
- `Server` 全量构建中的 `KnowledgeServiceChannelsAndRolesIntegrationTest` 使用进程内模型 stub 与真实受限 DB 登录账号复验该链路。

### C2 core 直连知识库表审计

审计范围为 `server/zhimesh-bootstrap`、`server/zhimesh-chat`、`server/zhimesh-admin` 与 `server/zhimesh-common` 中 core 可运行路径，检索对象为 `adi_knowledge_base*` 家族及相关 Mapper、原生 SQL、Port 与配置引用。

| 分类 | 路径 | 结论 |
| --- | --- | --- |
| core 公开业务入口 | `KnowledgeRetrievalPort.catalog()`、`KnowledgeWritePort`、`IndexingTaskPort` 及其 HTTP 适配器 | 知识库管理、收藏、列表、文档详情、图谱与向量详情、评估、上传落库、索引提交和外部 Key 全部经 Port 路由，未发现绕过 Port 的公开入口直查 |
| core 自有 QA 表 | `KnowledgeBaseQaService`、`KnowledgeBaseQaRecordReferenceService`、`KnowledgeBaseQaRefGraphService` 及对应 Mapper | 访问 `adi_knowledge_base_qa*`，按所有权清单归 core，引用快照与计费由 core 保存，属于书面例外 |
| local 回滚实现 | `LocalKnowledgeCatalog`、`LocalKnowledgeRetrievalPort`、`LocalKnowledgeWritePort`、`LocalIndexingTaskPort`、`KnowledgeBaseService`、`KnowledgeBaseItemService`、BM25、Embedding、Graph、RAG-local | 保留为 `local` 模式单进程实现，默认 `remote` 部署不执行这些写入路径 |
| knowledge 进程 | 内部详情、写入、检索、路由画像与 `Jobs.updateStatistic()` | 由独立 `knowledge` 进程使用 `svc_knowledge` 执行 |
| worker 进程 | `PersistentIndexTaskConsumer`、`PersistentIndexTaskDispatcher`、`PersistentIndexTaskRepository` 与索引产物写入 | 由 `indexing-worker` 使用 `svc_worker` 执行 |
| 配置与基础设施引用 | `PgVectorEmbeddingStoreConfig`、`ApacheAgeGraphStoreConfig`、`Neo4jGraphStoreConfig`、`Neo4jEmbeddingStoreConfig`、`BeanConfig`、`CodeGenerator` | 属于配置、拓扑或代码生成器引用，不进入公开业务请求路径 |
| multipart 上传 | core 接收并解析文件，解析后调用 `checkUpload`、`storeDocument` 与索引 Port | 文件接收与解析仍留在 core，文档元数据写入与索引意图经 Port 交给 knowledge，作为已知边界保留 |

审计结论：core 公开业务路径绕过 Port 直查知识库表为零。`adi_knowledge_base_qa*` 为 core 所有权例外，local 回滚实现仅在显式切换 `local` 后启用。

### 三进程定时任务归属

| 进程 | 运行中的定时任务 | 关闭或排除项 |
| --- | --- | --- |
| core API（`api`） | `Jobs`、`OpenRouterModelSyncJob`、`WorkflowRuntimeRecoveryJob`、`CacheRefresh`、`UserMcpService` | `Jobs.updateStatistic()` 在 remote write 下空转，仅在 local 回滚时执行。持久化索引 consumer、recovery、reconcile 与路由画像 scheduler 组件保留，Compose 默认关闭 |
| knowledge | `Jobs`、`CacheRefresh`、`KnowledgeRouteProfileCoordinator` | 排除持久化索引 consumer、索引 recovery、OpenRouter 同步与 workflow recovery。`UserMcpService` 通过配置跳过 |
| indexing-worker | `PersistentIndexTaskConsumer`、`CacheRefresh` | 包含 `IndexingRecoveryJob`，recovery 与 reconcile 默认开启。route profile scheduler 默认关闭，`Jobs`、OpenRouter 与 workflow recovery 被排除 |

Compose 默认值核对结果：API 三个 knowledge mode 均为 `remote`，API 不运行索引 consumer、recovery、reconcile 和 route profile scheduler。knowledge 运行 route profile scheduler，worker 关闭 route profile scheduler，双方 recovery 与 reconcile 按职责配置。

### C3 默认 remote 与内部令牌

- `docker/docker-compose.yml` 中 `ZHIMESH_KNOWLEDGE_MODE`、`ZHIMESH_KNOWLEDGE_INDEXING_MODE`、`ZHIMESH_KNOWLEDGE_WRITE_MODE` 默认值均为 `remote`，未设置 override 时 `docker compose config` 渲染结果已逐项核对。
- `ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN` 在 core 与 knowledge 两侧均为必填。Compose 插值缺少该变量时立即失败并提示 `Set ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN`。
- 直接启动容器且缺少 token 时，`api` 以退出码 `1` 失败，prod profile 在 `/data/zhimesh-logs/app.log` 记录 `Missing required configuration ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN`。`knowledge` 同样以退出码 `1` 失败，并在标准输出记录相同配置错误。

### C4 分 DB 账号与最小权限

- 初始化流程按 README 实际执行，包含 `all_ddl.sql`、带管理员会话变量的 `all_dml.sql`、`all_dml_cn.sql`、`verify_schema.sql`、`docker/init-vector-tables.sql`、`051_split_service_db_roles.sql` 与 `docker/init-db-roles.sh`。
- 三个登录账号与 051 组角色绑定关系为 `svc_core -> zhimesh_core_app`、`svc_knowledge -> zhimesh_knowledge_app`、`svc_worker -> zhimesh_worker_app`。三账号均通过容器网络 TCP/SCRAM 登录成功。
- `docker/init-db-roles.sh` 已验证缺密码拒绝、重名拒绝、复用 051 组角色拒绝、已有高权限角色拒绝、首次创建、幂等重跑以及重跑不重置密码。051 组角色均为 `NOLOGIN` 且无超级用户、建库、建角色、复制、绕过 RLS 属性。
- 容器内实际 DB 用户：`api` 为 `svc_core`，`knowledge` 为 `svc_knowledge`，`indexing-worker` 为 `svc_worker`。
- 最小权限真值实测：`svc_core` 查询 `adi_knowledge_base` 报 `permission denied for table adi_knowledge_base`，`svc_knowledge` 更新 `adi_user` 被拒，`svc_worker` 查询 `adi_user`、`adi_conversation`、`adi_llm_call_record` 均被拒。
- 分账号下普通用户经 `/api/auth/login` 登录成功。创建知识库 `816cffc4380a4f5d9e1e04fea9060452`、上传文档 `a73bbe70d9d9472a96ec82ce3fdf70a7`、worker 消费并完成问答 `6cc2571c92c94440a1b4f2cdf01190f3`。BM25 任务 `9aa3b8b3518d4983a0145981cc6084b1` 状态为 `SUCCEEDED`，批次状态为 `COMPLETED`。

### C5 全量回归与 Compose 冷启动

- 全量构建命令：`cd server && mvn -B -ntp clean verify`。
- 结果：2026-12-25 15:20:28 +08:00 `BUILD SUCCESS`，总耗时 4:39。
- Surefire：`1075 / 1075` 通过，0 失败、0 错误、0 跳过，共 193 个测试套件。模块分布为 `zhimesh-common` 1001、`zhimesh-chat` 3、`zhimesh-admin` 0、`zhimesh-indexing-worker` 2、`zhimesh-knowledge` 5、`zhimesh-bootstrap` 64。
- Failsafe：`5 / 5` 通过，0 失败、0 错误、0 跳过，共 4 个 packaged-service 进程测试套件。总测试数 `1080 / 1080`。
- 后端三个镜像通过仓库 Dockerfile 构建成功，镜像标签为 `zhimesh-api:s51`、`zhimesh-knowledge:s51`、`zhimesh-indexing-worker:s51`。前端冒烟使用 `zhimesh-user-web:s51` 与 `zhimesh-admin-web:s51`。
- Compose 冷启动后 `redis`、`api`、`knowledge`、`indexing-worker` 均为 `healthy`。Nginx 入口验证通过：`/` 返回用户端 HTML，`/admin/` 返回管理端 HTML，`/api/model/llms` 返回模型目录并包含 `local-test`。
- 知识库上传、worker 消费、阻塞问答与外部 API Key 全流程在分账号下全部通过。

### local 回滚实测

- 回滚时将三个 mode 改为 `local`，三个服务的 DB 环境变量切到同一个具备完整 schema 权限的单账号，开启 API 持久化 consumer、recovery、reconcile 与 route profile scheduler，并停止 `knowledge` 与 `indexing-worker`。
- 首次按旧命令 `docker compose up -d --no-deps api gateway` 操作时，`api` 被重建，`gateway` 仍保持运行并缓存旧上游 DNS，导致 `/api` 返回 `502`。修正后的命令为：

  ```bash
  docker compose stop knowledge indexing-worker
  docker compose up -d --no-deps --force-recreate api
  docker compose up -d --no-deps --force-recreate gateway
  ```

- 强制重建 `gateway` 后回滚验证通过：存量知识库、文档与 QA 可读。新增知识库 `1bec83745a5a4199aa3b7be6aee6418f`、文档 `51bcc1261ffb44e2901397248342af1e`、QA `f9f2352fb06f47c091dc7eebab91ebad` 均可写入和读取，BM25 产物写入成功。
- 新增任务 `775f7ee3a7704840b202d3eda83fa929` 状态为 `SUCCEEDED`，批次状态为 `COMPLETED`。core 日志显示 consumer `enabled:true`、claim types 包含 `[EMBEDDING, GRAPH, FULLTEXT]` 且出现 `Persistent FULLTEXT task succeeded`。`knowledge` 与 `indexing-worker` 保持 `exited/143`。
- 根 [README.md](../../README.md) 的回滚命令已同步修正，并说明 Nginx 会缓存 `api` 地址。

### 未处理的边界

- 长期记忆向量表权限仍未解决。`PgVectorEmbeddingStoreConfig` 使用 `adi_character_memory_embedding[_suffix]` 与 `adi_character_episodic_memory_embedding[_suffix]`，`051_split_service_db_roles.sql` 未向 `zhimesh_core_app` 授权，`docker/init-vector-tables.sql` 只创建知识库向量表。`ZHIMESH_VECTOR_AUTO_CREATE_TABLE=false` 时，即使手工建表，`svc_core` 仍无表权限，长期记忆会失败。修复需要新增向量表并扩大 `051` 对 core 的授权范围，已按停止点留待单独决策。
- `MultipartFile` 接收与解析继续留在 core，解析后的文档元数据与索引意图经 Port 写入 knowledge。
- 远程取消仅使用慢响应 stub HTTP 验证调用线程中断，未验证远程 knowledge JVM 内正在执行的 SQL 或向量查询中断。真实 Apache AGE、Neo4j、OSS 与收费模型均未联调。
- `deploy/` 生产编排未修改，生产拓扑接入 knowledge 与 worker 留待单独决策。
