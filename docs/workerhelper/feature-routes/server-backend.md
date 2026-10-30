# Feature Routes: server 后端

> 生成于 2026-09-22，由代码盘点自动汇总。每条路由 = 一个功能入口 → 落点文件。查代码先查这里。
> java 路径均相对 `server/<module>/src/main/java/com/pppp/zhimesh/`（如 `common/service/...` → zhimesh-common）。controller 仅是薄壳，业务实现基本都在 zhimesh-common 的 service/rag/workflow 包。

## 模块布局
- `zhimesh-bootstrap` → 唯一启动模块：`BootstrapApplication` + application.yml，打成运行镜像
- `zhimesh-chat` → C 端 REST 入口（controller 包 + externalapi/v1 子包）
- `zhimesh-admin` → 管理端 REST 入口（全部 `/admin/*` 前缀）
- `zhimesh-common` → 业务主体：service / rag / workflow / memory / openrouter / 定时任务 / 过滤器
- `server/pom.xml` → 父 pom，经 langchain4j-bom 统一版本；`server/db_migration/` 为 DDL 与校验脚本

## 路由表

### 会话与消息
- **SSE 聊天** — `ChatController` (`chat/controller/ChatController.java`) `POST /chat/process` → `CharacterChatService.sseAsk`：`ChatContextResolver` 解析会话/角色，四路检索器（`ZhiMeshEmbeddingStoreContentRetriever`/`DeduplicatingContentRetriever`/`GraphStoreContentRetriever`/`Bm25ContentRetriever`）+ 短/长期记忆，SSE 流式返回；检索装配收紧（2026-10-30）：零库角色与恢复轮跳过整个检索器装配（`CharacterChatService.assembleRetrieverWrappers` 唯一出口，有库路径参数逐字节不变；blocking/Agent 节点路 `LocalAgentService` 未覆盖留 v2）
- **Agent 协作工具与挂起-恢复（2026-09-23 agent-collab-tools）** — 入口仍是 `POST /chat/process`（恢复=用户下一条消息，无新端点）。挂起内核 `AbstractLLMService`：协作工具 execute 置 `ToolContext.suspensionSignal` → `suspendToolLoop`（同轮仅首个协作请求挂起、checkpoint 落库成功后才发 SSE、合成收尾复用普通 else 分支）；恢复装配 `CharacterChatService.tryResumeFromCheckpoint`/`buildResumeMessages`（消费 CAS 先行赢者独占，配对按 pendingRequestId，拒绝前缀 `[APPROVAL_REJECTED]` 不装配凭证）。协作工具与凭证 `common/languagemodel/tool/`：`AskUserTool`（追问；2026-09-24 agent-chat-ux 起 description 收敛为「只问方向性关键缺失信息、至多两问、带建议默认值、其余自行假设并在回答开头列出」）、`RequestHumanApprovalTool`（显式审批）、`ApprovalRequiredDecorator`+`ApprovalGrant`（tool_policy.approvalRequiredMcpTools 命中的 MCP 工具装配期包装：args 规范形哈希精确匹配、一次性凭证、fail-closed）。检查点 `PendingCheckpointService` ↔ 表 `adi_agent_pending_checkpoint`（迁移 044，惰性 TTL）。SSE 事件 `SseManager.sendAgentQuestion/sendApprovalRequest`（`[AGENT_QUESTION]`/`[APPROVAL_REQUEST]`，载荷键 kind；历史 AnswerMeta.suspension 字段名是 type——不对称）；工具执行前发 `sendToolStarted`（`[TOOL_STARTED]`，toolName+args 截断 200：普通工具执行前、协作工具闸门通过后发——内联回答/无 executor/TOOL_LIMIT_MARKER 不发，前端据此实时点亮步骤条）。思考开关 `CharacterChatHelper.checkIfReturnThinking(aiModel, platformName, toolsOrWebSearchActive)` 模型能力+模型级配置判定（2026-09-24：推理模型=思考；DeepSeek 平台+工具/联网活跃→强制关思考，langchain4j #3461 反转为「保工具关思考」；`is_enable_thinking` 列不再读）；上下文恒启用——`understand_context_enable` 列保留但聊天管线 5 处门控已删、不再读（2026-09-24，前端开关同批下线）。策略 `CharacterToolPolicy`（tool_policy JSON fail-safe 解析：NULL/坏 JSON=默认全允许）；生效 agentic = `zhimesh.agent.default-agentic-enabled && adi_character.is_agentic`。MCP guardrails 开关：`AbstractLLMService.executeToolWithGuardrails`（`mcp-guardrails-enabled` 默认关=MCP 直调）。角色能力闭合（2026-10-23 role-agent-capability-closure，配套迁移 `db_migration/045`）：tool_policy 第三键 `argConstraints`（`{工具名:{参数名:"@caller"}}`）——`CharacterToolPolicy` 解析为不可变 Map、坏 JSON fail-safe 为空；`ArgScopeDecorator`（`languagemodel/tool/ArgScopeDecorator.java`）在 `AbstractLLMService.discoverRequestTools` 装配期包装命中 MCP 工具（内层，`ApprovalRequiredDecorator` 仍最外层，凭证 hash 基于模型原始参数）：参数值 ≠ 当前对话用户名（`ToolContext.user.name`）→ 不执行、回喂「仅限本人办理」拒绝文本并自记 `[ARG_SCOPE]` 前缀 success=false 轨迹行；参数缺失同样拒绝并引导补填；当前用户解析失败 fail-open（与审批门 fail-closed 相反的明示决策）；约束集经 `ChatModelRequest.argConstraints` 仅随 agentic 生效路径装配。身份行注入：`CharacterChatHelper` 组装 system message 时，agenticEffective && `zhimesh.agent.caller-identity-injection-enabled`（默认 true）&& 用户可解析三条件齐备，则在 dateContext 后追加「当前对话用户：{name}…」身份行（文案为逐字契约，AgentNode 链路恒不注入）。迁移 045：system_kb_ids 按库标题幂等回填人事/IT/财务三预设、tool_policy jsonb 合并种入 HR `submit_leave_request`/IT `create_ticket` 审批标记与三领域 argConstraints、§3 仅同步未被管理端定制的实例（白名单守卫）——**已落库**（2026-10-23：T1 建系统库 13/14/15+文档向量化、045 幂等实跑两遍读回全绿；提示词按请求读库即时生效，argConstraints 等待新镜像）。延迟治理二轮（2026-10-30 agent-latency-round2）：①unknown-tool 回喂——`ToolRoundExecutor` null-executor 分支同样计数进 `failureCounts` 并回喂 `UNKNOWN_TOOL_NOTICE_TEMPLATE`（「工具不存在或未启用、勿再调用、用可用工具作答」英文逐字契约）；ghost 工具不进熔断分支（null 分支先于熔断检查），接受语义=每轮回喂明确指令、无执行不发 SSE。②实际工具清单注入——`AbstractLLMService.injectToolManifest`（工具发现后在 system message 末尾注入「当前实际可用工具：…」分组清单行，流式+阻塞单参入口双接线；开关 `zhimesh.agent.tool-manifest-injection-enabled` 默认 true；agentic 信号=ChatModelRequest 的 builtinTools/approvalRequiredTools/argConstraints 任一非空，非 agentic/恢复轮逐字节现状；注入只改请求副本不回写）。③data_query 快路径——`languagemodel/tool/DataQueryFastPath` 纯函数注册表（v1 恰一条目：假期余额特征→`get_leave_balance`+`employee_name=@caller`；守卫=第一人称必要+无领格「的」+无写关键词/第三人称/超长/多句，只读白名单硬编码非配置），`AbstractLLMService.applyDataQueryFastPath` 流式入口分流（命中即合成 AiMessage 走 executeToolRound 跳过模型决策轮，失败/未命中/非协作类/恢复轮逐字节回退正常循环；开关 `zhimesh.agent.data-query-fastpath-enabled` 默认 true）。思考判定第三规则（S1）：reasoner && `adi_ai_model.is_thinking_closable` && `is_default_close_thinking`（迁移 047，默认 false=逐字节现状）→ 关思考，DeepSeek 特例位次不变；管理端模型表单可配（后端 Jackson/BeanUtils 零代码透传）。测试：`languagemodel/ToolLoopSuspensionTest`/`ToolLoopApprovalTest`/`ToolExecutorResolutionTest`、`languagemodel/tool/ApprovalRequiredDecoratorTest`/`RequestHumanApprovalToolTest`/`CharacterToolPolicyTest`、`util/CharacterChatHelperThinkingTest`（思考判定矩阵）、`service/CharacterChatServiceResumeTest`（含恒启用改写负例）、`languagemodel/tool/ArgScopeDecoratorTest`（等值放行/拒绝/参数缺失/fail-open/叠加顺序）、`util/CharacterChatHelperIdentityLineTest`（身份行三条件矩阵）、`service/CharacterChatServiceAgenticTest`（身份行逐字节等价断言）、`languagemodel/tool/ToolRoundExecutorTest`（unknown-tool 计数/回喂/阈值）、`languagemodel/AbstractLLMServiceToolManifestTest`（清单注入开关/非 agentic/恢复轮逐字节矩阵）、`languagemodel/DataQueryFastPathTest`（守卫矩阵）
- **会话管理** — `ConversationController` (`chat/controller/ConversationController.java`) `/conversation` CRUD/`default`/`{uuid}/messages` → `ConversationService`；角色历史消息回填会话由 `CharacterService`→`ConversationBackfillService` 完成
- **消息与引用溯源** — `CharacterMessageController` (`chat/controller/CharacterMessageController.java`) `/character/message` → `CharacterMessageService`；`embedding-ref`/`memory-embedding-ref`/`graph-ref`/`keyword-ref` 分别查 `CharacterMessageRefEmbeddingService`/`...RefMemoryEmbeddingService`/`...RefGraphService`/`...RefBm25Service`；AI 消息耗时落库——`adi_character_message.duration_ms`（迁移 046，`CharacterChatService.saveAfterAiResponse` 唯一落点，SSE/blocking/挂起轮全覆盖；每角色/每模型/全站 p50·p95 聚合 SQL 见 `docs/workerhelper/2026-10-30-agent-latency-round2/latency-agg.sql`）
- **团队** — `TeamController` (`chat/controller/TeamController.java`) `/team` → `TeamService` 团队与成员管理

