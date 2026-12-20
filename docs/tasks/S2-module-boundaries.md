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

- [x] 混合上传成功、空文件、解析失败时，逐文件的 `parsed`、`itemUuid`、`indexQueued` 与提示一致。保留批次完成、库所有者并发限制和路由画像刷新。
- [x] 列出 core 直接访问知识表的剩余位置，包括外部 Key、统计、管理、文件、清理和历史引用；逐项指定 S5 迁移目标和验证用例。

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
- **回退方式**：S2-03a（`1552e9fd`）、S2-03b（`d4f36939`）、S2-03c（`aa5b89b8`）、S2-03d（`f3d9375f`）均为独立提交，可按逆序 `git revert` 任意单个调用方回退至原本地实现，不涉及表结构、公开接口或前端改动。

## S2-04 实施与验证记录

- **基线版本**：`f3d9375f`（分支 `feat/s2-module-boundaries`，S2-03d 提交）
- **环境**：Linux、OpenJDK 17.0.21.1、Docker（`pgvector/pgvector:pg16`、`redis:7.4-alpine`）、本地文件存储与确定性 mock embedding
- **核心改动**：
  - 新增本地索引提交与进度查询契约 `com.pppp.zhimesh.common.knowledge.indexing.IndexingTaskPort`（及命令/结果值对象 `KnowledgeBaseIndexingCommand`、`KnowledgeItemsIndexingCommand`、`IndexingSubmissionResult`、`IndexingProgressResult`）与实现 `LocalIndexingTaskPort`，初版委托 `KnowledgeBaseItemService`，统一收敛全库重建、文档子集批量索引、全选图谱重建前清图升级、库所有者维度 `USER_INDEXING` 并发锁、`IndexBatchCompletion` 批次收尾与 `KnowledgeRouteProfileCoordinator` 路由画像刷新。
  - 新增本地写入收口契约 `com.pppp.zhimesh.common.knowledge.write.KnowledgeWritePort` 与实现 `LocalKnowledgeWritePort`，将 `KnowledgeBaseController`、`KnowledgeBaseItemController`、`AdminKbController` 中分散的建库/编辑、单文件/批量上传、文档编辑、手动重建、删除、转移与进度查询统一收拢至 `KnowledgeWritePort` 与 `IndexingTaskPort`；`KnowledgeBaseService` 内部所有索引与锁检查均经 `IndexingTaskPort` 执行（并保留无 Spring 容器单测下的按需本地回退）。
  - 新增单元测试 `LocalIndexingTaskPortTest`（5 项）、`LocalKnowledgeWritePortTest`（3 项）与端到端集成测试 `KnowledgeWriteAndIndexingPortIntegrationTest`（1 项）。

### 写入与索引提交入口的事务边界与失败语义

