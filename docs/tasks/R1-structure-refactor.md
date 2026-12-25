# R1 项目结构重构：从技术分层到域分组

## 背景与问题

2+1 进程拆分已完成（core / knowledge / indexing-worker，默认 remote、分 DB 账号），但代码物理结构仍是单体时代的技术分层，项目所有者已无法从目录读懂结构：

- `zhimesh-common` 共 808 个主源码 Java 文件，按技术分层：dto 117、rag 95、workflow 89、service 68、languagemodel 62、entity 54、mapper 53、vo 50、knowledge 45、util 37 等。找一个业务功能要在 dto/entity/mapper/service/vo 五个包里各翻一遍，service 包内聊天、知识库、用户、成本的类混杂。
- 名字与内容对不上：`zhimesh-knowledge` 模块只有 6 个主源码文件，知识库实现实际在 common 的 `knowledge` 与 `rag` 包；`zhimesh-bootstrap` 是 core 入口但名字看不出。
- 历史命名包袱：`cosntant` 拼写错误包，`helper`、`interfaces`、`searchengine` 等含义模糊的小包。

目标：**只整理物理结构与依赖方向，不改业务逻辑**。整理后能从目录回答三个问题：这个进程装什么、这个功能在哪个域、服务间靠什么对话。

## 目标结构

本期（R1）落地结构：

```text
server/
├── zhimesh-kernel/          共享内核：base、exception、util、trace、enums、annotation、validator、constant
├── zhimesh-contract/        服务间契约：三个 Port 接口、内部 DTO、InternalKnowledgeHeaders、契约版本常量
├── zhimesh-common/          过渡业务层：内部按域重组（platform / chat / knowledge / indexing），只迁出不新增
├── zhimesh-chat/            core 进程公开聊天/外部 API 控制器（保留原模块名）
├── zhimesh-admin/           core 进程管理端控制器（保留原模块名）
├── zhimesh-bootstrap/       core 进程启动入口与集成/进程测试（保留原模块名，保持 CI 与镜像构建兼容）
├── zhimesh-knowledge/       knowledge 进程：内部控制器、鉴权过滤器、启动类
└── zhimesh-indexing-worker/ worker 进程：启动类与装配边界
```

> 远期演进（非本期）：待 S6 验收与 platform 拆分决策完成后，再视需要将 `zhimesh-common` 域代码彻底迁入 `zhimesh-core`（合并 `bootstrap`/`chat`/`admin`）、`zhimesh-knowledge`、`zhimesh-indexing-worker` 并移除 `zhimesh-common`。

依赖方向（单向，禁止环）：

```text
kernel ← contract ← common（过渡期）← chat / admin / bootstrap / knowledge / indexing-worker
kernel ← contract ← bootstrap / knowledge / indexing-worker
```

- kernel 不依赖任何业务包；contract 只依赖 kernel。
- core 域代码与 knowledge 域实现之间只经 contract 对话，不互相依赖实现。
- common 是过渡层：本期只往外搬，不往里加新代码；已抽入 kernel / contract 的类在 common 中不留副本。

## 非目标

- 不改业务逻辑、接口行为、表结构、表归属、DB 权限、mode 开关语义。
- 不重命名 `zhimesh-bootstrap` / `zhimesh-chat` / `zhimesh-admin`，也不在本期合并这些模块或彻底删除 `zhimesh-common`（避免牵动 CI 报告路径与镜像交付名）。
- 不拆 platform / chat-agent 进程；core 内部 platform 与 chat 只做包级分组，不做进程拆分。
- 不处理成本记账、ThreadContext、模型目录等横切逻辑的归属问题（等 S6 数据与 platform 决策）。
- 不改前端目录结构；不改部署拓扑（仅同步 `server/Dockerfile*` 中新增模块的 `COPY` 列表以保证镜像构建正常）。

## 实施顺序

每步一个提交，只搬家与改 import；每步结束跑 `cd server && mvn -B -ntp clean verify` 全绿才进下一步。搬家用 IDE/脚本做包移动，禁止手工复制粘贴改逻辑；发现必须改逻辑才能搬的，停下来记录（见停止点）。

### R1-01 结构地图

- 新增 `docs/ARCHITECTURE.md`：三个进程各装什么、common 每个包归哪个域（platform / chat / knowledge / indexing / kernel / contract）、服务间调用图、表归属指针（051 迁移）、mode 开关说明。
- 地图必须与当前代码实测一致（包与文件数以仓库实际为准），不写规划当现状。

