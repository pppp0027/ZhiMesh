# ZhiMesh

ZhiMesh 是一个基于 Java 17、Spring Boot、LangChain4j 与 Vue 3 的 AI 应用平台，提供聊天、知识库 RAG、角色长期记忆、工作流、模型平台管理、绘图、语音和 MCP 集成，并包含独立的 RAGAS 评估与接口性能测试工具。

## 项目结构

| 目录 | 内容 |
| --- | --- |
| [`server/`](server/) | Spring Boot 后端，8 模块 Maven 工程：`zhimesh-kernel`（共享内核）、`zhimesh-contract`（服务间契约）、`zhimesh-common`（按 `platform`/`chat`/`knowledge`/`indexing` 域分组）、`zhimesh-chat`、`zhimesh-admin`、`zhimesh-bootstrap`（core 入口）、`zhimesh-knowledge`（knowledge 入口）、`zhimesh-indexing-worker`（worker 入口） |
| [`admin-web/`](admin-web/) | 管理后台 |
| [`user-web/`](user-web/) | 用户端 |
| [`mcp-servers/`](mcp-servers/) | 领域 MCP 演示服务（stdio / Streamable HTTP）与种子数据 |
| [`docker/`](docker/) | 本地 Docker Compose 与 Nginx 网关 |
| [`deploy/`](deploy/) | 生产环境 Compose 编排与发版/回滚说明 |
| [`scripts/`](scripts/) | 流程图生成脚本与角色级 eval 跑分器 |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | 后端架构、2+1 进程边界、模块/域结构地图与 ArchUnit 守卫说明 |
| [`docs/tasks/`](docs/tasks/README.md) | 微服务拆分与结构重构任务、验收记录与风险清单 |
| [`ragas-evaluation/`](ragas-evaluation/) | RAGAS 实验、结果整理与 API 性能测试 |

## 技术栈

- 后端：Java 17、Spring Boot 3.5.x、LangChain4j 1.14.x、MyBatis-Plus
- 前端：Vue 3、TypeScript、Vite、Pinia
- 数据：PostgreSQL 16、pgvector、Redis；图检索可选 Apache AGE 或 Neo4j
- 部署：Docker Compose、Nginx
- 评估：Python、RAGAS、接口延迟/吞吐量测试

## 快速开始

### 1. 初始化数据库

需要 PostgreSQL 16；使用 pgvector 时先启用 `vector` 扩展（使用 Apache AGE 时另启用 `age`）。全量初始化脚本不包含默认管理员账号或密码，管理员通过同一数据库会话中的 `zhimesh.admin_email` 和 `zhimesh.admin_password_hash` 显式写入，密码哈希必须是 BCrypt `$2a$` cost 10-16（可用项目依赖的 jBCrypt 生成）：

```bash
jshell --class-path ~/.m2/repository/org/mindrot/jbcrypt/0.4/jbcrypt-0.4.jar <<'EOF'
import org.mindrot.jbcrypt.BCrypt;
System.out.println(BCrypt.hashpw("replace-with-strong-password", BCrypt.gensalt(12)));
EOF
```

在仓库根目录执行以下脚本（将 `<generated-hash>` 替换为上一步生成的哈希；`all_dml_cn.sql` 可按需要换成 `all_dml_en.sql`）：

```bash
psql "$DATABASE_URL" <<'SQL'
CREATE EXTENSION IF NOT EXISTS vector;
SET zhimesh.admin_email = 'admin@example.com';
SET zhimesh.admin_password_hash = '$2a$12$<generated-hash>';
\i server/db_migration/all_ddl.sql
\i server/db_migration/all_dml.sql
\i server/db_migration/all_dml_cn.sql
\i server/db_migration/verify_schema.sql
\i docker/init-vector-tables.sql
\i server/db_migration/051_split_service_db_roles.sql
SQL
```

`docker/init-vector-tables.sql` 对应默认嵌入模型 `local:bge-small-zh-v1.5`（512 维）。更换嵌入模型时，需在启用 `051` 前按实际模型后缀和维度创建对应的 `adi_knowledge_base_embedding[_<suffix>]` 表，再由 `051` 授予 knowledge 与 worker 组角色权限。