| 入口（Controller → Port） | 事务边界 | 失败与并发语义 |
| --- | --- | --- |
| 建库 / 编辑（`/knowledge-base/saveOrUpdate`、`/admin/kb/edit` → `KnowledgeWritePort.saveOrUpdateKnowledgeBase`） | 单个 `@Transactional` 事务；团队建库使用 `SELECT ... FOR UPDATE` 锁 `adi_team` 行串行化团队删库竞争 | 校验三级归属与工作台隔离（用户侧禁止创建/编辑系统库与企业库）；任一校验或持久化失败整体回滚，无副作用 |
| 单文件上传（`/knowledge-base/upload/{uuid}` → `KnowledgeWritePort.uploadDocument`） | 非事务包裹；顺序执行 `FileService.saveFile`（落盘/OSS + `adi_file` 按 `sha256` 去重）→ 解析文档 → 插入 `adi_knowledge_base_item` → 可选调用 `IndexingTaskPort.submitItems` | 不可解析类型（如 `.csv`）返回文件信息且不建文档行；解析异常（空 `.txt`、损坏 PDF）或入队抛异常统一封装为 `A_UPLOAD_FAIL`（已落盘文件与已建文档行不回滚） |
| 批量上传（`/knowledge-base/uploadDocs/{uuid}`、`/admin/kb/uploadDocs/{uuid}` → `KnowledgeWritePort.uploadDocuments`） | 逐文件独立解析入库（无外层大事务），全部解析完后将 `parsedItemUuids` 合并为一次 `IndexingTaskPort.submitItems` 批次提交 | 单文件隔离：成功文件 `parsed=true, itemUuid!=null, message=PARSED`；不支持类型 `parsed=false, itemUuid=null, message=UNSUPPORTED_OR_EMPTY`；空文件/解析异常 `parsed=false, itemUuid=null, message=UPLOAD_OR_PARSE_FAILED`。批次入队失败（如持有库所有者 `USER_INDEXING` 锁）时保留已解析文档行，返回 `parsed=true, indexQueued=false, message=INDEX_QUEUE_FAILED`（支持后续手动重试） |
| 文档编辑（`/knowledge-base-item/saveOrUpdate` → `KnowledgeWritePort.saveOrUpdateItem`） | 单个 `@Transactional` 事务；正文变更时在同一行更新中清空 `active/embedding/graphical/fulltext_chunk_set_uuid` 并重置 `embedding/fulltext_status=NONE` 围栏在途任务，随后同步清理 BM25 与向量索引并投递统计信号 | 失败时 PostgreSQL 更新回滚；图谱贡献不在编辑期清理（留待下次重建前 `cleanupDocument` 串行清理，避免与图谱写入锁竞争） |
| 全库手动重建（`/knowledge-base/indexing/{uuid}` → `IndexingTaskPort.submitKnowledgeBase`） | 非事务；`graphical` 请求先通过 `graphIngestSemaphore` 排空并清空全库图谱，再开启 `IndexBatchCompletion`（登记 `route_profile_generation`）并通过 `BizPager` 逐项投递异步任务，`finally` 调用 `submissionFinished()` | 空库直接返回 `submitted=true, itemCount=0`；任一异步提交抛异常会立即回退 `USER_INDEXING` 计数并递减批次计数，防止锁泄漏或批次悬空；全部子任务终态后触发一次路由画像重建信号 |
| 文档子集索引（`/knowledge-base/item/indexing-list`、`/admin/kb/items/indexing-list` → `IndexingTaskPort.submitItems`） | 非事务；按目标库分组，先对所有目标库检查库所有者维度 `USER_INDEXING` 锁，全选且含 `graphical` 时先全库清图，再逐库调用 `checkAndIndexing` | 任一目标库所有者锁活跃直接拒绝 `A_DOC_INDEX_DOING`（跨团队成员共享库创建者锁）；无写权限文档在 `checkAndIndexing` 内静默跳过，用户工作台入口前置拦截系统库（`A_DATA_NOT_FOUND`） |
| 索引进度查询（`/knowledge-base/indexing/check`、`/admin/kb/indexing/check` → `IndexingTaskPort.check*Progress`） | 只读（DB 查库元信息 + Redis `hasKey(USER_INDEXING)`） | 传 `kbUuid` 时按库 `ownerId` 查共享锁（团队成员/管理员视角一致）；无参旧接口按当前用户 ID 查锁 |
| 删除文档（`/knowledge-base-item/del/{uuid}` → `KnowledgeWritePort.deleteItem`） | `@Transactional` 内顺序删除 BM25、canonical chunks 与 `adi_knowledge_base_item` 行，随后删除向量、异步队列清图谱并投递统计信号 | PG 行删除失败整体回滚；图谱清理异步执行且队列满时降级同步 best-effort，不阻塞主删除 |
| 删除知识库（`/knowledge-base/del/{uuid}`、`/admin/kb/del/{uuid}` → `KnowledgeWritePort.deleteKnowledgeBase`） | 非外层大事务；先执行 `adi_knowledge_base` 删除（需 MANAGE 权限且禁止删系统库），成功后逐项独立 `try/catch` best-effort 清理路由画像、items、向量、BM25、canonical chunks 与图谱 | 主表删除成功即返回 `true`，派生存储单点抖动不回滚删库也不影响返回值；刻意不删除 `adi_file` 与底层对象（因按 `sha256` 跨库去重） |
| 知识库转移（`/knowledge-base/transfer` → `KnowledgeWritePort.transferKnowledgeBase`） | 单个 `@Transactional` 事务；`PERSONAL → TEAM` 加行锁 `FOR UPDATE` 校验目标团队存在与 `OWNER` 角色；`TEAM → PERSONAL` 重指向 `owner_*` 至当前调用者 | 仅允许 PERSONAL ↔ TEAM，禁止系统库（`A_DATA_NOT_FOUND`）与企业库（`A_KB_TRANSFER_FORBIDDEN`）；目标库所有者持有活跃 `USER_INDEXING` 锁时拒绝 `A_DOC_INDEX_DOING`，避免孤儿锁 |

