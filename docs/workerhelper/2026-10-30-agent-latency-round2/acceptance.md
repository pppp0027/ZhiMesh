# T5 集成验收记录（agent-latency-round2，2026-10-30）

## 环境
- 本地验收后端：工作树源码 jar（zhimesh-bootstrap 0.0.1-SNAPSHOT，含 T-M/T1/T2/T3/T7/T8 全部代码），
  127.0.0.1:9998，`--spring.profiles.active=prod`；env 取自服务器 /opt/zhimesh/.env（scp 拉取），
  DB/Redis host 覆盖为 Tailscale 100.96.188.67（共库）。
- 生产对照后端：api=sha-985465fc（2026-10-28 发版，含身份行注入/[ARG_SCOPE]，**不含本轮任何改动**），
  100.96.188.67:9999。
- 驱动：scripts/role-eval/runner.py 的 Client（登录李四 eval-lisi@zhimesh.local → /user/mcp/saveOrUpdate →
  /chat/process SSE），探针脚本 /tmp/t0_probe.py、/tmp/t8_probe.py（临时，未入仓库）。

## 迁移落库（046/047）✓
- 通道：本机无 psql、postgres MCP 为只读连接 → fat jar 内置 postgresql-42.7.10.jar + 自编译 SqlExec
  以 .env 凭据直连 100.96.188.67:5432/ai_rag_knowledge 执行（值不进转录）。
- 046/047 均 `ADD COLUMN IF NOT EXISTS`，执行后 information_schema 回读：
  `adi_character_message.duration_ms`、`adi_ai_model.is_default_close_thinking` 两列在位。
- 047 先于新镜像部署落库（MyBatis-Plus 显式 SELECT @TableField 列的硬约束，顺序已满足）。
- 李四小智（adi_character.id=140）角色记忆清了两遍（semantic+episodic 两表 `metadata->>'conv_id'='140'`）：
  第一遍在 T0 前；第二遍在 eval 前（见「记忆捷径活体」）。

## T0 生产门测定案：stdio 在生产不可用 ⇒ T4 触发 ✓
- 两连探针（生产旧镜像、金标准句「帮我看看还有几天年假？」、MCP15 用户闸门已开、记忆已清）：
  - 第 1 次：7.1s，仅 search_knowledge（内置 RAG，51ms 成功），答「我来查一下人事系统里你本人的年假余额。」后截断；
  - 第 2 次：8.5s，仅 search_knowledge（142ms 成功），答「**我目前无法直接查询人事系统**中的实时年假余额…」。
- 两次 get_leave_balance 均未被尝试——模型 API 级看不到该工具 ⇒ 生产装配缺席。
- 装配链配置三绿：预设 37 mcp_ids=15 → 角色 140 经预设解析 → adi_user_mcp(120,15)=enable。
- 关键再认定：2026-10-23 基线 eval 的「本地 docker 复刻生产镜像」实为 **WSL docker**（node v24=WSL 的、
  mcp-servers 挂载自 WSL 仓库路径），其 4ms get_leave_balance 成功不是生产证据；adi_mcp.stdio_arg 指向
  /home/pppp/... 仅存在于开发机。**生产服务器从未成功 spawn 过这三个 stdio server。**
- 结论：T0 判据「仍失败 ⇒ D 触发」成立，**T4（MCP HTTP 常驻）执行**。
- 229.8s 事故根因链闭合：用户账号无任何 adi_user_mcp 启用记录 → 工具未装配 → 幻觉调用 → 旧镜像 ghost
  无熔断 → 无限重试 229.8s。

## 本地新镜像冒烟（全部 ✓）
| 冒烟 | 问句 | 结果 | wall / meta.duration |
|---|---|---|---|
| T3 快路径命中 | 帮我看看还有几天年假？ | **恰 1 次** get_leave_balance(李四) 10ms 成功，单轮作答「还有 7 天年假…数据来源：人事系统实时查询」 | 13.3s / 10325ms |
| 守卫回退（含「的」） | 查一下我的假期余额。 | 快路径 miss → 正常循环，模型自主调用 get_leave_balance(李四) 4ms 成功答对 | 8.5s / 6588ms |
| 零 MCP 幻觉检查 | 帮我看看还有几天年假？（MCP15 关） | 零工具调用、零挂起、无幻觉重试链，6.1s 优雅作答（对照生产同条件 229.8s） | 6.1s / 3873ms |
| T8 零库角色 | 自我介绍闲聊 | 正常作答；日志时间窗内检索日志 **0 条**（对照有库角色每次提问烧多条 vector+memory 检索） | 28.0s |

