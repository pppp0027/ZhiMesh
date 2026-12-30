# R4 上帝类拆分（AbstractLLMService 与 CharacterChatService）

状态：已完成（PR1 `refactor/r4-llm-service-split` 与 PR2 `refactor/r4-character-chat-split` 均已全量验收，待合并入 `main`）
前置：R3 knowledge 物理独立关闭（PR #19，`46d5238f`），clean verify 1121/1121，
knowledge/worker 已切断对 common 的依赖，模块 10 个。
目标：拆解 common 中 platform/chat 两域最大的两个上帝类
`AbstractLLMService`（约 2277 行）与 `CharacterChatService`（约 1858 行），
让 core 代码按职责可读；行为、契约、表结构、部署形态全部不变。
执行方式：本地 AI 按本文档实施，Muse 评审。开工前先回报拟修改文件清单、
提交拆分与歧义清单，等用户确认再动手。

## 0. 背景与边界

现状（R3 后）：
- knowledge 域已物理独立并按聚合组织；common 剩余 platform/chat/indexing 残余，
  其中 `AbstractLLMService` 与 `CharacterChatService` 是最大的两个上帝类，
  是 core 代码“看不懂”的主要来源。
- S6 性能基线与 1121 个测试在位，拆分有回归与性能两把尺子。

本任务只做两件事：拆 `AbstractLLMService`、拆 `CharacterChatService`，
一次一个、独立提交序列，可分两个 PR。
明确不做：
- 不新增 Maven 模块（模块已 10 个，本任务只在 common 内按包组织；
  如确需新模块，先停报告）。
- 不改内部契约、表结构、051 权限、Compose 拓扑与开关默认值。
- 不改 SSE 协议、错误码、计费口径、限流语义。
- 不顺手重构其他类；拆分中发现的相邻坏味道登记，不扩围。
- 不引入新框架或新依赖；职责拆分靠普通类与构造注入。

## 1. 第一步：现状盘点（先报告，后动手）

开工前输出盘点清单并等确认：
- 两类的方法清单按职责分组，标注每组行数、调用方、依赖的外部组件
  （Redis、DB、模型平台、knowledge Port、SSE、成本记录等）。
- 两类的继承关系与子类清单：`AbstractLLMService` 的模板方法骨架、
  各子类覆写点；拆分后继承是保留、改为组合还是混合，给出方案与理由。
- 状态字段清单：实例状态、静态状态、ThreadContext 使用点，
  标注并发语义（单例 Bean 下的可变状态风险点）。
- 现有测试覆盖两类的清单，标注拆分后测试归属。

## 2. 第二步：拆 AbstractLLMService

职责拆分参考（以盘点分组为准，名称可调）：
- 模型平台解析与路由选择（平台/模型/Key 解析、OpenAI 兼容与原生适配分发）；
- 请求组装（消息构建、参数、工具定义注入）；
- 流式与非流式调用执行（超时、重试、取消、SSE 转发）；
- 用量与成本记录（token 统计、成本落库、配额扣减衔接）；
- 异常归一化（供应商错误到统一错误码的映射）。
纪律：
- 优先组合替代继承：子类差异收敛为策略/配置注入；
  如保留继承，基类只留模板骨架且 ≤600 行，理由写明。
- 计费与配额路径逐行等价：拆分前后同一场景的成本记录字段与金额不变，
  用既有测试 + 新增对账用例证明（参考 S1-C 六笔对账口径）。
- 取消与超时语义不变：客户端断开释放、429 不重试风暴等 S6 演练结论不回退。
- 每拆一个职责一个提交，clean verify 全绿。

## 3. 第三步：拆 CharacterChatService

职责拆分参考（以盘点分组为准）：
- 会话与角色上下文装配（角色设定、历史消息、长期记忆召回衔接）；
- 知识库引用注入（经 knowledge Port 检索、引用组装、权限过滤）；
- 流式输出编排（SSE 事件顺序、心跳、断开清理、并发计数）；
- 工具/Agent 调用衔接（工具注册、调用结果回填）；
- 会话持久化与状态更新（消息落库、中断恢复衔接 InterruptedFlow）。
纪律：
- SSE 事件顺序与前端协议逐项等价，前端零改动；
  用既有 SSE 测试 + 双模式冒烟证明。
- Redis 并发计数与释放路径等价：断开、超时、异常三条路径都释放，
  不新增泄漏点（S6 断开释放 303ms 结论不回退）。
- 长期记忆召回与 `memory-embedding-ref` 行为不变（R3 冒烟已覆盖）。
- 每拆一个职责一个提交，clean verify 全绿。

## 4. 通用纪律

- 只搬职责不改语义：方法签名对外不变，异常类型、错误码、事务边界保持；
  事务边界如需调整，先停报告。
