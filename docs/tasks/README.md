# ZhiMesh 微服务拆分执行计划

**S0、S1-A/B/C、S2 至 S5、S5.1（默认 remote + 分 DB 账号）、R1/R2 结构重构、S6 联合验收、S7 决策（结论：暂不拆 platform，维持 2+1）、R3 knowledge 物理独立（路线 A）与 R4 core 上帝类拆解（`AbstractLLMService`、`CharacterChatService`）均已完成实施与全量验收。** 完整回归在 `server/` 下执行 `mvn -B -ntp clean verify`，覆盖 5 套件 21 条零豁免 ArchUnit/POM 边界测试以及 worker 和 knowledge 的独立进程测试（当前 `1131 / 1131` 通过：Surefire `1126` + Failsafe `5`）。

- 架构与模块/域结构地图见 [ARCHITECTURE.md](../ARCHITECTURE.md)
- R1 结构重构记录见 [R1 项目结构重构](R1-structure-refactor.md)
- R2 kernel 瘦身与冻结桥接清零记录见 [R2 结构优化](R2-kernel-and-bridges-cleanup.md)
- R3 knowledge 物理独立与内部重构记录见 [R3 knowledge 重构](R3-knowledge-refactor.md)
- R4 core 上帝类拆分记录见 [R4 上帝类拆分](R4-god-class-split.md)
- R5 模型路由收口 ArgusGate、推理强度、多模态与语音清理及库表重构规划见 [R5 模型路由与库表重构](R5-model-gateway-schema-redesign.md)（ZhiMesh 侧 `R5-B` ~ `R5-F`、`"none"` 协议统一及与 ArgusGate `R5-A` 隔离 7 项实测联调已全部通过；待 ArgusGate 固定提交 SHA 回填及用户审批后执行 `R5-G` 生产库割接）
- S5.1 默认 remote、分 DB 登录账号与收口验证记录见 [S5.1 收口文档](S5-1-remote-default-closeout.md)
- S6 联合验收报告与 S7 决策见 [S6 联合验收报告](S6-verification-report.md)

