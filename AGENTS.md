# ZhiMesh 开发规范（Agent 通用）

本文件是所有 AI 编码 Agent（Claude Code、Codex、Antigravity 等）在本仓库工作的共同规范。`CLAUDE.md` 只做入口引用，规则以本文件为准；改规则时改这里，不要在各 Agent 的文件里复制分叉。

## 项目全貌

ZhiMesh 是 Java 17 / Spring Boot 3.5.x / LangChain4j 的 AI 应用平台（聊天、知识库 RAG、角色长期记忆、工作流、模型管理、绘图、MCP），前端为两个 Vue 3 应用。

| 目录 | 内容 |
| --- | --- |
| `server/` | 后端多模块 Maven 工程 |
| `user-web/`、`admin-web/` | 用户端、管理端（各自独立的 pnpm 工程，根目录不是 workspace） |
| `docker/` | 本地 Compose + Nginx 入口 |
| `deploy/` | 生产 Compose 与发版/回滚说明 |
| `docs/tasks/` | 微服务拆分任务文档、验收记录与风险清单 |
| `mcp-servers/`、`ragas-evaluation/`、`scripts/` | MCP 演示服务、RAGAS 评估、辅助脚本 |

后端模块：`zhimesh-kernel`（共享非业务内核）、`zhimesh-contract`（服务间契约 Port/DTO/模型）、`zhimesh-common`（过渡业务层，内部按 `platform`/`chat`/`knowledge`/`indexing` 四域分组）、`zhimesh-chat` / `zhimesh-admin`（公开控制器）、`zhimesh-bootstrap`（core 入口与 ArchUnit/集成测试）、`zhimesh-knowledge`（knowledge 入口）、`zhimesh-indexing-worker`（worker 入口）。结构地图与包归属见 `docs/ARCHITECTURE.md`。

## 当前架构：2+1，不要按单体老习惯改

系统已拆为三个进程，代码仍是单仓多入口、共享 `zhimesh-common`：

- **core**（bootstrap，9999）：登录鉴权、聊天 SSE、工作流、模型目录、成本、公开 API。
- **knowledge**（9997）：知识库 CRUD、检索、图谱/向量/BM25，只暴露 `/internal/v1/knowledge/**`。
- **indexing-worker**（无 HTTP）：领取持久化索引任务做切片、向量、全文、图谱构建。

拆分进度与下一步以 `docs/tasks/README.md` 为准。已完成 S0 安全网、S2 端口划界、S3 持久化索引任务、S4 独立 worker、S5 独立 knowledge；未完成 S1 ArgusGate 网关接入、S6 联合验收；platform 是否拆分等 S6 数据决策，**不要擅自开拆 platform 或新服务**。

### 边界红线

- core 访问知识库只能经三个 Port（位于 `zhimesh-contract`）：`KnowledgeRetrievalPort`、`KnowledgeWritePort`、`IndexingTaskPort`（含各自 HTTP 实现与 Routing 开关）。禁止在 core 侧新增直查/直写知识库内部表（`adi_knowledge_base*` 家族）的代码路径，且受 `ArchitectureBoundaryTest`（ArchUnit）约束。
- `com.pppp.zhimesh.common` 顶层包仅允许 `platform`/`chat`/`knowledge`/`indexing`，新增顶层包须先在 `docs/ARCHITECTURE.md` 登记。
- knowledge 对 core 的表（user、team、model_platform、file、ext_api_key、sys_config）只允许只读查询；禁止写用户、会话、消息、工作流、成本表。
- 表归属与 DB 角色权限以 `server/db_migration/051_split_service_db_roles.sql` 为准：core 对知识库内部表零权限，worker 权限最窄。新增表必须先定归属，再同步更新 051 的角色授权清单。
- 内部接口鉴权不许削弱：`InternalServiceAuthFilter` 的 token 常量时间比较、未配置 fail-closed、契约版本、请求预算、匿名身份不得冒充 admin，改动必须有对应测试。
- knowledge / worker 靠启动类的组件排除清单装配。新增 `@Scheduled` 任务、过滤器、控制器时，必须逐个确认它在三个进程里是否应该运行，并更新排除清单；不要默认“装了就会在对的进程跑”。
- 三个 mode 开关（`ZHIMESH_KNOWLEDGE_MODE` / `INDEXING_MODE` / `WRITE_MODE`）是 local/remote 回滚通道。改默认值、改 Routing 语义属于部署行为变更，必须在任务文档里写明并单独确认，不要顺手改。
- 服务间调用不走网关；ArgusGate 只做边缘入口和模型路由（S1 未接入前入口是 Nginx）。