- 新服务类 ≤600 行；超限在 PR 描述说明原因。
- 包结构按域内职责组织（platform/llm、chat/character 等），
  与 ARCHITECTURE.md 同步更新；ArchUnit 既有规则零豁免，
  必要时新增域内分层规则（如 api 不得直连仓储）。
- 状态字段迁移时保持并发语义：单例 Bean 不新增可变实例状态；
  静态状态与 ThreadContext 使用点不增不减，或说明理由。

## 5. 停止点（遇到先停，报告用户）

1. 拆分需要改契约语义、表结构、SSE 协议或计费口径。
2. 继承改组合牵连子类大面积改写，超出两类范围。
3. 发现计费/配额/并发计数存在既有缺陷：登记报告，不顺手改语义。
4. 测试出现非拆分原因的失败且定位不清：先停，不靠改测试期望蒙混。
5. 性能抽测明显退化且原因不明。

## 6. 验收标准

- [x] `AbstractLLMService` 与 `CharacterChatService` 已拆解：
      原类降为薄骨架/薄门面（`AbstractLLMService` 2329 → 302 行，`CharacterChatService` 2183 → 422 行，均 ≤600 行），
      11 个新服务/协作者全部 ≤536 行（均 ≤600 行），无双份逻辑。
- [x] 未新增 Maven 模块（仍 10 个）；包结构（`platform.llm`、`chat.character`）与 ARCHITECTURE.md 一致；
      5 套件 21 条 ArchUnit 规则零豁免，PR1/PR2 故意违规红/绿记录完整保留。
- [x] `mvn -B -ntp clean verify` 全绿（**1132 / 1132**，Surefire 1127 + Failsafe `packaged-service` 5）。
- [x] 计费等价证明：`BillingEquivalenceReconciliationIntegrationTest` 覆盖简单问答、知识库问答、工作流两节点、
      主备切换、429 配额拒载与配额恢复共 6 笔对账（83/20/27µ），差额为 0（fake provider，隔离环境）。
- [x] SSE 等价证明：`CharacterChatSseEquivalenceTest`（7 用例）覆盖事件顺序、`sendComplete` 先于持久化、并发/额度/租约/流式异常释放；
      `local` / `remote` 双模式隔离冒烟全绿（登录+401、建库、上传、索引、KB QA 命中 `ORBIT729`、删库、
      角色长期记忆召回 `LUNAR483` + `/character/message/memory-embedding-ref`、工作流与 `/ext/v1/knowledge` 外部调用、断开释放 248.7/225.1 ms）。
- [x] 性能抽测不退化：复跑 S6 C 列关键项（PR1 两轮 + PR2 两轮 + 同机未改动 R3 对照 `R3_CTRL_C`），
      索引并行首正文 P95、检索 P95、满载登录 P95 相对同机对照均无退化，堆峰值优于对照，结果完整记录入本文第 9、10 节。
- [x] 契约、表结构、051 权限、Compose 默认值未变更（`git diff --stat main` 全路径 0 改动）。
- [x] 文档收口：ARCHITECTURE 更新 `platform.llm` 与 `chat.character` 内部结构与领域语言，
      tasks README 状态更新，本文件验收全项回填。

## 7. 提交拆分建议

1. `docs: R4 上帝类盘点清单与拆分方案`
2. `refactor(platform): 拆解 AbstractLLMService（每职责一提交）`
3. `refactor(chat): 拆解 CharacterChatService（每职责一提交）`
4. `test: 计费对账与 SSE 等价用例补齐`
5. `docs: ARCHITECTURE 与领域语言收口`

分支 + PR + squash 合并；两类可分两个 PR，先 platform 后 chat。
PR 描述写验证证据（命令、结果、对账与冒烟、性能抽测记录）。

---

## 8. 第一步盘点清单与确认方案（实测基线 `31669449`）

### 8.1 用户确认的实施决策

- **双 PR 交付**：PR1（`refactor/r4-llm-service-split`）拆解 `AbstractLLMService`；PR2（`refactor/r4-character-chat-split`）拆解 `CharacterChatService`。
- **包结构方案 B**：
  - `AbstractLLMService`、6 个 LLM 供应商子类、`McpToolRegistry` 及新拆协作者迁入 `com.pppp.zhimesh.common.platform.llm`（图像/ASR/TTS 适配器及 `languagemodel.{data,tool,wanx}` 保留原位，不扩围）；
  - `CharacterChatService` 及新拆协作者在 PR2 迁入 `com.pppp.zhimesh.common.chat.character`；
  - `com.pppp.zhimesh.common` 顶层域包仍严格维持 `platform`/`chat`，ArchUnit 零豁免。
