# S0 安全网：拆分前置改造

S0-01 至 S0-08 本地完成（2026-12-19，`mvn test` 977 项通过），合入 `main` 后 Backend CI #3 通过。OSS 生产切换、存量迁移及生产旧密钥核对待决策。
前置：无（微服务拆分第一步）
后续：验收通过后，[S1 网关接入](S1-argusgate-integration.md) 和 [S2 单体内划界](S2-module-boundaries.md) 可并行。参见[总计划](README.md)。

## 背景

ZhiMesh 现在是模块化单体：`server/` 四个 Maven 模块（zhimesh-common / zhimesh-chat / zhimesh-admin / zhimesh-bootstrap），common 集中了 RAG、工作流、模型接入、实体与数据层，chat/admin 主要是控制器。目标形态是 platform / chat-agent / knowledge 三个服务加 indexing-worker，实际先做到 core + knowledge + worker（2+1）。

拆进程之前必须先有安全网。2026-12-19 架构审查确认的现状：

- 162 个测试文件全是单元测试，无 SpringBootTest / Testcontainers / MockMvc，关键链路改坏没有自动报警。
- `application*.yml` 中存在 AES 密钥等硬编码默认值，仓库公开可见。
- 系统配置与模型目录存在静态本地缓存（`LocalCache.CONFIGS`、`MODEL_ID_TO_OBJ`），多进程后变更无法失效其他进程。
- 文件存储默认本地路径并挂 Compose 卷，多服务共享本地卷是假拆分。
- 无全链路 traceId，后续跨服务排查无抓手。

本任务只补安全网，**不拆服务、不改业务逻辑、不改表结构**。

## S0-01

**第一项交付为注册登录集成测试。** 在 `server/zhimesh-bootstrap` 通过 `BootstrapApplication` 装配真实过滤器和控制器。以下命令在 `server/` 执行，测试类名为本次计划新增。

1. 在测试作用域引入 Spring Boot Test、PostgreSQL 16（pgvector）及 Redis 容器。独立 test profile 注入随机端口、临时密钥、假邮件发送器，显式关闭或替换图存储和外部同步。隔离开发环境配置。
2. 空库启用 vector 扩展，使用 `db_migration/all_ddl.sql` 和必要的初始化数据，验证默认角色可创建、登录配额可加载。显式关闭 `demo-register-enabled`，让注册进入邮件激活流程。测试重复运行时隔离账号与 Redis 键。
3. 用 MockMvc 请求 `GET /auth/register/captcha`，从隔离 Redis 读取该验证码，调用 `POST /auth/register`。从假邮件取得激活码，访问 `GET /auth/active`，检查激活结果和用户状态。
4. 调用 `POST /auth/login`，核对响应头、响应体与 Redis 中的用户身份。携带该 Authorization 访问 `GET /user/config` 应成功，独立无凭证请求和失效 token 应返回 401。
5. 先跑 `mvn -pl zhimesh-bootstrap -am -Dtest=AuthFlowIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，核对 Surefire 报告中该类执行数大于零，再跑 `mvn test`。从空容器重复一次。记录命令、耗时、测试数，隐藏凭证。

2026-12-19 在 Java 17、Docker、PostgreSQL 16 + pgvector、Redis 容器上执行 S0-01。上面的定向命令首次通过 1 项（含下载 3 分 33 秒），新容器复跑通过 1 项（19.723 秒）。`mvn -B -ntp test` 通过 957 项，其中集成测试 1 项，失败、错误、跳过均为 0，耗时 35.355 秒。

S0-01 基础设施最终形态：

- `ApplicationIntegrationTest` 使用 `@SpringBootTest(RANDOM_PORT)`、MockMvc 和 Testcontainers（`pgvector/pgvector:pg16`、`redis:7.4-alpine` 带随机密码）。每个测试 JVM 从空容器加载 `vector.sql`、`all_ddl.sql`、会话级管理员种子 + `all_dml.sql`、`all_dml_cn.sql`、`disable-models.sql`；随机生成 AES/DB/Redis 凭据，显式 mock 邮件、GraphStore、EmbeddingModel，并加载独立 `application-test.yml`。
- `AuthFlowIntegrationTest` 最终 2 项通过：注册验证码/邮件激活/登录/token 写 Redis/受保护接口与无 token、失效 token 拒绝；随机临时密码找回、重置链接消费、新密码登录。

## S0-02

2026-12-19 在 `server/` 运行以下命令，2 项测试中 1 项通过、1 项失败，耗时 19.957 秒。S0-01 的全量结果早于本次新增测试。

```sh
mvn -B -ntp -pl zhimesh-bootstrap -am -Dtest=ChatStreamIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

