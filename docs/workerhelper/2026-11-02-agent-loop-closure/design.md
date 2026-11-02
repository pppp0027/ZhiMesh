# Design: agent-loop-closure（Agentic 循环闭合）

## Goal

让 agentic 角色的工具循环从「模型自觉」变成「架构可控」：补齐 **计划、验证续环、档案分级**
三块控制逻辑，使小 agent 拥有完整的「分级 → 计划 → 行动 → 验证 → 续环/终止」环。
简单问答路径逐字节零影响。

## Scope

- In：
  1. **通用强制工具优先策略**（ForcedToolFirst）：涉及当前用户个人数据且工具可查时，禁止凭空作答；
  2. **两级验证续环**（VerifyGate）：Tier0 同请求自检指令（零成本）+ Tier1 可疑信号触发的独立判定（flash 级，命中才花）；
  3. **轻量计划 + 循环档案分级**（LoopProfile）：FAST / TOOL_FIRST / DEEP 三档，DEEP 档注入计划指令并放宽轮次。
- Out：
  - 记忆固化（写入侧，下一轮单独做）；
  - DataQueryFastPath 注册表扩容（快路径维持 v1 现状，作为本设计的优先短路）；
  - 前端 UI 改动（步骤条等已够用，不改）；
  - DeepSeek 平台「工具活跃 → 强制关思考」特例的适配（既有兼容规则，不动）。

## Assumptions

- 延迟预算：FAST 档零影响；TOOL_FIRST 最坏 +1 轮打回；Tier1 验证仅命中可疑时 +~1s；
  DEEP 档接受 8~15s（用户已接受该权衡）。
- DeepSeek + 工具场景思考保持强制关（langchain4j #3461 兼容特例）；思考升级只对
  非 DeepSeek 平台且模型可思考时生效，且不是本轮核心（DEEP 档只做计划指令，
  不改思考判定链）。
- 灰度决策（用户 2026-11-02 拍板）：**开关默认全开**。风险由两道防线兜：
  ① 开关保留、可一键关（沿用 `zhimesh.agent.*` 风格，default-agentic-enabled=false
  的全量回退先例）；② 真正的生产暴露点是发版——发版前必须先在本地对共库跑金标准句
  与 eval 剧本（本地 dev 与生产共库，行为验证即生产等效）。
- 用户在 MCP 页启用 MCP 15 是工具优先策略可观测的前置（闸门在 adi_user_mcp）。

## Current Behavior

- 单层 ReAct 式循环：模型决策 → `ToolRoundExecutor` 执行 → 结果回喂 → 再决策；
  depth 到 `max-tool-iterations` 强制无工具收尾轮（流式 `AbstractLLMService:625`、
  阻塞 `:952` 双路径）。
- 已有：unknown-tool 熔断回喂、工具清单注入、data_query 快路径（v1 恰一条硬编码特征）、
  审批门、参数约束、ask_user 追问、挂起-恢复。
- 缺：工具结果无人验证「是否答到题」；多步请求不拆计划；只有降级方向
  （快路径/关思考），没有「复杂 → 深循环」的反向通道；数据类问题是否调工具完全
  取决于模型自觉（实测：deepseek-flash 无工具直出并打太极，13310）。

## Proposed Behavior

### 1. ForcedToolFirst（通用强制工具优先）

- 触发条件（全部满足）：agentic 生效 && 请求携带 MCP 工具 && 问题命中个人数据特征
  （第一人称必要 + 数据域关键词：假期/年假/余额/工单/报销/薪资/考勤/个人信息…
  保守词表硬编码，守卫风格与 DataQueryFastPath 一致）。
- 动作 a：system message 追加一行策略指令（逐字契约，中英注释锚定）：
  「凡涉及当前用户个人数据且可用工具可查的，必须先调用工具查询，禁止凭记忆或常识作答」。
- 动作 b：循环以 tool_calls=0 收敛 且特征命中 且可用工具在场 → 打回一次
  （合成 nudge 消息回喂「未调用工具即作答个人数据问题，请先查询」），至多 1 次。
- 快路径命中优先于此机制（fastpath 本身就是工具调用，天然满足）。

### 2. VerifyGate（两级验证续环）

- Tier0（零成本，恒启用于 agentic 工具轮）：工具结果回喂消息末尾追加自检指令：
  「回答前自检：以上工具结果是否足以回答用户问题？不足且仍有可用工具则继续调用；
  不足且无工具可用则明确说明缺口」。
- Tier1（可疑信号才触发，每问至多 1 次）：
  - 可疑信号：任一工具 success=false 或结果空/极短；或终答含缺口措辞
    （无法确认/以…为准/建议咨询…）而可用工具未穷尽。
  - 动作：一次独立判定调用（v1 用当前角色模型，小 max_tokens）判
    「终答是否有工具结果支撑」；无支撑 → 回喂判词续环一轮（计入 depth，受
    max-tool-iterations 约束）；判定调用异常 fail-open（视为通过）。