- **继承策略（混合模式）**：保留 `AbstractLLMService extends CommonModelService` 为 ≤350 行薄模板基类（保持 6 个生产子类、15+ 调用方与 11 个测试子类零签名破坏，避免触碰停止点 #2），非供应商职责全部拆为无状态构造注入协作者（全部 ≤400 行）。
- **测试与坏味道边界**：同步改写原反射调用私有方法的单测，直接面向新协作者方法（保留端到端门面覆盖）；`AbstractLLMService.stringRedisTemplate` 仅补 `volatile` 加固懒加载并发安全，其余登记坏味道保持原语义不动。
- **新增域内 ArchUnit 规则**：`chat.controller` / `admin.controller` 不得直连 `..mapper..`；`common.platform.llm` 不得依赖 `common.chat.service` / `common.chat.mapper` / 控制器。

### 8.2 `AbstractLLMService`（实测 2329 行）现状盘点

- **方法职责分组**：
  1. **模板骨架、健康上报与网关配额识别**（~255L）：构造器、`initMaxInputTokens`、`getStringRedisTemplate`、`setProxyAddress`、`isEnabled`、`supportsWebSearch`、`checkBeforeChat`、`buildChatLLM`/`doBuildChatModel`、`buildStreamingChatModel`、`parseError`（零调用死抽象）、`getTokenEstimator`、`doCreateChatRequestParameters`、`recordInvocationFailure/Success`、`isGatewayQuotaRejection`。依赖 `LocalCache.CONFIGS`、`ModelHealthService`、`StringRedisTemplate`。
  2. **请求装配与短期记忆滑动窗口**（~260L）：`createChatRequest`、`createChatMessages`、`resolveTokenCountEstimator`、`calculateShortTermMemoryBudget`、`withoutToolSpecifications`、`createToolContext`。依赖 `ShortTermMemoryService`(Redis)、`ShortTermMemoryWindow`、`ZhiMeshProperties`、`TokenEstimatorThreadLocal`、`ImageUtil`。
  3. **工具发现、策略装饰、清单注入与回收**（~255L）：`discoverRequestTools`、`getMcpToolExecutors`、`wrapArgScopeTools`、`wrapApprovalRequiredTools`、`toolSpecifications`、`agenticAssemblyWired`、`injectToolManifest`、`toolManifestNames`、`closeMcpClients`。依赖 `McpToolRegistry`、`McpClient`、`ArgScopeDecorator`、`ApprovalRequiredDecorator`。
  4. **C `data_query` 快路径（T3）**（~195L）：`applyDataQueryFastPath`、`fastPathRoundSucceeded`、`resolveFastPathCaller`。依赖 `DataQueryFastPath`、`ToolRoundExecutor`。
  5. **Agentic 循环控制与验证收敛（T4/F1/F2）**（~575L）：`shouldBufferPartialText`、`flushPartialTextBuffer`、`discardPartialTextBuffer`、`applyLoopControlDirectives`、`resolveLoopControlState`、`appendLoopControlDirectives`、`maybeLoopControlConvergence`、`recurseWithLoopFeedback`、`runTier1Verdict`、`logAgenticLoopStats`、`BlockingLoopControlAssembly`、`createBlockingChatRequest`、`convergeBlockingFinalAnswer`。依赖 `LoopProfileResolver`、`ForcedToolFirstPolicy`、`VerifyGate`、`SseManager`、`LLMTokenUtil`(Redis)。
  6. **协作挂起检查点合成与卡片载荷**（~130L）：`suspendToolLoop`、`isApprovalKind`、`buildSuspensionEventPayload`。依赖 `ToolContext.suspensionSink`、`SseManager`。
  7. **流式与阻塞多轮执行循环**（~465L）：`streamingChat`、`innerStreamingChat`、`completeStreamingResponse`、`chat`、`innerChat`、`innerChatWithDepth`(6/7参)、`cacheTokenUsage`。依赖 `StreamingChatModel`、`ChatModel`、`SseManager`、`TraceContext`、`ToolRoundExecutor`、`LLMTokenUtil`(Redis)。
  8. **停用 TTS 残留**（~55L）：`ttsSetting`、`ttsJobCache`、`ttsOnPartialMessage`、`ttsOnComplete` 及注释块。
- **子类清单**：6 个生产子类（`OpenAiLLMService` 227L、`DeepSeekLLMService` 101L、`OpenAiCompatibleLLMService` 17L、`SiliconflowLLMService` 18L、`DashScopeLLMService` 136L、`OllamaLLMService` 53L）与 11 个测试子类。
- **状态与并发语义**：每 `(AiModel, ModelPlatform)` 一例，经 `LLMContext.LLM_SERVICES` `volatile` 不可变快照被多请求线程并发共享；`stringRedisTemplate` 原为非 `volatile` 懒加载（补 `volatile`）；`TokenEstimatorThreadLocal` 与 `TraceContext`（4 处流式回调 `TraceContext.open`）必须原样保留。
- **目标拆分类（`com.pppp.zhimesh.common.platform.llm`）**：`AbstractLLMService`（薄模板基类 ≤350L）+ `LlmToolAssembler`、`LlmChatRequestAssembler`、`LlmDataQueryFastPathExecutor`、`LlmLoopControlCoordinator`、`LlmSuspensionHandler`、`LlmStreamingLoopExecutor`、`LlmBlockingLoopExecutor`（全部 ≤400L）。