- 聊天正常流通过。真实 HTTP 收到 START、首个增量、DONE 分别用时 87、600、619 毫秒。模型 stub 等客户端收到首段才继续。两条消息、用量、平台与模型名、Redis 活跃集合释放均已验证。时间为单次记录。
- 失败用例为 `knowledgeAnswerUsesUploadedEvidenceAndRecordsModelUsage`。从空容器启用 vector，加载 `all_ddl.sql`、`all_dml.sql`，禁用预置模型并注册本地 stub。登录后请求 `POST /knowledge-base/saveOrUpdate`，HTTP 200，响应 `success=false`。PostgreSQL 报 `column "is_system" of relation "adi_knowledge_base" does not exist`。
- `KnowledgeBase` 写入 `is_system`、`is_enabled`。这两列在 `019_system_knowledge_base_minimal.sql` 定义，全量建表和 `verify_schema.sql` 的知识库列清单均遗漏。按 README 全量初始化的新环境无法通过该接口建库。已执行对应增量迁移的环境需按实际结构判断。
- 再次从空容器使用上面的命令并将选择器改为 `-Dtest=AuthFlowIntegrationTest,ChatStreamIntegrationTest`，耗时 20.337 秒。3 项中注册登录和聊天正常流通过，知识库在同一步骤失败，无跳过。
- 复查发现 `KnowledgeBaseService.updateQaRecord` 将模型名写入平台字段。问答用例中平台为 `stub`、模型名为 `local-test`，待建库恢复后通过成本断言验证。
- 按停止点 1 保留失败断言，等待决定是否单独修复全量 DDL 与结构校验。上传、索引、召回、问答流、异常流和断开取消均待验证。

**停止点处理与最终结果（2026-12-19）**

- 用户授权修复测试暴露的小 bug 后，补齐 `all_ddl.sql` 中迁移 019/020 已定义的 `adi_knowledge_base.is_system`、`is_enabled` 及索引，并同步 `verify_schema.sql`；未新增表、列或迁移。
- 修正 `KnowledgeBaseService.updateQaRecord` 的成本记录平台字段，改为 `modelPlatform`。
- 实测 SSE 断开后上游未停止，修复两处：`AbstractLLMService` 覆盖带上下文的 `onPartialResponse`，`CompositeRag` 改用 `onPartialResponseWithContext`，两者统一经 `SseManager.forwardWhileConnected` 检查连接并取消 `StreamingHandle`、按需清理 MCP 客户端。
- 实测知识库问答进程锁在客户端断开后要等 10 分钟过期。改为在 `SseEmitter.onCompletion` 时通过 Redis Lua 比较 `sseUuid` 后删除锁，避免旧请求误删新请求的锁。
- `ChatStreamIntegrationTest` 最终 6 项通过，覆盖聊天正常流、知识库建库/上传/索引/召回/问答、聊天与知识库两条断开取消（含 Redis 槽位清零、模型 stub 观察到断连、知识库锁释放）、失败生成不落回答不计成本、并发 trace 与成本归属。真实 HTTP 单次样本：聊天首事件/首个正文/终态约 6/27/32ms，知识库约 68/279/319ms（随环境波动）。
- 原生 SDK 模型的流式取消与出站 trace 头未在本次实测范围内，见文末待验证项。

## S0-03 工作流与外部 Key

- 新增 `WorkflowIntegrationTest`，2 项通过：无 Key 和非法 `ext-*` Key 调用 `POST /ext/v1/workflow/run` 返回 401；登录后创建最简工作流，更新加入 End 节点与边，生成 workflow 资源 Key，通过外部 API 以 `response_mode=blocking` 运行，断言 `task_id`、`status=completed`、输出含 `workflow-evidence`，以及 `adi_workflow_runtime` 状态为完成、归属该用户与工作流、两个节点均落库。
- 内部 `/workflow/run/{uuid}` SSE 路径未单独做真实 HTTP 测试；S0 的五条关键链路由外部 blocking 路径覆盖。

## S0-04 密钥、管理员与密码找回

