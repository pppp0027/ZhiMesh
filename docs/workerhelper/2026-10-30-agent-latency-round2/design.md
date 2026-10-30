# Design: agent-latency-round2（对话延迟第二轮治理：工具链修复 + data_query 快路径 + MCP HTTP 常驻）

> 起因：2026-10-30 生产实测，人事助手"帮我看看还有几天年假？"耗时 229.8s，且回答本身
> 未办成事（未报出余额，让用户自行登录系统查询）。本任务为该病理的系统性处方。
> 上游：chat-latency-optimization（2026-10-04 六项改造）之后第二轮；用户已拍板三决策：
> ①先不换模型通道；②MCP 改 HTTP 常驻（条件触发）；③代码修复连 data_query 快路径一起做。

## Goal
- 修复 2026-10-30 生产暴露的工具链断链形态：模型幻觉调用未装配工具 → 无熔断重试 → 兜底答非所问
- 压缩 data_query 类问答的 LLM 轮数：正常循环 2-3 轮 → 快路径命中 1 轮
- （条件）生产 mock MCP 改 HTTP 常驻，消除 stdio 绝对路径依赖
- 总目标：同问题总延迟从 229.8s 量级显著下降（<60s，理想 <30s；天花板=free 模型通道，见 Risks）

## Scope
- In:
  - A：ToolRoundExecutor unknown-tool 熔断 + 明确回喂文本
  - B：system message 追加"实际可用工具清单"行（独立开关，默认开）
  - C：data_query 快路径 v1（规则识别、只读白名单、直通执行、单轮生成、未命中回退）
  - D（条件触发，T0 验证失败才做）：mcp-servers 单进程三端点 HTTP 常驻、scp+systemd 手工部署、
    adi_mcp 三行切 streamable_http、监听 Tailscale 地址
  - T0（用户操作）：MCP 页重新启用「智聘人事系统（mock）」→ 生产问一句 → 看轨迹定 D 做不做
- Out:
  - 换模型通道（用户拍板先不换；free 模型是剩余延迟天花板）
  - 五栏提示词瘦身/改版、回答长度风格控制
  - 快路径场景扩展（IT 工单查询、财务报销汇总等，留 v2）
  - MCP 部署进 CI/CD（mock 定位配手工部署）
  - 写入类操作快路径（永不进，硬约束非配置）

## Assumptions
- C 识别从高精度起步：v1 只覆盖"查本人假期余额"一类模式（假期/年假/余额/还剩几天等特征组合），
  宁可不触发不误触发；未命中一律回正常循环，行为与现状逐字节一致
- C 复合句不命中（"查下余额顺便帮我请假"含写操作意图 → 回正常循环走 ask_user/审批全链）
- C 快路径执行走装配期 executor map（过装饰器链与既有护栏），v1 白名单只含无审批门只读工具；
  参数 employee_name 取 ToolContext.user.name（与 ArgScopeDecorator 同源口径）
- C 答案轮仍用原角色 system message（含五栏人设），保持口吻一致；专用短 prompt 留 v2
- B 开关 `zhimesh.agent.tool-manifest-injection-enabled` 默认 true；关闭时 system message 逐字节
  回到现状（与 caller-identity-injection-enabled 同款契约）；非 agentic 路径恒不注入
- B 注入点在工具发现之后（AbstractLLMService），因 system message 构建时工具集未定
- D 触发条件 = T0 验证失败（生产 stdio 拉不起）；T0 通过则 D 整体不做、DB 不动
- D 监听 100.96.188.67（服务器 Tailscale 地址）：共库下 WSL dev 与生产后端连同一 URL，漂移免疫；
  迁移保留 stdio 字段，回滚 = UPDATE 回 stdio

## Current Behavior（2026-10-30 生产证据，消息 13266）
- 229.8s 拆账：工具执行合计 175ms（search_knowledge 成功）；4 次 "No Tool executor found"
  （get_leave_balance×1、search_employee×3，模型把不存在的工具重试 3 次）；其余全部为 LLM 轮次耗时
  （模型 nvidia/nemotron-3.5-lightning:free，OpenRouter free 档，reasoner 思考不可关）
- 根因1：user 1 的 adi_user_mcp 15/16/17 启用行已被清理 SQL 删除，MCP 页未重新启用 →
  预设 MCP 运行时解析为空 → 工具未装配（产品规则：用户须在 MCP 页手动启用）
- 根因2：提示词【能力清单】静态点名 5 个 MCP 工具，模型据此幻觉调用；ToolRoundExecutor
  null-executor 分支（:93-98）不计入连续失败熔断、回喂文本不含"勿重试"指令
- 根因3（结构性）：data_query 正常也要 2+ 轮 LLM（决策轮+作答轮），free 档每轮排队+慢吐字
- 根因4（待 T0 证实）：adi_mcp.stdio_arg 为 WSL 绝对路径（/home/pppp/...），生产服务器可能不存在；
  工具轨迹显示 2026-10-23 同批工具曾全部成功（user 120 eval 链路），分界在启用行清理而非 transport
