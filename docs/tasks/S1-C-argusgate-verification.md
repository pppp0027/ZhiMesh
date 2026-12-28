# S1-C 模型代理隔离验收

2026-12-28，Asia/Shanghai。ZhiMesh 基线 `f2e4351d`，ArgusGate 固定 `86c20dffbe80a6f6fe0a95cb6e84ed043a268b79`。验收范围见 [S1 第 3 节](S1-argusgate-integration.md#3-s1-c-模型代理灰度zhimesh-仓库可与-s1-a-并行)。

## 环境与复现

WSL2，Java 17.0.21.1，Maven 3.9.12，Docker 29.8.2，Compose v5.5.1，Python 3.14.4，requests 2.32.5，bcrypt 5.0.0。复用 S1-B 的本地 `s51` 镜像与初始化脚本，用本轮构建的三个 JAR 覆盖镜像内程序。每次创建独立的项目、内网、pgvector pg16 和 Redis 7.4 数据卷。Nginx 仅发布到 `127.0.0.1:18762`，沿用直连 core 模板。core、knowledge、indexing-worker 各一实例，使用 051 的三个服务账号和三个 remote 开关。两份文档经公开上传接口提交，等待 worker 完成两项 FULLTEXT 任务。core 直接调用 knowledge 内部检索接口。

在 ZhiMesh 根目录执行以下命令。示例假设同级目录有 ArgusGate 检出，已具备上述本地镜像及 Python 依赖。临时目录位于仓库外，沿用 Compose 变量名 `S1B_DIR`。

```bash
set -euo pipefail
export S1B_DIR="$(mktemp -d)"
git -C ../ArgusGate archive 86c20dffbe80a6f6fe0a95cb6e84ed043a268b79 | tar -x -C "$S1B_DIR"
(
  cd "$S1B_DIR"
  mvn -B -ntp -pl gateway-core -am package -DskipTests
)
(
  cd server
  mvn -B -ntp clean verify
  cp zhimesh-{bootstrap,knowledge,indexing-worker}/target/*.jar "$S1B_DIR/"
)
(
  cd docker
  S1C_API_KEY="$(openssl rand -hex 24)" python3 -Bu ../scripts/s1c/verify.py
)
```

脚本从环境变量读取一次性测试 Key，按固定版网关的静态 Key 方式登记 SHA-256 摘要，授权范围仅 `s1c-chat`。通过管理接口 `/admin/model-platform/add` 把测试 Key 写入隔离库的平台配置，平台名为 `argusgate`，开启 OpenAI 兼容，baseUrl 为 `http://argusgate:8080/v1`。网关访问 provider 使用另一份临时凭证。脚本通过 `/admin/model/edit` 在同一个模型 ID 上切换平台绑定。结束时清理本次项目和卷。

## 请求与计量口径

- 全部模型生成调用都走 `POST /v1/chat/completions`。直连时 stub 收到 `s1c-chat`。网关将同一逻辑模型映射至主部署 `stub-chat-v1`，仅在主部署生成前返回 503 时切到 `stub-chat-v2`。两个部署均为隔离网络内的 Python fake provider。
- 每个业务请求使用独立的入口 traceId。core 日志中的 `businessTrace`、`callId`、`gatewayTrace` 和 `recordUuid` 关联业务请求、HTTP 调用、网关访问日志和成本记录。网关只接受最长 64 字符的 trace，子 trace 采用 `llm_<callId>`，完整父标识保留在 core。成本日志的 `record` 对应 `adi_llm_call_record.id`。
- 本轮成功样本按 `callId = recordUuid = adi_llm_call_record.uuid` 逐笔连接。聊天、知识库、工作流的 source_type 分别为 1、2、4。工作流两个 Answer 节点各自记账。简单聊天使用 `hello`，命中已有短问候策略，跳过长期记忆提取。复用同一轮参数的额外工具调用有独立 callId，沿用该轮聚合 recordUuid。
- ZhiMesh 客户端重试数按同一逻辑调用多发的 HTTP 请求计。网关重试数取 `max(upstreamAttempts - 1, 0)`。固定版网关向 provider 发独立凭证，stub 侧没有业务 trace 头。回放串行执行，以每次业务请求前后的 stub 增量和各调用的 upstreamAttempts 划分尝试，逐次核对部署、状态和时间。每个 callId 从 attempt 1 起算。
- 两个部署使用相同的测试价格，每百万输入 token 150000 微单位，每百万输出 token 600000 微单位。网关金额取 `costMicrounits`。ZhiMesh 仅持久化 token，从数据库逐笔计算 `ceil(输入 × 150000 / 1000000) + ceil(输出 × 600000 / 1000000)`，再按业务 trace 汇总。缺失用量在记录中标为未知。金额均为模拟计量。

## 业务回放

隔离项目 `zhimesh-s1c-66d77fb2`，执行版本 `5ecd4588`。2026-12-28 16:56，脚本依次完成 14 个业务场景和一个独立的 429 协议探针，退出码 0。聊天使用新会话，知识库问答使用同一知识库，问题只询问档案号。stub 根据收到的检索内容返回文档标记。

| 业务 | 直连三段到达时间（ms） | 网关三段到达时间（ms） | 两端实际文本 |
| --- | --- | --- | --- |
| 聊天 | 512、741、991 | 132、369、619 | first、second、hello |
| 知识库问答 | 3027、3277、3528 | 166、414、664 | first、second、ORBIT729 |

计时从发起请求开始。直连先跑，包含首次初始化。两端均为 HTTP 200 和 `text/event-stream`，聊天依次收到 START、两次 STATE_CHANGED、三段文本和 DONE，DONE 的 data 携带 META，问答省略状态事件。脚本核对首末事件、三段文本及分段间隔。模型端收到 `stream_options.include_usage=true`，最后一帧为空 choices 与完整 usage，随后发送 `[DONE]`。

聊天和知识库问答各注入一次生成前 HTTP 400。直连的 SSE ERROR 带 `error.code=400`、`type=test_error`、`message=Invalid test request`。网关归一为 `BAD_REQUEST`、`invalid_request_error`、`bad request`，同时返回网关 traceId。两端公开接口均已建立 HTTP 200 的 SSE 通道，ERROR 结束后没有 DONE。脚本解析错误 JSON 并校验 code、type 和非空 message。四次拒绝各访问 provider 一次，成本记录增量均为 0，网关未给出 usage 和金额。

## 逐笔对账

| 业务 | 业务 traceId | 网关 callId（子 trace 去掉 llm_） | 成本记录 id / source_id | 网关入/出 | ZhiMesh 入/出 | 客户端/网关重试 | 网关/复算微单位 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 简单问答 | 09efd286a6544c4686ef38ee9102b722 | 96191bd1cc0b4cda9c45d80948ab9d41 | 5 / 4 | 12/3 | 12/3 | 0/0 | 4/4 |
| 知识库 | a40b2631b49e4581a2e622337db52db3 | ee0df43fa70d4a67862dd567e614e268 | 6 / 3 | 12/3 | 12/3 | 0/0 | 4/4 |
| 工作流节点一 | 2129495b34dc4f4386a8cda9842dfcbd | 27d5533fe9e947b59f1f2c79bee7dd9b | 7 / 15 | 12/3 | 12/3 | 0/0 | 4/4 |
| 工作流节点二 | 2129495b34dc4f4386a8cda9842dfcbd | cca05bfd420245f1b1e7058657c6064d | 8 / 16 | 23/5 | 23/5 | 0/0 | 7/7 |
| 主备切换 | 2836a612e4564baf948fc6164371ade9 | 5368f2a698954285b00e340d8b5df609 | 9 / 6 | 12/3 | 12/3 | 0/1 | 4/4 |
| 配额恢复 | 5fa67da35eec4f1c8d446788b3d0cff8 | c33cc63093c54b92aaebca99b98132f9 | 10 / 8 | 12/3 | 12/3 | 0/0 | 4/4 |

- 简单问答在 16:56:23.502 由网关记录 `traceId=llm_96191bd1cc0b4cda9c45d80948ab9d41`，路由 s1c-chat，primary，200，upstreamAttempts=1。core 的 businessTrace 对应表中第一行，成本日志 record=5，recordUuid 与 callId 相等。直连对照 traceId `11f1e3bc1ed5406e96fc69b54d77976d`、record=1，同为 12/3。
- 两节点工作流经 `/ext/v1/workflow/run` 发起一次，两个 Answer 节点各有一次 attempt 1，均为 200。两侧汇总 35 入、8 出、11 微单位，差额为 0。直连对照 traceId `49242ca23bb5416e9f8a05e3e24ce17b`，记录 3、4 同为 12/3、23/5。
- 六笔网关成功记录共 83 入、20 出，逐笔金额合计 27 微单位，两侧差额为 0。若先合并 token 再算金额会得到 25 微单位，少 2 的原因是改变了每笔输入、输出分别向上取整的次数。
- 主备样本使用短问候 `thanks` 触发 stub 故障。attempt 1 主部署 503，attempt 2 备部署 200，stub 观察到两次到达相隔 2.988 ms。网关 failover=true、upstreamAttempts=2，ZhiMesh 只写一笔。主部署在生成前返回错误且没有 usage，网关按可能已计费标记 `usage_unknown=true`。4 微单位覆盖备部署报告的已知用量。对账依据访问日志和已提交成本记录，异步结算期间部分日志的 quotaResult 为 reserved。

## 配额与回滚

按 API_KEY_ID 将每日 token-limit 从 1000000 降到 1，单次输出上限为 512。独立协议探针 `57c00c1559d94794b24a4db2567e2c6e` 收到 HTTP 429、`LLM_QUOTA_EXCEEDED`、Retry-After 54203 秒。该探针单独发起。

16:56:38.004，聊天 traceId `e7aec74dbbea4849b67959fc6caa9dc7`，网关 traceId `llm_e4d260a8a9c04feab4acf47ec5cfcb51`，s1c-chat 路由，HTTP 429，quotaResult=rejected。客户端 42 ms 收到 SSE ERROR，英文环境提示 “The daily token quota for this model gateway is exhausted. Try again after the quota resets.”。10 秒观察窗口内，ZhiMesh 发出 1 次请求、重试 0 次，重试间隔不适用。网关 upstreamAttempts=0，stub 收到 0 次请求，数据库新增 0 笔。阻塞客户端回归初次实测 429 发出 2 次 HTTP 请求，关闭 ArgusGate 平台的 SDK 自动重试后为 1 次。该平台的阻塞调用由网关负责故障切换。

恢复配额后收到三段文本，记录 10 对账通过。按第 9 节恢复原模型绑定，唯一 core 实例再次直连 stub，观察到原模型名、三段文本（26、276、526 ms）和记录 11，随后通过管理接口移除隔离平台。回滚 traceId `ebc68f6fed6a4079be0e008d04aa2935`，含复测与平台停用耗时 1741 ms。Compose 日志与 core 文件日志中脚本核对的七项凭证均无匹配。共写入 11 条成本记录，演练项目和卷已清理。

## 独立复测

17:02 至 17:03 使用同批 JAR 在新项目 `zhimesh-s1c-41108e54` 从空库重跑，脚本退出码 0。工作流 traceId `6999a9dd4af5439387a584555bcd34bc` 仍为两笔共 11 微单位。主备两次尝试相隔 5.453 ms，成功记账一笔。配额拒绝 traceId `f17b0b7c200b44c782b1ef056360c47d`，网关 `llm_957267231e614dbe88a82b8cb1ace007`，32 ms 收到提示，10 秒内重试和上游请求均为 0。回滚 1715 ms，凭证扫描通过。

## 全量验证

各阶段在 server 目录运行 `mvn -B -ntp clean verify`，含 ArchUnit、Testcontainers 和 Failsafe packaged-service。

| 阶段 | Surefire | Failsafe | 失败 / 错误 / 跳过 | Maven 耗时 |
| --- | ---: | ---: | --- | --- |
| 基线 | 1084 | 5 | 0 / 0 / 0 | 04:54 |
| 隔离环境 | 1084 | 5 | 0 / 0 / 0 | 05:08 |
| 调用关联 | 1086 | 5 | 0 / 0 / 0 | 05:08 |
| 回放及审查修复 | 1087 | 5 | 0 / 0 / 0 | 04:53 |
| 交付复验 | 1087 | 5 | 0 / 0 / 0 | 04:53 |

后续收敛项为 DashScope、Ollama、SiliconFlow 等原生接入。S1-C 等待 Muse 评审。