- `application.yml` 移除 AES 与邮件默认值；`application-dev.yml.example`、`application-prod.yml` 清空数据库/Neo4j 口令默认值；`docker/.env.example`、`deploy/.env.example`、`scripts/role-eval/.env.example` 清空示例密码；`docker/docker-compose.yml` 对 AES、数据库、Redis 口令使用必填校验，并为 Redis 启用 `requirepass`。
- 新增 `RequiredSecrets`（静态 `BeanFactoryPostProcessor`）启动 fail-fast：AES 必填且 UTF-8 长度必须为 16 字节；数据库、Redis 密码必填；选择 Neo4j 时 Neo4j 密码必填；配置邮件 host 或 username 时邮件密码必填。错误只给变量名，不输出值。`RequiredSecretsTest` 6 项通过。`AesUtil.AES_KEY` 改为 `volatile` 且无字面量，移除 `Initializer` 中的旧密钥判断和 `ZhiMeshConstant.DEFAULT_PASSWORD`。
- `all_dml.sql` 不再内置管理员邮箱/口令；要求同一 PostgreSQL 会话先 `SET zhimesh.admin_email` 与 `SET zhimesh.admin_password_hash`，口令哈希必须为 BCrypt `$2a$` cost 10-16，否则 `RAISE EXCEPTION`。操作方式写入 README。
- 密码找回改为生成随机 UUID 临时密码，将 `userId:BCryptHash` 写入 Redis，邮件展示临时密码与重置链接；`resetPassword` 用 `getAndDelete` 原子消费并写回哈希。升级前已签发但未消费的旧格式重置链接会失效，需要重新申请；这是去除硬编码默认口令带来的行为变化。`AuthFlowIntegrationTest` 覆盖新流程。
- 当前工作树已清除已知旧默认值；仓库历史提交仍包含旧值，不会声称已从历史消除。生产是否使用过旧 AES 值或默认管理员口令未核实，发布前必须单独确认；如使用过，先做密钥轮换与已加密数据迁移决策。

## S0-05 静态缓存失效与启动恢复

- `LocalCache.CONFIGS`、限流配置和 `MODEL_ID_TO_OBJ` 改为 `volatile`；`SysConfigService` 构建快照后原子替换。新增 `CacheChange`、`CacheRefresh`：变更在事务提交后刷新本地并广播 Redis `zhimesh:cache:invalidate`，消息仅含 `CONFIG|MODEL|PLATFORM` 与数字 ID；未知消息打日志忽略；订阅恢复和每 60 秒定期从数据库校准。`zhimesh.cache.broadcast-enabled=false` 可回退单进程行为，`zhimesh.cache.reconcile-ms` 可调周期。
- `AiModelInitializer` 先构建完整模型服务集合，再一次性替换 `LLMContext`、图片/ASR/TTS 上下文和 `MODEL_ID_TO_OBJ`，消除 clear 后逐个 put 的空窗；模型与平台变更、OpenRouter 同步均走刷新事件。
- `CacheIntegrationTest` 最终 2 项通过。双 JVM 测试（`CachePeer` 启动第二个真实应用上下文）验证：
  - 事务内读取仍为旧值，回滚后第二进程也看不到未提交值；提交后配置传播约 108–110ms；平台地址变更约 108–109ms，下一次真实模型调用到达替换后的本地 stub（原 stub 保持 1 次调用）。
  - 禁用/启用/删除模型与平台同步约 104–110ms；重复失效通知 5 次保持幂等；停止订阅模拟漏消息后，6 秒校准周期在约 5.1 秒收敛；恢复订阅后约 105ms 补齐。
  - 并发刷新测试在持续读取 `LLMContext`、`MODEL_ID_TO_OBJ` 与本地配置的同时连续刷新 15 次，未观察到空快照或空配置。
  - 同一测试复现启动误判：数据库先插入 `graphical_status=2`（A 正在执行），启动第二个真实 JVM B 后，`IndexingRecoveryJob` 的 `ApplicationReadyEvent` 将其改为 `4`（FAIL）。按任务要求未修复，归入 S3-02；证据为测试输出中的 `RECOVERY item=... A=... status=2` 与 `B=... status=4`（示例：2026-12-19T14:45:18Z A 写入，14:45:27Z B 启动后改为 4）。

## S0-06 文件存储定版

