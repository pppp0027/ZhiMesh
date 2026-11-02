# Execution Plan: agent-loop-closure（Agentic 循环闭合）

## Summary

- 按 design.md 落地三件套：ForcedToolFirst（通用强制工具优先）、VerifyGate（两级
  验证续环）、LoopProfile（轻量计划 + 档案分级）；4 个 `zhimesh.agent.*` 开关
  **默认全 true**，关=逐字节现状。
- 接线三处：请求装配处（指令注入，照 injectToolManifest 的请求副本模式）、
  终答接受处（打回/续环，照 tool-less wrap-up 的注入+递归模式，流式
  `AbstractLLMService:736` 与阻塞路径对应处双接）、`ToolRoundExecutor`
  回喂消息组装尾（Tier0 自检指令，单点覆盖双路径）。

## Tasks

- [x] T1: Agent 配置组 4 开关（2026-11-02 完成：4 字段默认 true，编译过，主线程 diff 复核通过）
  - Files: `config/ZhiMeshProperties.java`（Agent 组）
  - Change: `loopControlEnabled`(总闸)/`forcedToolFirstEnabled`/
    `verifyEscalationEnabled`/`planDirectiveEnabled`，默认 true，javadoc 中英
    对照（照 dataQueryFastpathEnabled 风格，注明关=逐字节回退）。
  - Verify: 编译过 + 存量测试绿（默认值由 T4 矩阵测试断言）。
  - Depends on: none

- [x] T2: LoopProfileResolver + ForcedToolFirstPolicy（纯逻辑）（2026-11-02 完成：11/11 绿；两个逐字契约锁定；主线程全文复核通过。偏离已记录：测试置于 languagemodel/ 包、的-排除刻意不应用于 Policy 守卫）
  - Files: 新 `languagemodel/tool/LoopProfileResolver.java`、
    `languagemodel/tool/ForcedToolFirstPolicy.java`；新测试
    `LoopProfileResolverTest`、`ForcedToolFirstPolicyTest`
  - Change: ①ForcedToolFirstPolicy：个人数据特征守卫（第一人称必要 + 保守数据域
    词表：假期/年假/余额/工单/报销/薪资/考勤/个人信息…，风格照 DataQueryFastPath
    守卫）+ system 策略指令行常量 + nudge 消息文本（**逐字契约，测试锁定**）；
    ②LoopProfileResolver：问题文本 × (MCP 工具在场, agentic, 开关) →
    FAST/TOOL_FIRST/DEEP（多步信号=多分句/多动词/显式「先…再…」，宁 FAST 不 DEEP）。
    两类均纯函数、开关以参数传入（不拉 Spring 依赖，便于矩阵测试）。
  - Verify: `mvn -B -ntp -pl zhimesh-common test -Dtest='LoopProfileResolverTest,ForcedToolFirstPolicyTest'`
  - Depends on: none

- [x] T3: VerifyGate（Tier0 常量 + 可疑信号 + Tier1 判定调用器）（2026-11-02 完成：17/17 绿，主线程亲测复跑确认。偏离已记录：①TOOL_LIMIT_MARKER 按值镜像（上游包私有）②parseVerdict 否定优先；评审补充硬性守卫移交 T4：Tier1 仅在 depth<max 时升级）
  - Files: 新 `languagemodel/tool/VerifyGate.java`；新测试 `VerifyGateTest`
  - Change: ①Tier0 自检指令常量（逐字契约）；②可疑信号纯函数（输入：ToolCallTrace
    列表 + 终答文本 → boolean：任一 success=false 或结果空/极短；终答含缺口措辞
    「无法确认/以…为准/建议咨询」且工具未穷尽）；③Tier1 判定调用器：用当前服务的
    阻塞 ChatModel（复用 buildChatModel 装配）小 prompt 判「终答是否有工具结果
    支撑」，**任何异常 fail-open=通过**；④每问 Tier1 至多 1 次的计数由调用方
    （T4）持有，本类提供判定与判词文本。
  - Verify: `mvn -B -ntp -pl zhimesh-common test -Dtest='VerifyGateTest'`
  - Depends on: none

- [x] T4: AbstractLLMService 双路径接线（核心）（2026-11-02 完成：流式装配/终答收敛 + 阻塞三镜像点 + AGENTIC_LOOP_STATS + LoopControlState 状态载体；新增 AbstractLLMServiceLoopControlTest 16 测试；主线程全文 diff 复核 + 全量 946/946 亲测绿。偏离已记录：①快路径哨兵（fastpath 实为改写参数非提前 return）②阻塞三收敛点③删单参 createChatRequest（唯一调用方 chat()）④5 存量套件 setUp 关闸（分层契约）⑤nudge 判定以 profile==TOOL_FIRST 为准）
  - Files: `languagemodel/AbstractLLMService.java`；新测试
    `AbstractLLMServiceLoopControlTest`
  - Change: ①请求装配处（流式入口 applyDataQueryFastPath 之后、阻塞入口对应处）：
    agentic 信号（builtinTools/approvalRequiredTools/argConstraints 任一非空，与
    injectToolManifest 同口径）&& requestTools 含 MCP 工具 → LoopProfileResolver
    判档；TOOL_FIRST/DEEP → 请求副本 system 末尾注入策略行/计划指令行（快路径命中
    优先：已命中则跳过注入）；②终答接受处（流式 `onCompleteResponse` else 分支
    :736、阻塞路径对应处）：`toolCallDepth==0 && ForcedToolFirst 命中 && nudge
    未用过` → 注入 nudge UserMessage + 递归（**保留工具规格**，复用 wrap-up 的
    注入+递归形式），nudge 计数封顶 1；Tier1 可疑（depth>0 或 nudge 后）→
    VerifyGate 判定 → 无支撑则回喂判词续轮 1 次（计入 depth，受
    max-tool-iterations 约束）；③`AGENTIC_LOOP_STATS` 日志行
    （profile/depth/nudge/tier1/forced 命中，风格照 INTENT_ROUTE_STATS）；
    ④守卫矩阵：总闸关/非 agentic/恢复轮/挂起轮(toollessFinalRound=true)/无 MCP
    工具 → 逐字节现状。
  - Verify: `mvn -B -ntp -pl zhimesh-common test -Dtest='AbstractLLMServiceLoopControlTest'`
  - Depends on: T1, T2, T3

