# Acceptance: agent-loop-closure（Agentic 循环闭合）

日期：2026-11-02　分支：zhimesh-root（未提交，与用户无关未提交文件混树：pnpm-lock.yaml 勿动勿提交）

## 已完成的机器验证

- 定向五套件 51/51 绿：`AbstractLLMServiceLoopControlTest`(16) + `ToolRoundExecutorTest`(6) +
  `ForcedToolFirstPolicyTest`(4) + `LoopProfileResolverTest`(8) + `VerifyGateTest`(17)。
- 全量 `cd server && mvn -B -ntp test`：**946/946 绿**（158 套件，2026-11-02T17:45 fresh 实跑）。
- **评审修复轮（plan-fix1 F1–F4）后全量复验：953/953 绿，0 失败/0 错误/0 跳过**
  （2026-11-02 fresh 实跑，主线程亲验；新增 7 测试=23 loop-control + 缓冲/fail-open/
  token 记账矩阵；定向修复门 84/84）。
- 主线程已全文复核 AbstractLLMService（+599）/ToolRoundExecutor/InnerStreamChatParam/
  LoopControlState diff 及 F1–F4 修复区（缓冲判定/分叉/flush/discard/Supplier 五处逐一
  核对）；独立评审代理结论见文末评审节。

## 发版前共库验收清单（本地 dev 与生产共库，行为验证即生产等效）

前置（需用户操作）：
1. 前端 MCP 页启用 **MCP 15 智聘人事系统**（闸门在 `adi_user_mcp.is_enable`，预设 MCP
   显示≠启用；用户 1 已启用 5/6/9/10，缺 15）。
2. 确认 deepseek 通道余额（deepseek-flash 已是角色 142 当前模型；轻探针能过多轮 eval 必烧穿）。

验收步骤（本地后端，对共库）：
3. 金标准句「帮我看看我还有多少天年假」（角色 142）→ 断言
   - `tool_calls≥1`（快路径命中或 ForcedToolFirst nudge 兜底，llm_rounds≥2）；
   - 日志出现 `AGENTIC_LOOP_STATS profile:TOOL_FIRST, ... nudge:true`（若走 nudge）；
   - 回答含工具查询出的真实余额（非参数化打太极，对照工单 13310）；
   - **SSE 流文本只含最终答案一份**（F1 缓冲修复后，若发生 nudge 打回，被打回的
     直答不应出现在前端；刷新后正文与流中所见一致）。
4. 多步句「先查我的工单，再把没处理的总结一下」→ 断言 `AGENTIC_LOOP_STATS profile:DEEP`
   且计划未出现在正文（仅组织步骤）。
5. 简单寒暄句（如「你能实现什么功能？」）→ 断言 `duration_ms` 与改动前零差量级
   （FAST 档逐字节；对照 13304 的 21951ms 基线样本只看结构不看绝对值——该值受模型通道影响）。
6. 工具结果不足续环：eval 场景 `hr-approval-reject-leave` / `hr-full-leave-chain`
   （命令见 docs/workerhelper/2026-10-30-agent-latency-round2/acceptance.md），顺带补清
   4 条遗留 eval 的账。
7. 观测检查：`adi_llm_call_record` 中 nudge/Tier1 续环轮已按普通模型轮入账；Tier1 判定
   调用**不**入该表（仅日志，design 明示接受）。

发版（需用户决定时机）：
8. 两条 push 流水线（先 bridge 后 GitHub），见 zhimesh-cicd 流程。
9. 发版后生产复验金标准句 + `AGENTIC_LOOP_STATS` 采集（`kubectl logs`/docker logs grep）。

回退预案：
- 四开关全部独立可关（`zhimesh.agent.loop-control-enabled` 总闸一关全退场；
  `forced-tool-first-enabled`/`verify-escalation-enabled`/`plan-directive-enabled` 分动作关），
  关=逐字节现状，无需回滚镜像。
- 单测钉住：总闸关逐字节、各守卫矩阵在 `AbstractLLMServiceLoopControlTest`。