- B 相关现状：systemTail = dateContext (+身份行)，CharacterChatHelper.java:637；
  工具装配在 AbstractLLMService.discoverRequestTools（:939），晚于 system message 构建

## Proposed Behavior
- A：调用未装配工具 → 首次即回喂「工具不存在或未启用，请勿重试」并计入 max-tool-failures-per-tool
  熔断计数；幻觉重试从"到轮数上限"压到最多 1 次（配合 B 后应趋近 0）
- B：agentic 生效路径下，system message 在身份行后追加一行实际可用工具清单（内置/MCP 分组 + 
  「未列出的工具不可用，不要尝试调用」）；从源头消灭幻觉调用的动机
- C：问题命中 data_query 规则（v1：查本人假期余额）→ 跳过模型决策轮，服务端以 @caller 直通执行
  白名单只读工具 → 工具结果注入上下文 → 单轮生成回答；SSE 步骤条与工具轨迹照常；识别失败、
  工具失败、非单意图一律回退正常循环
- D（条件触发）：三 mock MCP 合并单进程 HTTP 常驻（/hr /helpdesk /finance 三端点），监听
  100.96.188.67；adi_mcp 三行切 streamable_http + streamable_http_url；systemd 托管

## Implementation Direction
- A：`ToolRoundExecutor.executeToolRound` null-executor 分支补 `failureCounts.merge(toolName,1,+)`
  + 回喂文本常量（新逐字契约，测试锁定）；阈值复用 `max-tool-failures-per-tool`
- B：注入点在 `discoverRequestTools` 返回后（AbstractLLMService :920/:740 两条调用路径共用），
  按 requestTools.keySet() 生成分组清单行写入 system message 尾部；开关走
  `ZhiMeshProperties.Agent` 新字段，与身份行开关同模式；实施前读清 streaming/blocking 两路径
  与 B2 装配抽离的既有结构
- C：新增 agent 层快路径组件（暂名 DataQueryFastPath）：规则匹配（单意图特征 + 白名单映射：
  模式 → 工具名 + 参数模板）→ 构造 ToolExecutionRequest（employee_name=@caller）→ 经 executor
  map 执行（复用超时/截断/轨迹/SSE）→ 结果消息注入首轮 → 单轮 LLM 调用；接线在
  CharacterChatService 进入循环前；开关 `zhimesh.agent.data-query-fastpath-enabled` 默认 true
- D：mcp-servers 新增 http-host 入口（@modelcontextprotocol/sdk StreamableHTTPServerTransport），
  三 index.js 的 registerTool 定义抽为 stdio/HTTP 两用模块；systemd unit（Restart=always）；
  迁移 046 幂等 UPDATE adi_mcp transport（保留 stdio 字段可回滚）；部署步骤进 mcp-servers/README.md
- 顺序：T0（用户验证，与开发并行）→ A → B → C →（D 若触发）；A+B 不依赖任何验证，先行落地

## Affected Files
- `server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/languagemodel/tool/ToolRoundExecutor.java`
  (route-map): A 熔断与回喂
- `server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/languagemodel/AbstractLLMService.java`
  (route-map): B 注入点（工具发现后）
- `server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/config/ZhiMeshProperties.java`
  (route-map): B/C 两个开关字段
- `server/zhimesh-common/src/main/java/com/pppp/zhimesh/common/service/CharacterChatService.java`
  (route-map): C 接线（循环前分流）
- `.../languagemodel/tool/DataQueryFastPath.java`（新，scan）: C 主体
- `server/zhimesh-common/src/test/java/...`（ToolLoop 系测试旁新增；CharacterChatHelper 逐字节
  契约测试风格参照 CharacterChatHelperIdentityLineTest）(route-map): A/B/C 测试
- `mcp-servers/zhimesh-{hr,helpdesk,finance}/index.js` + 新 `mcp-servers/http-host.js`（scan）: D
- `server/db_migration/046_mcp_http_transport.sql`（新，scan）: D transport 切换（幂等、可回滚）
- `mcp-servers/README.md` (scan): D 部署文档
- `scripts/role-eval/` (scan): C 上线后 hr data_query 剧本轨迹形态变化（工具调用少一轮）需核对
  断言兼容性

## Risks
- B 改 system message 字节：身份行已有逐字节契约测试先例，照抄其矩阵风格可锁；system message
  不下发前端，前端无感；eval 若有 system 文案断言需同步
- C 误触发（复杂问题当简单查询）：高精度正则 + 单意图特征 + 白名单硬编码（写入类永不进）+ 全路径回退兜底
- A 回喂文本措辞不当可能诱发更多重试：文本明确「不存在或未启用，不要再次调用」，单测锁文案
- D 共库切换影响本地 dev：transport 是 adi_mcp 行级全局属性，本地/生产共用——URL 用 Tailscale
  地址两端可达；回滚 = UPDATE 回 stdio（字段保留）