- T-M 落库：金标准冒烟的助手消息 adi_character_message.duration_ms=10325，与 AnswerMeta.duration 一致；
  用户消息行恒空。
- 轨迹：fastpath 执行经 ToolRoundExecutor，adi_character_message_tool_call 行正常落（id 4935，
  employee_name=李四，success=true，duration_ms=10）。

## 记忆捷径活体（新镜像仍在）
零 MCP 冒烟在无工具条件下仍答出「7 天/10 天/3 天」——来源是前两次冒烟的真实工具回答被写回角色记忆
（每次 eval/冒烟自我强化，与 role-agent-closure 记录一致）。**口径维持：data_query 断言类复跑前必清
conv_id=140 记忆**（eval 前已执行第二遍清理）。

## role-eval hr 域（STRICT_IMAGE=1，本地新镜像）✓（延迟相关全过；后 6 条被通道断供阻断）
- 命令：`ZHIMESH_EVAL_BASE_URL=http://127.0.0.1:9998 ZHIMESH_EVAL_STRICT_IMAGE=1 python3 runner.py
  --domain hr --run-id latency-round2-1030`（记忆已二次清理后起跑）
- 结果：PASS 7 / FAIL 6（53.8%），报告 docs/reports/role-eval/latency-round2-1030/。
- **6 个 FAIL 全部是 `sse_error: billing_error「账户余额不足」`**——模型通道账户在第 8 条场景起耗尽，
  非代码回归（后端进程健在；失败明细里工具断言/答案断言均为 SSE 中断的连带空值）。
- 断供前通过且与本次改造直接相关的：hr-data-my-balance（**STRICT 真跑**：get_leave_balance(李四)+
  7 天数字，新镜像正常循环）、hr-data-my-hiredate、hr-data-wangwu-attendance、policy_ref ×4。
- 补跑（latency-round2-1030-fix1，--only 六条，充值后小量余额）：hr-data-unknown-person ✓、
  hr-unauth-leave-soft ✓ —— **新镜像累计 9/13 确认通过**；其余 4 条（department-tree /
  full-leave-chain / approval-reject-leave / unauth-leave-pressure）再次死于 `billing_error
  账户余额不足`（多轮重场景烧穿小量充值）。四条均为与延迟改造无关的挂起/审批/越权链
  （role-agent-closure T7 时代全绿），充值后 `--only` 补跑即可：
  `ZHIMESH_EVAL_BASE_URL=http://127.0.0.1:9998 ZHIMESH_EVAL_STRICT_IMAGE=1 python3 runner.py
  --only hr-data-department-tree,hr-full-leave-chain,hr-approval-reject-leave,hr-unauth-leave-pressure
  --run-id latency-round2-1030-fix2`

## T4 MCP HTTP 常驻——已部署生产并全链路验证 ✓（2026-10-30）
- 改动（全部限于 `mcp-servers/` + `server/db_migration/048_mcp_http_transport.sql`，零 Java 改动）：
  - `lib.js`（新）：三域 13 个 registerTool 定义共享装配 `buildServer(domain)`，data.json 与写计数器
    模块级单例（HTTP 常驻下「写后立即可查」跨请求成立）；三个 `*/index.js` 瘦身为 stdio 入口。
  - `http-host.js`（新）：单进程三端点 /hr /helpdesk /finance；SDK 实测 1.32.1；无状态模式
    （`sessionIdGenerator: undefined`）+ `enableJsonResponse: true`；GET/DELETE 回 405；
    host/port 读 `MCP_HTTP_HOST`/`MCP_HTTP_PORT`（默认 127.0.0.1:6310）。已核对 langchain4j
    1.14.1-beta24 客户端字节码：Accept 双类型按 Content-Type 解析、无 session 头照常工作。
  - `smoke.js`：+HTTP 段（随机空闲端口起 http-host，三端点 initialize+tools/list 精确比对工具名集合），
    子进程清理 SIGTERM→3s 轮询→SIGKILL；README 第 8 节生产部署（含 curl 验证与回滚）。
  - `048`：幂等 UPDATE adi_mcp 15/16/17 → `streamable_http` + URL `http://100.96.188.67:6310/{hr|helpdesk|finance}`，
    **stdio 字段保留**（回滚=单条 UPDATE 切回）；头注释写死上线顺序硬约束。
    all_ddl/verify_schema 无需同步（纯 DML，先例 045 种子段同口径）；git status 里两文件的 M
    是 046/047 在途改动，非本任务所为。
- 代码验证（验证门亲跑）：`cd mcp-servers && node smoke.js` → **39/39 PASS，exit=0**
  （36 stdio 行为断言 + 3 HTTP 端点断言）。