使用分账号部署时，再以数据库管理员身份创建三个服务登录账号并绑定 `051` 组角色：

```bash
ZHIMESH_DB_HOST=127.0.0.1 ZHIMESH_DB_ADMIN_USERNAME=postgres \
ZHIMESH_DB_ADMIN_PASSWORD='<admin-password>' \
ZHIMESH_CORE_DB_PASSWORD='<core-password>' \
ZHIMESH_KNOWLEDGE_DB_PASSWORD='<knowledge-password>' \
ZHIMESH_WORKER_DB_PASSWORD='<worker-password>' \
docker/init-db-roles.sh
```

### 2. 启动后端

必填密钥没有可用默认值，缺失或不合法时启动会 fail-fast：`ZHIMESH_ENCRYPT_AES_KEY`（必须恰好 16 个 UTF-8 字节，可用 `openssl rand -hex 8` 生成）、`ZHIMESH_DB_PASSWORD`、`ZHIMESH_REDIS_PASSWORD`。选择 Neo4j 时还需 `ZHIMESH_NEO4J_PASSWORD`，配置 `ZHIMESH_MAIL_HOST` 或 `ZHIMESH_MAIL_USERNAME` 时还需 `ZHIMESH_MAIL_PASSWORD`。已有加密数据的环境必须沿用现有 AES 密钥，不能随意重新生成。

```bash
export ZHIMESH_ENCRYPT_AES_KEY="$(openssl rand -hex 8)"
export ZHIMESH_DB_PASSWORD="<db-password>"
export ZHIMESH_REDIS_PASSWORD="<redis-password>"
# 使用 Neo4j 时：export ZHIMESH_NEO4J_PASSWORD="<neo4j-password>"
# 启用邮件时：export ZHIMESH_MAIL_HOST=... ZHIMESH_MAIL_USERNAME=... ZHIMESH_MAIL_PASSWORD=...
cd server
cp zhimesh-bootstrap/src/main/resources/application-dev.yml.example zhimesh-bootstrap/src/main/resources/application-dev.yml
# 按需编辑数据库主机、Redis、向量库和图数据库等非敏感配置
mvn -pl zhimesh-bootstrap -am package -DskipTests
java -jar zhimesh-bootstrap/target/zhimesh-bootstrap-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev
```

### 3. 启动两个前端

根目录不是 Node workspace，两个前端应分别执行：

```bash
cd admin-web
pnpm install
pnpm dev
```

```bash
cd user-web
pnpm install
pnpm dev
```

### 4. 使用 Docker

Compose 默认启动真 2+1 拓扑：core（`api`）通过内部令牌调用独立 `knowledge` 进程，`indexing-worker` 消费持久化索引任务，三个进程分别使用 `svc_core`、`svc_knowledge`、`svc_worker` 登录 PostgreSQL。`ZHIMESH_KNOWLEDGE_MODE`、`ZHIMESH_KNOWLEDGE_INDEXING_MODE`、`ZHIMESH_KNOWLEDGE_WRITE_MODE` 默认均为 `remote`，`ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN` 在 core 与 knowledge 两侧均必填。

先按“初始化数据库”完成 `all_ddl.sql`、向量表、`051_split_service_db_roles.sql` 和三个登录账号，然后：

```bash
cd docker
cp .env.example .env
# 填写三个服务各自的数据库密码、Redis、AES 和内部服务令牌
docker compose up -d --build
```

Compose 默认提供用户端 `/`、管理端 `/admin/` 和后端 `/api/`。

#### 切回 local 回滚

1. 在 `docker/.env` 将三个 `ZHIMESH_KNOWLEDGE_*_MODE` 改为 `local`。
2. 将 `ZHIMESH_CORE_DB_USERNAME` / `ZHIMESH_CORE_DB_PASSWORD` 切回具备完整 schema 权限的单账号；同时将 knowledge 与 worker 的 DB 用户名、密码指向同一单账号（保持 Compose 配置完整）。
3. 设置 `ZHIMESH_API_INDEXING_CONSUMER_ENABLED=true`、`ZHIMESH_API_CLAIM_TYPES=FULLTEXT,EMBEDDING,GRAPH`、`ZHIMESH_API_RECOVERY_ENABLED=true`、`ZHIMESH_API_RECONCILE_ENABLED=true`、`ZHIMESH_API_ROUTE_PROFILE_SCHEDULER_ENABLED=true`。保留 `ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN`，Compose 解析仍会校验该必填项。
4. 执行：

   ```bash
   docker compose stop knowledge indexing-worker
   docker compose up -d --no-deps --force-recreate api
   docker compose up -d --no-deps --force-recreate gateway
   ```