### 角色系统
- **角色 CRUD** — `CharacterController` (`chat/controller/CharacterController.java`) `/character` → `CharacterService`（含 `addByPreset` 从预设建角色：tool_policy 实例化时复制；MCP 绑定经预设关系运行时解析——`resolveEffectiveMcpIds` 合并 character.mcp_ids 与预设 mcp_ids——不写 character.mcp_ids、不自动启用，工具激活仍以用户在 MCP 页启用为闸；用户端 add/edit 剥离 toolPolicy（CharacterController 入口置 null），预设实例化内部透传与管理端 `/admin/character/edit/{uuid}` 保留写入；tool_policy 策略与 is_agentic 生效口径见「Agent 协作工具与挂起-恢复」条；测试 `service/CharacterServicePresetInstantiationTest`、`service/CharacterServiceEffectiveMcpIdsTest`）
- **角色预设** — `CharacterPresetController` (`chat/controller/CharacterPresetController.java`) `/character-preset` → `CharacterPresetService`
- **预设绑定关系** — `CharacterPresetRelController` (`chat/controller/CharacterPresetRelController.java`) `/character-preset-rel` → `CharacterPresetRelService`

### 认证与用户
- **注册/登录/找回密码** — `AuthController` (`chat/controller/AuthController.java`) `auth` 前缀（register/captcha/active/login/password/forgot|reset/search-engine/list）→ `UserService`，验证码与激活码走 `AUTH_*` Redis key
- **用户信息** — `UserController` (`chat/controller/UserController.java`) `/user` → `UserService`：info/config/edit/改密/头像
- **前台系统配置** — `SysConfigController` (`chat/controller/SysConfigController.java`) `/sys/config` → `AiModelService` 返回默认模型等前台配置
- **鉴权过滤器** — `TokenFilter` (`common/filter/TokenFilter.java`) 解析 `USER_TOKEN`；`HttpServletRequestReplacedFilter` 包装可重复读请求

