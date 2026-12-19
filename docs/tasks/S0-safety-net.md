# S0 安全网：拆分前置改造

状态：待实施
前置：无（微服务拆分第一步）
后续：S1 ArgusGate 接入（`S1-argusgate-integration.md`），S0 验收通过后才开工

## 背景

ZhiMesh 现在是模块化单体：`server/` 四个 Maven 模块（zhimesh-common / zhimesh-chat / zhimesh-admin / zhimesh-bootstrap），common 集中了 RAG、工作流、模型接入、实体与数据层，chat/admin 主要是控制器。目标形态是 platform / chat-agent / knowledge 三个服务加 indexing-worker，实际先做到 core + knowledge + worker（2+1）。

拆进程之前必须先有安全网。2026-12-19 架构审查确认的现状：

- 162 个测试文件全是单元测试，无 SpringBootTest / Testcontainers / MockMvc，关键链路改坏没有自动报警。
- `application*.yml` 中存在 AES 密钥等硬编码默认值，仓库公开可见。
- 系统配置与模型目录存在静态本地缓存（`LocalCache.CONFIGS`、`MODEL_ID_TO_OBJ`），多进程后变更无法失效其他进程。
- 文件存储默认本地路径并挂 Compose 卷，多服务共享本地卷是假拆分。
- 无全链路 traceId，后续跨服务排查无抓手。

本任务只补安全网，**不拆服务、不改业务逻辑、不改表结构**。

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
- 集成测试与单元测试分开命名/分组，`mvn test` 默认全跑；若集成测试耗时明显，提供 profile 说明但 CI 必须跑全量。

### 2. 配置密钥去默认值

- 全仓扫描 `application*.yml`、`.env.example`、Compose 与 deploy 配置：AES 密钥、数据库/Redis 口令、管理员初始口令、OSS 密钥等不得有可用默认值，只留占位符说明。
- 必填密钥缺失时启动 fail-fast 并给出明确报错，不许静默用空值或默认值启动。
- 若生产环境用过旧 AES 默认值：停下来报告用户，轮换密钥与已加密数据迁移单独决策，本任务不擅自执行。
- 验收扫描：仓库内 grep 不到旧默认值；提交历史里有旧值这一事实在 PR 描述中明示（不假装已消除）。

### 3. 静态缓存失效

- `LocalCache` 的系统配置与模型目录缓存增加 Redis pub/sub 失效：配置/模型变更时广播失效消息，各进程收到后刷新对应缓存。
- 失效消息只带变更类型与 ID，不带敏感值；收到未知消息忽略并打日志。
- 本地起两个 api 实例验证：实例 A 改系统配置/模型，实例 B 在数秒内读到新值，无需重启。

### 4. 文件存储定版

- 验证 OSS 实现的上传/下载/删除全链路（用测试 bucket 或 mock，不碰生产数据）。
- 明确默认策略：生产用 OSS，本地存储只作开发与临时文件；配置项与 README 同步说明。
- 存量本地文件是否迁移、生产是否切换，停下来问用户，本任务只做到“可切换且验证过”。

### 5. traceId 贯通

- 入口生成或透传 `X-Trace-Id`（无则生成 UUID），写入日志 MDC 与响应头；异步线程池任务传递 traceId，不靠 ThreadLocal 隐式继承的侥幸。
- SSE 事件与成本记录能关联 traceId（字段或日志均可，选改动最小者并写明）。

### 6. CI

- 新增 GitHub Actions workflow：push/PR 触发后端构建与全量测试（含集成测试，Testcontainers 在 runner 上可用 Docker）。
- 与现有 `deploy.yml` 分开，CI 不做部署；失败必须红，不许 `continue-on-error` 掩盖。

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

1. `test: 集成测试基础设施与五条关键链路`
2. `fix(config): 移除密钥默认值并启动 fail-fast`
3. `feat(cache): LocalCache Redis 失效广播`
4. `feat(file): OSS 存储验证与默认策略定版`
5. `feat(observability): traceId 贯通入口、异步与日志`
6. `ci: 后端构建与全量测试 workflow`

每个提交信息写明验证方式与结果（命令、测试数），不写“已测试”空话。

## 验收标准

- [ ] `mvn test` 全绿，含新增集成测试；提交记录写明总测试数与集成测试数。
- [ ] 五条关键链路集成测试在 CI 跑绿（附 Actions 运行结果）。
- [ ] 仓库内无可用密钥默认值，缺密钥启动 fail-fast 有测试或手动验证记录。
- [ ] 双实例配置/模型变更同步验证通过，记录步骤与结果。
- [ ] OSS 上传/下载/删除验证通过；默认策略写进 README/配置注释。
- [ ] 任意请求日志可按 traceId 串起入口、异步任务与成本记录。
- [ ] 无业务逻辑与表结构变更（diff 自查结论写进 PR 描述）。

## 回滚

全部为增量改造：集成测试与 CI 可独立回滚；缓存失效可通过配置开关关闭广播、退回单进程行为；密钥去默认值回滚时注意不要把旧默认值写回仓库。