- [x] T5: ToolRoundExecutor Tier0 接线（小）（2026-11-02 完成：executeToolRound 尾部 appendTier0SelfCheck，总闸门控，全挂起轮空列表跳过，SSE/轨迹保留原始结果；ToolRoundExecutorTest 3 新增 + 1 逐字断言补后缀）
  - Files: `languagemodel/tool/ToolRoundExecutor.java`、
    `languagemodel/tool/ToolRoundExecutorTest.java`
  - Change: `executeToolRound` 尾部：loopControl 开关开 && 本轮有工具结果消息 →
    最后一条 ToolExecutionResultMessage 追加 Tier0 自检指令（无结果消息的轮
    ——全挂起——不动；实现不含 toolContext 非空条件，回写实况）。单点覆盖流式+阻塞。
  - Verify: `mvn -B -ntp -pl zhimesh-common test -Dtest='ToolRoundExecutorTest'`
  - Depends on: T3（Tier0 常量）

- [x] T6: 全量验证 + worker-sync + 状态维护（2026-11-02 完成：全量 953/953 绿（含评审修复轮
  F1-F4 后复验，主线程亲跑）；worker-sync 已做（server-backend.md「Agentic 循环控制层」新条 +
  配置骨架 4 开关）；acceptance.md 含发版前共库验收清单/评审结论/已知限制；plan-fix1.md F1-F5
  全勾。剩余=共库手动验收（清单见 acceptance.md，等用户启用 MCP 15）+ 发版（等用户决定））
  - Files: `docs/workerhelper/feature-routes/server-backend.md`、本目录
    design.md/plan.md 勾选、acceptance.md 新建（含发版前共库验收清单）
  - Change: ①`mvn -B -ntp test` 全绿（存量 901+ + 新增）；②worker-sync：Agent
    协作条加「循环控制层」段（三组件+四开关+AGENTIC_LOOP_STATS）、配置骨架条加
    4 开关；③acceptance.md 写明共库验收步骤。
  - Verify: fresh 全量测试输出 + route map diff
  - Depends on: T4, T5

## Verification

- Commands: `cd server && mvn -B -ntp test`（全量）；分任务单测命令见各任务。
- Manual checks（发版前、共库，需用户配合）:
  1. 用户在 MCP 页启用 MCP 15（智聘人事系统）；
  2. 本地后端跑金标准句「帮我看看我还有多少天年假」→ 断言 `tool_calls≥1`
     （快路径或 ForcedToolFirst 兜底）、`AGENTIC_LOOP_STATS` 日志可见 profile；
  3. 简单寒暄句 → duration_ms 与改动前零差（FAST 档逐字节）；
  4. 4 条遗留 eval 剧本（latency-round2-1030-fix2 系列，deepseek 通道）。

## Task Relationships

- Strongly related: T4 + T5（同一循环流的两处接线，T5 极小，**同一子代理串行执行**，
  主线程后审 diff）；T2 + T3 弱相关（同目录新文件、互不引用，可并行）。
- Independent: T1（纯配置）。
- Conflict risks: T4 触碰 `AbstractLLMService` 与 T5 触碰 `ToolRoundExecutor` 文件
  不同，但语义同流——禁止并行改，串行；T4 不得动 fastpath/挂起/收尾既有分支语义。

## WorkerSync

- Need worker-sync: yes
- Expected updates: server-backend.md「Agent 协作工具与挂起-恢复」条（循环控制层
  三组件 + AGENTIC_LOOP_STATS + 测试入口）、配置骨架条（4 开关）。

## Risks

- 阻塞路径（LocalAgentService 等使用方）漏接 → T4 明确双路径镜像，矩阵测试各断言一遍。
- nudge 续轮与挂起/收尾不变量冲突 → nudge 仅在「无挂起信号且非 toollessFinalRound」
  的终答处触发；nudge 后再挂起照常走既有挂起分支。
- nudge/续轮的 token 入账 → 走既有 onCompleteResponse 记账（nudge 轮是普通模型轮，
  天然入账）；Tier1 判定调用是裸 ChatModel 调用，不入 adi_llm_call_record，仅日志
  （design 已注明，接受）。
- Tier1 判定调用延迟/失败 → 小 max_tokens + 异常 fail-open。
- 词表误伤 → 第一人称必要 + 保守词表 + nudge 仅 1 次。
