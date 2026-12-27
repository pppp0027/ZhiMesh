# S1-B 隔离验收记录

2026-12-27，Asia/Shanghai。ZhiMesh 基线 `ca171d3f`，ArgusGate `86c20dffbe80a6f6fe0a95cb6e84ed043a268b79`。入口与鉴权见 [路由清单](S1-B-argusgate-routes.md)。

## 旧 ext 客户端例外（第 6.6 节）

20:36 单独执行 `python3 ../scripts/s1b/verify.py legacy`。旧客户端只带合法业务 Authorization 请求 `POST /api/ext/v1/knowledge`，traceId `2a664030f306465ea37ee2865039ba34`。网关返回 401，authFailure=missing、upstreamAttempts=0，core 无该请求。相同业务凭证直连成功。触发停止点后已报告，并用 `./s1b-entry.sh direct` 恢复隔离入口，含健康检查耗时 2 秒。

用户已确认方案 A，接受兼容性阻塞，保留旧客户端使用的原 Nginx → core 直连入口。切换命令作用于整个 `/api/`，网关模式下 ext 必须携带双凭证，仅用于隔离演练。正式统一入口前仍需验证单凭证兼容和撤销同步。

恢复直连后再次执行 `python3 ../scripts/s1b/verify.py rollback`，旧凭证返回 ORBIT729，登录、上传和查询参数下载通过，聊天三段在 19、370、720 ms 到达（traceId `873d09a68f744f3b87a6e919e1463bef`）。

## 环境与复现

WSL2、Java 17.0.21、Maven 3.9.12、Docker 29.8.2、Compose v5.5.1。Compose 项目 zhimesh-s1b，Nginx 1.27、pgvector pg16、Redis 7.4、独立网络与卷。仅发布 127.0.0.1:18761。api、knowledge、indexing-worker 分别以 svc_core、svc_knowledge、svc_worker 连接，三个 mode 均为 remote，图存储 none。两端使用本地 s51 前端镜像，后端以本轮 Maven 产出的三个 JAR 覆盖容器内程序。模型使用隔离网络内的 Python 3.12 stub，问答检索使用真实知识库和 worker 的 FULLTEXT 索引。

在仓库外准备临时目录 S1B_DIR，将 ArgusGate 在上述提交的干净检出放入其 argusgate 子目录。在该检出执行 `mvn -B -ntp -pl gateway-core -am package -DskipTests`，确认 `git rev-parse HEAD` 等于上述完整提交号。将 ZhiMesh 全量构建的 bootstrap、knowledge、indexing-worker 三个 SNAPSHOT JAR 按原名复制到 S1B_DIR。回放客户端依赖 Python 3 和 requests，启用断言。

在 docker 目录导出以下环境变量。所有凭证按本次实验随机生成，只在运行环境中传递。

- `COMPOSE_PROJECT_NAME=zhimesh-s1b`、`COMPOSE_FILE=docker-compose.yml:docker-compose.s1b-test.yml`、`HTTP_PORT=18761`、`HTTP_BIND_ADDRESS=127.0.0.1`、`IMAGE_VERSION=s51`、`ZHIMESH_DB_HOST=postgres` 和仓库外目录 `S1B_DIR`。
- `POSTGRES_PASSWORD`、`ZHIMESH_{CORE,KNOWLEDGE,WORKER}_DB_PASSWORD` 三项、`ZHIMESH_REDIS_PASSWORD`、16 字节 `ZHIMESH_ENCRYPT_AES_KEY`、`ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN`。
- `S1B_ADMIN_EMAIL` 使用独立测试邮箱，`S1B_PASSWORD` 为实验登录凭证，`S1B_HASH` 为对应 BCrypt 2a 哈希（cost 10）。`S1B_EXT_KEY` 是客户端网关 Key，`S1B_KEY_HASH` 是对应 SHA-256 小写十六进制摘要。

在全新隔离数据库执行以下步骤。先等 PostgreSQL 就绪，再通过 psql 会话初始化。用查询返回的两列分别设置 S1B_USER_ID 和 S1B_CHARACTER，按 prepare 输出设置 S1B_A、S1B_B，等待索引完成。S1B_TRUSTED_PROXY 取 Nginx 在项目 default 网络的地址，切换后核对地址一致。