最后一步必须重建 `gateway` 容器。Nginx 在启动时解析并缓存 `api` 容器地址，只重建 `api` 会继续使用旧上游地址，导致 `/api` 返回 `502`。

回滚后 core 在进程内执行知识库读写、索引消费与后台任务，无需数据迁移。恢复默认 remote 拓扑时，把三个 mode 改回 `remote`、DB 账号切回分账号并重新启动 `knowledge` 与 `indexing-worker`。

## 文件存储策略

- 生产环境默认使用 OSS：在 `adi_sys_config` 将 `storage_location` 设为 `2`，并在 `storage_location_ali_oss` 配置 `endpoint`、`bucket_name`、`access_key_id`、`access_key_secret`。凭据只通过部署环境配置，不提交到仓库。
- 本地存储（`storage_location=1`）仅用于开发与临时文件；`all_dml.sql` 的种子仍为 `1` 以便本机启动，新装生产环境需显式切换。
- 存量本地文件迁移与生产 OSS 切换需要单独决策和执行，不要在未核对旧文件访问路径前直接切换。

## 缓存与追踪

- 系统配置与模型目录通过 Redis pub/sub 跨进程失效，默认启用。设置 `ZHIMESH_CACHE_BROADCAST_ENABLED=false`（或 `zhimesh.cache.broadcast-enabled=false`）可退回单进程行为；`ZHIMESH_CACHE_RECONCILE_MS` 控制定期从数据库校准的周期，默认 60000ms。
- 入口校验或生成 `X-Trace-Id`，写入响应头、日志 MDC 与模型成本日志，并在调用 OpenAI 兼容模型时透传该请求头；未传或非法值自动生成 UUID。

## 测试与 CI

在后端根目录执行与 CI 相同的完整验证。

```bash
cd server
mvn -B -ntp clean verify
```

- `mvn test` 运行单元测试和不依赖服务 JAR 的集成测试。完整验证会按模块顺序构建 indexing-worker 和 knowledge，再由 bootstrap 的 Failsafe 启动独立 JVM，执行标记为 `packaged-service` 的测试。
- 进程测试报告位于 `zhimesh-bootstrap/target/failsafe-reports/`，其余测试报告位于各模块的 `target/surefire-reports/`。
- 需要 Docker：集成测试通过 Testcontainers 启动 `pgvector/pgvector:pg16` 与 `redis:7.4-alpine`，模型、embedding、邮件和图存储使用本地 stub/mock，不调用真实收费接口或真实 OSS。
- CI 配置见 `.github/workflows/backend-ci.yml`（push/PR 触发全量测试并校验集成测试执行，不部署）。
- 直连性能基线与多实例风险清单见 [`docs/tasks/S0-safety-net.md`](docs/tasks/S0-safety-net.md)。

## 开发约定

- 不提交真实 `.env`、数据库文件、日志、IDE 配置、`node_modules`、`dist`、`target` 和运行时上传目录。
- 数据库结构变化必须同步更新全量 DDL、编号迁移、实体/Mapper 与 `verify_schema.sql`。
- 所有文档统一放在 `docs/` 对应分类，仓库只保留根目录本 README。
- 不在仓库写入真实密钥或可用默认值；AES、数据库、Redis 等必填项缺失会启动失败。
- 管理员初始账号通过数据库初始化会话变量显式创建，首次部署后应立即修改管理员口令并轮换所有示例密钥。
- 历史提交中仍包含已从当前工作树移除的旧默认值；若生产环境曾使用旧值，应单独安排密钥轮换和已加密数据迁移，禁止把旧值写回仓库。

## 许可证

项目采用 [MIT License](LICENSE)。
