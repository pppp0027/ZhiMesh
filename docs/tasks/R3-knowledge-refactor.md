# R3 knowledge 物理独立与内部重构

状态：待实施
前置：S6 联合验收关闭（PR #17，`327fbf16`），clean verify 1092/1092，
性能基线见 `S6-verification-report.md`。
目标：把 knowledge 从“入口模块 6 个文件 + 代码寄居 common”重构为代码层真独立的
服务模块，内部按聚合组织，拆掉 `KnowledgeBaseService` 上帝类；
行为、契约、表结构、部署形态全部不变。
执行方式：本地 AI 按本文档实施，Muse 评审。开工前先回报拟修改文件清单、
提交拆分与歧义清单，等用户确认再动手。

## 0. 背景与边界

现状（R2 后）：
- 进程层已独立：knowledge 独立入口、9997 端口、只暴露 `/internal/v1/knowledge/**`，
  051 最小权限账号 `svc_knowledge`，core 经 contract 的 Port 调用。
- 代码层未独立：knowledge 业务代码在 `zhimesh-common` 的 knowledge 域，
  `zhimesh-knowledge` 模块只有入口与装配；common 仍是过渡层。
- `KnowledgeBaseService` 约 2124 行，是 knowledge 域最大的上帝类；
  另有路由画像、图清理、ext Key 等职责散布。

本任务只做三件事：物理搬家、内部按聚合组织、拆上帝类。
明确不做：
- 不改内部契约（contract 的 Port 接口与 DTO 语义不变；如需改，先停报告）。
- 不改表结构、不改 051 权限、不改 Compose 拓扑与开关默认值。
- 不动 core / worker 的业务逻辑；core 侧只允许改 import 与装配引用。
- 不顺手重构 platform/chat 域，不拆 `AbstractLLMService`（另立任务）。
- 不引入 DDD 框架或新依赖；聚合组织靠包结构与类职责，不靠注解堆砌。

## 1. 第一步：现状盘点（先报告，后动手）

开工前输出盘点清单并等确认：
- common knowledge 域全部文件清单与行数，标注每类职责
  （知识库 CRUD、文档/条目、检索、路由画像、图存储、ext Key、索引任务发布）。
- knowledge 代码对 common 其他域（platform/chat/indexing）的全部依赖点，
  逐条标注：可经 contract 抽象、可下沉 kernel、必须保留并说明理由。
- `KnowledgeBaseService` 方法清单按职责分组，给出拆分方案（见第 3 节参考）。
- 现有测试覆盖 knowledge 的清单（单元、集成、packaged-service），
  标注搬家后测试文件归属。

## 2. 第二步：物理搬家

- 将 knowledge 域代码从 `zhimesh-common` 迁入 `zhimesh-knowledge` 模块，
  包名保持 `com.pppp.zhimesh.knowledge.*`（或盘点后确认的等价命名，
  一次定死不反复）。
- 依赖方向：`zhimesh-knowledge` 只依赖 `zhimesh-kernel`、`zhimesh-contract`
  与必要的第三方库；**不得依赖 `zhimesh-common`**。
  搬家时发现的反向依赖按盘点结论处理：共享抽象上移 contract，
  纯工具下沉 kernel，业务耦合改经 Port 调用。
- core（bootstrap/chat/admin）对 knowledge 实现的直接引用清零，
  只经 contract Port；装配层（local 模式进程内实现）如需引用实现类，
  集中在 bootstrap 装配配置并写明理由，不散布业务代码。
- ArchUnit 规则同步更新：新增“knowledge 模块不得依赖 common”规则，
  既有域边界规则保持零豁免；故意违规红/绿验证记录保留。
- 每步提交后 `mvn -B -ntp clean verify` 全绿（≥1092），
  local / remote 两种模式冒烟各一轮（登录、建库、上传、索引、问答）。

## 3. 第三步：内部按聚合组织 + 拆上帝类

目标包结构（盘点后可微调，调整需在 PR 描述说明）：

