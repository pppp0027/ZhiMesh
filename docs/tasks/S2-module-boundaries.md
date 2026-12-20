# S2 单体内划分知识库职责

前置为 [S0](S0-safety-net.md) 验收通过。可与 [S1](S1-argusgate-integration.md) 并行。完成后进入 [S3](S3-indexing-jobs.md)。

目标是在现有 JVM 中跑通“授权 → 检索 → 生成 → 引用回看”和“上传 → 提交索引 → 查询状态”。沿用现有公开接口、数据库和前端，先以本地 Java 调用验证职责划分。

## S2-01 角色聊天取回一条知识库引用

1. 用固定文档和确定性 embedding 建立对照，记录角色聊天实际送入模型的片段、来源、顺序以及消息详情返回的引用。加入无权访问的第二个库。
2. 从 `CharacterChatService` 的检索装配和 `createRef` 中提取知识库部分。以 `KnowledgeBaseAccessService` 的现有规则判断可访问范围，角色绑定的候选库再与调用者权限求交集。
3. 定义本地 `KnowledgeRetrievalPort`。请求携带已验证的主体、候选库、查询、检索策略和结果上限。结果包含片段、稳定来源标识、得分、排序和类型化引用，保留图元素、向量命中和 BM25 词项信息。明确区分无权限、零命中与检索失败，向外映射为原有响应。
4. 先迁移普通角色聊天的向量召回。由 core 负责提示词、角色记忆、流式生成、消息和引用持久化。知识库模块负责检索器装配、知识片段筛选和来源信息提取。

- [x] 授权用户能从消息回看命中文档。无权库的片段和元数据均未进入提示词、日志或引用。零库角色保持原有查询开销。

## S2-02 补齐混合检索与历史引用

依赖 S2-01。迁移图、BM25、混合去重及多轮工具收集的知识引用。将检索来源判断收回知识库模块，角色长期记忆与短期记忆按原策略处理。用旧消息样本核对引用查询和续聊。

- [x] 同一片段被多路命中时，排序、去重和各类型引用与改造前一致。覆盖空结果、删除文档、撤销团队权限、历史引用缺字段。
- [x] 聊天对知识库检索的调用只接收业务结果，具体检索器、LangChain4j 对象、数据库实体和线程上下文都留在实现内部。

## S2-03 分批迁移调用方

依赖 S2-02。每行单独交付，复用相同测试语料和授权矩阵。

| 调用入口 | 需要保留的行为 |
| --- | --- |
| Agent 知识工具与暂停恢复 | 工具只能查授权库，恢复时重新核对权限，引用合并去重 |
| Workflow 知识检索节点 | 入参映射、节点输出、失败状态与原运行记录一致 |
| 知识库问答及外部 knowledge API | 检索结果来自同一接口，问答记录、引用、SSE 和成本由 core 管理 |
| 管理端检索评估 | 评估策略与命中详情可查询，管理员权限单独验证 |

- [x] 对比个人、团队、公司库和外部 Key 的授权结果。跨团队、撤权和资源类型错误不能通过其他入口读到知识。
- [x] 用本地替身模拟超时、拒绝和无结果，确认调用方的行为与日志可区分。

## S2-04 收拢知识库写入与索引提交

可在 S2-01 后开展。梳理单文件、批量、编辑、手动重建、删除与转移的调用点，逐个收拢到知识库模块。通过本地 `IndexingTaskPort` 提交索引和查询进度，初版委托现有 `KnowledgeBaseItemService`。记录每个入口的事务边界和失败语义。

- [ ] 混合上传成功、空文件、解析失败时，逐文件的 `parsed`、`itemUuid`、`indexQueued` 与提示一致。保留批次完成、库所有者并发限制和路由画像刷新。
- [ ] 列出 core 直接访问知识表的剩余位置，包括外部 Key、统计、管理、文件、清理和历史引用；逐项指定 S5 迁移目标和验证用例。

## 验收与回退

在 `server/` 先跑 `mvn -pl zhimesh-common -Dtest='CharacterChatService*Test,KnowledgeBase*Test,KnowledgeRetrievalNodeTest' test`，再跑 `mvn test`，复测 S0 的角色、问答和外部 API。每个调用方迁移单独提交，可按相反顺序恢复到原本地调用。遇到权限或引用语义差异，先保留复现样本并暂停该入口迁移。

## S2-01 实施与验证记录