### 知识库与 RAG
- **知识库管理** — `KnowledgeBaseController` (`chat/controller/KnowledgeBaseController.java`) `/knowledge-base`：saveOrUpdate、`uploadDocs|upload/{uuid}`、`mine|team|company/search`、`transfer`、`indexing/{uuid}`、`item/indexing-list`、`indexing/check` → `KnowledgeBaseService`（向量/图谱/BM25 三路索引触发）
- **知识库 QA（SSE）** — `KnowledgeBaseQAController` (`chat/controller/KnowledgeBaseQAController.java`) `/knowledge-base/qa/`：`add`/`process/{qaRecordUuid}`(SSE)/`search`/`del`/`embedding-ref`/`graph-ref`/`clear` → `KnowledgeBaseQaService` 出答案，`KnowledgeBaseQaRecordReferenceService`+`KnowledgeBaseQaRefGraphService` 出引用溯源；process 由 `KB_QA_PROCESS_LOCK` 防重
- **知识点/文档条目** — `KnowledgeBaseItemController` (`chat/controller/KnowledgeBaseItemController.java`) `/knowledge-base-item` → `KnowledgeBaseItemService` + `CanonicalChunkQueryService`（共享 canonical chunk）
- **向量索引** — `KnowledgeBaseEmbeddingController` (`chat/controller/KnowledgeBaseEmbeddingController.java`) `/knowledge-base-embedding` → `IKnowledgeEmbeddingService`
- **图谱管理** — `KnowledgeBaseGraphController` (`chat/controller/KnowledgeBaseGraphController.java`) `/knowledge-base-graph` → `KnowledgeBaseGraphService`
- **知识库收藏** — `KnowledgeBaseStarController` (`chat/controller/KnowledgeBaseStarController.java`) `/knowledge-base/star` → `KnowledgeBaseStarService`
- **检索引擎内核** — `common/rag/`：`CompositeRag` 聚合 `EmbeddingRag`/`GraphRag`/`rag.bm25.Bm25Rag`；`rag.intent.IntentRoutingService` 决定检索路由；`rag.profile.KnowledgeRouteProfileCoordinator` 维护有界路由画像
- **图谱化 ingest 管线（2026-09-22 B 档稳定性改造）** — `KnowledgeBaseItemService.indexingGraph`（graphConcurrency 信号量 + DOING/DONE/FAIL 状态机）→ `GraphRag.extractSegment` 质量自愈循环（`graphExtractionQualityMaxAttempts` 默认 3 轮：首轮抽取、后续轮携带累积 issues 修复；坏 JSON 与质检不过均进下一轮，轮数耗尽 fail-closed 抛出；`recordCost` 对缺失 tokenUsage 记 0 防 NPE）→ `GraphExtractionRequestExecutor`（HTTP 级重试只管超时/限流/5xx，与质量层重试不叠加）→ `GraphExtractionTaskRunner` fail-fast（任一段失败取消整文档）→ AGE 串行写入；失败路径 `cleanupDocument` 再失败时写 `KB_GRAPH_CLEANUP_RETRY_SIGNAL`，消费侧核对条目状态——仅 FAIL 才清理、DONE/NONE 丢弃陈旧标记、DOING 推迟、条目已删除仍清残留

