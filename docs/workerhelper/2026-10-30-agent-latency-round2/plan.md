# Execution Plan: agent-latency-round2（A 熔断回喂 → B 工具清单注入 → C data_query 快路径 → D 条件：MCP HTTP 常驻）

## Summary
- 依据同目录 design.md（已确认：模型不换、D 走 scp+systemd+Tailscale 监听、C 一起做）。
- 目标：消灭 2026-10-30 生产形态（幻觉调用未装配工具→无熔断重试→答非所问，229.8s），
  并把 data_query 类问答压到快路径 1 轮 LLM。
- 代码顺序 A→B→C（T1→T2→T3），D（T4）由 T0 验证结果触发，与代码线并行推进。

## Gate（非代码任务）
- **T0（用户手工，5 分钟）**：MCP 页重新启用「智聘人事系统（mock）」→ 生产问"帮我看看还有几天年假？"
  → 查 `adi_character_message_tool_call` 最新轨迹：`get_leave_balance` success=true ⇒ D 不做（T4 跳过）；
  仍失败 ⇒ D 触发（T4 执行；判据看 success 列与 error 文本——T1 上线后失败文案已换为
  `Tool … does not exist or is not enabled…`，旧文案 "No Tool executor found" 只在历史轨迹）。
  结论回填本文件。

## Tasks
- [x] T-M（测量：每消息耗时落库——先有表后有刀，排全序列首）
  - Files: `server/db_migration/046_message_latency.sql`（新列 `adi_character_message.duration_ms`
    bigint 可空；若 T4 已先占 046 则顺延取号，执行时按当时空闲号定）；`.../entity/CharacterMessage.java`
    （补字段）；AI 消息落库点（执行时定位——消息在回答完成后持久化，`duration` 已在
    `CharacterChatService:255` 算出，落库点补传即可）；测试
  - Change: 只落总时长一列起步（工具耗时已可由 `adi_character_message_tool_call.duration_ms`
    按 message_id 聚合得出，不重复建列；检索/首字分段计时若装配点有自然卡口顺手加，没有就不加，
    不为测量改管线）；不做查询端点，验收聚合 SQL 记入本任务目录
  - Verify: 单测（落库字段填充）；本地后端问一句 → `SELECT duration_ms FROM adi_character_message
    ORDER BY id DESC LIMIT 1` > 0；p50/p95 聚合 SQL 附任务目录
  - Depends on: none（与 T1 无交集，先行落地）
- [x] T1（A：unknown-tool 熔断+回喂）
  - Files: `zhimesh-common/.../languagemodel/tool/ToolRoundExecutor.java`；测试就近新增/扩展
    （`languagemodel/tool/` 下，参照既有 ToolLoop 系测试风格）
  - Change: `executeToolRound` 的 null-executor 分支（:93-98）：①`toolContext!=null` 时
    `failureCounts.merge(toolName, 1, Integer::sum)`；②回喂文本改为明确常量
    （英文，与既有 breaker notice 同语言），形如
    `Tool {name} does not exist or is not enabled for this conversation; do not call it again — answer from available tools`，
    逐字契约、单测锁定；③计数进熔断同表，但 null 分支位于熔断检查之前——**从未装配的工具不会
    进入熔断分支**（T1 执行结论，修正原"自然生效"假设）：接受语义=ghost 工具每轮回喂新的明确
    指令（比熔断文案更准、保住"无执行不发 SSE"设计），真实工具熔断行为原样；总轮数仍受
    max-tool-iterations 兜底
  - Verify: 单测——首次 unknown 调用即计数+新文案、阈值后熔断文案、`toolContext=null` 不 NPE；
    `mvn -pl zhimesh-common test` 绿；既有 ToolLoopSuspensionTest 不回归
  - Depends on: none