```bash
docker compose up -d postgres redis stub user-web admin-web
docker compose exec -T postgres pg_isready -U postgres -d zhimesh
docker compose exec -T postgres psql -X -U postgres -d zhimesh < ../scripts/s1b/init.sql
docker compose exec -T postgres bash /roles.sh
docker compose up -d --wait api knowledge indexing-worker gateway
docker compose exec -T postgres psql -U postgres -d zhimesh -Atc "select c.user_id,c.uuid from adi_character c join adi_user u on c.user_id=u.id where u.email='user@s1b.invalid'"
docker inspect -f '{{(index .NetworkSettings.Networks "zhimesh-s1b_default").IPAddress}}' zhimesh-s1b-gateway-1
docker compose up -d --wait argusgate
python3 ../scripts/s1b/verify.py prepare
python3 ../scripts/s1b/verify.py direct
./s1b-entry.sh gateway
python3 ../scripts/s1b/verify.py gateway
python3 ../scripts/s1b/verify.py legacy
./s1b-entry.sh direct
python3 ../scripts/s1b/verify.py rollback
```

## 入口与上传

- 直连及网关两端的 / 和 /admin/ 均返回 HTML。取注册验证码并读取实验 Redis 的验证码完成注册，用户与管理员登录成功。管理员调用模型搜索返回分页数据，匿名或普通用户附带 X-User-Id、X-Caller-Admin、X-Role、X-Team-Id、X-Is-Admin、X-Gateway-Owner 仍返回 401。前端源码零改动，覆盖范围为页面入口及 API 回放。
- 两端上传 2097152、10484736 字节成功，带 token 及含空格、加号的查询参数下载，逐字节相等。批量上传两份文档均解析成功并入队。
- 10485761 字节单文件和 3 × 7 MiB 请求由 core 拒绝，HTTP 200、success=false、B0003。原错误文本为 Global exception，无法从响应区分单文件与总量。初次网关回放 21 MiB 曾出现 502，core 日志显示 22020449 > 20971520。仅在隔离环境设置 SERVER_TOMCAT_MAX_SWALLOW_SIZE=22MB 后重新按直连、网关顺序回放，两端均收到 B0003。3 × 8 MiB 直连仍由 core 拒绝，网关提前返回 413 PAYLOAD_TOO_LARGE。
- 网关下对 ext 知识库、管理员模型搜索、聊天路径发 DELETE 均返回 405，网关日志 upstreamAttempts=0。Nginx 切换到网关耗时 2 秒，回滚耗时 1 秒（脚本整数秒）。回滚后登录、旧 ext Authorization、上传下载、聊天 SSE 成功，首字 25 ms。

## 鉴权与限流证据

同一知识库 A 的问题经直连和网关均返回 ORBIT729，B 返回 LUNAR483。stub 仅回显模型实际收到的文档标记，问题本身不含标记。业务 Key 由公开 API 生成或读取，日志只留 traceId。

| 用例 | HTTP 与责任层 | 网关回放 traceId |
| --- | --- | --- |
| E1 仅携带业务凭证 | 401，zhimesh-ext，authFailure=missing，upstreamAttempts=0，core 无该请求 | babee8915f774cbcb97febb5a637913a |
| E2 网关凭证有效、业务凭证错误 | 401，网关转发 1 次，core ExtApiAuthFilter 拒绝 | 8b4fbc76b67a41d99e656a44e7fb80aa |
| E3a 网关凭证有效、合法角色 Key 请求知识库 | 401，网关转发 1 次，core ExtApiAuthFilter 拒绝 | 71a5b94a017f4863a86823175ec0fa2e |
| E3b A、B 资源绑定 | 200，各自仅返回所属库标记 | f7b14d6cb63f45b7a985454af5bdaf80、64952f3b072746ff9e2501a598a0ded3 |
| E4 两者有效且资源匹配 | 200，网关与业务均通过 | 89aa8f7e109e4c4daf168961d7397b60 |

ExtApiKbQaReq 只有 query、model、response_mode，知识库 UUID 取自业务凭证。按确认口径记录跨类型拒绝及同类型资源隔离。现有接口无法单独指定 B 并携带 A 的 Key 发起显式跨库请求。

2026-12-27 20:30:14，16 线程突发回放，每次给出不同的伪造转发地址。admin 18 个请求有 8 个网关 CLIENT_IP 429，其余 10 个由 core 拒绝普通用户。用户模型列表 18 个均为 200。ext 55 个请求中 Nginx IP 限流 34 个（HTML 429），网关 API_KEY 限流 12 个（JSON 429），剩余 9 个由 core 拒绝普通登录凭证。

## 可观测性与差异

2026-12-27 20:30:44 从 ArgusGate Console 数据接口 `/actuator/console/metrics?window=5m&routeId=…` 读取。下列为 5 秒桶最大 QPS 和窗口延迟，含首次 502 及鉴权、限流演练。未命中具体路由的 405 和 Nginx 提前拒绝的请求未计入三行。

| routeId | 请求数 | 峰值 QPS | 状态分布 | P50 / P95 (ms) |
| --- | ---: | ---: | --- | ---: |
| zhimesh-user | 64 | 6.6 | 200 × 62，413 × 1，502 × 1 | 14.68 / 220.34 |
| zhimesh-admin | 24 | 3.6 | 200 × 2，401 × 14，429 × 8 | 4.66 / 12.30 |
| zhimesh-ext | 27 | 5.4 | 200 × 3，401 × 12，429 × 12 | 3.23 / 126.39 |