### 3. LoopProfile（轻量计划 + 档案分级）

- 三档判定 v1 纯启发式，宁 FAST 不 DEEP：
  - FAST：无工具在场或问题非代理型 → 现状路径，逐字节。
  - TOOL_FIRST：ForcedToolFirst 触发 → 动作 a+b + Tier0。
  - DEEP：多步信号（多分句/多动词 + 工具在场，或显式编排「先…再…」）→
    注入计划指令（先内部列 ≤3 步计划再执行；计划不作为正文输出）+ Tier0，
    轮次上限沿用 max-tool-iterations 现值不另设。
- 可观测：`AGENTIC_LOOP_STATS` 日志行（profile/rounds/nudge/tier1/forced 命中），
  与 INTENT_ROUTE_STATS 同风格；llm_rounds 聚合已天然可用（adi_llm_call_record）。

## Implementation Direction

- 新组件放 `languagemodel/tool/`（与 DataQueryFastPath 同目录风格）：
  - `LoopProfileResolver`（纯函数：问题特征 × 工具在场 → 档案）；
  - `ForcedToolFirstPolicy`（特征守卫 + system 指令常量 + nudge 消息合成）；
  - `VerifyGate`（Tier0 指令常量、Tier1 可疑信号判定 + 判定调用器 + 判词回喂）。
- 接入点：`AbstractLLMService` 流式/阻塞双路径——system 装配处（指令注入，照
  injectToolManifest 的「只改请求副本」模式）与循环收敛处（nudge/Tier1 续环，
  照 tool-less wrap-up 的强制轮模式）；`ToolRoundExecutor` 回喂消息组装处接 Tier0。
- 开关：`zhimesh.agent.loop-control-enabled`（总闸）+ `forced-tool-first-enabled`
  + `verify-escalation-enabled`（Tier1；Tier0 随总闸）+ `plan-directive-enabled`，
  **默认全 true**，关=逐字节回到现状。
- 非 agentic / 恢复轮 / 挂起轮：逐字节现状（照 tool-manifest 注入的回退口径）。

## Affected Files

- `server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/languagemodel/AbstractLLMService.java`
  （source: route-map）：流式+阻塞双路径接入，指令注入与续环收敛。
- `server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/languagemodel/tool/ToolRoundExecutor.java`
  （source: route-map）：回喂消息组装接 Tier0 自检指令。
- `server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/config/ZhiMeshProperties.java`
  （source: route-map）：Agent 组 4 个新开关。
- 新文件 3 个：`languagemodel/tool/LoopProfileResolver.java`、
  `ForcedToolFirstPolicy.java`、`VerifyGate.java`。
- `docs/workerhelper/feature-routes/server-backend.md`：完成后 worker-sync。

## Risks

- 默认开全量 + 本地生产共库 → 缓解：开关一键回退 + 发版闸门（eval 先行）。
- 打回/验证造成延迟回归 → nudge 限 1 次、Tier1 限 1 次、FAST 档零影响。
- Tier1 判定调用失败 → fail-open 不打回。
- 个人数据词表误伤一般问题 → 第一人称必要 + 保守词表（fastpath 守卫先例）。
- 指令注入膨胀 prompt → 每类指令限 1~2 行，Tier0 仅工具轮生效。

## Test Strategy

- 单测矩阵（风格照 ToolRoundExecutorTest / AbstractLLMServiceToolManifestTest）：
  档案判定矩阵；ForcedToolFirst 触发/不触发/打回封顶 1 次；Tier0 注入逐字节断言；
  Tier1 可疑信号/判词回喂/异常 fail-open；非 agentic/恢复轮逐字节；总闸关=现状。
- e2e：启用 MCP 15 后金标准句「我还有多少天年假」（预期 tool_calls≥1，
  fastpath 或 ForcedToolFirst 兜底）；4 条遗留 eval 剧本
  （latency-round2-1030-fix2 系列，deepseek 通道已有余额，正好补跑）。

## WorkerHelper Impact

- Need worker-sync: yes
- Affected routes: server-backend.md「Agent 协作工具与挂起-恢复」条（循环控制层）、
  配置骨架条（4 开关）。

## Acceptance Criteria

1. 启用 MCP 15 后「我还有多少天年假」tool_calls≥1（llm_rounds≥2 或 fastpath 单轮）；
2. 工具结果不足时发生续环（eval 场景 hr-approval-reject-leave / hr-full-leave-chain）；
3. 简单寒暄路径 duration 与现状零差（逐字节 + duration_ms 对比）；
4. 全部开关关闭 = 与现状逐字节等价（单测断言）；
5. 存量 901+ 测试全绿。