### core 直接访问知识表的剩余位置与 S5 迁移清单

| 分类 | 当前位置（类/方法） | 访问的知识表/存储 | S5 迁移目标 | 对应验证用例 |
| --- | --- | --- | --- | --- |
| 外部 Key | `ExtApiService`（`generateApiKey` / `getApiKeyInfo` / `revealApiKey` / `validateApiKey` / `checkOwnershipSilent`）、`ExtKnowledgeBaseController.knowledgeBaseQa` | `adi_knowledge_base.api_key` 及库元信息 | 迁入 `knowledge` 内部 Key 管理与校验接口（`/internal/knowledge/api-keys/**`）；`ExtApiAuthFilter` 与外部问答入口仅调内部接口校验并获取库只读投影 | `KnowledgeRetrievalAuthorizationMatrixIntegrationTest`（合法 Key、错误 workflow Key 返回 401、撤权/删库后失效）及 Key 生成/掩码/明文/轮换回归 |
| 统计 | `StatisticService.calKbStat()`、`Jobs.run()` → `KnowledgeBaseService.updateStatistic()` | `adi_knowledge_base`、`adi_knowledge_base_item`、`adi_knowledge_base_embedding` | `Jobs.run()` 随库内统计维护整体迁入 `knowledge`；`StatisticService.calKbStat()` 改为调用 `knowledge` 汇总接口（`GET /internal/knowledge/stats/summary`）并保留 core 缓存 | 管理端统计总览核对；上传/删除/索引完成后 `item_count`、`embedding_count` 自动刷新核对 |
| 管理与工作台只读 / 角色绑定 | `AdminKbController`（`/search`、`/items/search`、`/items/embeddings/*`、`/items/graph/*`）、`KnowledgeBaseController`（`/mine/search`、`/team/search`、`/company/search`、`/info/*`、`/star/toggle`）、`KnowledgeBaseStarController`、`KnowledgeBaseItemController`（`/search`、`/info/*`、`/chunk-sets/**`）、`KnowledgeBaseEmbeddingController`、`KnowledgeBaseGraphController`、`CharacterService`（`listByIds` / `filterEnabledSystemIds`）、`CharacterPresetService.filterSystemKnowledgeBaseIds` | `adi_knowledge_base`、`adi_knowledge_base_star`、`adi_knowledge_base_item`、`adi_knowledge_base_chunk_set`、`adi_knowledge_base_chunk`、`adi_knowledge_base_embedding`、图存储 | 统一收口为 `knowledge` 内部目录与检查接口（`KnowledgeCatalogPort` / `/internal/knowledge/catalog/**`），由 core 透传调用者身份与团队快照；`KnowledgeWritePort` 与 `IndexingTaskPort` 本地实现切换为远程客户端 | 个人/团队/企业/系统库工作台列表与详情对比、角色绑定上限与无权库过滤、预设系统库过滤、管理端向量/图谱/切片只读检查 |
| 文件 | `KnowledgeBaseService.uploadDoc`（调 `FileService.saveFile`）、`KnowledgeBaseItemService.search`（调 `FileService.getUrl`）、`KnowledgeBaseService.softDelete`（保留 `adi_file`） | `adi_file`、`adi_knowledge_base_item.source_file_id`、本地/OSS 存储 | 按用途拆分 `adi_file`（`knowledge` 拥有知识文档文件表与对象前缀，`core` 保留生图/头像/聊天附件）；知识文档通过 OSS/S3 共享给 `indexing-worker`，下载签名由 `knowledge` 内部提供 | `OssIntegrationTest`、`KnowledgeWriteAndIndexingPortIntegrationTest`（跨库同 `sha256` 去重不互相破坏、删库不误删共享对象、worker 独立读取对象） |
| 清理与定时恢复 | `TeamService.delete`（直查 `KnowledgeBaseMapper.selectCount(teamId)`）、`IndexingRecoveryJob`、`KnowledgeRouteProfileCoordinator`、`KnowledgeBaseService.softDelete` / `KnowledgeBaseItemService.softDelete` 派生清理 | `adi_knowledge_base`、`adi_knowledge_base_item`、`adi_knowledge_base_bm25_*`、`adi_knowledge_base_chunk*`、`adi_knowledge_base_embedding`、`adi_knowledge_base_route_profile*`、图存储 | `IndexingRecoveryJob` 在 **S3** 改为持久化任务租约恢复并在 **S4** 迁入 `indexing-worker`；`KnowledgeRouteProfileCoordinator` 与删库/删文档清理在 **S5** 迁入 `knowledge`；`TeamService.delete` 改为调 `knowledge` 前置检查接口（`GET /internal/knowledge/teams/{teamId}/has-kbs`） | `TeamService` 有库拦截删团队用例、`KnowledgeBaseServicePhysicalCleanupTest`、`KnowledgeBaseItemGraphCleanupRetryTest`、S3 双执行者租约接管演练 |
| 历史引用 | `CharacterMessageRefEmbeddingService`、`KnowledgeBaseQaRecordReferenceService`（经 `IKnowledgeEmbeddingService.listByEmbeddingIds` 查原文）；`CharacterMessageRefBm25Service`、`CharacterMessageRefGraphService`、`KnowledgeBaseQaRefGraphService`（读 core 侧引用快照表） | `adi_knowledge_base_embedding`（原文反查）；core 归属的 `adi_character_message_ref_*` 与 `adi_knowledge_base_qa_ref_*` | 引用关系与快照表留在 `core`；按 `embeddingIds` 反查敏感原文改为调 `knowledge` 内部接口（`POST /internal/knowledge/references/embeddings:batchGet`）并由 `knowledge` 按当前主体重新鉴权，已删/已撤权安全返回空 | `CharacterChatHybridAndHistoryIntegrationTest`、`LegacyCharacterMessageRefTest`、`ChatStreamIntegrationTest`（问答引用回看与删文档/撤权安全降级） |