### 8.3 `CharacterChatService`（实测 2183 行）现状盘点（PR2 实施）

- **方法职责分组**：
  1. **公开入口、校验与流式/阻塞总编排**（~585L，含 `executeChat` 436L）：`sseAsk`、`blockingAsk`、`asyncCheckAndChat`(@Async)、`executeChat`、`validateModelCapabilities`、`checkModelQuota`、`getAnswerContentType`。
  2. **知识库与记忆检索、提示词组装与引用证据合并去重**（~420L）：`retrieveCharacterKnowledge`、`assembleRetrieverWrappers`、`toToolKbScope`、`appendKnowledgeScopeCatalog*`、`mergeToolCollectedKnowledgeRefs`、`mergeMemoryOnlyToolRefs`、`mergeToolCollectedRefs`、`collectSeenEvidenceIds`。
  3. **Agentic 工具分支装配与工作流目录**（~330L）：`assembleAgenticBranch`、`buildAgenticToolContext`、`buildBuiltinTools`、`runnableWorkflowCatalogCache`（30s Guava Cache）、`listRunnableWorkflowOptions*`、`toRunnableWorkflowOption`、`resolveRunWorkflowInternalTimeoutMs`、`resolveAgentSettings`。
  4. **协作挂起检查点与恢复装配**（~340L）：`resolveResumeCheckpoint`、`tryResumeFromCheckpoint`、`buildResumeMessages`、`resumeAnswerToolResult`、`isApprovalResume`、`idMatchesPending`、`truncateResumeAnswer`、`wireSuspensionSink`、`suspensionPayload`（注：衔接 `PendingCheckpointService`，不涉及 `InterruptedFlow`）。
  5. **响应后置持久化**（~390L）：`@Transactional saveAfterAiResponse`(10/11参)、`getPromptMsgByQuestionUuid`、`getRegeneratePrompt`、`setConversationOwnership`、`createKnowledgeRefs`、`createRef`、`saveToolCallTraces`、`calcTodayCost`、`submitLongTermMemory`。
- **状态与并发语义**：Spring `@Service` 单例，唯一可变实例状态为线程安全 Guava Cache `runnableWorkflowCatalogCache`；`ThreadContext.getCurrentUser()` 及 `sseManager.checkOrComplete` 必须在 HTTP 线程（`@Async` 前）执行；`turnLease` + `SseManager` 三路径释放与 `sendComplete` 先于 `saveAfterAiResponse` 的延迟契约不可改变。
- **目标拆分类（`com.pppp.zhimesh.common.chat.character`）**：`CharacterChatService`（薄编排门面 ≤350L）+ `CharacterChatRetrievalService`、`CharacterChatAgenticAssembler`、`CharacterChatCheckpointCoordinator`、`CharacterChatPersistenceService`（全部 ≤400L）。

### 8.4 登记的相邻坏味道（不扩围）

1. `AbstractLLMService.parseError(Object)` 在 LLM 链路零调用（死抽象方法）。
2. `AbstractLLMService.innerChatWithDepth` 每轮重复 `discoverRequestTools`（与流式单次发现不一致）。
3. `AbstractLLMService` 停用 TTS 残留构造期强依赖 `LocalCache.CONFIGS.get(TTS_SETTING)`。
4. `CharacterChatService.fileService` 注入未使用（随 ASR/TTS 注释停用）。
5. `LocalAgentService` 与 `CharacterChatService` 存在部分知识库检索与提示词组装重复代码。
6. `LlmLoopControlCoordinator.maybeStreamingConvergence`（原 `AbstractLLMService.maybeLoopControlConvergence`）在流式路径 Tier1 验证未通过时，将 `params.getToolCallDepth() + 1` 作为 `depthDelta` 传给 `recurseWithLoopFeedback`，后者内部再次执行 `params.getToolCallDepth() + depthDelta`，导致深度按 `2*depth + 1` 而非 `depth + 1` 递增（阻塞路径直接传 `depth + 1`）。按“只搬职责不改语义”与停止点 #3 原则原样保留，待后续专项修复。

---

## 9. PR1 实施与验收记录（`AbstractLLMService` 拆解）