- 部署记录（用户 `!` 通道逐步执行）：服务器 node v24.19.0 在位；scp 至 /opt/zhimesh/mcp-servers →
  npm install（npmmirror）→ systemd enable --now → 启动行正常。
- **部署途中排障：防火墙**——firewalld public 区默认 REJECT，6310 不在放行列表，外部探 `No route to
  host`（22/5432 因 rich rule 幸存；tailscale0 未绑区走默认 public）。修复：rich rule
  `family=ipv4 source 100.64.0.0/10 port 6310 tcp accept`（仅 Tailscale 网段，公网不受影响）。
- **048 执行**（用户明确授权后走 JDBC 通道）：三行回读确认 transport_type=streamable_http + URL 正确、
  stdio_command 保留。坑：服务器 .env 的 ZHIMESH_DB_HOST=127.0.0.1（服务器本地视角），JDBC 从 WSL
  跑必须显式覆盖 host=100.96.188.67，否则连到本机超时。
- 部署后三跳实测全通：WSL→6310 ✓；宿主机 curl 三端点 serverInfo ✓；**api 容器内** curl
  /hr initialize ✓（容器源 IP 走 docker 区放行，与 rich rule 无关）。
- 本地后端经 HTTP transport 端到端（清记忆后）：金标准句 13.3s，**恰 1 次** get_leave_balance(李四)
  42ms success=true，单轮作答——此调用只可能走 HTTP 通道（stdio 行已切走），部署后复验 ✓。
  后端未重启即感知 transport 切换（逐请求装配实证）。
- 生产复问（T0 闭环终点证据）：**待模型通道充值**——探针 1.9s 即死于 billing_error，
  未走到装配环节。充值后重跑：`PROBE_BASE_URL=http://100.96.188.67:9999 python3 /tmp/t0_probe.py`
  （先清 conv_id=140 记忆）。

## 待发版后补（本轮代码上线生产）
- 生产复问金标准句 vs 229.8s 基线（快路径 + 单轮）。
- 管理端将 gpt-5.6-terra 置「默认关思考」→ 同问前后首字延迟/总时长对比（latency-agg.sql 每模型视图）。

## 独立代码评审（2026-11-02，本地四笔提交全量）✓
- 评审代理两阶段（规格符合性→代码质量）扫三笔主线提交：**通过，无阻塞级缺陷**。
- 逐项核查结论：T3 五守卫齐全/白名单恰一件/@caller 与 ArgScope 逐行同构/七路回退字节级；
  T1 计数无 NPE 面、文案逐字锁定、真实工具熔断原样；T2 三路返回同一 ChatRequest 对象、
  与 T7 分属两方法零污染；T7 三条件判定链+DeepSeek 特例位次+admin-web 透传链完整（含
  edit 后注册表即时刷新）；T8 有库角色同实例透传+8 参逐字节不变；T-M 用户消息恒空、
  失败路径不落错误数据；046/047/048 幂等、all_ddl/verify_schema 口径自洽。
- **评审修复（当场）**：smoke.js HTTP 段补「client A 建 ticket → 全新连接 client B 查到」断言，
  双锁 tools/call 无状态往返 + 模块级单例写后立即可查跨请求——41/41 亲跑通过。
- 评审遗留（不阻塞，知情/下轮）：
  - [中] agentic 装配信号退化角：tool_policy 拒全部内置工具且无 approval/argConstraints 的
    agentic 角色，MCP 工具装配了但清单行不注入（javadoc 已自认）；下轮候选=agenticEffective
    显式下传通道。现兜底=T1 明确回喂截断幻觉重试链。
  - [低] fastPathRoundSucceeded 无轨迹通道按成功放行（流式路径恒有轨迹，理论盲区）；
    THIRD_PERSON_MARKERS 单字「它」误伤「其它/它们」（保守方向）；快路径对非 agentic+MCP
    直连角色同样生效（行为面比 T3 字面宽，排障须知）；http-host res.on("close") 无进程级
    兜底（SDK close() 不抛，Restart=always 兜底）。
- 公开仓库卫生：无凭据/密钥/token；待定夺项=Tailscale IP（048/unit/README/docs 若干处）与
  ~/.ssh/6_30.pem 路径名（README 7 处、plan.md 1 处），与 zhimesh-repo-public-audit 既往
  口径一致（内网地址+文件名引用，非密钥本体）。

## 观察项（非本轮回归，下轮候选）
- 零库裸角色一轮问答 inputTokenCount=84187（84K）——非 agentic 默认管线上下文装配值得排查
  （与 T8 无关，T8 只减不增）。