后续遗留与按需联调项见 [S5 遗留边界](S5-knowledge-service.md#s5-遗留边界记录供-s6--分库切换前处理) 及 [S6 分级问题清单与可选联调登记](S6-verification-report.md#4-分级问题清单与可选联调登记)。

## 交付顺序

| 阶段 | 开工条件 | 完成时能演示什么 |
| --- | --- | --- |
| [S0 安全网](S0-safety-net.md) | 可立即开始 | 从空库跑通五条链路，记录直连 SSE、索引和并发基线 |
| [S1-A 网关能力](S1-argusgate-integration.md#s1-a) | S0 通过 | 普通 HTTP 路由实时传递 SSE，断开后释放上游连接 |
| [S1-B 业务入口](S1-B-argusgate-routes.md) | S1-A 固定 `86c20dff` | [隔离演练完成](S1-B-argusgate-verification.md)，旧 ext 客户端保留原直连入口，已合入 `main`（PR #14） |
| [S1-C 模型代理](S1-argusgate-integration.md#s1-c) | S0 通过 | [隔离演练完成](S1-C-argusgate-verification.md)，逐笔对账、429 与回滚通过，已合入 `main`（PR #15） |
| [S2 单体内划界](S2-module-boundaries.md) | S0 通过 | 聊天、工具、工作流经同一知识检索接口获得有权限的引用 |
| [S3 持久化索引任务](S3-indexing-jobs.md) | S2 通过 | 请求已返回后进程退出，重启能接管任务，过期执行者无法覆盖新结果 |
| [S4 独立 worker](S4-indexing-worker.md) | S3 通过 | 停掉 worker 仍可聊天、入队，重启后积压任务完成 |
| [S5 独立 knowledge](S5-knowledge-service.md) | S4 通过 | core 通过内部接口检索，知识库由 knowledge 独立管理 |
| [S6 联合验收](S6-verification.md) | S1-A/B/C 和 S5 通过 | [联合验收报告已完成](S6-verification-report.md)：四列性能对比+复跑、九项故障演练、冷启动/升级/四项回退全绿 |
| [S7 拆分决策](S6-verification.md#5-s7-决策用数据说话) | S6 有实测数据 | **决策完成：暂不拆 platform，维持 2+1**（依据数字与重开触发条件见 [验收报告](S6-verification-report.md#5-s7-决策结论用数据说话)） |
| [R3 knowledge 物理独立](R3-knowledge-refactor.md) | S6/S7 收口 | **已完成**：拆出 `zhimesh-platform-core` 与 `zhimesh-knowledge-core`，切断 `knowledge`/`worker` 对 `zhimesh-common` 依赖，按 7 聚合重组并拆解三大上帝类，顺手解决 S6 遗留 L2/L4，双模式冒烟与 S6 C 列性能复测全绿 |
| [R4 上帝类拆分](R4-god-class-split.md) | R3 收口 | **已完成**：`AbstractLLMService`（2329 → 302 行 + 7 协作者 ≤354 行）迁入 `platform.llm`，`CharacterChatService`（2183 → 422 行 + 4 协作者 ≤536 行）迁入 `chat.character`，补齐 6 笔计费等价对账（差额 0）、7 项 SSE 等价测试与 3 条域内 ArchUnit 规则（21 条零豁免），双模式含长期记忆冒烟与同机 A/B C 列性能抽测全绿，`clean verify` `1132/1132` |
| [R5 模型路由与库表重构](R5-model-gateway-schema-redesign.md) | R4 收口 | **ZhiMesh 侧 `R5-B`~`R5-F` 与 ArgusGate 隔离实测联调已全部通过**：全栈语音与 `jave`/DashScope/Ollama SDK 清零；`all_ddl`/`051`/`053`/`054`/`verify_schema` 对齐并通过双路径迁库等价验证；统一 `GatewayClientFactory` + AES Key 加密运维接口 + 网关连通测试与 `/v1/models` 同步；GPT 思考强度全链路统一 `"none"` 协议值与后台零思考税；`ImageUtil` 魔数 MIME 与 OSS 统一读取；修复远端 Embedding 启动顺序两处实测缺陷；`scripts/r5/verify.py` 7/7 门禁全绿，`clean verify` `1131/1131`（Surefire `1126` + Failsafe `5`），`admin-web`/`user-web` 构建通过。待推进：ArgusGate `R5-A` 固定提交 SHA 回填及 `R5-G` 生产库割接（需单独确认） |

S0 后可以并行做网关和业务划界。S1-C 由 core 通过现有 LLM 路由发起灰度模型请求。S5 先在内网验证，S6 再联合验证入口。单人推进时优先做 S2 → S3 → S4，尽早验证索引负载隔离的收益。

## 2+1 的职责和调用方向

```mermaid
flowchart LR
    client[用户端 / 管理端 / 外部 API] --> nginx[Nginx]
    nginx --> gateway[ArgusGate 业务入口]
    gateway --> core[core]
    core -->|知识库操作与检索| knowledge[knowledge]
    core --> coredb[(core 数据)]
    knowledge --> kbdb[(knowledge 数据与索引任务)]
    worker[indexing-worker] -->|领取任务与发布索引| kbdb
    knowledge --> stores[(对象存储 / 向量与图存储)]
    worker --> stores
    core --> model[ArgusGate 模型路由]
    knowledge --> model
    worker --> model
```

首版由 core 承接现有公开接口，保留登录、管理鉴权、业务编排和 SSE 连接。knowledge 暴露内部接口。这样聊天和知识库问答都只跨进程取检索结果，生成过程由持有连接的进程负责。两类 ArgusGate 路由可以共用一个部署，模型代理只覆盖已经验证过的模型。

| 所有者 | 负责的数据和行为 | 跨模块约束 |
| --- | --- | --- |
| core | 用户、团队成员、角色、会话与记忆、消息及引用、知识库问答记录及引用、工作流、模型目录、业务成本 | 解析调用者身份和团队关系，保存回答时的引用快照。读取敏感原文时重新鉴权 |
| knowledge | 库、归属与可见性、收藏、文档、切片、检索索引、图谱、路由画像、知识库级外部 Key 映射、索引任务 | 依据可信身份与资源归属授权，负责知识数据的迁移和删除 |
| indexing-worker | knowledge 的后台执行进程，处理切片、向量、全文和图谱构建 | 使用 knowledge 授予的任务及索引写权限，按版本发布结果，沿用同一套迁移 |

以业务归属分表。例外包括归 core 的 `adi_knowledge_base_qa*` 和 `adi_character_message_ref_*`，按用途拆分的 `adi_file`，以及角色记忆与知识库共用的向量存储。允许先共用 PostgreSQL 实例，S5 验证独立账号、权限和迁移所有权。

## 每阶段如何交付

- 每次领取一个编号步骤。先记录复现命令和预期行为，再实现并复跑对应链路。阶段验收通过后更新本文状态。
- 在阶段文档末尾记录版本、环境、命令、通过与失败数、脱敏证据、遗留问题和回退结果。涉及两个仓库时分别记录两个版本。
- 默认使用本地或测试环境、隔离数据和模型 stub。生产流量、存量文件迁移、密钥轮换以及删除旧数据需要单独决策。