- **基线版本**：`9f6722f0`（`main`，未提交工作树变更）
- **环境**：Linux、OpenJDK 17.0.21.1、Docker（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）、本地模型 stub 与确定性 mock embedding
- **核心改动**：
  - 在 `com.pppp.zhimesh.common.knowledge.retrieval` 新增纯业务契约 `KnowledgeRetrievalPort` 及请求/结果值对象（`KnowledgePrincipal`、`KnowledgeRetrievalRequest`、`KnowledgeRetrievalStrategy`、`KnowledgeRetrievalResult`、`KnowledgeRetrievalStatus`、`AuthorizedKnowledgeBase`、`KnowledgeFragment`、`KnowledgeSourceRef`、`KnowledgeFragmentScores`、`KnowledgeTypedReferences`），无 LangChain4j 对象、实体或 `ThreadContext` 泄漏。
  - 新增本地实现 `LocalKnowledgeRetrievalPort`：复用 `KnowledgeBaseAccessService` 执行候选库与调用者权限求交集（含预设系统库白名单、系统库优先排序及上限控制），显式区分 `HIT` / `NO_HIT` / `UNAUTHORIZED` / `FAILED`，负责检索器装配、片段排序提取及向量/图谱/BM25 类型化引用提取，且不记录无权库元数据或内容到结果和日志。
  - 扩展 `CharacterService.resolveCandidateKbBinding`（仅读取 core 归属的角色与预设表）、`CharacterChatHelper.retrieveMemory` / `formatKnowledgeFragments` 与 `KnowledgeBaseService.listByUuids`。
  - 在 `CharacterChatService` 中将普通角色聊天的向量召回迁移至 `KnowledgeRetrievalPort`，拆出 `createKnowledgeRefs` 持久化类型化知识引用；core 保留提示词拼装、角色记忆、流式生成与消息/引用持久化；零库角色直接短路，不触发知识库端口、表查询与查询向量化。
- **验证命令与结果**：
  1. 基线对照（改造前）：`mvn -pl zhimesh-bootstrap -am -Dtest=CharacterChatKnowledgeRetrievalIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` → 3/3 通过（16.69s），记录授权库 `DOC-ALPHA-1001` 排在 `DOC-BETA-2002` 之前、无权库（`SECRET-UNAUTH-99887` / `Restricted Secret Vault` / `TOP-SECRET-REMARK-7712` / UUID）未出现在提示词/日志/引用、全无权库无泄漏、零库零 embedding 调用。
  2. S2 单元测试：`mvn -pl zhimesh-common -Dtest='CharacterChatService*Test,KnowledgeBase*Test,KnowledgeRetrievalNodeTest,LocalKnowledgeRetrievalPortTest' test` → 171/171 通过（0 失败/错误/跳过，16.438s），新增 `LocalKnowledgeRetrievalPortTest`（4 项）与 `CharacterChatServiceKnowledgePortTest`（3 项）。
  3. 全量回归：`mvn -B -ntp test` → **987/987 通过**（0 失败/错误/跳过，55.609s；common 960、chat 3、admin 0、bootstrap 24，其中 `CharacterChatKnowledgeRetrievalIntegrationTest` 3 项、`ChatStreamIntegrationTest` 6 项、`AuthFlowIntegrationTest` 2 项、`WorkflowIntegrationTest` 2 项、`CacheIntegrationTest` 2 项、`OssIntegrationTest` 1 项、`TraceIntegrationTest` 2 项、`RequiredSecretsTest` 6 项）。
- **遗留问题与下一步**：
  - 图谱、BM25、混合去重、Agentic 工具检索收集的引用以及历史引用/续聊兼容按计划归入 **S2-02**；
  - `SearchKnowledgeTool`、`KnowledgeRetrievalNode`、知识库问答/外部 API 与管理端检索评估归入 **S2-03**；
  - 写入与索引提交收拢（`IndexingTaskPort`）归入 **S2-04**。
- **回退方式**：撤销 `CharacterChatService` 中普通角色聊天对 `KnowledgeRetrievalPort` 的调用分支即可回到原有 `CharacterService.filterEnableKb` + `CharacterChatHelper.retrieve` 本地路径，不涉及表结构或公开接口变更。

## S2-02 实施与验证记录