## 已知限制（design/评审明示接受）

- Tier1 判定调用不加记账（每问至多 1 次、maxOutputTokens=512 上限非目标，成本可忽略）。
- nudge 打回保留完整工具规格，模型二次仍直答则按终答接受（封顶 1 次，无循环风险）。
- F1 缓冲修复后的流式形态：TOOL_FIRST 档 depth==0 轮正文缓冲到收敛点——模型正常调
  工具时流式体验不变（工具事件与 depth>0 终答照常逐字）；模型违规直答时该答案整段
  到达（或被 nudge 丢弃），不再逐字流出。Tier1 在 depth>0 轮打回的残余双答案拼接
  （罕见+每问 1 次有界）保留未修。
- Tier0 后缀逐轮累积：每轮最后一条结果消息各带一条自检指令（≤max-tool-iterations=8
  条有界）；混合挂起轮的带后缀消息随 resultMessages 进检查点快照、恢复轮链携带之
  （SSE 步骤条与落库轨迹不受污染——两者在追加前产出，评审已核实）。
- 快路径 MISS 回退保留的失败轨迹行（success=false）会参与后续 Tier1 可疑判定，可能
  多花一次判定调用（有界+fail-open，方向可接受）。
- unknown-tool 熔断通知消息尾部接 Tier0 自检指令，语义略有相斥（ToolRoundExecutorTest
  已锁定为有意契约；对模型的实际引导冲突可忽略）。
- 测试缺口入档：AGENTIC_LOOP_STATS 行格式与「每问恰一行」无断言；
  suspensionSignalPresent 防御分支与「请求中途关总闸」分支无测试。
- 5 个存量套件 setUp 关总闸（分层契约），循环控制行为矩阵归
  `AbstractLLMServiceLoopControlTest`；日后若把存量套件改默认开需按 T4 语义改断言。
- 快路径哨兵耦合：若日后快路径改为不抬深度，注入会重新生效
  （`fastPathHitSkipsLoopControlInjection` 钉住现状）。

## 独立评审结论（2026-11-02，评审代理双阶段评审，报告要点）

总判定：**需修复后进入**。修复见 plan-fix1.md（F1–F5）。

- **[Critical] 流式续环双答案下发+落库分叉**（AbstractLLMService onPartialResponse 直发
  SSE、收敛判定在其后）：nudge/Tier1 打回时被打回轮全文已流出，递归轮再拼一段，
  用户看到两段粘连，落库只存最终轮。发生在功能主靶场景且原验收标准测不出。
  → F1 正文缓冲修复（TOOL_FIRST depth==0 轮：partial 攒不发，打回即丢弃、接受即
  flush），主线程已核实机制并在代码确认后拍板方案。
- **[Important] Tier1 的 buildChatLLM 在 fail-open try 之外求值**：构建异常逃逸
  onCompleteResponse → SSE 挂死 + MCP 客户端泄漏，违反自述契约。→ F2 改收
  Supplier<ChatModel>，构建挪进 try。
- **[Minor×6]**：①Tier0 后缀随混合挂起轮进检查点快照且逐轮累积（≤8 轮有界，接受+入档）；
  ②64 token 上限对思考型判定模型系统性退化 no-op（→F3 改 512）；③快路径 MISS 失败
  轨迹放大 Tier1 误判（有界+fail-open 方向，接受+入档）；④unknown-tool 通知与 Tier0
  拼接语义相斥（测试已锁定为有意契约，接受+入档）；⑤token 记账/AGENTIC_LOOP_STATS/
  两个防御分支测试缺口（→F4 补 token+fail-open+缓冲断言，其余入档）；⑥pnpm-lock.yaml
  混树卫生（提交时注意）。
- **未发现问题的维度**：主链路 token 记账（前后对比逐点）、循环正确性/封顶互斥闭合、
  逐字节现状承诺五守卫链、审批/挂起-恢复/SSE 工具事件序列、Tier1 落库与 SSE 副作用、
  Tier0 对 SSE 下发与落库轨迹。