- [x] T2（B：实际工具清单注入 system message）
  - Files: `zhimesh-common/.../config/ZhiMeshProperties.java`（Agent 组新开关
    `tool-manifest-injection-enabled`，默认 true）；`zhimesh-common/.../helper/CharacterChatHelper.java`
    （agenticEffective 判定处同步置标记，随 ChatModelRequest 下传——与 argConstraints 仅 agentic
    装配同一管道模式）；`zhimesh-common/.../languagemodel/AbstractLLMService.java`
    （`streamingChat` :288 工具发现后、`createChatRequest` 前注入；blocking 路径 :740 同款若共用则一并）
  - Change: 注入函数按 `requestTools.keySet()` 生成分组清单行（内置/MCP 两组，追加于 system message
    末尾，形如 `当前实际可用工具：…；未列出的工具不可用，不要尝试调用。`），开关关/标记缺省时
    system message **逐字节**等于现状（身份行契约同款）；注入点在工具发现后（此时清单才真实）
  - Verify: 逐字节契约单测（开=含清单行且工具集合精确、关=逐字节现状、非 agentic=逐字节现状），
    矩阵风格对齐 `CharacterChatHelperIdentityLineTest`；`mvn -pl zhimesh-common test` 绿
  - Depends on: none（与 T1 无文件交集）
- [x] T3（C：data_query 快路径 v1）
  - Files: 新 `zhimesh-common/.../languagemodel/tool/DataQueryFastPath.java`；
    `AbstractLLMService.java`（`streamingChat` :288 工具发现后分流——同文件接 T2，顺序执行避免冲突）；
    `ZhiMeshProperties.java`（开关 `data-query-fastpath-enabled` 默认 true）；单测
  - Change:
    1. 注册表 v1 单条目：模式匹配（假期/年假/余额/还剩几天特征组合，要求单意图——含
       请假/提交/申请/报销/工单等写操作关键词即不命中；超长/多问句不命中）→ `get_leave_balance`
       + 参数模板 `employee_name=@caller`（取 `ToolContext.user.name`，ArgScope 同源口径）
    2. 白名单硬编码只含无审批门只读工具；写入类永不进（非配置）
    3. 执行复用：合成 `AiMessage(toolExecutionRequests=[req])` 走
       `ToolRoundExecutor.executeToolRound`（护栏/轨迹/SSE 步骤条全复用）→ 结果消息注入
       messages → 本轮 LLM 调用自然成为"作答轮"，全程 1 轮
    4. **跳过恢复轮**：`resumedToolCallDepth>0` 或恢复装配路径不触发（:312 既有字段判定）
    5. 未命中/执行异常/开关关：完全回退正常循环，行为逐字节现状
  - Verify: 单测（命中直通注入、未命中回退、写关键词不命中、白名单外拒绝、@caller 参数、
    工具失败回退、恢复轮不触发）；本地后端 agentic 冒烟一句年假（启动配方见 memory
    role-agent-closure-status：Tailscale DB + setsid nohup，日志 $LOG_PATH/app.log）
  - Depends on: T2（同文件 AbstractLLMService，顺序执行）
- [x] T4（D：MCP HTTP 常驻——**条件任务，仅 T0 证实 stdio 失败时执行**；已部署生产并全链路验证：
  smoke 39/39 亲验、firewalld rich rule 放行 6310、048 落库三行确认、三跳连通性实测、
  本地 HTTP transport 端到端 13.3s 单工具调用 ✓；唯生产复问待模型通道充值）
  - Files: `mcp-servers/http-host.js`（新，单进程三端点 /hr /helpdesk /finance，
    `@modelcontextprotocol/sdk` StreamableHTTPServerTransport，监听 `100.96.188.67`）；三个
    `zhimesh-*/index.js`（registerTool 定义抽为 `lib.js` 导出 `buildServer()`，stdio 入口保留不变）；
    `mcp-servers/package.json`（start 脚本）；`server/db_migration/046_mcp_http_transport.sql`
    （幂等 UPDATE 三行 transport_type='streamable_http' + streamable_http_url，**保留 stdio 字段**可回滚）；
    `mcp-servers/zhimesh-mcp-http.service`（systemd unit，Restart=always）；`mcp-servers/README.md`
    （部署步骤：scp -i ~/.ssh/6_30.pem → npm install → systemd enable → 046 落库）；`smoke.js` 扩展
  - Change: 无 Java 改动（客户端 `UserMcpService.java:645` StreamableHttpMcpTransport 已现成）；
    **上线顺序硬约束：先部署服务并 curl 验证三端点，再跑 046 切流量**（顺序颠倒=工具全断）
  - Verify: 本地 `node smoke.js`（扩展后：三端点 HTTP 握手 + tools/list 断言 + 既有 36 项 stdio 冒烟
    仍绿）；部署后生产轨迹 `get_leave_balance` success=true；role-eval hr data_query 剧本复跑
    （**先清 prod 常驻角色记忆**——memory role-agent-closure-status 已知捷径噪声）
  - Depends on: T0 结论 = 触发；与 T1-T3 无文件交集