- 新增 `OssIntegrationTest` 1 项通过：mock 阿里云 OSS SDK，并以本地 JDK HttpServer 模拟下载地址，走真实 `AliyunOssFileHelper`、`AliyunOssFileOperator`、`FileOperatorContext(storage=2)`，验证上传、存在性检查、URL 生成、文档文本读取与删除；测试结束恢复原 helper。未接触真实 bucket 或真实 OSS 凭据。
- 默认策略写入 README 与配置注释：生产使用 OSS（`storage_location=2`，在 `adi_sys_config.storage_location_ali_oss` 配置 endpoint/bucket/凭据，凭据不入仓库）；`storage_location=1` 本地存储仅用于开发与临时文件。`all_dml.sql` 的本地开发种子仍为 1，生产切换与存量本地文件迁移属于单独决策，本次未执行。

## S0-07 TraceId 贯通

- 新增 `TraceContext` 与最高优先级 `TraceFilter`：校验或生成并透传 `X-Trace-Id`（`[a-zA-Z0-9._-]{1,96}`，否则 UUID），写入 MDC 与响应头，请求结束恢复外层 MDC。所有业务 `ThreadPoolTaskExecutor` 添加 `TraceContext::capture` 装饰器；`GraphExtractionTaskRunner`、工具执行池和 `RunWorkflowTool` 独立线程也传递 traceId。
- `AbstractLLMService`、`CompositeRag` 在部分响应、完成、异常回调恢复发起请求的 trace；`OpenAiLLMService` 构建聊天/流式模型时注入当前 `X-Trace-Id` 请求头；`SseManager` 启动日志与 `LLMCallRecordService` 成本日志包含 traceId 上下文，logback 控制台模式输出 `[traceId=...]`。
- 测试：`TraceIntegrationTest` 2 项通过（空/非法请求头生成 UUID 并恢复外层 MDC；线程池复用不残留 traceId）；`ChatStreamIntegrationTest` 并发测试通过（两个并发请求的 stub 请求头/请求体与成本日志按用户和 traceId 一一对应）。
- 关联方式说明：SSE 事件体未增加字段，使用响应头 `X-Trace-Id` + 日志 MDC + 成本日志关联，符合“字段或日志选改动最小者”的要求。

## S0-08 CI、基线准备

- `.github/workflows/backend-ci.yml` 由 push/PR 触发。S0 通过六个 Surefire 集成测试套件验收。加入独立服务后，CI 与发版前验证统一执行 `mvn -B -ntp clean verify`，Backend CI 同时检查四个进程级套件的 Failsafe 报告。
- 2026-12-19 在 `server/` 执行最终全量 `mvn -B -ntp test` 通过，耗时 54.808 秒；模块与测试数为 common 953、chat 3、admin 0、bootstrap 21，合计 977，失败/错误/跳过均为 0。已有 Surefire 告警 `Corrupted channel by directly writing to native stream...` 不影响构建结果。

### S5 合并后的 CI 回归（2026-12-25）

基于 `862008e5` 的干净副本，使用 Java 17、Maven 3.9.12 和 Docker 29.8.2。在 `server/` 下用 `mvn test` 运行四个进程级套件，19 项中有 5 项因 worker 或 knowledge 的 JAR 尚未生成而失败。相同套件改用 `clean verify` 后 19 项通过。

将 5 项依赖 JAR 的方法交给 Failsafe 后，在两个干净副本分别执行以下命令。

| 命令 | 结果 | 耗时 |
| --- | --- | --- |
| `mvn -B -ntp clean test` | Surefire 1059 项通过 | 2 分 28 秒 |
| `mvn -B -ntp clean verify` | Surefire 1059 项、Failsafe 5 项通过，0 失败、错误或跳过 | 4 分 46 秒 |

按测试类和方法核对两阶段报告，执行集合无交集。Backend CI 的报告检查在本地通过。worker 停机、租约接管、knowledge 故障恢复和受限账号回放均通过。

## 执行顺序

| 步骤 | 交付 | 依赖 |
| --- | --- | --- |
| S0-02 | 聊天与知识库问答真实 HTTP 流式测试，覆盖消息、引用和成本 | S0-01 |
| S0-03 | 文档上传至召回、工作流运行、外部 Key 正反例 | S0-01 |
| S0-04 | 配置去默认值和缺失配置启动测试 | S0-01 |
| S0-05 | 双实例缓存变更与断线补偿、启动恢复风险复现 | S0-04 |
| S0-06 | OSS 契约测试和开发、生产配置说明 | S0-04 |
| S0-07 | TraceId 串联入口、异步、SSE、成本以及模型出站 | S0-02 |
| S0-08 | CI 全量回归、性能基线和风险记录 | S0-01 至 S0-07 |