## 构建与测试

```bash
cd server
mvn -B -ntp clean verify   # 与 CI 相同的完整验证，交付前必须跑这个
```

- 需要 Docker：集成测试用 Testcontainers 起 pgvector 与 Redis，模型/embedding/邮件/图存储用 stub/mock，**禁止在测试里调用真实收费模型或真实 OSS**。
- `mvn test` 不跑依赖服务 JAR 的进程测试（Failsafe `packaged-service`）；只跑 `test` 不能宣称全量通过。
- 前端在各自目录 `pnpm install && pnpm dev`，不要在根目录装依赖。
- 报告结果时写明实际跑的命令和通过/失败数；没跑的就说没跑，不许用“应该没问题”代替证据。

## 数据库变更

- 结构变化必须四处同步：全量 DDL（`server/db_migration/all_ddl.sql`）、编号迁移（下一个序号）、实体/Mapper、`verify_schema.sql`；涉及表归属再加 051 角色清单。
- 迁移脚本要幂等、可重跑；不写真实密码，登录账号由部署方绑定 NOLOGIN 组角色。
- 索引任务相关改动必须保持租约/围栏语义：过期执行者不能覆盖新结果，任务接管后只有一个有效产物。

## 密钥与配置

- 仓库里不许出现真实密钥或可用默认值；必填密钥（AES、DB、Redis 等）缺失必须启动 fail-fast，不要为了“本地能跑”加默认值。
- 历史提交里有已移除的旧默认值，禁止把旧值写回仓库或文档。
- 不提交 `.env`、数据库文件、日志、IDE 配置、`node_modules`、`dist`、`target`、运行时上传目录。
- 管理员账号只通过初始化会话变量显式创建，不写死默认账号密码。

## 任务与交付流程

- 大改动先有任务文档：放 `docs/tasks/`，写清范围、非目标、停止点、提交拆分和可观察的验收项（真实数据/真实调用，不接受骨架或空状态充数）。阶段完成后更新 `docs/tasks/README.md` 的状态。
- 动手前先列拟修改文件和实施顺序；遇到任务文档的停止点停下来报告，不要自行扩大范围。
- 提交按逻辑拆分，提交信息写明验证命令与结果。走分支 + PR 合并，不直接推 `main`。
- 文档统一放 `docs/` 对应分类，根目录只保留 README 与本规范文件。
- 完成度按验收项算，不按文件数/行数算；骨架、占位页、空状态不算完成。

## 必须先经用户确认的事

- 生产流量切换、生产 Compose 变更、存量文件迁移、OSS 切换。
- 密钥轮换、已加密数据迁移、删除旧数据。
- 调用真实收费模型、真实 OSS 或其他产生费用的外部服务。
- 新拆服务、改 mode 默认值、改 DB 角色权限范围。

## 代码约定

- 沿用现有分层与命名：控制器在 chat/admin，业务在 common 的 service/rag/workflow/languagemodel，实体与 Mapper 一一对应。
- SSE 相关改动注意：emitter 映射在进程内、并发计数走 Redis、断开必须释放连接与计数。
- 系统配置与模型目录的缓存失效走 Redis pub/sub，不要新增进程内静态缓存绕过它。
- 入口 traceId（`X-Trace-Id`）要透传到日志 MDC、成本记录和内部调用，不要在新链路里丢弃。
- 成本记账是横切关注点：新增模型调用路径必须接入用量记录，重复请求不能重复计费。