### 模型与平台
- **模型列表/详情** — `ModelController` (`chat/controller/ModelController.java`) `/model` → `ModelPlatformService`+`AiModelService`+`ModelHealthService`（健康探测）
- **提示词模板** — `PromptController` (`chat/controller/PromptController.java`) `/prompt` → `PromptService`

### MCP
- **MCP 服务端点** — `McpController` (`chat/controller/McpController.java`) `/mcp` → `McpService`
- **用户 MCP** — `UserMcpController` (`chat/controller/UserMcpController.java`) `/user/mcp` → `UserMcpService`（运行时配置校验走 `McpRuntimeConfigValidator`）

### 绘画社区与文件
- **绘图** — `DrawController` (`chat/controller/DrawController.java`) `/draw` → `DrawService`+`FileService`（`USER_DRAWING` 并发锁）
- **绘图收藏** — `DrawStarController` (`chat/controller/DrawStarController.java`) `/draw/star` → `DrawService`
- **绘图评论** — `DrawCommentController` (`chat/controller/DrawCommentController.java`) `/draw/comment` → `DrawCommentService`（`DRAW_COMMENT_LIMIT_KEY` 防并发提交）
- **文件上传/下载** — `FileController` (`chat/controller/FileController.java`) 无类级前缀：`/file/upload`、`/image/upload`、`/file/{uuid}`、`/my-thumbnail/{uuid}`、`/file/del/{uuid}` → `FileService`