### R1-02 抽 zhimesh-kernel

- 新建模块，迁入无业务依赖的基础包：base、exception、util、enums、annotation、validator 及 trace 相关类；`cosntant` 改名为 `constant` 并迁入。
- kernel 的 pom 不依赖任何 zhimesh 业务模块；common 改为依赖 kernel，原包删除不留副本；同步更新 `server/Dockerfile*` 的模块 `COPY` 列表。

### R1-03 抽 zhimesh-contract

- 新建模块，迁入三个 Port 接口（KnowledgeRetrievalPort、KnowledgeWritePort、IndexingTaskPort）、内部请求/响应 DTO、InternalKnowledgeHeaders 与契约版本常量。
- Port 的 local/remote 实现留在原处（common 或各进程模块），contract 里只有接口与数据类，不出现 Spring 组件与业务逻辑。
- core（bootstrap / chat / admin）、knowledge、worker 与 common 改为依赖 contract 取接口；同步更新 `server/Dockerfile*` 的模块 `COPY` 列表；验证内部契约版本与序列化兼容不变（现有契约测试全过）。

### R1-04 域分组搬家

- common 内按域重组包：`platform`（用户/团队/模型/成本/配置）、`chat`（会话/角色/Agent/工作流/绘图/MCP）、`knowledge`（含 rag）、`indexing`。每个域内再分 service/entity/mapper/dto，找功能先定位域。
- `helper`、`interfaces`、`searchengine`、`file`、`openrouter`、`memory` 等小包逐个归入对应域或 kernel，归属写进 ARCHITECTURE.md；不留含义模糊的顶层包。
- 只移动与改 import；类名、方法、SQL、配置键一律不动。Mapper XML 路径随包移动时同步 MyBatis 配置，并有测试覆盖。

### R1-05 架构测试守边界

- 引入 ArchUnit（或等价）测试，至少覆盖：
  - kernel 不依赖业务包；contract 不依赖实现包。
  - core 域包不依赖 knowledge 域实现包（只经 contract）；knowledge 域不依赖 chat 域。
  - 新增顶层包必须先在 ARCHITECTURE.md 登记（以测试或清单校验实现）。
- 故意写一个违规依赖验证测试会红，再移除；记录验证过程。

### R1-06 文档与命名收口

- ARCHITECTURE.md 更新为整理后现状；README 项目结构表与 AGENTS.md 模块清单同步。
- `docs/tasks/README.md` 状态更新；本文件验收项逐项打勾并记录每步验证命令与通过数。

## 停止点（遇到先停，报告用户）

- 某包搬家必须改业务逻辑、改 SQL、改配置键或改序列化格式才能完成。
- 出现循环依赖且无法用 contract 接口解开（记录环路类清单，不要用临时 hack 绕过）。
- clean verify 出现与搬家无关的失败且定位不清。
- 需要改表结构、权限、mode 默认值或部署拓扑。

## 提交拆分

1. `docs: 新增 ARCHITECTURE.md 结构地图`
2. `refactor(structure): 抽取 zhimesh-kernel`
3. `refactor(structure): 抽取 zhimesh-contract`
4. `refactor(structure): common 按域分组搬家`
5. `test(architecture): ArchUnit 边界规则`
6. `docs: 结构整理收口与状态更新`

每个提交写明验证命令与通过数。分支 + PR 合并，不直接推 `main`；PR 描述写清每步证据。

## 验收标准

- [ ] `docs/ARCHITECTURE.md` 与整理后代码实测一致：进程、域、包归属、调用图无虚构。
- [ ] `zhimesh-kernel` 与 `zhimesh-contract` 为独立模块，依赖方向单向无环（`mvn dependency:tree` 记录）。
- [ ] common 顶层包按域分组，`cosntant` 与含义模糊的顶层包清零；搬家前后类名/方法/SQL/配置键无变化（diff 抽查记录）。
- [ ] ArchUnit 规则生效：故意违规能触发失败，移除后恢复全绿，过程有记录。
- [ ] 每步 `mvn -B -ntp clean verify` 全绿，最终通过数不低于整理前基线（1080）。
- [ ] 默认 remote、分 DB 账号、内部契约版本行为不变；Compose 冷启动冒烟通过。
- [ ] README 与 AGENTS.md 模块清单与新结构一致。

## 回滚

每步独立提交，任一步出问题 revert 该提交即可；不涉及数据与配置迁移。R1-04 搬家量最大，合并前确保前三步已单独验证。