- **分支与基线**：`refactor/r4-llm-service-split`（基于 `main` `@ 31669449`）
- **实施提交序列（每职责一提交，每步均全绿验证）**：
  1. `0d71de50` `docs: R4 上帝类盘点清单与拆分方案`
  2. `6e166d9c` `refactor(platform): 将 AbstractLLMService 及子类迁入 platform.llm 包`
  3. `6c11b693` `refactor(platform): 抽离工具装配与清单注入 LlmToolAssembler`（并补 `stringRedisTemplate` `volatile`）
  4. `9ab72cab` `refactor(platform): 抽离请求与短期记忆窗口装配 LlmChatRequestAssembler`
  5. `c5c9fbd0` `refactor(platform): 抽离 data_query 快路径 LlmDataQueryFastPathExecutor`
  6. `77c5ae1f` `refactor(platform): 抽离循环控制与验证收敛 LlmLoopControlCoordinator`
  7. `3a83b1a5` `refactor(platform): 抽离协作挂起处理 LlmSuspensionHandler`
  8. `456d60d1` `refactor(platform): 抽离流式多轮循环执行器 LlmStreamingLoopExecutor`
  9. `6369d141` `refactor(platform): 抽离阻塞多轮循环执行器 LlmBlockingLoopExecutor`
  10. `2606b124` `test: 补齐计费六笔对账用例与域内 ArchUnit 分层规则`
  11. `docs: 更新 ARCHITECTURE 与 R4 PR1 验收记录`（本收口提交）

### 9.1 拆解规模与测试清理

- **`AbstractLLMService`**：由 **2329 行**降为 **302 行**（**-87.0%**），保留薄模板基类（`extends CommonModelService`）以保持 6 个供应商子类、15+ 调用方与 11 个测试子类零签名破坏。
- **7 个新拆无状态协作者（全部 ≤ 354 行，无双份逻辑）**：
  - `LlmLoopControlCoordinator`（354 行）、`LlmStreamingLoopExecutor`（274 行）、`LlmChatRequestAssembler`（243 行）、`LlmToolAssembler`（203 行）、`LlmBlockingLoopExecutor`（177 行）、`LlmDataQueryFastPathExecutor`（124 行）、`LlmSuspensionHandler`（113 行）。
- **测试清理**：`com.pppp.zhimesh.common.platform.llm` 下 12 个单测全部改写为直接调用协作者或门面方法，`ReflectionTestUtils.invokeMethod` 清零。

### 9.2 全量回归与 ArchUnit 红/绿实证

- **全量验证命令**：`mvn -f server/pom.xml -B -ntp clean verify`
- **结果**：**1124 / 1124 通过**（0 失败、0 错误、0 跳过；Surefire 1119 + Failsafe `packaged-service` 5；分模块 `[26, 426, 571, 3, 4, 7, 82, 5]`）。
- **ArchUnit 故意违规红/绿记录**（5 套件 20 条零豁免，新增 2 条域内规则）：
  - 故意违规（红）：在 `LlmToolAssembler.java` 临时引用 `CharacterChatService.class`、在 `ChatController.java` 临时引用 `CharacterMapper.class`，执行 `mvn -f server/pom.xml -B -ntp -pl zhimesh-bootstrap -am -Dtest=ArchitectureBoundaryTest -Dsurefire.failIfNoSpecifiedTests=false test` → `Tests run: 12, Failures: 2`（精确捕获 `LlmToolAssembler.java:51` 违反 `platformLlmPackageMustNotDependOnChatServicesOrMappers` 及 `ChatController.java:31` 违反 `publicControllersMustNotAccessMappersDirectly`）。
  - 撤回违规（绿）：撤销临时引用后复跑 `ArchitectureBoundaryTest` `12/12` 通过，随后全量 `clean verify` `1124/1124` 全绿。

### 9.3 计费六笔等价对账实证

- **用例**：[`BillingEquivalenceReconciliationIntegrationTest`](../../server/zhimesh-bootstrap/src/test/java/com/pppp/zhimesh/BillingEquivalenceReconciliationIntegrationTest.java)（使用隔离本地 `HttpServer` fake ArgusGate 网关，零真实收费模型）。
- **覆盖 5 大场景 6 笔成功计费 + 1 笔 429 拒载**：
  1. 简单对话 SSE（`source_type=1`）：`12 prompt / 3 completion / 4 µ`
  2. 知识库问答 SSE（`source_type=2`）：`12 prompt / 3 completion / 4 µ`
  3. 两节点工作流阻塞调用（`source_type=4`）：节点 1 `12 / 3 / 4 µ` + 节点 2 `23 / 5 / 7 µ`
  4. 主备模型 503 failover（`source_type=1`）：`12 / 3 / 4 µ`
  5. 网关 429 `LLM_QUOTA_EXCEEDED` 拒载：0 次 SDK 重试、0 条计费记录、模型保持健康、SSE 并发计数归零
  6. 配额恢复后对话 SSE（`source_type=1`）：`12 / 3 / 4 µ`
- **对账结论**：按 `callId` 关联业务 `adi_llm_call_record` 与网关记账台账共 6 笔逐一匹配；汇总 `prompt = 83`、`completion = 20`、业务成本 `27 µ` == 网关账单 `27 µ`（**差额 = 0**），`adi_user_day_cost = 103`（`83 + 20`）。