### 工作流
- **工作流定义与运行** — `WorkflowController` (`chat/controller/WorkflowController.java`) `/workflow`：CRUD/copy/set-public/enable/`run/{wfUuid}`(SSE)/mine+public search/operators → `WorkflowStarter`（编译执行）+ `WorkflowService` + `WorkflowComponentService`
- **运行实例** — `WorkflowRuntimeController` (`chat/controller/WorkflowRuntimeController.java`) `/workflow/runtime`：`resume`/page/单实例/`nodes/{uuid}`/cancel/clear/del → `WorkflowRuntimeService`
- **引擎内核** — `common/workflow/`：`WorkflowEngine`+`WfNodeFactory`+node/edge/def 子包；`WorkflowRuntimeExecutionRegistry` 登记活跃执行

### 外部 API（/ext/v1，API key 鉴权）
- **API key 管理** — `ExtApiKeyController` (`chat/controller/ExtApiKeyController.java`) `/external-api-key` → `ExtApiService`
- **鉴权** — `ExtApiAuthFilter` (`common/filter/ExtApiAuthFilter.java`) 拦截 `/ext/v1/` → `ExtApiService.validateApiKey|validateUserApiKey`
- **ext 角色对话** — `ExtCharacterController` (`chat/controller/externalapi/v1/ExtCharacterController.java`) `/ext/v1/character` → `CharacterChatService`
- **ext 知识库** — `ExtKnowledgeBaseController` (`chat/controller/externalapi/v1/ExtKnowledgeBaseController.java`) `/ext/v1/knowledge` → `KnowledgeBaseService`+`KnowledgeBaseQaService`
- **ext 绘图** — `ExtDrawController` (`chat/controller/externalapi/v1/ExtDrawController.java`) `/ext/v1/draw` → `DrawService`
- **ext MCP** — `ExtMcpController` (`chat/controller/externalapi/v1/ExtMcpController.java`) `/ext/v1/mcp` → `UserMcpService`+`McpService`
- **ext 工作流** — `ExtWorkflowController` (`chat/controller/externalapi/v1/ExtWorkflowController.java`) `/ext/v1/workflow` → `WorkflowStarter`

### 管理端（zhimesh-admin，/admin/*）
- **用户管理** — `AdminUserController` (`admin/controller/AdminUserController.java`) `/admin/user` → `UserService`
- **系统配置** — `SystemConfigController` (`admin/controller/SystemConfigController.java`) `/admin/sys-config` → `SysConfigService`
- **运营统计** — `StatisticController` (`admin/controller/StatisticController.java`) `/admin/statistic` → `StatisticService`（读 `statistic:*` Redis hash）
- **模型管理** — `AdminModelController` (`admin/controller/AdminModelController.java`) `/admin/model` → `AiModelService`（模型编辑含 `is_default_close_thinking`「默认关思考」开关，2026-10-30 迁移 047，后端零代码透传，判定链见「Agent 协作工具与挂起-恢复」条；OpenRouter 同步不写该列）
- **模型平台** — `ModelPlatformController` (`admin/controller/ModelPlatformController.java`) `/admin/model-platform/` → `ModelPlatformService`
- **OpenRouter 同步** — `AdminOpenRouterModelSyncController` (`admin/controller/AdminOpenRouterModelSyncController.java`) `/admin/openrouter-model-sync` → `OpenRouterModelSyncService`/`OpenRouterSyncRunService`/`OpenRouterModelStateService`（手动触发与运行历史）
- **角色/预设管理** — `AdminCharacterController` (`admin/controller/AdminCharacterController.java`) `/admin/character`、`AdminCharacterPresetController` (`admin/controller/AdminCharacterPresetController.java`) `/admin/character-preset` → `CharacterService`/`CharacterPresetService`
- **知识库管理** — `AdminKbController` (`admin/controller/AdminKbController.java`) `/admin/kb` → `KnowledgeBaseService`+`KnowledgeBaseItemService`+`IKnowledgeEmbeddingService`+`KnowledgeBaseGraphService`
- **MCP 管理** — `AdminMcpController` (`admin/controller/AdminMcpController.java`) `/admin/mcp` → `McpService`
- **工作流管理** — `AdminWorkflowController` (`admin/controller/AdminWorkflowController.java`) `/admin/workflow` → `WorkflowService`；`AdminWfComponentController` (`admin/controller/AdminWfComponentController.java`) `/admin/workflow/component` → `WorkflowComponentService`
- **RAG 评估** — `AdminRagEvaluationController` (`admin/controller/AdminRagEvaluationController.java`) `/admin/rag-evaluation` → `KnowledgeBaseService`（评估任务下发/查询，配套 `rag/RagEvaluationResultMapper`）