- [x] T7（S1：模型级思考开关，Round 2 追加）
  - Files: `server/db_migration/047_model_default_close_thinking.sql`（新列
    `adi_ai_model.is_default_close_thinking` boolean 默认 false，幂等）；`.../entity/AiModel.java`、
    `.../dto/AiModelDto.java`（字段已通管理端链路，补新列）；`.../util/CharacterChatHelper.java`
    （`checkIfReturnThinking` :749 增判定：reasoner && isThinkingClosable && isDefaultCloseThinking
    → return false；DeepSeek 工具强制关特例语义保持不变）；管理端模型编辑透传（AdminModelController
    → AiModelService 既有 edit 链路补字段）；测试扩展 `CharacterChatHelperThinkingTest` 矩阵
  - Change: 默认 false=全模型行为逐字节现状；管理端把 gpt-5.6-terra 置 true 后主通道每条回答
    不再烧思考 token（首字延迟主降点）；nemotron is_thinking_closable=false 天然不满足条件
  - Verify: 矩阵单测（默认不变/三条件齐才关/DeepSeek 特例仍成立/closable=false 不关）；
    `mvn -pl zhimesh-common test` 绿；手工验收见 T5-7
  - Depends on: none（与 T2 同文件 CharacterChatHelper，顺序执行 T2→T7 规避）
- [x] T8（S2：检索空转收紧 v1，Round 2 追加）
  - Files: 检索装配处（`CharacterChatService.sseAsk` 检索接线/`CompositeRag` 装配——执行时先核
    2026-10-04 EMPTY_VECTOR_RETURN 修复覆盖面，已覆盖则本任务收窄为验证记录并回填结论）
  - Change: v1 只做"生效知识库集合为空（无绑定库+无系统库授权）的角色跳过整个检索装配"
    （16 槽 55% 空返回的主要来源）；per-KB 剪枝、记忆/图谱路单独门控留 v2。
    T8 执行结论：EMPTY_VECTOR_RETURN 仅诊断日志无装配跳过，v1 已实施（sseAsk 管线
    executeChat 接线）；**v2 候选清单**：①零库角色预检索记忆召回被一并跳过（零库+有
    记忆角色失去记忆注入 prompt，长期记忆读写不受影响）——记忆路单独门控即解法；
    ②`LocalAgentService.java:103`（Agent 节点/blockingAsk 路径）的同款 retrieve 调用
    未覆盖
  - Verify: 单测（零库角色不装配检索器/有库角色装配不变）；本地后端零库角色冒烟一次问答
    无检索日志、回答正常
  - Depends on: none
