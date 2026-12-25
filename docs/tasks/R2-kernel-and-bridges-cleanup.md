# R2 结构优化：kernel 瘦身与冻结桥接清零

## 背景

R1 已完成域分组与 ArchUnit 守边界，留下两处显式记录的欠账：

1. **kernel 依赖偏重**：`zhimesh-kernel` 53 个类，但 pom 挂着 spring-web、mybatis-plus、langchain4j-core、jsoup、postgresql 等重型依赖。原因是搬入的工具类用到了这些库（`MPPageUtil`、`BizPager`、`EntityRefreshUtil`、`BaseEntity`、`MemoryType`、`ZhiMeshConstant` 等）。任何模块依赖 kernel 都被动带上整串框架，kernel 名义是内核、实际是杂物间。
2. **冻结桥接白名单**：`ArchitectureBoundaryTest` 中两份存量跨域依赖白名单——`FROZEN_KNOWLEDGE_TO_CHAT` 5 个类（CompositeRag、EmbeddingRag、ContextualQueryRewriter、KnowledgeBaseService、EmbeddingUtil）、`FROZEN_CORE_TO_KNOWLEDGE` 15 个类（Jobs、Initializer、SearchKnowledgeTool、ToolContext、CharacterChatHelper、CharacterChatService、CharacterMessageRef*、CharacterMessageService、CharacterService、KnowledgeBaseQaRecordReferenceService、LocalAgentService、两个 Neo4j 记忆 embedding 服务、KnowledgeRetrievalNode）。规则禁止新增，但存量桥接还在，边界不是真干净。

目标：kernel 只留纯基础依赖；冻结白名单清零或每条剩余都有书面阻塞理由。完成后结构从“清晰”进到“干净”。

## 非目标

- 不改业务行为、接口、表结构、权限、mode 语义；不拆 platform 进程。
- 不为了清零白名单而改检索/记忆的业务语义；语义必须变的停下来报告（见停止点）。
- 不引入新框架；依赖只减不增（ArchUnit 已有除外）。

## 实施顺序

每步一个提交，每步结束 `cd server && mvn -B -ntp clean verify` 全绿才进下一步。

### K1 kernel 依赖审计

- 列出 kernel 每个类实际用到的外部库，产出“类 → 依赖”清单写入本文档末尾。
- 定 kernel 依赖白名单目标：JDK、lombok、commons-lang3、jackson 注解类轻量依赖可留；spring-web、mybatis-plus 全家桶、langchain4j、jsoup、postgresql 必须清出或逐项书面说明保留理由。

### K2 kernel 瘦身

- 用到重型库的工具类按归属迁回对应域（分页/MyBatis 相关归 platform 或 common 域包，HTML 解析归使用方域，记忆类型枚举归 chat 域等），kernel 只留纯基础类。
- `BaseEntity` 的 MyBatis 注解依赖单独决策：能用注解级轻量依赖解决就不带全家桶；不能则把 BaseEntity 迁出 kernel 并记录理由。
- 瘦身后 `mvn dependency:tree -pl zhimesh-kernel` 记录在文档，pom 依赖与 K1 白名单一致。

### K3 knowledge → chat 桥接清零（5 个类）

- 逐个分析 CompositeRag、EmbeddingRag、ContextualQueryRewriter、KnowledgeBaseService、EmbeddingUtil 依赖 chat 域的什么：共享类型上移 contract/kernel，行为依赖改经 Port 或回调接口反转。
- 每消掉一个，从白名单删一个；禁止把依赖藏到反射、字符串类名或新包绕过 ArchUnit。

### K4 core → knowledge 桥接清零（15 个类，按组推进）