### 后台任务与恢复（全部在 zhimesh-common）
- **索引恢复** — `IndexingRecoveryJob` (`common/rag/IndexingRecoveryJob.java`)：@Scheduled 60s 找回 abandoned 索引（embedding/fulltext 各自 DoingTimeout 配置，默认 30 分钟）+ 消费 `KB_GRAPH_CLEANUP_RETRY_SIGNAL` 重试清理（见图谱化管线条目）；@ApplicationReadyEvent 把上一进程遗留的 graph 索引即刻置失败（`KnowledgeBaseItemService.failGraphIndexingStartedBefore`，严格早于启动时刻才转 FAIL，消除重启后最长 60 分钟盲区）
- **路由画像协调** — `KnowledgeRouteProfileCoordinator` (`common/rag/profile/KnowledgeRouteProfileCoordinator.java`)：3 个 @Scheduled —— processSignals（消费 rebuild 信号，防抖 5s）、recoverIncompleteBuilds（60s）、refreshActiveCaches（每小时从 ACTIVE release 刷 Redis）
- **工作流恢复** — `WorkflowRuntimeRecoveryJob` (`common/workflow/WorkflowRuntimeRecoveryJob.java`) @Scheduled 30s：对照 `WorkflowRuntimeExecutionRegistry` 快照，把僵死 run/node 落终态
- **OpenRouter 模型同步** — `OpenRouterModelSyncJob` (`common/openrouter/OpenRouterModelSyncJob.java`)：cron 每日 04:00 全量同步 + 0/9/14/19 点健康检查 + 启动时若数据过期补跑（后台线程池执行）。429 语义（2026-09-22 修复）：账户级限流中止整轮 + 60 分钟冷却；`limit_source: upstream_provider_shared_pool`（上游共享免费池按模型饱和）只废掉该次探测、继续下一模型，否则 discovery 永远到不了、清单冻结
- **知识库统计** — `Jobs` (`common/base/Jobs.java`) @Scheduled 60s → `KnowledgeBaseService.updateStatistic()`，消费 `KB_STATISTIC_RECALCULATE_SIGNAL`
- **模型上下文初始化** — `AiModelInitializer` (`common/service/`)：按 DB 配置构建 LLM/TTS/ASR/图像模型上下文与搜索引擎上下文（`AiModelService` 调用）；`Initializer` 以 @PostConstruct 做系统预热

### 角色级 eval（scripts/role-eval，2026-10-23 role-agent-capability-closure）
- **角色级跑分器** — `scripts/role-eval/runner.py`（仅标准库，强制直连忽略 http_proxy）：登录评估账号 → 幂等实例化三预设 + 启用 MCP 15/16/17 → 逐剧本驱动 `/chat/process`（turns 自动答复挂起、`[APPROVAL_REJECTED] {理由}` 拒绝口径）→ 12 键断言（any-of 词表 + 空白归一化 + imageGated 门控）→ 报告落 `docs/reports/role-eval/<run-id>/`（results.json + report.md，FAIL/SKIPPED_PREREQ 退出 1 可挂 CI）。剧本 `scenarios/{hr,it,finance}.json` 39 条五类（policy_ref/data_query/full_chain/unauthorized/approval_path）；依赖身份行/`[ARG_SCOPE]` 的场景基线跳过，`ZHIMESH_EVAL_STRICT_IMAGE=1` 真跑。断言口径与已知抖动（审批拒绝路径 trace success=true 失真、SSE 偶发空答案、full_chain 挂起 3~4 次不定）见 `scripts/role-eval/README.md`