## 性能基线（S0-08）

**环境**：AMD Ryzen 7 8845H（16 逻辑 CPU）、15GiB RAM、WSL2 Linux 6.18、OpenJDK 17.0.21.1；Docker 运行 `pgvector/pgvector:pg16` 与 `redis:7.4-alpine`；JVM 参数 `-Xms512m -Xmx1024m -XX:ActiveProcessorCount=4 -XX:+UseG1GC`。

**复跑命令**（在 `server/`）：

```sh
mvn -B -ntp -pl zhimesh-bootstrap -am -Dtest=DirectBaseline#measure \
  -Dsurefire.failIfNoSpecifiedTests=false test \
  '-DargLine=-Xms512m -Xmx1024m -XX:ActiveProcessorCount=4 -XX:+UseG1GC'
```

`DirectBaseline` 类名不匹配默认 Surefire 模式，不计入 `mvn test` 的 977 项，手动执行。固定方法：模型 stub 流式首段前与第二段前各延迟 25ms；mock embedding 每次 `embedAll` 延迟 75ms、固定 384 维向量；4 次预热后分空闲组与并行索引组，每组 2 并发用户 × 12 轮 = 24 样本；每轮直接对 `kbEmbeddingStore` 做 5 条向量检索并记录首正文；批量索引为一次 multipart 上传 40 个文档（每份内容由 `Observatory archive ZM-67931.` 重复 160 次加编号构成，约 4.8KB），等待全部 `embedding_status=3`；每 25ms 采样堆峰值、GC 累计暂停和 PostgreSQL 客户端连接数。并行组要求 12 轮均与批量索引重叠。使用批量上传是因为现有 per-owner `USER_INDEXING` 互斥会让并行单文件上传返回 `indexQueued=false`，属于测试方法调整。

| 场景 | 样本/并发 | 失败 | 首正文 P95 | 直接向量检索 P95 | 批量索引 | 堆峰值 | GC 暂停 | DB 连接峰值 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 空闲聊天 | 24 / 2 | 0 | 63ms | 1ms | 0ms（`rounds during batch=0`） | 231MiB | 4ms | 11 |
| 聊天与批量索引并行 | 24 / 2 | 0 | 49ms | 1ms | 2514ms（40 文档，约 955 文档/分钟；`rounds during batch=12`） | 370MiB | 5ms | 13 |

该结果使用 mock embedding 与本机 stub，仅作为 S4/S6 在相同语料、资源和延迟参数下对比的单体直连基线，不代表真实厂商吞吐。

## 多实例风险清单（S0-08）