- 记忆 embedding 组（CharacterMessageRef*、两个 Neo4j 记忆服务）：共享向量存储抽象上移 contract 或独立包，chat 不再直连 knowledge 实现。
- 工具组（SearchKnowledgeTool、ToolContext、KnowledgeRetrievalNode、LocalAgentService）：统一只经 KnowledgeRetrievalPort，删除对 knowledge 域类的直接引用。
- 聊天服务组（CharacterChatHelper、CharacterChatService、CharacterMessageService、CharacterService、KnowledgeBaseQaRecordReferenceService）：引用快照与 QA 记录走 contract DTO，来源回看走内部接口语义。
- 生命周期组（Jobs、Initializer）：统计与初始化中涉及知识库的部分改经 Port 或事件，不直连 knowledge 域。
- 每组一个提交，白名单同步删减；组内消不掉的写明阻塞点（缺什么契约、要改什么语义），不硬凑。

### K5 规则收紧与文档收口

- 白名单清零后，ArchUnit 规则去掉冻结例外，改为无条件禁止；未清零的，剩余每条在 ARCHITECTURE.md 登记阻塞理由与后续归属阶段。
- 更新 `docs/ARCHITECTURE.md`（kernel 依赖、边界规则现状）、AGENTS.md 如有涉及、`docs/tasks/README.md` 状态。

## 停止点（遇到先停，报告用户）

- 清桥接必须改变检索、记忆、QA 回看的业务语义或数据格式。
- kernel 瘦身需要改实体映射、SQL 或序列化格式。
- 出现循环依赖且 contract 接口解不开（记录环路清单）。
- clean verify 失败且与本次改动关系定位不清。

## 提交拆分

1. `docs: R2 kernel 依赖审计清单`
2. `refactor(kernel): 迁出重型依赖工具类，kernel 瘦身`
3. `refactor(boundary): 清除 knowledge 到 chat 冻结桥接`
4. `refactor(boundary): 清除 core 到 knowledge 冻结桥接（按组拆分多个提交）`
5. `test(architecture): 边界规则去掉冻结例外`
6. `docs: R2 收口与状态更新`

每个提交写明验证命令与通过数，PR 描述写清每步证据。分支 + PR 合并，不直接推 `main`。

## 验收标准

- [x] kernel pom 依赖与 K1 白名单一致，spring-web/mybatis-plus/langchain4j/jsoup/postgresql 清出或逐项有书面保留理由；dependency:tree 记录入文档。
- [x] 两份冻结白名单清零；未清零的每条有阻塞理由与后续归属，ArchUnit 规则与实际一致且禁止新增。
- [x] 无反射/字符串类名等绕过 ArchUnit 的手法（grep 记录）。
- [x] 每步 clean verify 全绿，最终通过数不低于 1089；默认 remote、分账号、契约版本行为不变，Compose 冷启动冒烟通过。
- [x] ARCHITECTURE.md 与整理后实测一致。

## 回滚

每步独立提交，revert 单步即可；不涉及数据与配置迁移。K4 按组提交，任一组出问题只回滚该组，白名单恢复对应条目。

---

## 附录 A：K1 `zhimesh-kernel` 依赖审计清单（53 个类）

### A.1 目标依赖白名单（K2 瘦身后）

`zhimesh-kernel` 仅允许保留以下轻量级编译依赖：

| 依赖 | 保留理由 |
| --- | --- |
| JDK 17 标准库 | 运行时基础 |
| `org.projectlombok:lombok` (`optional`) | 编译期代码生成，不传递到运行期 |
| `org.slf4j:slf4j-api` | `TraceContext` MDC 追踪与 `@Slf4j` 日志门面（轻量 API，无日志实现绑定） |
| `org.apache.commons:commons-lang3` | `AiModelUtil`、`CollectionUtil`、`JsonUtil`、`LocalDateTimeUtil` 纯字符串/序列化工具 |
| `com.fasterxml.jackson.datatype:jackson-datatype-jsr310` + `jackson-datatype-jdk8` | `JsonUtil`、`LocalDateTime*` 与跨模块 JSON 序列化工具（附带 `jackson-databind`/`core`/`annotations`） |
| `com.baomidou:mybatis-plus-annotation` | **轻量纯注解包（零 Spring/MyBatis/JDBC 传递依赖）**：保留 `BaseEntity`（`@TableId`/`@TableField`，被 `zhimesh-contract` 5 个模型和全仓 45 个实体继承）与 `BaseEnum`（`IEnum`），不改动实体映射与序列化格式 |