- **基线版本**：`c60f062a`（分支 `feat/s2-module-boundaries`，S2-01 提交）
- **环境**：Linux、OpenJDK 17.0.21.1、Docker（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）、本地模型 stub 与确定性 mock embedding
- **核心改动**：
  - 检索来源判断（`KnowledgeScopePreflightGate`、`Bm25ReadinessService`、`IntentRoutingService`、已配置路由探测 `isRouteConfigured`）全部收回 `LocalKnowledgeRetrievalPort` 内部，补齐 Vector + Graph + BM25 混合检索与 `DeduplicatingContentRetriever` 融合/去重/溯源同步。
  - 在 `KnowledgeTypedReferences` 新增纯业务多轮引用合并与去重 `merge(...)`（向量按 `embeddingId`、BM25 按 `chunkUuid` 与词项并集、图谱按实体/节点/边键去重）；`ToolContext` 新增 `knowledgeRefCollector`。
  - `CharacterChatService` 全量角色聊天（普通 + Agentic + 恢复轮重鉴权）均经 `KnowledgeRetrievalPort` 只接收纯业务 `KnowledgeRetrievalResult`，并由 `mergeToolCollectedKnowledgeRefs` 汇总多轮工具引用；角色长期记忆（`retrieveMemory`）与短期记忆保持原策略留在 core。
  - 加固历史引用读取服务，修复缺字段/空/损坏 JSON/非 UUID/多行快照问题：`CharacterMessageRefGraphService`（多行合并 + 容错 `"null"` 与损坏 JSON）、`CharacterMessageRefBm25Service`（容错 `null`/空 `queryTerms` 与空快照 + 词项合并）、`CharacterMessageRefEmbeddingService` 与 `pgvector/KnowledgeEmbeddingService`（过滤空白与非法历史 `embedding_id`，底层文档删除后安全返回空集合）。
- **验证命令与结果**：
  1. S2 单元测试：`mvn -pl zhimesh-common -Dtest='CharacterChatService*Test,KnowledgeBase*Test,KnowledgeRetrievalNodeTest,LocalKnowledgeRetrievalPortTest,LegacyCharacterMessageRefTest' test` → **178/178 通过**（0 失败/错误/跳过，17.996s），新增多路融合去重、`NO_RAG` 跳过、多轮工具引用合并、撤权禁用检索工具及历史引用缺字段单测。
  2. S2-02 集成测试：`mvn -pl zhimesh-bootstrap -am -Dtest=CharacterChatHybridAndHistoryIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` → **4/4 通过**（17.23s），覆盖 Vector+BM25 同片段去重与双引用、删除文档后引用查询安全、空库零命中、团队成员移出后同会话续聊撤权无泄漏、历史缺字段引用读取与续聊。
  3. 全量回归：`mvn -B -ntp test` → **998/998 通过**（0 失败/错误/跳过，1m00s；`common` 967、`chat` 3、`admin` 0、`bootstrap` 28）。
- **遗留问题与下一步**：
  - 下一步进入 **S2-03 分批迁移调用方**（`SearchKnowledgeTool` 与暂停恢复、`KnowledgeRetrievalNode`、知识库问答及外部 `/ext/v1/knowledge`、管理端检索评估）以及 **S2-04 收拢写入与索引提交（`IndexingTaskPort`）**。
- **回退方式**：按提交逆序 `git revert` S2-02 提交即可回退至 S2-01（普通角色聊天向量召回走端口、Agentic/混合走旧路径），不涉及表结构或公开接口变更。

## S2-03 实施与验证记录

- **基线版本**：`8f5c1a11`（分支 `feat/s2-module-boundaries`，S2-02 提交）
- **环境**：Linux、OpenJDK 17.0.21.1、Docker（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）、本地模型 stub 与确定性 mock embedding
- **分批交付与独立提交**：
  1. **S2-03a（`1552e9fd`）— Agent 知识工具与暂停恢复**：迁移 `ToolRagContext`、`SearchKnowledgeTool`、`CharacterChatService.buildAgenticToolContext` 与 `LocalAgentService` 至 `KnowledgeRetrievalPort`；保留 `kbHint` 非提权收窄（仅允许在已授权库范围内收窄）、恢复轮经端口重新核对权限、多轮工具引用经 `knowledgeRefCollector` 合并去重，并在单测 `SearchKnowledgeToolPortTest`（3 项）中用本地替身验证 `UNAUTHORIZED`、`TIMEOUT`/`FAILED`、`NO_HIT` 的不同返回与日志。
  2. **S2-03b（`d4f36939`）— Workflow 知识检索节点**：扩展 `KnowledgeRetrievalStrategy`（`rerankEnabled`、`dedicatedSingleKbScope`、`useAllAvailableRoutes`、`systemMessage`）与 `LocalKnowledgeRetrievalPort`（单库 `ingestModelId` 图查询模型与 `graphHopDepth`），将 `KnowledgeRetrievalNode` 切换至 `KnowledgeRetrievalPort`，保留配置映射、指标记录、`default_response` 兜底、`UNAUTHORIZED -> A_DATA_NOT_FOUND` 与超时失败传播；扩充 `KnowledgeRetrievalNodeTest` 至 6 项。
  3. **S2-03c（`aa5b89b8`）— 知识库问答及外部 knowledge API**：新增 `UpdateQaParam.knowledgeRefs` 与 `CharacterChatHelper.formatRawKnowledgeFragments`，将 `KnowledgeBaseService.blockingAsk` 与 `retrieveAndPushToLLM`（覆盖 `/knowledge-base/qa/**` 与 `/ext/v1/knowledge` 阻塞/流式双模式）切换至 `@Lazy KnowledgeRetrievalPort`；core 继续托管问答记录、引用持久化（`createQaKnowledgeRefs`）、SSE 推流（`SseManager.call`）、并发租约与锁清理及成本记账；新增 `KnowledgeBaseServiceQaPortTest`（1 项）验证授权、超时拒绝与行为区分。
  4. **S2-03d（本提交）— 管理端检索评估与授权矩阵回归**：在 `KnowledgeRetrievalPort` 新增 `evaluate(KnowledgeEvaluationRequest)` 及值对象 `KnowledgeEvaluationRequest` / `KnowledgeEvaluationResult`，在 `LocalKnowledgeRetrievalPort` 实现管理员专用评估检索（强制 `principal.admin()`、BM25 就绪检查、可选 reranker、`CompositeRag` 与候选/路由/图谱/意图诊断映射）；`KnowledgeBaseService.evaluateAsk` 保留纵深防御的管理员校验、答案生成与用量记账，检索委托给 `KnowledgeRetrievalPort.evaluate`。新增 `KnowledgeBaseServiceEvaluationPortTest`（3 项）与 `KnowledgeRetrievalAuthorizationMatrixIntegrationTest`（1 项端到端矩阵）。