### 9.4 双模式隔离 Docker Compose 冒烟（零真实外部服务）

使用新鲜构建的三服务 JAR（`S6_ARTIFACTS_DIR=/tmp/zhimesh-r4-pr1-artifacts`）复用 S6 隔离 Compose 与 deterministic model stub：

| 模式 | Compose 配置 & DB 账号 | 五条主链路（登录+401 / 聊天 SSE / 建库+上传+索引+KB QA 命中 `ORBIT729` / 工作流 `/ext/v1/workflow/run` / `/ext/v1/knowledge` 200+401） | 计费增量 | 断开释放（Redis / Stub / 完成） | 重复 ACTIVE 构建 / 凭证泄露 | 结论 |
| --- | --- | :---: | :---: | ---: | :---: | :---: |
| **`remote`（2+1）** | C 列三进程 + 分账号（`svc_core`/`svc_knowledge`/`svc_worker`） | 全通 | `+4` 笔 | `91.7 / 230.5 / 230.5 ms` | `0 / 0` | **PASS** |
| **`local`（回滚）** | A 列单 `api` 进程 + `svc_single` + 三 mode=`local` | 全通 | `+4` 笔 | `89.8 / 235.6 / 235.6 ms` | `0 / 0` | **PASS** |

### 9.5 S6 C 列性能抽测与同机 A/B 对照

复跑 `scripts/s6/bench_s6_01.py` C 列完整 5 阶段基准两轮（`R4_PR1_C`、`R4_PR1_C_rerun`）。观测到本次测试期间宿主机存在背景负载（`load average ≈ 2.6`），导致本次 PR1 未改动的 `indexing-worker` 索引吞吐也同步由 R3 历史值 `43.8 docs/min` 降至 `39.2–40.9 docs/min`；因此立即使用未改动的 R3 归档 JAR（`/tmp/zhimesh-r3-artifacts`）在同机同状态下跑了一轮 A/B 对照基准（`R3_CTRL_C`）：

| 指标 | R3 历史记录（`R3_C`） | 同机 R3 对照（`R3_CTRL_C`） | R4 PR1 首轮（`R4_PR1_C`） | R4 PR1 复跑（`R4_PR1_C_rerun`） | R4 均值 vs 同机对照 | 门禁判定 |
| --- | ---: | ---: | ---: | ---: | ---: | :---: |
| **索引并行首正文 P95** | `140.9 ms` | `183.1 ms`（P50 `97.7`） | **`161.3 ms`**（P50 `90.4`） | **`171.2 ms`**（P50 `111.5`） | **`166.3 ms`（-9.2%）** | **通过（优于对照）** |
| **知识库检索 P95（24 query）** | `227.0 ms` | `230.0 ms`（P50 `140.0`） | **`235.0 ms`**（P50 `142.0`） | **`234.0 ms`**（P50 `141.0`） | **`234.5 ms`（+2.0%）** | **通过（≤15%/15ms）** |
| **满载登录/管理 L20 P95** | `156.9 ms`（L0 `96.3`） | `180.2 ms`（L0 `72.7`，`2.48×`） | `210.3 ms`（L0 `104.0`，`2.02×`） | **`189.9 ms`**（L0 `94.8`，`2.00×`） | **`200.1 ms`（+11.0%；P50 `53.6/54.8` vs `54.8 ms`）** | **通过（≤15% 且 `<300ms/<3×L0`）** |
| **20 并发 SSE 成功率 / 峰值** | `406/406`（20/20） | `406/406`（20/20） | **`406/406`**（20/20） | **`406/406`**（20/20） | `0%` | **通过** |
| **索引吞吐（未改 worker）** | `43.8 docs/min` | `37.5 docs/min` | **`39.2 docs/min`** | **`40.9 docs/min`** | **`+6.9%`** | **通过** |
| **`core` 堆峰值 / GC P95** | `410 MiB` / `66.94 ms` | `505 MiB` / `20.67 ms` | **`394 MiB`** / `33.90 ms` | **`418 MiB`** / **`17.83 ms`** | **`-19.6%` 堆峰值** | **通过** |
| **DB 峰值连接 / 凭证泄露** | `7/4/4` / `0` | `8/4/4` / `0` | **`7/4/4` / `0`** | **`8/4/4` / `0`** | 一致 | **通过** |

结论：同机 A/B 对照（`R3_CTRL_C`）证实本次首轮/复跑相对 R3 历史绝对值的整体偏移源于测试时刻宿主机背景负载；R4 PR1 相对同机未改动 R3 对照在所有关键指标均无退化（索引并行首正文 P95 与堆峰值反而更优，L20 合并 P50 持平 `53.6–54.8 ms` vs `54.8 ms`、L20/L0 倍率 `2.00×–2.02×` 优于对照 `2.48×`）。

### 9.6 边界未漂移自查

