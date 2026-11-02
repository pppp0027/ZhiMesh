# Fix Plan 1: 独立评审修复（agent-loop-closure Wave 2）

评审来源：独立评审代理（2026-11-02，报告全文见本目录 acceptance.md 评审节）。
总判定「需修复后进入」。本文件引用 plan.md 稳定任务 ID（T4/T5/T6）。

- [x] F1（Critical，修 T4 流式续环）（2026-11-02 完成：缓冲判定:717/分叉:727/flush:753,840/discard 主点在 recurseWithLoopFeedback:1196 递归前+else 兜底:831；MockedStatic 线级断言）：流式 nudge/Tier1 续环会把已流出的被打回答案与
  重答拼接下发（onPartialResponse 直发 SSE :707，收敛判定 :785 在其后），且与落库
  正文分叉。修复=TOOL_FIRST 档 depth==0 流式轮正文缓冲：partial 攒入缓冲不直发；
  收敛点裁决——nudge 打回→缓冲丢弃（坏答案不出门，SSE==落库）；接受/工具轮→先
  flush 再走原路径（文本先于工具事件/DONE，顺序不变）。缓冲条件在 innerStreamingChat
  发起 chat() 前判定；FAST/DEEP/depth>0/收尾轮/无状态请求零改动。已知残余（入档）：
  Tier1 在 depth>0 轮的双答案（罕见+有界）。
- [x] F2（Important，修 T4 Tier1）（2026-11-02 完成：Supplier<ChatModel> :1239，构建入 try，流式:1154/阻塞:1441 两调用点）：`runTier1Verdict(..., buildChatLLM(...))` 实参在
  try 外求值，构建异常逃逸 onCompleteResponse → SSE 挂死+MCP 泄漏。修复=改收
  `Supplier<ChatModel>`，buildChatLLM 挪进 try（fail-open 契约真正闭合；阻塞路径传
  已建 chatModel 的 supplier，行为不变）。
- [x] F3（Minor，修 T4 常量）（2026-11-02 完成：64→512 :220，javadoc 更新）：TIER1_VERDICT_MAX_OUTPUT_TOKENS 64→512（max_tokens 是
  上限非目标，守规矩模型零成本；思考型判定模型获得输出空间，Tier1 不再系统性退化
  为 no-op）。
- [x] F4（Minor 测试缺口，补 T4）（2026-11-02 完成：7 新测试含 token 恰好一次（红性实删验证）/fail-open/缓冲线级矩阵×4；日志行与两防御分支缺口入档 acceptance.md）：①nudge/Tier1 递归路径 token 恰好一次记账断言
  （recurseWithLoopFeedback 的 cacheTokenUsage 被删测试须红）；②buildChatLLM 抛异常
  → fail-open 不逃逸断言；③缓冲行为断言（TOOL_FIRST depth==0 轮不直发/打回丢弃/
  接受 flush/工具轮 flush 先于工具事件——静态 SseManager 单测难断言时以缓冲状态+
  收敛结果为观测面，如实记录）。AGENTIC_LOOP_STATS 日志断言与两个防御分支
  （suspension-present/请求中途关总闸）暂缓，入档为已知缺口。
- [x] F5（文档收口，T6 内）（2026-11-02 完成：acceptance.md 评审节/已知限制重写/SSE 单一答案验收项；plan.md T5 回写）：acceptance.md 补评审结论、残余限制（Tier0 逐轮累积入
  检查点快照/快路径 MISS 失败轨迹放大 Tier1 误判/unknown-tool 通知与 Tier0 拼接/
  日志行与防御分支测试缺口）与「金标准句 SSE 流文本只含最终答案一份」人工验收项；
  plan.md T5 条件文本回写（实现不含 toolContext 非空条件）。

## Verification

- 定向：`cd server && mvn -B -ntp -pl zhimesh-common test -Dtest='AbstractLLMServiceLoopControlTest,ToolRoundExecutorTest,AbstractLLMServiceToolManifestTest,DataQueryFastPathTest,ToolLoopSuspensionTest,ToolLoopApprovalTest,ToolExecutorResolutionTest'`
- 主线程终验：全量 `mvn -B -ntp test` fresh（T6 验证门）。
- Depends on: T4, T5（已完成）；阻塞 T6 收尾勾选。