- **验证命令与结果**：
  1. 既有知识库单测回归：`mvn -pl zhimesh-common -Dtest='KnowledgeBase*Test' test` → **114/114 通过**。
  2. S2-04 新增端口单测：`mvn -pl zhimesh-common -Dtest=LocalIndexingTaskPortTest,LocalKnowledgeWritePortTest test` → **8/8 通过**。
  3. S2-04 写入与索引集成测试：`mvn -pl zhimesh-bootstrap -am -Dtest=KnowledgeWriteAndIndexingPortIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` → **1/1 通过**（14.52s），实测覆盖混合批量上传（正常 `.txt` / 不支持 `.csv` / 空 `.txt` / 损坏 `.pdf` 逐文件 `parsed`/`itemUuid`/`indexQueued`/`message`）、批次完成与路由画像代次推进及重建信号、团队库创建者维度 `USER_INDEXING` 并发锁（跨成员进度查询、`INDEX_QUEUE_FAILED`、转移阻断与解锁恢复）、单文件上传、文档编辑围栏重置、全库手动重建、文档删除、归属转移与删库。
  4. 全量回归：`mvn -B -ntp -f server/pom.xml test` → **1016/1016 通过**（0 失败/错误/跳过，1m01s；`zhimesh-common` 983、`zhimesh-chat` 3、`zhimesh-admin` 0、`zhimesh-bootstrap` 30）。
- **遗留问题与下一步**：
  - **S2（S2-01 至 S2-04）已全部验收通过**；所有读检索入口经 `KnowledgeRetrievalPort`、所有写入口经 `KnowledgeWritePort`、所有索引提交与进度查询经 `IndexingTaskPort`。
  - 下一步进入 **[S3 持久化索引任务与故障恢复](S3-indexing-jobs.md)**（在 `IndexingTaskPort` 背后引入 PostgreSQL 持久化任务表、短事务 `FOR UPDATE SKIP LOCKED` 领取、续租与双执行者故障恢复，替换 `IndexingRecoveryJob` 全局超时误判）。
- **回退方式**：按提交逆序 `git revert` 本提交即可恢复原控制器直接调用 `KnowledgeBaseService` / `KnowledgeBaseItemService` 的路径，不涉及表结构、公开接口或前端改动。