必须从 `zhimesh-kernel/pom.xml` 清出的重型依赖（共 8 项）：
- `spring-boot-starter-web`（连带 Tomcat/Spring MVC/Spring Web/Spring Core）
- `spring-boot-starter-validation`（连带 Hibernate Validator/Tomcat EL）
- `mybatis-plus-spring-boot3-starter`（连带 MyBatis/HikariCP/Spring JDBC/Spring TX/Spring Boot Autoconfigure）
- `org.postgresql:postgresql`
- `dev.langchain4j:langchain4j-core`
- `org.jsoup:jsoup`
- `org.apache.commons:commons-collections4`
- `org.jetbrains:annotations`

> 伴随检查：`zhimesh-contract` 当前隐式继承了 `zhimesh-kernel` 的传递依赖（`KnowledgeCatalog` 使用 `Page`、`KnowledgeWritePort` 使用 `MultipartFile`、3 个 Req DTO 使用 `@Validated` 与 `jakarta.validation.constraints.*`）。K2 瘦身 `zhimesh-kernel` 时将在 `zhimesh-contract/pom.xml` 显式声明其自身直接使用的最小依赖，避免依赖断裂。

### A.2 全量 53 个类“类 → 外部依赖 → K2 处置”清单

| 类（`com.pppp.zhimesh.kernel.*`） | 实际外部依赖 | K2 处置 |
| --- | --- | --- |
| `annotation.DistributeLock` | 仅 JDK / kernel | 保留 |
| `annotation.ElementInArray` | `jakarta.validation-api` | 迁入 `common.chat.validation`（仅 `common.chat` 使用） |
| `annotation.ParamsLog` | 仅 JDK / kernel | 保留 |
| `base.BaseEntity` | `lombok`, `mybatis-plus-annotation` | 保留（改用纯注解包 `mybatis-plus-annotation`） |
| `base.BaseResponse` | `lombok` | 保留 |
| `base.JsonNodeTypeHandler` | `jackson-databind`, `mybatis`, `postgresql` | 迁入 `common.platform.typehandler` |
| `base.JsonStrTypeHandler` | `mybatis`, `postgresql` | 迁入 `common.platform.typehandler`（当前 0 引用，保留兼容或确认后清理） |
| `base.ObjectNodeTypeHandler` | `commons-lang3`, `jackson-databind`, `mybatis`, `postgresql` | 迁入 `common.platform.typehandler` |
| `base.UUIDTypeHandler` | `mybatis` | 迁入 `common.platform.typehandler` |
| `constant.RedisKeyConstant` | 仅 JDK / kernel | 保留 |
| `constant.ZhiMeshConstant` | `langchain4j-core`, `lombok` | 保留类；将 `PROMPT_INFO_EXTRA_TEMPLATE*`（仅 `common.chat.helper.PromptUtil` 使用）迁入 `PromptUtil`，清出 `langchain4j-core` |
| `enums.AiModelStatus` | `lombok` | 保留 |
| `enums.BaseEnum` | `mybatis-plus-annotation` | 保留（改用纯注解包 `mybatis-plus-annotation`） |
| `enums.ChatMessageRoleEnum` | `lombok` | 保留 |
| `enums.EmbeddingStatusEnum` | `lombok` | 保留 |
| `enums.ErrorEnum` | `lombok` | 保留 |
| `enums.EventType` | 仅 JDK / kernel | 保留 |
| `enums.ExtApiResourceType` | `lombok` | 保留 |
| `enums.FulltextStatusEnum` | `lombok` | 保留 |
| `enums.GraphicalStatusEnum` | `lombok` | 保留 |
| `enums.KbAccessType` | `lombok` | 保留 |
| `enums.KbCompanyScopeEnum` | `lombok` | 保留 |
| `enums.KbOwnerTypeEnum` | `lombok` | 保留 |
| `enums.LLMCallRecordSourceType` | `lombok` | 保留 |
| `enums.MemoryType` | `lombok` | 迁入 `common.chat.enums`（仅 `common.chat` 域使用） |
| `enums.ModelHealthStatus` | 仅 JDK / kernel | 保留 |
| `enums.PendingCheckpointKind` | `lombok` | 保留 |
| `enums.PendingCheckpointStatus` | `lombok` | 保留 |
| `enums.TeamRoleEnum` | `lombok` | 保留 |
| `enums.UserStatusEnum` | `lombok` | 保留 |
| `enums.WfIODataTypeEnum` | `lombok` | 保留 |
| `exception.BaseException` | 仅 JDK / kernel | 保留 |
| `trace.TraceContext` | `slf4j-api` | 保留 |
| `util.AesUtil` | `mybatis-plus-core/extension` | 保留；替换 `Constants.AES`/`AES_CBC_CIPHER`/`IdWorker`/`MybatisPlusException` 为纯 JDK 常量与 `UuidUtil`/`IllegalStateException`（算法与密文格式不变） |
| `util.AiModelUtil` | `commons-lang3` | 保留 |
| `util.BizPager` | `commons-collections4`, `mybatis-plus-core/extension` | 迁入 `common.platform.util` |
| `util.CollectionUtil` | `commons-lang3` | 保留 |
| `util.EntityRefreshUtil` | `mybatis-plus-core/extension` | 迁入 `common.platform.util` |
| `util.HashUtil` | `jetbrains-annotations`, `lombok`, `spring-web` | 迁入 `common.platform.util`（仅 `FileService` 使用） |
| `util.IPAddressUtil` | `jakarta.servlet-api` | 迁入 `common.platform.util`（当前 0 引用） |
| `util.JsonUtil` | `commons-lang3`, `jackson-databind`, `jackson-datatype-jdk8`, `jackson-datatype-jsr310`, `lombok` | 保留 |
| `util.LocalDateTimeDeserializer` | `jackson-databind` | 保留 |
| `util.LocalDateTimeSerializer` | `jackson-databind` | 保留 |
| `util.LocalDateTimeUtil` | `commons-lang3`, `jackson-databind` | 保留 |
| `util.MD5Utils` | `spring-core`, `spring-web` | 迁入 `common.platform.util`（当前 0 引用） |
| `util.MPPageUtil` | `commons-collections4`, `lombok`, `mybatis-plus-core/extension`, `spring-beans` | 迁入 `common.platform.util` |
| `util.NumberUtil` | 仅 JDK / kernel | 保留 |
| `util.TriConsumer` | 仅 JDK / kernel | 保留 |
| `util.UrlUtil` | 仅 JDK / kernel | 保留 |
| `util.UuidUtil` | 仅 JDK / kernel | 保留 |
| `util.ZhiMeshAssert` | 仅 JDK / kernel | 保留 |
| `util.ZhiMeshStringUtil` | `jsoup` | 保留类；将依赖 Jsoup 的 `clearStr`（仅 `common.knowledge.rag` 两个类使用）迁入 `common.knowledge.util`，清出 `jsoup` |
| `validator.ElementInArrayValidator` | `jakarta.validation-api` | 迁入 `common.chat.validation` |