### Redis 键速查（`common/cosntant/RedisKeyConstant.java`，注意包名拼写就是 cosntant）
- **信号（Set，生产者 → 消费者）**：`KB_STATISTIC_RECALCULATE_SIGNAL`（`KnowledgeBaseService`/`KnowledgeBaseItemService` → `Jobs` 每分钟重算）；`KB_GRAPH_CLEANUP_RETRY_SIGNAL`（`KnowledgeBaseItemService` 图谱化失败标记 → 重试清理）；`KB_ROUTE_PROFILE_REBUILD_SIGNAL`（`KnowledgeRouteProfileCoordinator.requestRebuild` → 同类 processSignals）
- **跨实例锁**：`KB_ROUTE_PROFILE_BUILD_LOCK:{kbUuid}`（画像构建）；`CHARACTER_MEMORY_UPDATE_LOCK:{characterId}`（角色语义记忆合并，可续期）；`KB_QA_PROCESS_LOCK:{qaRecordUuid}`（QA 记录防重处理）
- **并发/限流计数**：`USER_ACTIVE_SSE_COUNT`（SSE 并发数，替代已废弃 `USER_ASKING`）、`USER_DRAWING`、`USER_REQUEST_TEXT_TIMES`/`USER_REQUEST_IMAGE_TIMES`、`AQ_ASK_TIMES`（每日提问量）、`QA_ITEM_CREATE_LIMIT`、`USER_INDEXING`、`DRAW_COMMENT_LIMIT_KEY`
- **认证/会话**：`USER_TOKEN`、`GUEST_UUID`、`USER_INFO`、`LOGIN_FAIL_COUNT`、`AUTH_ACTIVE_CODE`/`AUTH_*_CAPTCHA_ID`、`FIND_MY_PASSWORD`
- **统计与缓存**：`STATISTIC`/`STATISTIC_USER`/`STATISTIC_KNOWLEDGE_BASE`/`STATISTIC_TOKEN_COST`/`STATISTIC_CHARACTER`/`STATISTIC_IMAGE_COST`（hash）、`TOKEN_USAGE_KEY`、`WORKFLOW_COMPONENTS` 等 `workflow:*` 组件缓存

### 配置骨架（`common/config/ZhiMeshProperties.java`，前缀 `zhimesh.*`）
- `Auth` 演示注册开关；`Proxy` 出网代理；`Datasource`+`Neo4j` 图库连接；`Encrypt` AES key
- `Indexing` 共享 canonical chunk 索引；`GraphStore` 图存储（ApacheAge）；`Retrieval`（含 `Bm25` 子组）检索并发与 BM25 总开关
- `IntentRouting` 意图路由开关；`KnowledgeScopeGate` 知识范围门控（含 rebuild 防抖参数）
- `Memory` 记忆参数；`Conversation` 会话（legacy rollout flag）；`Agent` 工具循环与协作（max-tool-iterations / tool-timeout-ms / tool-result-max-chars 内置工具防护；default-agentic-enabled 全量 agentic 兜底开关=false 回到改造前单轮问答；mcp-guardrails-enabled MCP 纳入超时/截断（默认关）；pending-ttl-hours 挂起检查点惰性 TTL；max-suspensions 同链挂起/审批次数上限；caller-identity-injection-enabled 身份行注入独立开关（2026-10-23，默认 true，关闭即 system message 逐字节回到改造前）；tool-manifest-injection-enabled 工具清单行注入（2026-10-30，默认 true）；data-query-fastpath-enabled data_query 快路径（2026-10-30，默认 true））
- `AsyncExecution`/`Executor` chat 等线程池；`OpenRouterSync` 模型同步与健康检查开关