| 组件 / 进程内状态 | 所属进程（拆分后） | 多实例后果 | 现有保护 | 验证/责任阶段 |
| --- | --- | --- | --- | --- |
| `IndexingRecoveryJob` 启动时将全局 graph DOING 改为 FAIL | 单体 / core 或 worker | 启动 B 会把 A 正在执行的任务误判为 FAIL；S0 已复现（状态 2→4） | 60 秒超时回收、按 owner 的 Redis `USER_INDEXING` 计数器、无执行者身份 | S3-02 移除启动全局回收并重测双执行者 |
| `IndexingRecoveryJob` 定时超时回收、`USER_INDEXING` 与 embedding/graph 信号量 | 单体 / worker | 多实例可能回收对方仍在执行的任务、重复构建、释放错误；长任务可能超过 10 分钟计数器 TTL | 定时回收、Redis owner 计数、进程内信号量，无租约/代次 | S3-01/S3-02/S3-03 |
| `WorkflowRuntimeRecoveryJob`、`WorkflowRuntimeExecutionRegistry`、`InterruptedFlow` | 单体 / core | 各实例只为本进程 active runtime 写心跳；心跳停滞 180 秒后任意实例会全局失败；暂停恢复依赖本进程 Guava 缓存（10 分钟/1000 条），无法跨节点恢复或取消 | 30 秒本地心跳、DB 全局 reconcile、取消标志；无跨进程恢复存储 | S4-01（核对后台作业实例数）、S5/S6 |
| `OpenRouterModelSyncJob` / `OpenRouterModelSyncService` | 单体 / core | 每个实例都调度 cron 和启动补偿；启动时按本实例启动时间过期“另一实例仍在运行”的 run；本地 `synchronized` 不跨进程 | Redis 30 分钟任务锁、数据库 run 状态、事件刷新模型目录 | S4-01 / S6（单所有者或租约验证） |
| `KnowledgeRouteProfileCoordinator` | 单体 / core 或 knowledge | 每个实例轮询信号集合、恢复 STALE/BUILDING/FAILED、刷新 ACTIVE 缓存；存在重复扫描和重复构建尝试 | Redis 每库构建锁、generation 核验、失败重入队 | S4/S5/S6 |
| `Jobs.run`（`KnowledgeBaseService.updateStatistic`） | 单体 / core | 每 60 秒每个实例都重算统计；`finally` 无条件 remove 可能删掉并发新写入的信号，造成统计更新丢失 | Redis 信号集合、最终统计计算幂等，无分布式锁 | S3/S4 改为持久任务或原子消费 |
| `SseManager` 本地 emitter 表与断开取消 | 单体 / core | 客户端连接和上游句柄只在当前进程；跨节点断开无法直接取消，Redis 活跃计数与本地 emitter 可能不一致 | Redis 活跃集合/计数、KB QA Lua 锁释放、进程内 `isCompleted` 检查 | S1-B（网关断开）、S5/S6（粘性路由或共享取消） |
| `UserMcpService` 本地 MCP 客户端缓存 | 单体 / core | 每个实例各建一份远程连接/STDIO 进程；配置变更或关闭只影响本进程，靠 60 秒本地 sweep 收敛 | 进程内缓存与引用计数、60 秒空闲清理 | S4-01 / S5 / S6 |
| `GraphRag.cleanupKnowledgeBase` / `cleanupDocument` 与图清理 | 单体 / worker | `synchronized (graphStore)` 和索引信号量仅在 JVM 内有效；多实例可与在途图构建并发清理同一库/文档 | 进程内同步与信号量，owner 计数不覆盖所有清理入口 | S3-03 / S4（跨进程互斥与真实图存储验证） |
| `BgeReranker` 熔断表、`Bm25ReadinessService` 本地缓存、`RouteActivationStats` 进程内计数 | 单体 / core 或 knowledge | 各实例熔断、就绪缓存和统计独立，观测值和短暂降级行为不一致 | 各自 TTL/电路恢复，不影响持久数据正确性 | S6 观察并决定是否集中化 |

## 待决策与未验证项

- **GitHub Actions** 在 S5 合入后第 9 次运行失败。干净副本执行 `mvn test` 复现 5 项进程测试缺少服务 JAR，调整构建阶段后待远端复验。
- **生产旧凭据**：未核实生产是否使用过旧 AES 默认值或默认管理员口令，也不触碰生产数据。仓库当前工作树已清除旧默认值，但历史提交仍含旧值；发布前确认，如使用过则单独轮换并迁移已加密数据。
- **OSS 生产切换**：本次仅用 mock 完成契约验证，未配置真实 bucket，未决定或执行存量本地文件迁移及生产 OSS 切换。
- **断线模拟范围**：缓存测试以停止/恢复 Redis 监听容器模拟漏消息，未做真实网络分区和 Redis 重启；多实例并发请求规模也仅覆盖本地两进程。
- **模型提供方覆盖**：`X-Trace-Id` 出站头和断开取消实测基于 OpenAI 兼容 stub；原生 SDK 提供方（如 DeepSeek、DashScope）需在 S1/S6 补验证。
- **工作流入口**：外部 `/ext/v1/workflow/run` 已测，内部 `/workflow/run/{uuid}` SSE 未单独做真实 HTTP 回归。
- **启动误判**：`IndexingRecoveryJob` 的 2→4 误判按任务要求保留复现，S3-02 修复时需同步调整 `CacheIntegrationTest` 的预期。
- **密码找回兼容性**：升级前未消费的旧格式重置链接会失败，需在发布说明中提示重新申请。

## 范围

### 1. 关键链路集成测试