### A.3 K2 瘦身后实测 `mvn -B -ntp dependency:tree -pl zhimesh-kernel`（compile 范围仅 9 个轻量 JAR）

```text
com.pppp:zhimesh-kernel:jar:0.0.1-SNAPSHOT
+- org.projectlombok:lombok:jar:1.18.46:compile (optional)
+- org.slf4j:slf4j-api:jar:2.0.17:compile
+- org.apache.commons:commons-lang3:jar:3.17.0:compile
+- com.fasterxml.jackson.datatype:jackson-datatype-jsr310:jar:2.21.2:compile
|  +- com.fasterxml.jackson.core:jackson-annotations:jar:2.21:compile
|  +- com.fasterxml.jackson.core:jackson-core:jar:2.21.2:compile
|  \- com.fasterxml.jackson.core:jackson-databind:jar:2.21.2:compile
+- com.fasterxml.jackson.datatype:jackson-datatype-jdk8:jar:2.21.2:compile
+- com.baomidou:mybatis-plus-annotation:jar:3.5.12:compile
\- org.springframework.boot:spring-boot-starter-test:jar:3.5.14:test
```

`zhimesh-kernel` 主源码由 53 个类精简至 40 个类；`spring-web`、`spring-boot-starter-validation`、`mybatis-plus-spring-boot3-starter`、`postgresql`、`langchain4j-core`、`jsoup`、`commons-collections4`、`org.jetbrains:annotations` 全部清出。