- **验证命令与结果**：
  1. S2-03a 定向单测：`mvn -pl zhimesh-common -Dtest='SearchKnowledgeTool*Test,CharacterChatService*Test,LocalAgentService*Test,LocalKnowledgeRetrievalPortTest' test` → **85/85 通过**。
  2. S2-03b 定向单测：`mvn -pl zhimesh-common -Dtest='KnowledgeRetrievalNodeTest,LocalKnowledgeRetrievalPortTest,CharacterChatServiceKnowledgePortTest' test` → **17/17 通过**。
  3. S2-03c 定向单测与流式集成：`mvn -pl zhimesh-common -Dtest='KnowledgeBase*Test' test` → **111/111 通过**；`ChatStreamIntegrationTest` → **6/6 通过**。
  4. S2-03d 定向单测：`mvn -pl zhimesh-common -Dtest='KnowledgeBaseServiceEvaluationPortTest,KnowledgeBaseServiceQaPortTest,LocalKnowledgeRetrievalPortTest,KnowledgeRetrievalNodeTest,SearchKnowledgeToolPortTest' test` → **19/19 通过**。
  5. S2-03 授权矩阵集成测试：`mvn -pl zhimesh-bootstrap -am -Dtest=KnowledgeRetrievalAuthorizationMatrixIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` → **1/1 通过**（16.56s），实测覆盖：
     - 个人库：所有者 `HIT`，外部用户 `UNAUTHORIZED`；
     - 团队库：成员 `HIT`，非成员 `UNAUTHORIZED`，移出团队成员后立即 `UNAUTHORIZED`；
     - 公司库：`STAFF` 全员 `HIT`，`EXECUTIVE` 管理员 `HIT` / 普通员工 `UNAUTHORIZED`；
     - 外部 API `/ext/v1/knowledge`：合法知识库 Key 阻塞问答成功并记录 LLM 成本，错误资源类型（workflow Key）返回 `401`（`ExtApiAuthFilter` 拒绝）；
     - 管理端检索评估 `/admin/rag-evaluation/ask/{kbUuid}`：普通用户返回 `401`（`TokenFilter` 拦截，服务层亦保留 `A_USER_NOT_AUTH` 防护），管理员 `200` 返回命中上下文、路由诊断与 `configSnapshot`。
  6. 全量回归：`mvn -B -ntp -f server/pom.xml test` → **1007/1007 通过**（0 失败/错误/跳过，57.582s；`zhimesh-common` 975、`zhimesh-chat` 3、`zhimesh-admin` 0、`zhimesh-bootstrap` 29，含全部 S0、S2-01、S2-02、S2-03 集成测试）。
- **遗留问题与下一步**：
  - 所有读检索调用方（角色聊天、Agent 工具与暂停恢复、Workflow 节点、知识库问答、外部 knowledge API、管理端检索评估）均已收口至 `KnowledgeRetrievalPort`；
  - 下一步进入 **S2-04 收拢知识库写入与索引提交**（梳理写入调用点、引入本地 `IndexingTaskPort` 并产出 core 剩余直访知识表清单及 S5 迁移映射）。
- **回退方式**：S2-03a（`1552e9fd`）、S2-03b（`d4f36939`）、S2-03c（`aa5b89b8`）、S2-03d 均为独立提交，可按逆序 `git revert` 任意单个调用方回退至原本地实现，不涉及表结构、公开接口或前端改动。