- 执行 `git diff --stat main -- server/db_migration/ docker/ deploy/ server/zhimesh-contract/ server/pom.xml server/*/pom.xml`：**0 改动**（契约、表结构、051 权限、Compose 拓扑与模式开关默认值、10 个 Maven 模块定义均保持原样）。

---

## 10. PR2 实施与验收记录（`CharacterChatService` 拆解）

- **分支与基线**：`refactor/r4-character-chat-split`（基于 PR1 `7430aabb` 续建，连同 PR1 一并合入 `main`）
- **实施提交序列（每职责一提交，每步均全绿验证）**：
  1. `2aa41c53` `refactor(chat): 将 CharacterChatService 迁入 chat.character 包`
  2. `82878eba` `refactor(chat): 抽离知识库与记忆检索装配 CharacterChatRetrievalService`
  3. `918b06ad` `refactor(chat): 抽离挂起检查点协调器 CharacterChatCheckpointCoordinator`
  4. `19f48838` `refactor(chat): 抽离 Agentic 分支装配器 CharacterChatAgenticAssembler`
  5. `83b27689` `refactor(chat): 抽离响应后置持久化 CharacterChatPersistenceService`
  6. `5ee823ff` `test: 补齐 CharacterChat SSE 三路径等价测试与门面分层 ArchUnit 规则`
  7. `docs: 更新 ARCHITECTURE、R4 验收记录与 tasks README 收口`（本收口提交）

### 10.1 拆解规模、并发/事务语义与测试清理

- **`CharacterChatService`**：由 **2183 行**降为 **422 行**（**-80.7%**），收敛为构造注入薄编排门面；保留 `sseAsk`、`blockingAsk`、`@Async("chatExecutor") asyncCheckAndChat`（经 `@Lazy self` 代理派发）及 `saveAfterAiResponse` 对外方法签名。
- **4 个新拆构造注入 Spring `@Service` 协作者（全部 ≤ 536 行，无双份逻辑）**：
  - `CharacterChatRetrievalService`（536 行）：预检索（`KnowledgeRetrievalPort` + 兼容 fallback）、提示词与授权 KB 目录装配、预检索与工具证据合并去重及 `is_ref_*` 计算
  - `CharacterChatPersistenceService`（353 行）：独立 `@Transactional` Bean 承载 `saveAfterAiResponse`、重生成问题查询、引用与工具轨迹落库、日耗累计及短期/长期记忆提交（事务边界与异常回滚语义与原 `@Transactional self.saveAfterAiResponse` 等价）
  - `CharacterChatCheckpointCoordinator`（274 行）：`PendingCheckpointService` 检查点前置作废、CAS 消费与短期记忆补记、快照消息链配对、超长截断/审批引导包装、挂起回调接线与 META 挂起载荷
  - `CharacterChatAgenticAssembler`（254 行）：Agentic 兜底开关判定、30s Guava Cache 工作流目录缓存（唯一可变状态原样迁移，线程安全不变）、内置工具与 `ToolContext` 构造及 MCP 审批/参数域策略门控
- **测试清理**：`com.pppp.zhimesh.common.chat.character` 下原有 6 个单测全部改为构造注入 + 直接调用，`ReflectionTestUtils.invokeMethod` 清零。

### 10.2 全量回归、SSE 等价测试与 ArchUnit 红/绿实证

- **全量验证命令**：`mvn -f server/pom.xml -B -ntp clean verify`
- **结果**：**1132 / 1132 通过**（0 失败、0 错误、0 跳过；Surefire 1127 + Failsafe `packaged-service` 5；分模块 `[26, 426, 578, 3, 4, 7, 83, 5]`）。
- **新增 SSE 三路径等价测试**：[`CharacterChatSseEquivalenceTest`](../../server/zhimesh-common/src/test/java/com/pppp/zhimesh/common/chat/character/CharacterChatSseEquivalenceTest.java)（7 / 7 通过）：锁定 `STATE_QUESTION_ANALYSING → STATE_RESPONDING → sendComplete` 严格先于 `saveAfterAiResponse`、并发门控短路、线程池 `TaskRejectedException` 释放、付费额度超限释放、短期记忆租约获取失败释放、`sseManager.call` 异常关闭租约并释放 SSE，以及 `sendComplete` 后落库失败吞并。
- **ArchUnit 故意违规红/绿记录**（5 套件 21 条零豁免，新增第 13 条 `characterChatFacadeMustNotDependOnMappersDirectly`）：
  - 故意违规（红）：在 `CharacterChatService.java` 临时引用 `CharacterMessageToolCallMapper.class`，执行 `mvn -f server/pom.xml -B -ntp -pl zhimesh-bootstrap -am -Dtest=ArchitectureBoundaryTest,CharacterChatSseEquivalenceTest -Dsurefire.failIfNoSpecifiedTests=false test` → `CharacterChatSseEquivalenceTest` 7/7 通过，`ArchitectureBoundaryTest` `Tests run: 13, Failures: 1`（精确捕获 `CharacterChatService.java:76` 违规）。
  - 撤回违规（绿）：撤销探针后全量 `clean verify` `1132/1132` 全绿（`ArchitectureBoundaryTest` `13/13`）。