- 引入 Testcontainers（PostgreSQL 含 pgvector、Redis）与 MockMvc，测试 profile 独立，不依赖真实模型厂商密钥。
- 模型调用在测试中用 fake/stub 平台实现（OpenAI 兼容的本地 stub 服务或 mock bean），embedding 同理，禁止测试打真实收费接口。
- 至少覆盖五条链路，每条断言状态码、关键响应字段与落库/落 Redis 结果：
  1. 注册/登录 → token 签发 → 带 token 访问需登录接口 → 无 token 被拒。
  2. 聊天 SSE：建会话 → 发消息 → 收到流式事件序列（START/增量/结束）→ 消息落库 → 成本记录产生。
  3. 知识库：建库 → 上传文档 → 索引状态流转到完成 → 问答命中召回片段。
  4. 工作流：建最简工作流 → 运行 → runtime 状态到终态。
  5. 对外 API：`/ext/v1/**` 无 Key 被拒、合法 Key 通过、错误 Key 被拒。
- 图存储（Neo4j/AGE）在测试中可关闭或 mock，但要在测试配置里显式声明，不许靠本地环境恰好没装来跳过。
- `mvn test` 运行单元测试和无需打包的集成测试。依赖独立服务 JAR 的用例标记为 `packaged-service`，由 Failsafe 在打包后执行。CI 从 `server/` 执行 `mvn clean verify` 跑全量。
- 对 `POST /chat/process` 与 `POST /knowledge-base/qa/process/{qaRecordUuid}` 使用随机端口和真实 HTTP 客户端。让 stub 发出第一段后等待测试端放行，客户端收到增量后才允许生成结束。设置有界等待，确保整包缓冲会让测试失败。记录首事件、首个正文增量和终态的时间。
- 分别断言客户端断开、Redis 计数回落和模型 stub 观察到取消。异常流检查成本与消息的最终状态。断开取消以实测为准，按停止点处理已有缺陷。测试客户端允许传入入口地址，供 S1 复用。

### 2. 配置密钥去默认值

- 全仓扫描 `application*.yml`、`.env.example`、Compose 与 deploy 配置：AES 密钥、数据库/Redis 口令、管理员初始口令、OSS 密钥等不得有可用默认值，只留占位符说明。
- 必填密钥缺失时启动 fail-fast 并给出明确报错，不许静默用空值或默认值启动。
- 若生产环境用过旧 AES 默认值：停下来报告用户，轮换密钥与已加密数据迁移单独决策，本任务不擅自执行。
- 验收扫描：仓库内 grep 不到旧默认值；提交历史里有旧值这一事实在 PR 描述中明示（不假装已消除）。

### 3. 静态缓存失效

- `LocalCache` 的系统配置与模型目录缓存增加 Redis pub/sub 失效：配置/模型变更时广播失效消息，各进程收到后刷新对应缓存。
- 失效消息只带变更类型与 ID，不带敏感值；收到未知消息忽略并打日志。
- 本地起两个 api 实例验证：实例 A 改系统配置/模型，实例 B 在数秒内读到新值，无需重启。
- 事务提交后发布，验证回滚时其他实例不会读到未提交值。通过现有 `AiModelInitializer` 同步更新模型目录和 `LLMContext` 等实际客户端，覆盖平台地址变化、禁用和删除。用两个本地 stub 验证下一次调用到达正确上游。
- 启动、重新订阅和定期校验时从数据库补齐漏掉的变更。记录断线后收敛时间，测试刷新期间并发请求以及重复通知。

### 4. 文件存储定版

- 验证 OSS 实现的上传/下载/删除全链路（用测试 bucket 或 mock，不碰生产数据）。
- 明确默认策略：生产用 OSS，本地存储只作开发与临时文件；配置项与 README 同步说明。
- 存量本地文件是否迁移、生产是否切换，停下来问用户，本任务只做到“可切换且验证过”。

### 5. traceId 贯通

- 入口生成或透传 `X-Trace-Id`（无则生成 UUID），写入日志 MDC 与响应头；异步线程池任务传递 traceId，不靠 ThreadLocal 隐式继承的侥幸。
- SSE 事件与成本记录能关联 traceId（字段或日志均可，选改动最小者并写明）。
- 在本地模型 stub 检查每次调用的 `X-Trace-Id`，并发请求和线程池复用时核对身份与追踪信息，清理已结束请求的 MDC。

### 6. CI

- 新增 GitHub Actions workflow：push/PR 触发后端构建与全量测试（含集成测试，Testcontainers 在 runner 上可用 Docker）。
- 与现有 `deploy.yml` 分开，CI 不做部署；失败必须红，不许 `continue-on-error` 掩盖。

### 7. 多实例风险与直连基线