- 模型通道是天花板：A/B/C 后剩余延迟取决于 free 模型排队与吐字速度，验收预期要按此校准
- eval 记忆捷径噪声（prod 常驻实例记忆污染，见 memory role-agent-closure-status）：复跑
  data_query 剧本验收前先清该角色记忆，否则断言口径又被情景记忆带偏

## Test Strategy
- A：ToolRoundExecutor 单测——unknown-tool 首调即计数+回喂、达阈值熔断、文案锁定
- B：逐字节契约测试（开关开=有清单行 / 关=逐字节现状 / 非 agentic 恒不变），矩阵风格对齐身份行测试
- C：快路径单测——命中直通 / 未命中回退 / 白名单外拒绝 / @caller 参数构造 / 工具失败回退；
  mvn 全量回归（当前基线 804 tests）
- D：smoke.js 扩展三端点 HTTP 握手 + 工具列表断言；部署后生产复跑 hr data_query 剧本（先清记忆）
- 终验：生产重问"帮我看看还有几天年假？"——预期轨迹：快路径 1 次 get_leave_balance
  （employee_name=当前用户）success + 单轮回答；总时长对比 229.8s 基线

## WorkerHelper Impact
- Need worker-sync: yes
- Affected routes: server-backend.md「Agent 协作工具与挂起-恢复」条（A/B/C 新开关与新组件）、
  「MCP」条（D transport）、「配置骨架」条（Agent 组新字段）

## Acceptance Criteria
1. 实例装配 0 个 MCP 工具时：模型首轮即知工具不可用、无重试链（A+B）
2. B 开关关闭时 system message 与现状逐字节一致（契约测试锁）
3. "我还有几天年假"快路径命中：轨迹恰 1 次 get_leave_balance（employee_name=当前用户）success +
   回答报出正确数字；未命中场景行为与现状一致（C）
4. T0 若证实 stdio 失败：D 部署后生产轨迹 get_leave_balance success=true
5. 同问题总延迟 <60s（理想 <30s，受模型通道天花板约束，如实记录）
6. mvn 全量绿

---

# Round 2 Addendum: 系统级提速范围（2026-10-30 追加）

> 用户要求从"单角色"拉高到"整体问答响应速度"。取证结论与追加范围如下。

## 系统级取证结论
- 全站 14 天 155 条 AI 回答：153 条走 `gpt-5.6-terra`（平台 Others = 中转站-灵算
  lingsuan.org，reasoner）；nemotron free 仅 2 条（测试）。主通道=灵算中转+reasoner
- **思考税**：`CharacterChatHelper.checkIfReturnThinking`（:749）reasoner 恒开思考、无任何
  开关（2026-09-24 产品决策下线前端开关，角色列 is_enable_thinking 不再读）；关思考管道
  现成（DeepSeek+工具活跃强制关，:753）
- 模型表已有 `is_thinking_closable` 列（管理端 AiModelDto 已携带、判定从不读）；
  gpt-5.6-terra=true（可关），nemotron=false（不可关，与元数据一致）
- 意图路由排除嫌疑（规则+原型识别，非 LLM 调用）；rerank 远程硅基流动但带熔断+门控（中低嫌疑）
- 检索空转：sse 压测旧账 16 槽 55% 空返回（无知识库会话也在烧检索）

## 追加范围（用户拍板：模型级思考开关 + 检索空转收紧 + 测量先行；通道不动）
- S-M（=plan T-M）每消息耗时落库：`adi_character_message.duration_ms` 新列，回答完成时把已算出
  的 `duration`（`CharacterChatService:255`）随消息持久化；工具耗时经 tool_call 表聚合可得；
  目的=给 T7/T8 的收益提供生产 p50/p95 证据，验收从体感改为查账
- S1（=plan T7）模型级思考开关：新列 `adi_ai_model.is_default_close_thinking`（默认 false，
  迁移 047，零行为变化起步）；管理端模型编辑可配；`checkIfReturnThinking` 增判定——
  reasoner && is_thinking_closable && is_default_close_thinking → 关思考（DeepSeek 工具强制关
  特例语义保持）；管理端给 terra 拍 false 前所有模型行为逐字节不变
- S2（=plan T8）检索空转收紧 v1：生效知识库集合为空的角色跳过整个检索装配（先核 2026-10-04
  EMPTY_VECTOR_RETURN 修复的覆盖面，已覆盖则本任务收窄为验证记录）；per-KB 剪枝留 v2
- Out（追加）：通道/默认模型更换（用户明确不动）；per-KB 检索剪枝 v2；前端思考开关复活

## 追加验收
7. 管理端将 gpt-5.6-terra 置"默认关思考"后：普通知识库问答首字延迟可见下降（前后对比记录
   进验收记录）；未开启的 reasoner 模型行为逐字节不变（矩阵测试锁）
8. 零知识库角色提问不再产生检索空转（日志/插桩前后对比）
