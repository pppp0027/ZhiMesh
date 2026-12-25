# S5.1 收口：默认 remote + 分 DB 账号

## 背景与目标

S5 已把 knowledge 拆为独立进程，内部契约与 DB 最小权限角色（`051_split_service_db_roles.sql`）均已落地并有隔离测试。但默认部署仍是单体行为：

- `docker/docker-compose.yml` 中 `ZHIMESH_KNOWLEDGE_MODE` / `INDEXING_MODE` / `WRITE_MODE` 默认均为 `local`，core 本地执行知识库逻辑，knowledge 进程空转。
- 三个服务共用同一个 `ZHIMESH_DB_USERNAME`，051 只建了 NOLOGIN 组角色，最小权限在默认部署里没有生效。
- `ExtApiService` 仍在 core 直连 `adi_knowledge_base`：`generateApiKey` 的 KNOWLEDGE 分支直接更新 `api_key`，`validateApiKey` 的 KNOWLEDGE 分支按 `api_key` 直查，`getKbOrThrow` 按 uuid 直查。core 账号一旦回收知识库表权限，这三处立即失效（S5 遗留边界记录已标注）。

目标：默认启动即真 2+1——core 经内部接口访问 knowledge、三服务各用最小权限登录账号；保留 flip 回 `local` 的回滚通道。完成后开 S1 网关接入。

## 非目标

- 不做 S1 ArgusGate 接入，不拆 platform，不改表结构与表归属。
- 上传与文档解析迁往 knowledge 不在本期（仍同步留在 core）。
- 不切换生产流量；`deploy/docker-compose.prod.yml` 目前只有 api 与两个前端，生产拓扑变更单独决策（见停止点）。

## 实施顺序

### C1 知识库外部 Key 迁内部接口

- 扩展 `KnowledgeWritePort`：新增知识库 Key 生成/轮换操作。core 生成 raw key 并加密，只把加密值经内部接口交给 knowledge 落库；管理权限校验（owner / 团队 OWNER）在 knowledge 侧复核，不能只信 core 传入的身份断言之外的结论。raw key 只在 core 内存与响应中出现，不进内部请求、不进日志。
- 新增内部校验接口：core 把加密后的 Key 交 knowledge 查询，返回 kbUuid 与 ownerId；不返回 Key 材料。`validateApiKey` 的 KNOWLEDGE 分支改走此接口，CHARACTER / WORKFLOW 分支不变。
- `getKbOrThrow` 在 KNOWLEDGE 路径上的直查一并消除（复用已有 detail/verify 内部接口或并入上述接口）。
- local 模式下同一 Port 的本地实现保持现有行为，单体回滚不受影响。
- 测试：生成→校验→轮换后旧 Key 失效、新 Key 有效；无管理权限者生成被拒；团队成员离队后 Key 仍按 owner 身份执行的现有语义不回归。

### C2 core 直连知识库表审计

- 全仓 grep core 侧（bootstrap/chat/admin 及 common 中 core 运行路径）对 `adi_knowledge_base*` 家族的直查直写，逐处列清单：已走 Port 的标注，绕过的迁 Port 或写明例外理由。
- 审计结论写回本文档末尾；不允许以“测试能过”代替清单。

### C3 默认切 remote

- `docker/docker-compose.yml` 三个 mode 默认值改 `remote`；`ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN` 在 core 与 knowledge 两侧均为必填（缺失启动失败，不给默认值）。
- 同步 `docker/.env.example` 与 README 快速开始：说明默认拓扑、如何 flip 回 `local` 回滚、回滚时 knowledge/worker 可停。
- flip 回 `local` 的回滚路径实测一次并记录。

### C4 分 DB 登录账号

- 为三服务各建登录账号并绑定 051 组角色：core→`zhimesh_core_app`、knowledge→`zhimesh_knowledge_app`、worker→`zhimesh_worker_app`。提供幂等初始化脚本或文档化 SQL，密码只走环境变量，不进仓库。
- Compose 三服务改各自的 DB 账号环境变量（如 `ZHIMESH_CORE_DB_USERNAME` 等，命名与现有风格一致即可）；保留单账号回退说明，但默认必须是分账号。
- 验证最小权限真生效：以 core 账号直查 `adi_knowledge_base` 应被拒；以 knowledge 账号写 `adi_user` 应被拒；正常业务链路（登录、聊天、知识库 CRUD、索引、外部 API Key 全流程）在分账号下全通。

### C5 回归与文档收口

- `cd server && mvn -B -ntp clean verify` 全量通过，报告写明命令与通过数。
- Compose 默认配置冷启动冒烟：三进程健康、前端经 Nginx 可用、知识库上传→索引→问答、外部 Key 调用各走一遍，记录环境与结果。
- 更新 `docs/tasks/README.md` 状态与 S5 遗留边界记录（关闭 ext Key 一条）；README 中“构建修复待 GitHub Actions 复验”确认 CI 绿后一并更新。

## 停止点（遇到先停，报告用户）

- 需要改表结构、表归属或 051 权限范围才能继续。
- 生产 Compose（`deploy/`）拓扑要不要同步加 knowledge/worker：先报告方案与影响，等用户决定，不擅自改生产编排。
- 真实 OSS / AGE / Neo4j 联调或真实收费模型调用。
- flip 回 `local` 后行为与切换前不一致且原因不明。

## 提交拆分

1. `feat(ext-key): 知识库 Key 生成与校验迁内部接口`
2. `refactor(core): 清除 core 直连知识库表路径`（含审计清单入文档）
3. `feat(deploy): 默认 remote 模式与内部 token 必填`
4. `feat(deploy): 三服务分 DB 登录账号与最小权限验证`
5. `docs: 更新拆分状态与遗留边界`

每个提交信息写明验证命令与结果。分支 + PR 合并，不直接推 `main`。

## 验收标准

- [ ] 知识库 Key 生成/校验/轮换全程不直连 `adi_knowledge_base`，旧 Key 轮换后失效，无管理权限生成被拒，有自动化测试。
- [ ] core 直连知识库表审计清单入文档，绕过路径为零或例外有书面理由。
- [ ] Compose 默认三 mode 为 `remote`，内部 token 缺失时启动失败；flip 回 `local` 实测可用并记录。
- [ ] 三服务默认使用各自最小权限登录账号；越权直查/直写被拒有实测记录；分账号下核心业务链路全通。
- [ ] `mvn -B -ntp clean verify` 全量通过（写明通过数）；Compose 冷启动冒烟记录完整。
- [ ] `docs/tasks/README.md` 与 S5 遗留边界更新，仓库内无真实密钥与可用默认值。

## 回滚

三个 mode flip 回 `local`、DB 账号切回单账号即可退回 S5 完成时状态；C1 的内部接口保留不用，不影响本地实现。回滚不涉及数据迁移，无需数据回退。
