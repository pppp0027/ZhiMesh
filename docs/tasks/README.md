# ZhiMesh 微服务拆分执行计划

当前阶段：**S0 已合入 main，S2（S2-01 至 S2-04）已在 `feat/s2-module-boundaries` 全部完成，S3（S3-01 至 S3-03）已在 `feat/s3-indexing-jobs` 全部完成，S4（S4-01 至 S4-03）已在 `feat/s4-indexing-worker` 全部完成，S5-01（独立 `zhimesh-knowledge` 只读检索服务与内部 HTTP 适配器）已在 `feat/s5-knowledge-service` 完成（`mvn -B -ntp test` 1053 项全绿）**。S0-01 至 S0-08 见 [S0 安全网](S0-safety-net.md)；S2-01 至 S2-04 见 [S2 单体内划界](S2-module-boundaries.md)；S3-01 至 S3-03 见 [S3 持久化索引任务](S3-indexing-jobs.md)；S4-01 至 S4-03 见 [S4 独立 worker](S4-indexing-worker.md)；S5-01 装配、内部认证/防伪造与本地/远程一致性验证见 [S5 独立 knowledge](S5-knowledge-service.md)。OSS 生产切换、生产旧密钥核查、真实 AGE/Neo4j 图存储联调与容器镜像构建仍是待决策/待实测项；下一步推进 **S5-02 逐批移交读写职责**。

## 交付顺序

| 阶段 | 开工条件 | 完成时能演示什么 |
| --- | --- | --- |
| [S0 安全网](S0-safety-net.md) | 可立即开始 | 从空库跑通五条链路，记录直连 SSE、索引和并发基线 |
| [S1-A 网关能力](S1-argusgate-integration.md#s1-a) | S0 通过 | 普通 HTTP 路由实时传递 SSE，断开后释放上游连接 |
| [S1-B 业务入口](S1-argusgate-integration.md#s1-b) | S1-A 通过 | 同一前端可切换直连和网关，鉴权、上传、流式行为可对比 |
| [S1-C 模型代理](S1-argusgate-integration.md#s1-c) | S0 通过 | 单个测试模型可独立切换代理，完成用量对账与 429 验证 |
| [S2 单体内划界](S2-module-boundaries.md) | S0 通过 | 聊天、工具、工作流经同一知识检索接口获得有权限的引用 |
| [S3 持久化索引任务](S3-indexing-jobs.md) | S2 通过 | 请求已返回后进程退出，重启能接管任务，过期执行者无法覆盖新结果 |
| [S4 独立 worker](S4-indexing-worker.md) | S3 通过 | 停掉 worker 仍可聊天、入队，重启后积压任务完成 |
| [S5 独立 knowledge](S5-knowledge-service.md) | S4 通过 | core 通过内部接口检索，知识库由 knowledge 独立管理 |
| [S6 联合验收](S6-verification.md) | S1-A/B/C 和 S5 通过 | 复测 2+1 性能、故障隔离、数据一致性、升级与回退 |
| [S7 拆分决策](S6-verification.md#s7) | S6 有实测数据 | 根据独立扩容、故障或发布需求决定是否拆出 platform |

S0 后可以并行做网关和业务划界。S1-C 使用现有 LLM 路由，可直接从单体发请求。S5 先在内网验证，S6 再联合验证入口。单人推进时优先做 S2 → S3 → S4，尽早验证索引负载隔离的收益。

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