```
zhimesh-knowledge/
  kb/            知识库聚合：KnowledgeBase 实体、仓储、生命周期服务
  document/      文档聚合：条目、切片、上传解析衔接、删除清理
  retrieval/     检索服务：向量/BM25/混合、引用组装、权限过滤
  indexing/      索引任务发布与状态、批次与构建版本
  routeprofile/  路由画像构建与协调
  graph/         图存储适配与 GraphWriteLock 协调
  extkey/        ext API Key 生成/校验/轮换
  api/           内部接口控制器与 DTO 转换（只做适配，不含业务规则）
```

`KnowledgeBaseService` 拆分参考（以盘点方法分组为准）：
- 知识库生命周期（创建、更新、软删、权限校验）→ `kb` 域服务；
- 文档条目增删与清理 → `document` 域服务；
- 检索与问答引用 → `retrieval` 服务；
- 图清理相关 → `graph` 服务，并顺带评估 S6 遗留 L4
  （softDelete 图清理未持 `GraphWriteLockCoordinator`）：
  本任务内能低风险补锁就补并加测试，不能则登记不强改。
- 原类删除或降为薄门面（二选一写明理由），不留双份逻辑。

拆分纪律：
- 只搬职责不改语义：方法签名、异常类型、错误码、事务边界保持不变；
  事务边界如需调整，先停报告。
- 每拆一个职责一个提交，测试随迁并保持全绿；
  新增类有对应单元测试或说明为何由既有集成测试覆盖。
- 单类行数目标：新服务类 ≤600 行；超限在 PR 描述说明原因。

## 4. 第四步：文档收口

- `docs/ARCHITECTURE.md` 更新：knowledge 模块结构图、聚合与职责表、
  依赖方向、与 common 的剩余关系。
- 补“领域语言”小节（knowledge 部分）：知识库、文档、切片、索引任务、
  构建版本、路由画像、ext Key 的定义、属主与生命周期。
- `docs/tasks/README.md` 状态更新；本文件验收勾选与实施记录回填。
- S6 遗留 L4/L5 若在本任务处理，更新遗留清单状态；未处理保持登记。

## 5. 停止点（遇到先停，报告用户）

1. 需要改 contract 接口语义、表结构或 051 权限才能搬家。
2. 发现 knowledge 与 chat/platform 的循环依赖无法用 Port/上移抽象解开。
3. 拆上帝类需要改事务边界、错误码或对外行为。
4. 测试出现非搬家原因的失败且定位不清：先停，不靠改测试期望蒙混。
5. 性能抽测明显退化（见第 6 节）且原因不明。

## 6. 验收标准

- [ ] `zhimesh-knowledge` 不依赖 `zhimesh-common`（pom 与 ArchUnit 双重证明），
      common 中 knowledge 域代码清零。
- [ ] core 业务代码对 knowledge 实现类零直接引用（grep 记录），只经 contract。
- [ ] `KnowledgeBaseService` 已拆解，新服务类行数达标或有书面说明；
      包结构与 ARCHITECTURE.md 一致。
- [ ] `mvn -B -ntp clean verify` 全绿（≥1092），ArchUnit 零豁免；
      故意违规红/绿记录保留。
- [ ] local / remote 双模式冒烟通过（登录、建库、上传、索引、问答、ext 调用）。
- [ ] 性能抽测不退化：复跑 S6 C 列关键项（索引并行首正文 P95、检索 P95），
      与 S6 基线偏差在复跑判据内（≤max(15%,15ms)），结果记录入 PR。
- [ ] 契约、表结构、051 权限、Compose 默认值未变更（diff 自查记录）。
- [ ] 文档收口完成（ARCHITECTURE、领域语言、README 状态）。

## 7. 提交拆分建议

1. `docs: R3 knowledge 盘点清单与拆分方案`
2. `refactor(knowledge): 域代码迁入 zhimesh-knowledge 模块`
3. `refactor(knowledge): 切断对 common 的依赖，共享抽象上移 contract/kernel`
4. `refactor(knowledge): 按聚合重组包结构`
5. `refactor(knowledge): 拆分 KnowledgeBaseService（每职责一提交）`
6. `test(architecture): knowledge 模块边界规则`
7. `docs: ARCHITECTURE 与领域语言收口`

分支 + PR + squash 合并；PR 描述写验证证据（命令、结果、冒烟与抽测记录）。