- 在隔离库中让 A 的图索引停在 DOING，启动 B，检查 `IndexingRecoveryJob` 是否把 A 的任务改为 FAIL。记录启动前后状态、任务主体和时间。发现误判按停止点 1 处理，修复和双执行者复测列入 S3。
- 盘点启动监听、定时任务、进程内锁和 SSE 连接表，至少覆盖工作流恢复、路由画像重建、模型同步、图谱清理。逐项注明所属进程、重复执行后果、保护措施和验证阶段。
- 固定机器资源、JVM、样本文档、模型 stub 输出节奏、并发数、预热与采样次数。分别测空闲聊天、聊天并行批量索引，记录首正文 P95、检索 P95、SSE 并发及失败数、索引文档数/分钟、堆峰值、GC 暂停和数据库连接峰值。保存复跑命令与数据集标识，供 S4、S6 对比。

## 非目标

- 不拆任何服务、不新增微服务模块、不引入 Nacos/Spring Cloud。
- 不改表结构、不改接口契约、不改前端。
- 不重构上帝类（AbstractLLMService / KnowledgeBaseService / CharacterChatService 的拆类是 S2）。
- 不切换生产文件存储、不轮换生产密钥（需用户单独决策）。

## 停止点（遇到先停，报告用户）

1. 集成测试暴露现有 bug：记录复现与影响，先报告再决定修还是登记，不顺手大改业务逻辑。
2. 发现生产在用旧 AES 默认值或默认管理员口令。
3. Testcontainers 与现有测试基础设施冲突、需要大面积改测试基类时。
4. 任何需要真实模型密钥、真实 OSS bucket、生产数据的验证。

## 提交拆分

以下为建议拆分，当前尚未提交；落提交时按实测结果填写命令与测试数。

1. `test: 集成测试基础设施与五条关键链路`
2. `fix(config): 移除密钥默认值并启动 fail-fast`
3. `feat(cache): LocalCache Redis 失效广播`
4. `feat(file): OSS 存储验证与默认策略定版`
5. `feat(observability): traceId 贯通入口、异步与日志`
6. `ci: 后端构建与全量测试 workflow`
7. `test: 记录多实例风险与直连性能基线`

每个提交信息写明验证方式与结果（命令、测试数），不写“已测试”空话。

## 验收标准

- [x] 本地 `mvn -B -ntp test` 全绿（977 项，54.808 秒，0 失败/错误/跳过；common 953、chat 3、admin 0、bootstrap 21）；提交信息在落提交时附命令与测试数。
- [x] 五条关键链路集成测试在 GitHub Actions 跑绿（S0 合并提交 `9f6722f0`，Backend CI #3）。
- [x] 仓库内无可用密钥默认值；缺密钥/长度错误由 `RequiredSecretsTest` 6 项和完整集成上下文验证 fail-fast。生产是否用过旧值及历史提交含旧值另见待决策。
- [x] 双实例配置/模型变更同步验证通过，步骤与耗时见 S0-05。
- [x] 断线补偿（暂停/恢复订阅模拟）、模型实际出站地址、聊天与知识库两条直连 SSE 首段与取消均有证据；真实网络断线与原生 SDK 提供方待补验证。
- [x] 有可复跑的两组性能基线、多实例风险清单和后续责任阶段；已触发停止点有结论（S0-02 已修复，启动误判保留复现并归 S3-02）。
- [x] OSS 上传/下载/删除 mock 契约验证通过；默认策略写入 README、配置注释与 `all_dml.sql` 注释。生产 OSS 切换和存量本地文件迁移未执行，待决策。
- [x] 请求可通过 traceId 串起入口、异步任务、SSE 与成本记录（已测 OpenAI 兼容流式路径）；SSE 事件体本身不加字段，关联使用响应头、MDC 和成本日志。
- [x] diff 自查：未新增表/列/迁移、未改接口路径或前端；仅将 019/020 既有列同步进全量脚本并修复已确认 bug。明确行为变化：密钥缺失 fail-fast、密码找回改为随机一次性临时密码（旧未消费链接失效）、SSE 断开取消、KB 问答锁提前释放、缓存/模型目录刷新改为跨进程事件与原子快照；PR 描述需按此清单明示。

## 回滚

全部为增量改造：集成测试与 CI 可独立回滚；缓存失效可通过配置开关关闭广播、退回单进程行为；密钥去默认值回滚时注意不要把旧默认值写回仓库。