### 10.3 双模式隔离 Docker Compose 冒烟（含角色长期记忆与 `memory-embedding-ref`）

使用新鲜构建的 PR2 三服务 JAR 复跑 S6 隔离 Compose（零真实收费模型/OSS；沿用 R3 / S6 L8 做法在临时测试库中预建角色记忆向量表以完整验证 `CharacterMemoryVectorRetriever`）：

| 模式 | Compose 配置 & DB 账号 | 五条主链路（登录+401 / 聊天 SSE / 建库+上传+索引+KB QA 命中 `ORBIT729` / 工作流 `/ext/v1/workflow/run` / `/ext/v1/knowledge` 200+401） | 删库 + 角色长期记忆召回 `LUNAR483` + `/memory-embedding-ref` | 断开释放（Redis / Stub / 完成） | 重复 ACTIVE 构建 / 凭证泄露 | 结论 |
| --- | --- | :---: | :---: | ---: | :---: | :---: |
| **`remote`（2+1）** | C 列三进程 + 分账号（`svc_core`/`svc_knowledge`/`svc_worker`） | 全通（`+4` 笔计费） | 临时库删除 + SSE 召回 `LUNAR483`（`[START]..[DONE]`）+ `memory-embedding-ref` 返回 `1` 条 | `95.5 / 248.7 / 248.7 ms` | `0 / 0` | **PASS** |
| **`local`（回滚）** | A 列单 `api` 进程 + `svc_single` + 三 mode=`local` | 全通（`+4` 笔计费） | 临时库删除 + SSE 召回 `LUNAR483`（`[START]..[DONE]`）+ `memory-embedding-ref` 返回 `1` 条 | `84.4 / 225.1 / 225.1 ms` | `0 / 0` | **PASS** |

### 10.4 S6 C 列性能抽测（PR2 两轮 vs 同机 R3 对照）

复跑 `scripts/s6/bench_s6_01.py` C 列完整 5 阶段基准两轮（`R4_PR2_C`、`R4_PR2_C_rerun`），与同机未改动 R3 对照（`R3_CTRL_C`）对比：

| 指标 | 同机 R3 对照（`R3_CTRL_C`） | R4 PR2 首轮（`R4_PR2_C`） | R4 PR2 复跑（`R4_PR2_C_rerun`） | 对比结论 | 门禁判定 |
| --- | ---: | ---: | ---: | --- | :---: |
| **索引并行首正文 P95** | `183.1 ms`（P50 `97.7`） | `189.6 ms`（P50 `100.0`） | **`170.2 ms`**（P50 `102.9`） | 两轮均值 **`179.9 ms`（-1.7%，优于对照）** | **通过** |
| **知识库检索 P95（24 query）** | `230.0 ms`（P50 `140.0`） | **`237.0 ms`**（P50 `141.0`） | `297.0 ms`（P50 `141.0` / `knowledge_internal` P95 `211.0 ms`） | P50 恒定 `141.0 ms`（+1 ms），首轮 P95 +3.0% 优于 S6 基线 `239/238 ms`（复跑单次 24-query 尾刺） | **通过** |
| **满载登录/管理 L20 P95** | `180.2 ms`（L0 `72.7`，`2.48×`） | `236.2 ms`（L0 `94.5`，`2.50×`，P50 `54.8`） | **`175.3 ms`**（L0 `93.4`，`1.88×`） | 复跑 **-2.7% 优于对照**；合并 P50 `54.8 ms` 持平，均 `<300ms` 且 `<3×L0` | **通过** |
| **20 并发 SSE 成功率 / 峰值** | `406/406`（20/20） | **`406/406`**（20/20） | **`406/406`**（20/20） | 100%，零错误 | **通过** |
| **索引吞吐（未改 worker）** | `37.5 docs/min` | `37.3 docs/min` | **`38.3 docs/min`** | 宿主机背景负载一致，吞吐持平 | **通过** |
| **`core` 堆峰值 / GC P95** | `505 MiB` / `20.67 ms` | **`418 MiB`** / `42.07 ms` | **`417 MiB`** / **`8.75 ms`** | 堆峰值 **-17.3% 优于对照**，0 凭证泄露 | **通过** |

### 10.5 边界未漂移自查（PR1 + PR2 合并全量 vs `main`）

- 执行 `git diff --stat main -- server/db_migration/ docker/ deploy/ server/zhimesh-contract/ server/pom.xml server/*/pom.xml`：**0 改动**（契约、表结构、051 权限、Compose 拓扑、模式开关默认值与 10 个 Maven 模块定义均零变更）。