---

## 附录 B：R2 执行与验收证据（2026-12-25）

### B.1 冻结桥接清零汇总（20 → 0，零豁免）

- **`FROZEN_KNOWLEDGE_TO_CHAT`（5 → 0）**：
  - `EmbeddingUtil` 迁回 `common.chat.util`；
  - `InputAdaptor`/`InputAdaptorMsg` 迁入 `common.platform`，`EmbeddingRag.getRetrieveMaxResults` 改为委托；
  - 抽离无状态规则 `QueryContextRules` 与 `QueryInformationAnalyzer` 至 `common.platform.util`，`ContextualQueryRewriter` 迁入 `common.chat.helper`；
  - `LabeledEvidenceFormatter`/`LabeledEvidenceContentInjector` 迁入 `common.platform.helper`，`CompositeRag.ragChat` 迁出至 `common.chat.helper.RagChatHelper`；
  - 评估 DTO 与 `RetrievalRoute`/`LegacyRetrievalModeAdapter` 迁入 `zhimesh-contract`，`KnowledgeBaseService` QA/评估编排迁出至 `common.chat.service.KnowledgeBaseQaAskService`。
- **`FROZEN_CORE_TO_KNOWLEDGE`（15 → 0）**：
  - 记忆 embedding 组（5 个类）：共用 Neo4j 向量存储抽象（`ZhiMeshNeo4jEmbeddingStore`/`Neo4jEmbeddingUtils`/`ZhiMeshNeo4jFilterMapper`）迁入 `common.platform.storage.neo4j`；3 个 RefEmbedding 服务随 `EmbeddingUtil` 迁回自动解耦；
  - 生命周期组（2 个类）：`Jobs` 迁入 `common.knowledge.config`（同步更新 `IndexingWorkerApplication` 排除清单）；`Initializer` 中的 RAG 上下文注册拆至 `common.knowledge.config.RagContextInitializer`（`@DependsOn("initializer")`）；
  - 工具/工作流/角色绑定组（5 个类）：`KnowledgeBaseAccessService`、`RetrieverWrapper` 迁入 `common.platform`；`MemoryRetrievalPolicy`/`MemoryRetrievalMode` 迁入 `common.chat.memory`；
  - 聊天服务组（3 个类）：`common.platform.rag` 引入证据检索接口（`CompositeContentRetriever`/`VectorEvidenceRetriever`/`GraphEvidenceRetriever`/`Bm25EvidenceRetriever`）、`KnowledgeWrapperReferenceExtractor` 与 `CharacterRagExecutor` 依赖反转接口；BM25 命中记录统一至契约 `KnowledgeTypedReferences.Bm25HitReference`；`CharacterChatHelper` 记忆检索与遗留回退下沉至 `common.knowledge.retrieval.DefaultCharacterRagExecutor`。
- **ArchUnit 规则收紧**：`ArchitectureBoundaryTest` 已删除两份冻结白名单与例外谓词，`knowledgeDomainMustNotDependOnChatDomain` 与 `coreDomainsMustNotDependOnKnowledgeDomain` 均为无条件零豁免禁止。

### B.2 反绕过检查（无反射/字符串类名）

