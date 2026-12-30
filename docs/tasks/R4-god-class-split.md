# R4 上帝类拆分（AbstractLLMService 与 CharacterChatService）

状态：进行中（PR1 `refactor/r4-llm-service-split` 实施中；已确认按双 PR + 方案 B 包结构推进）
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

- [ ] `AbstractLLMService` 与 `CharacterChatService` 已拆解：
      原类删除或降为 ≤600 行薄骨架/门面（二选一写明理由），
      新服务类全部 ≤600 行或有书面说明，无双份逻辑。
- [ ] 未新增 Maven 模块；包结构与 ARCHITECTURE.md 一致；
      ArchUnit 零豁免，故意违规红/绿记录保留。
- [ ] `mvn -B -ntp clean verify` 全绿（≥1121），含 packaged-service 进程测试。
- [ ] 计费等价证明：对账用例覆盖简单问答、知识库问答、工作流两节点、
      主备切换、配额恢复，差额为 0（fake provider，隔离环境）。
- [ ] SSE 等价证明：事件顺序、断开释放、并发计数释放三路径有测试或冒烟记录；
      local / remote 双模式冒烟通过（登录、建库、上传、索引、问答、
      角色长期记忆、ext 调用）。
- [ ] 性能抽测不退化：复跑 S6 C 列关键项（索引并行首正文 P95、检索 P95、
      满载登录 P95），与 R3 复测基线（140.9 / 227.0 / 156.9 ms）
      偏差在判据内（≤max(15%,15ms)），结果记录入 PR。
- [ ] 契约、表结构、051 权限、Compose 默认值未变更（diff 自查记录）。
- [ ] 文档收口：ARCHITECTURE 更新 core 内部结构与领域语言（platform/chat 部分），
      tasks README 状态更新，本文件验收回填。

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