- [ ] T5（集成验收，Round 2 扩充）——主体完成（见 acceptance.md）：046/047 已落库；T0 定案
  stdio 生产不可用（T4 触发）；本地冒烟四连全绿（快路径 13.3s vs 229.8s）；role-eval hr 7/13 过
  （延迟相关全过，后 6 条被通道「账户余额不足」阻断待充值后 --only 补跑）；生产复问与
  terra 关思考对比待发版
  - Files: 无新改动（验收动作）
  - Change: `mvn test` 全量绿（基线 804）；本地后端端到端：零 MCP 装配时问年假——无幻觉重试链
    （T1+T2）；启用 MCP 后快路径命中——轨迹恰 1 次 `get_leave_balance`(employee_name=本人)
    + 单轮回答（T3）；生产复问同一句并记录总时长 vs 229.8s 基线；role-eval hr 剧本过（清记忆后）；
    **Round 2**：管理端将 terra 置"默认关思考"→ 普通知识库问答同一问题前后对比首字延迟/总时长
    记录进验收记录；零知识库角色问答无检索空转（日志对比）
  - 审查回填观测口径：①快路径失败吃一格熔断预算（max=3，快路径失败后模型自身
    只剩 2 次真实尝试即见熔断文案，T5 轨迹按此预期）；②检索空转验收只对 SSE 路径
    成立——LocalAgentService:103（blockingAsk/Agent节点）零库仍烧检索，日志对比须
    分路径看，别把 blocking 路径的燃烧误判成回归；③快路径守卫已含第一人称必要条件
    与领格「的」回退（审查 Important 修复，人名/政策类问法不再误触发）
  - Depends on: T1+T2+T3+T7+T8（+T4 若触发）
- [x] T6（worker-sync 路由图更新）
  - Files: `docs/workerhelper/feature-routes/server-backend.md`
  - Change: 「Agent 协作工具与挂起-恢复」条补 A/B/C（新开关×2、unknown-tool 熔断语义、
    DataQueryFastPath 分流）；「MCP」条补 D transport；「配置骨架」条补 Agent 组新字段；
    「SSE 聊天」条思考判定口径更新（模型级 is_default_close_thinking 判定链）；
    「模型与平台」条管理端模型编辑新字段
  - Depends on: T1-T5、T7-T8 完成

## Verification
- Commands:
  - `cd server && mvn -pl zhimesh-common test`（每任务后）；`mvn test`（T5 全量，基线 804）
  - `cd mcp-servers && node smoke.js`（T4，扩展后含 HTTP 断言）
  - 本地后端启动/eval 配方：memory role-agent-closure-status（Tailscale DB、setsid、
    ZHIMESH_EVAL_BASE_URL）
- Manual checks:
  - T0 gate 结论回填 plan.md；生产复问"我还有几天年假？"轨迹与总时长记录进 T7 验收记录（对齐
    role-agent-closure 的记录惯例）

## Task Relationships
- Strongly related: T2 + T3（同文件 AbstractLLMService 相邻区域，必须顺序 T2→T3）；
  T2 + T7（同文件 CharacterChatHelper，顺序 T2→T7）
- Weakly related: T1 与 T2（不同文件，可并行，但同模块测试跑批按序合并不冲突）
- Independent: T4 与 T1/T2/T3/T7/T8（文件与验证边界完全独立，仅 T0 gate 联动）；
  T8 与其余任务（检索装配边界独立）
- Conflict risks: T2/T3/T7 三处触碰热点共享文件（AbstractLLMService/CharacterChatHelper），
  建议执行顺序 T1→T2→T3→T7→T8；T4 的 046 与 T7 的 047 迁移编号已错开；
  AbstractLLMService/CharacterChatService 若与其他在途改动并行须先 rebase
- 执行顺序（Round 2 定稿）：**T-M → T1 → T2 → T3 → T7 → T8**（T0 用户随时做，只定 T4；
  T5 验收须用 T-M 落库数据出前后对比，不再靠体感）

## WorkerSync
- Need worker-sync: yes（T6）
- Expected updates: server-backend.md 三条（Agent 协作条 / MCP 条 / 配置骨架条）

## Risks
- AbstractLLMService/CharacterChatService 为共享热点文件，混树提交前按惯例分拣
- T4 的 046 若先于服务部署执行会把生产工具切向不存在的端点——上线顺序已在任务内写死
- 验收复跑 eval 前必须清 prod 常驻角色记忆（已知情景记忆捷径会带偏 data_query 断言）
- free 模型通道是延迟天花板：T5 记录的时长对比须注明模型通道未换（用户拍板），预期 <60s
- T3 的规则识别用生产语言习惯校准（"帮我看看还有几天年假？"为金标准样本，必须命中）