执行命令：
```bash
git diff main -- server/ | grep -E '^\+.*(Class\.forName|getBean\("com\.pppp|loadClass|common\.knowledge|common\.chat)' | grep -v '^\+\+\+' | grep -v '^\+import ' | grep -v '^\+package ' | grep -v 'Test\.java'
```
结果：**0 命中**，无任何通过反射或字符串类名绕过 ArchUnit 的实现。

### B.3 分步提交与全量回归记录

所有步骤均执行 `cd server && mvn -B -ntp clean verify`，全部 `1089 / 1089` 通过（`0 failures, 0 errors, 0 skipped`）：

| 阶段 | 提交摘要 | `mvn clean verify` 结果 |
| --- | --- | --- |
| K1 | `docs: R2 kernel 依赖审计清单` (`aa9e5eb5`) | 1089/1089 通过 |
| K2 | `refactor(kernel): 迁出重型依赖工具类，kernel 瘦身` (`0a4cc5ef`) | 1089/1089 通过 |
| K3 | `refactor(boundary): 清除 knowledge 到 chat 冻结桥接` (`30f8a84a`) | 1089/1089 通过 |
| K4a | `refactor(boundary): 清除 core 到 knowledge 冻结桥接（记忆 embedding 组 5 个类）` (`9a4e5c79`) | 1089/1089 通过 |
| K4b | `refactor(boundary): 清除 core 到 knowledge 冻结桥接（生命周期组 2 个类）` (`e4343ca9`) | 1089/1089 通过 |
| K4c | `refactor(boundary): 清除 core 到 knowledge 冻结桥接（工具/工作流/角色绑定组 5 个类）` (`69e6c242`) | 1089/1089 通过 |
| K4d | `refactor(boundary): 清除 core 到 knowledge 冻结桥接（聊天服务组 3 个类清零）` (`e351e087`) | 1089/1089 通过 |
| K5 (rules) | `test(architecture): 边界规则去掉冻结例外` (`b878fb79`) | 1089/1089 通过 |

### B.4 Compose 2+1 冷启动冒烟记录

- **镜像构建**：基于重构后的 `server/Dockerfile`、`server/Dockerfile.knowledge`、`server/Dockerfile.indexing-worker` 构建 `zhimesh-api:r2-smoke`、`zhimesh-knowledge:r2-smoke`、`zhimesh-indexing-worker:r2-smoke`，全部成功。
- **隔离环境**：独立 `pgvector/pgvector:pg16`（按 README 顺序初始化 `all_ddl.sql`、`all_dml.sql`、`all_dml_cn.sql`、`verify_schema.sql`、`docker/init-vector-tables.sql`、`051_split_service_db_roles.sql` 并创建 `svc_core`/`svc_knowledge`/`svc_worker` 最小权限登录账号），`docker compose -p zhimesh-r2-smoke` 默认 `remote` 模式启动（`ZHIMESH_GRAPH_DATABASE=none`，未调用收费模型或真实 OSS）。
- **验证结果**：
  - 最小权限：`svc_core` 直查 `adi_knowledge_base` 被 PostgreSQL 拒绝（`LEAST_PRIVILEGE_OK`）；
  - 容器健康：`redis`、`api`、`knowledge`、`indexing-worker` 全部进入 `healthy`；
  - 内部鉴权与契约版本：无 token 访问 `knowledge` `/internal/v1/knowledge/retrieve` 返回 `401`，错误版本 `v999` 返回 `400`；
  - 公开接口与跨进程业务链路：`/model/llms` 返回 `200`，管理员经 `/auth/login` 登录，调用 `/knowledge-base/saveOrUpdate` 通过 `api -> knowledge` 远端写入创建知识库 `34271aece63240529d37481b3dfc31b6`，随后经 `/knowledge-base/mine/search` 检出（`foundInSearch=True`）；
  - 清理：冒烟完成后自动销毁临时容器、卷、网络、环境变量文件与临时镜像标签。