traceId `2592f51b1de54b438ab41f7939fd9be1` 在网关命中 zhimesh-user，POST /api/chat/process，200，1082 ms，1 次上游调用。core 的 TraceFilter 和 LLMCallRecordService 带同一 traceId，成本日志关联 adi_llm_call_record.id=29（source_type=1，source_id=18，local-test，12 入 / 3 出）和 30（source_type=6，10 入 / 2 出）。表内通过日志 record id 关联。

检查 Nginx、ArgusGate、stub、Redis、PostgreSQL、core、knowledge、worker 日志，测试的登录密码、业务与网关 Key、内部 token、Redis 口令、core DB 口令、AES 值和查询串 token 标记均无匹配。

## SSE 回放

相同用户、新会话、相同知识库和同一模型 stub。每次请求从发送开始计时，到客户端收到完整的第一条模型文本 data 行为首字。首字不包含 START 或状态事件。用两轮回放区分首次启动和预热后的表现。

| 项目 | 直连 | 网关 |
| --- | --- | --- |
| 首轮普通聊天 | core 重启后首条 514 ms，预热复测 33 ms | 28 ms，后续 379、729 ms |
| 首轮长流 | 65.113 s，65 段 | 65.052 s，65 段 |
| 首轮断开 | 285 ms 内 Nginx → core 连接关闭、Redis 1 → 0、stub 收到取消 | 240 ms 内 ArgusGate → core 连接关闭、Redis 1 → 0、stub 收到取消 |
| 首轮并发 | 同用户上限 1，第二条 HTTP 200、event:[ERROR]、Responding... | 结果一致，关闭第一条后三项释放耗时 243 ms |
| 首轮知识库问答 | 首字 188 ms，ORBIT729 | 首字 69 ms，ORBIT729，traceId `66728f27af0d458489591b02b2f424e4` 在 knowledge 日志可查 |

中断探针比较网关网络命名空间 /proc/net/tcp 和 tcp6 中对端 9999 的 ESTABLISHED 连接，读取用户活跃集合 SCARD，另核对 stub 的同 traceId cancelled 记录。网关侧样本 `f0c8a4c054414fb7b57d23d0f8a85f3d` 关闭的本地端口为 0xC2E4。正常聊天均按 START、两次 STATE_CHANGED、模型文本、DONE、META 到达，知识库问答按 START、模型文本、DONE、META 到达。两端 Content-Type 均为 text/event-stream。本轮 core 流中未观测到独立注释心跳。

调试直连断开探针期间，连续五次取消使 ModelHealthService 将唯一的 stub 标为 UNHEALTHY。紧接的知识库异步调用出现 A0025，客户端 90 秒超时。等模型健康保护和活跃集合恢复后重跑，按脚本固定顺序的两次断开和后续问答均正常。此现象发生于网关切换前。

### 使用仓库回放脚本的复测

| 项目 | 直连 | 网关 |
| --- | --- | --- |
| 聊天三段到达时间 | 19、370、720 ms | 34、384、735 ms |
| 慢速生成 | 65 段，65.045 s | 65 段，65.055 s |
| 客户端断开 | 253 ms 内 TCP 关闭、SCARD 1 → 0、stub cancelled | 290 ms 内三项均确认，traceId `464e212f4fe34acea2d4c4f1814a5ced` |
| 并发第二条 | HTTP 200，ERROR、Responding... | HTTP 200，ERROR、Responding... |
| 知识库问答 | 首字 183 ms，三段，命中 A | 首字 127 ms，三段，命中 A，traceId `b8537609b88b44bb88b9b91f160cdce1` |

两轮内部各自先测直连再切换，脚本断言正常完成、文本顺序、分段间隔及资源绑定。第二轮 ext 四情形、两层限流、错误方法拒绝与首次结果一致。独立新库运行 init.sql 和 init-db-roles.sh 成功。

## 全量验证

每次在 server 执行 `mvn -B -ntp clean verify`。Java 17、Docker Testcontainers，包含 ArchUnit 和 Failsafe packaged-service。下表耗时取 Maven 汇总。

| 阶段 | Surefire | Failsafe | 失败 / 错误 / 跳过 | 耗时 |
| --- | ---: | ---: | --- | --- |
| 基线 | 1084 | 5 | 0 / 0 / 0 | 05:09 |
| 入口切换 | 1084 | 5 | 0 / 0 / 0 | 04:57 |
| 路由配置 | 1084 | 5 | 0 / 0 / 0 | 04:46 |
| 隔离验收脚本 | 1084 | 5 | 0 / 0 / 0 | 04:31 |
