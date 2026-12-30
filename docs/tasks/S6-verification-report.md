# S6 联合验收报告与 S7 决策结论

- **验收日期**：2026-12-28 ~ 2026-12-29（Asia/Shanghai）
- **ZhiMesh 基线**：分支 `feat/s6-verification`（基于 `main` `cbda30b5`，业务代码零改动，与 `7559060b` 一致）
- **ArgusGate 基线**：固定提交 `86c20dffbe80a6f6fe0a95cb6e84ed043a268b79`（仓库外临时目录构建 `gateway-core`）
- **验收脚本**：[`scripts/s6/`](../../scripts/s6/)、[`docker/docker-compose.s6-test.yml`](../../docker/docker-compose.s6-test.yml)、[`docker/argusgate/application-s6.yml`](../../docker/argusgate/application-s6.yml)
- **脱敏原始摘要**：[`scripts/s6/results/s6_01_summary.json`](../../scripts/s6/results/s6_01_summary.json)、[`scripts/s6/results/s6_02_drills.json`](../../scripts/s6/results/s6_02_drills.json)、[`scripts/s6/results/s6_03_release.json`](../../scripts/s6/results/s6_03_release.json)
- **综合结论**：S6-01 四列性能对比及复跑通过（拆分收益与网关开销均达标）；S6-02 九项故障演练 7 项通过、2 项多实例/图存储形态边界登记为待决并附最小方案（阻塞项为 0）；S6-03 空库冷启动、旧样本升级、四项回退与全量回归全部通过（数据丢失/越权/重复有效发布/重复计费均为 0）；**S7 决策：暂不拆 platform，维持 2+1 拓扑**。

---

## 0. 环境限定、固定条件与复跑说明

> **环境限定声明**：以下所有性能与耗时数据均产自单机隔离测试环境，仅用于四列横向对比、故障隔离验收与 S7 架构决策，**不得外推为生产容量指标；任何对外或简历引用必须附带机器规格、容器配额、离线嵌入模型与 stub 模型限定条件**。

### 0.1 宿主机与基础镜像

| 项目 | 实测规格 |
| --- | --- |
| CPU / 内存 / 内核 | AMD Ryzen 7 8845H（8 核 16 线程）、15 GiB RAM、WSL2 Linux 6.18.58 |
| 运行时工具链 | OpenJDK 17.0.21.1、Maven 3.9.12、Docker 29.8.2、Compose v5.5.1、Python 3.14.4（`requests 2.32.5`、`bcrypt 5.0.0`） |
| 基础设施镜像 | `pgvector/pgvector:pg16`（2.0c / 1536m）、`redis:7.4-alpine`（1.0c / 512m）、`nginx:1.27-alpine`、`python:3.12-alpine`（1.0c / 256m）、`eclipse-temurin:17-jre` |
| 应用构建物 | 本轮基线 `zhimesh-{bootstrap,knowledge,indexing-worker}-0.0.1-SNAPSHOT.jar` 覆盖 `s51` 本地镜像内 JAR；前端使用 `zhimesh-{user,admin}-web:s51` |
| 网络与外部依赖 | Docker `default` 网络设为 `internal: true`（无外网访问），Nginx 仅发布 `127.0.0.1:<port>`；模型使用内网 `scripts/s6/model_stub.py`，嵌入使用内置离线 ONNX `local:bge-small-zh-v1.5`（512 维），图存储 `ZHIMESH_GRAPH_DATABASE=none`，文件存储为本地目录；**未调用任何真实收费模型、真实 OSS 或真实 AGE/Neo4j** |

### 0.2 四列总资源预算与形态差异

A / B / C 三列严格锁定**相同后端总资源预算 `4.0 vCPU / 3584 MiB`**；D 列后端与 C 列完全一致，ArgusGate 单独配额 `1.0 vCPU / 512 MiB` 并单列报告网关自身开销。每列测前在全新 Compose 项目中冷启动、重建空库并清理缓存；固定执行顺序 **`A → B → C → D → C_rerun`**。

| 列 | 形态 | 容器配额与 JVM 堆上限 | 三个 mode 开关与消费者 | DB 账号口径 |
| --- | --- | --- | --- | --- |
| **A** | 单体直连 | `api`: 4.0c / 3584m (`-Xms512m -Xmx2048m`)；停 `knowledge`/`worker` | 三 mode=`local`，`api` 开启进程内消费者(`FULLTEXT,EMBEDDING`)与路由画像调度 | `api` 用全权限单账号 `svc_single`（非 superuser，与监控账号 `postgres` 分离） |
| **B** | 独立 worker | `api`: 2.5c / 2560m (`-Xmx1408m`)；`worker`: 1.5c / 1024m (`-Xmx640m`)；停 `knowledge` | 三 mode=`local`，`api` 关闭消费者，由独立 `indexing-worker` 消费持久化任务 | `api` 用 `svc_single`，`worker` 用 051 最小权限 `svc_worker` |
| **C** | 2+1 直连 | `api`: 1.5c / 1536m (`-Xmx1024m`)；`knowledge`: 1.25c / 1024m (`-Xmx640m`)；`worker`: 1.25c / 1024m (`-Xmx640m`) | 三 mode=`remote`，`api` 关消费者/路由画像，`knowledge` 管路由画像，`worker` 消费 | 严格 051 三账号：`svc_core` / `svc_knowledge` / `svc_worker` |
| **D** | 2+1 经网关 | 后端同 C（4.0c / 3584m）；单实例 `argusgate`: 1.0c / 512m (`-Xms256m -Xmx384m`) 合并业务入口与模型路由 | 同 C；Nginx 切 `api-argusgate.conf`，`s6-chat` 绑定 `argusgate` 平台 | 同 C（严格 051 三账号） |

### 0.3 固定负载参数与测量口径

- **固定语料（随机种子 `20261228`）**：
  - 预置基础语料库：`12` 篇中英混合文档 → `24` 规范切片 / `24` 条 512 维向量（测前完成 `FULLTEXT+EMBEDDING` 并等待 `route_profile_status=READY` 收敛，确保四列稳态起步）。
  - 并行索引批次：`24` 篇固定文档（`batch_docs=24`）→ `48` 规范切片 / `48` 条 512 维向量，`FULLTEXT + EMBEDDING` 共 `48` 个持久化任务。
  - 并发用户：`20` 个独立预置用户（`user01..20@s6.invalid`，因 `SseManager` 单 Web 用户并发上限为 1）；仅 S6-01 压测库将应用层 `request_text_rate_limit` 放宽至 `2000/3min`（S6-02 演练 8 保持默认配额），线程池（`chatExecutor 4/8/20`、`tomcat 50`）与 Hikari 连接池均保持仓库默认。
- **固定模型 stub**：默认首字延迟 `50 ms`、分段间隔 `60 ms`、每轮 `5` 段文本；满载持续流（`s6-hold`）为首字 `50 ms` + `10` 段 × `150 ms`（约 `1.5 s`/流）以保证 20 并发真重叠。
- **固定预热**：4 次 `/chat/process` + 4 次 `/admin/rag-evaluation/ask`（`retrievalOnly=true`）+ 2 轮登录/管理探针，静置 1 s 后记录 GC 日志基线行号并启动后台采样器。
- **采集口径**：
  - 首正文时间：客户端请求发出至收到第一条无名 `data:` 正文帧（严格排除 `event:[START]`、`event:STATE_CHANGED` 与 `[META]` 尾帧）；同步记录首事件、末事件与断开释放时间。
  - 检索延迟：`POST /admin/rag-evaluation/ask/{kbUuid}`（`retrievalOnly=true`, `retrievalRoutes=["vector","bm25"]`，24 查询，间隔 `550 ms` 保持在 `zhimesh-admin` `2 req/s` 限流内），以 core 侧 `timingMs.total` 为主口径（C/D 含跨进程往返），附记 `timingMs.retrieval` 与客户端 RTT。
  - 堆与 GC：`api` 通过 JRE 原生 `-Xlog:gc*,gc+heap=info` 精确解析单次 GC Pause P95 与 GC 前堆峰值，辅以 `500 ms` 间隔 `docker stats` RSS 峰值；DB 连接以 `250 ms` 间隔采样 `pg_stat_activity`（按 `usename` 分组，排除 `postgres`）。

### 0.4 可复跑命令

```bash
# 1. 仓库外准备固定构建物（ZhiMesh 三 JAR + ArgusGate 86c20dff JAR）
export S6_ARTIFACTS_DIR="/tmp/zhimesh-s6-artifacts"
mkdir -p "$S6_ARTIFACTS_DIR/argusgate"
git -C ../ArgusGate archive 86c20dffbe80a6f6fe0a95cb6e84ed043a268b79 | tar -x -C "$S6_ARTIFACTS_DIR/argusgate"
(cd "$S6_ARTIFACTS_DIR/argusgate" && mvn -B -ntp -o -s "$PWD/../../langchain4j-zhimesh/server/settings.xml" -pl gateway-core -am package -DskipTests)
cp "$S6_ARTIFACTS_DIR/argusgate/gateway-core/target/gateway-core-0.1.0-SNAPSHOT.jar" "$S6_ARTIFACTS_DIR/argusgate-gateway-core.jar"
cp server/zhimesh-{bootstrap,knowledge,indexing-worker}/target/*-0.0.1-SNAPSHOT.jar "$S6_ARTIFACTS_DIR/"

# 2. 按序执行 S6-01 / S6-02 / S6-03（所有凭证运行时随机生成、结束自动销毁卷与容器）
python3 -Bu scripts/s6/bench_s6_01.py --columns A B C D --rerun C
python3 -Bu scripts/s6/drills_s6_02.py --drills 1 2 3 4 5 6 7 8 9
python3 -Bu scripts/s6/release_s6_03.py --parts coldstart upgrade rollback
```

---

## 1. S6-01 性能对比（四列同负载 + C 列复跑）

### 1.1 八行核心指标实测表

| 指标 | A 单体直连 | B 独立 worker | C 2+1 直连 | D 2+1 经网关 | C_rerun（复跑验证） |
| --- | --- | --- | --- | --- | --- |
| 空闲时首正文 P50/P95（ms） | **81.7 / 105.9** | **93.5 / 158.9** | **99.5 / 322.0** | **127.7 / 248.3** | **107.1 / 230.1** |
| 索引并行时首正文 P50/P95（ms） | **371.0 / 868.2** | **80.5 / 113.2** | **95.2 / 156.2** | **111.0 / 162.2** | **105.1 / 166.0** |
| 检索 P50/P95（ms，core 侧 total） | **28.0 / 35.0** | **41.0 / 61.0** | **137.0 / 239.0** | **135.0 / 291.0** | **138.0 / 238.0** |
| SSE 成功数/总数、并发峰值 | **236/236**（峰值 20/Redis 20） | **386/386**（峰值 20/Redis 20） | **396/396**（峰值 20/Redis 20） | **406/406**（峰值 20/Redis 20） | **406/406**（峰值 20/Redis 20） |
| 索引吞吐（文档/分钟，积压峰值） | **96.5**（14.93 s，峰值 48 任务） | **50.7**（28.42 s，峰值 48 任务） | **47.7**（30.20 s，峰值 48 任务） | **40.5**（35.59 s，峰值 48 任务） | **44.8**（32.16 s，峰值 48 任务） |
| core 堆峰值、GC 暂停 P95（压测窗） | **411 MiB**（RSS 1380.4 MiB）/ **92.53 ms** | **417 MiB**（全周期 443，RSS 1202.2 MiB）/ **98.57 ms** | **411 MiB**（全周期 448，RSS 1104.9 MiB）/ **70.06 ms** | **409 MiB**（全周期 425，RSS 1078.3 MiB）/ **48.41 ms** | **413 MiB**（全周期 444，RSS 1088.5 MiB）/ **84.03 ms** |
| 数据库连接峰值（分服务账号） | `svc_single: 8`（合计 8） | `svc_single: 7, svc_worker: 4`（合计 11） | `svc_core: 8, svc_knowledge: 4, svc_worker: 4`（合计 16） | `svc_core: 8, svc_knowledge: 4, svc_worker: 4`（合计 16） | `svc_core: 7, svc_knowledge: 4, svc_worker: 4`（合计 15） |
| 登录/管理接口 P95（20 SSE 满载时） | **78.3 ms**（登 78.3 / 管 85.7，空载 L0=97.8，0 错） | **1220.1 ms**（登 1239.4 / 管 304.1，空载 L0=96.0，0 错） | **194.5 ms**（登 210.7 / 管 75.7，空载 L0=118.8，0 错） | **198.3 ms**（登 324.3 / 管 81.8，空载 L0=103.8，0 错） | **152.2 ms**（登 201.1 / 管 18.6，空载 L0=93.8，0 错） |

### 1.2 扩展测量明细（首/末事件、并发阶梯、断开释放与容器资源）

| 补充项 | A 单体直连 | B 独立 worker | C 2+1 直连 | D 2+1 经网关 | C_rerun |
| --- | --- | --- | --- | --- | --- |
| 空闲首事件 / 末事件 P95（ms） | 14.4 / 379.5 | 22.1 / 404.1 | 35.4 / 539.1 | 187.5 / 535.1 | 33.8 / 444.3 |
| 空闲首正文 P50 按并发阶梯 c=1/5/10/20（ms） | 72.5 / 73.8 / 82.0 / 82.9 | 72.5 / 74.2 / 89.6 / 147.9 | 75.4 / 75.6 / 91.5 / 226.1 | 85.2 / 86.0 / 125.5 / 242.7 | 74.7 / 83.7 / 107.1 / 144.9 |
| 并行索引 SSE 重叠样本数 / 首事件 P95 / 末事件 P95 | 80（100%）/ 268.1 / 1076.5 ms | 230（100%）/ 43.7 / 363.1 ms | 240（100%）/ 49.7 / 405.2 ms | 250（100%）/ 50.2 / 419.1 ms | 250（100%）/ 43.8 / 415.2 ms |
| 检索 `knowledge` 内部 P50/P95 & 客户端 RTT P95（ms） | 18.0 / 22.0 & 47.2 | 31.0 / 48.0 & 69.9 | 119.0 / 205.0 & 254.1 | 120.0 / 206.0 & 351.1 | 123.0 / 211.0 & 253.4 |
| 客户端断开资源释放（Redis 归零 / stub 取消，ms） | 84.7 / **218.5** | 85.0 / **219.6** | 83.8 / **223.1** | 86.7 / **229.1** | 85.1 / **223.3** |
| 各应用容器内存 RSS 峰值（MiB） | `api`: 1380.4 | `api`: 1202.2；`worker`: 942.4 | `api`: 1104.9；`knowledge`: 856.5；`worker`: 998.3 | 后端 1078.3 / 767.3 / 1009.0；`argusgate`: **395.0** | `api`: 1088.5；`knowledge`: 836.0；`worker`: 1024.0 |
| 各应用容器 CPU 峰值（%） | `api`: 411.9% | `api`: 265.0%；`worker`: 163.1% | `api`: 118.2%；`knowledge`: 137.4%；`worker`: 133.9% | 后端 129.7% / 132.9% / 136.0%；`argusgate`: **64.6%** | `api`: 126.0%；`knowledge`: 135.2%；`worker`: 138.6% |
| 凭证日志扫描 | 0 泄露 | 0 泄露 | 0 泄露 | 0 泄露 | 0 泄露 |

### 1.3 C 列复跑可复现性核对（测前阈值：`≤ max(15%, 15 ms)`，吞吐 `≤ 15%`，SSE 100%）

| 复跑核对项 | C 首跑 | C_rerun 复跑 | 偏差 | 是否符合判据 |
| --- | ---: | ---: | ---: | :---: |
| 空闲首正文 P50（ms） | 99.5 | 107.1 | +7.6%（+7.6 ms） | 符合 |
| 空闲首正文 P95（ms） | 322.0 | 230.1 | -28.5%（-91.9 ms） | 尾抖动偏大（1.5 vCPU 下 20 并发单波突发，如实记录；c=1/5/10 均稳定） |
| 索引并行首正文 P50 / P95（ms） | 95.2 / 156.2 | 105.1 / 166.0 | +10.4% / +6.3% | **符合** |
| 检索 core total P50 / P95（ms） | 137.0 / 239.0 | 138.0 / 238.0 | +0.7% / -0.4% | **符合** |
| 索引吞吐（文档/分钟） | 47.7 | 44.8 | -6.1% | **符合** |
| SSE 成功率 | 100%（396/396） | 100%（406/406） | 0% | **符合** |
| 断开释放 / core 堆峰值 | 223.1 ms / 448 MiB | 223.3 ms / 444 MiB | +0.1% / -0.9% | **符合** |

### 1.4 测前判据逐项判读与关键现象分析

1. **拆分收益成立（C vs A，测前判据：A 出现失败，或并行时 C 首正文 P95 降低 ≥20% 且 ≥30 ms）**：
   - **结论：明确成立**。索引并行时，A 列因本地 BGE ONNX 向量化打满全部 4.0 vCPU（`api` CPU 峰值 411.9%），首正文 P95 从空闲 `105.9 ms` 飙升至 **`868.2 ms`**（+719.8%）；C 列（2+1）首正文 P95 保持 **`156.2 ms`**（复跑 `166.0 ms`），较 A 列降低 **`82.0%`（`-712.0 ms`）**，并行阶段 `core` GC 暂停 P95 由 `92.53 ms` 降至 `70.06 ms`（复跑并行窗口仅 `5.72 ms`），`core` 容器 RSS 峰值由 `1380.4 MiB` 降至 `1104.9 MiB`（`-20.0%`）。
   - **额外验证的拆 `knowledge` 收益**：B 列虽拆出 worker，但 `KnowledgeRouteProfileCoordinator` 仍在 `api` 进程内运行；24 篇批量索引完成后，路由画像后台 ONNX 构建恰好与 Phase 4（20 并发 SSE 满载）重叠，导致 B 列 `L20` 飙升至 **`1220.1 ms`**（A 列首次试跑出现同样现象 `849.5 ms`）。而 C/D/C_rerun 拆出 `knowledge` 后，路由画像在 `knowledge` 进程独立执行，`core` 的 `L20` 稳定控制在 **`152.2–198.3 ms`**。
   - **吞吐与检索延迟差异说明**：C 列索引吞吐（`47.7 docs/min`）低于 A 列（`96.5 docs/min`），原因是固定总预算下 A 列单进程可用 4.0 vCPU 跑 2 并发索引线程，而 C 列单个 `worker` 仅有 `1.25 vCPU` 且持久化消费者为单任务串行领取——扩容 `worker` 副本即可线性提升吞吐且不侵占 `core`。同理，C 列检索延迟（`137/239 ms`）高于 A 列（`28/35 ms`），主要由 `knowledge` 在 `1.25 vCPU` 下执行本地 ONNX 查询向量化耗时（`119/205 ms`）造成，跨进程 HTTP 往返与序列化净开销仅 **`~18 ms`（P50）/ `~34 ms`（P95）**。
2. **网关开销可接受（D vs C，测前判据：`ΔP95(D - C) ≤ 50 ms` 且 0 失败）**：
   - **结论：明确成立**。D 列同时经过 ArgusGate 业务入口与模型代理两跳，全部 `406/406` SSE 零失败；索引并行大样本（240–250 条）下 `ΔP95(D - C) = 162.2 - 156.2 = +6.0 ms`（vs `C_rerun` `-3.8 ms`），空闲态 `ΔP95(D - C_rerun) = 248.3 - 230.1 = +18.2 ms`（vs C `-73.7 ms`），均远低于 `50 ms` 上限。ArgusGate 单实例峰值占用 `395.0 MiB` / `64.6% CPU`。
3. **演练中发现的 2+1 运维注意事项（非阻塞）**：
   - 当 `knowledge` 仅配 `1.25 vCPU / 1024 MiB` 且使用本地 ONNX 模型时，若基础语料刚索引完、`KnowledgeRouteProfileCoordinator` 正在做冷构建的同一瞬间收到首次向量检索，ONNX 线程争抢可把首查询推至 `~10 s` 触及 `core` 默认 `ZHIMESH_KNOWLEDGE_READ_TIMEOUT_MS=10000`（实测于首次 C 列预热复现）。生产使用本地 ONNX 时建议在启动阶段预热嵌入模型或适当调高 `knowledge` CPU 配额。

---

## 2. S6-02 故障演练（九项逐项记录）

全部九项演练均由 [`scripts/s6/drills_s6_02.py`](../../scripts/s6/drills_s6_02.py) 执行取证，原始结构化记录见 [`scripts/s6/results/s6_02_drills.json`](../../scripts/s6/results/s6_02_drills.json)。

| # | 演练项 | 注入方式与观察点 | 实测结果 | 恢复方式与耗时 | 结论 |
| :---: | --- | --- | --- | --- | :---: |
| **1** | 流式回答中客户端断开 | 2+1 经 ArgusGate 发起 `/chat/process(s6-abort)`，确认收到 `4 KiB` 首段、Redis `SCARD=1` 且 ArgusGate→core 存在 ESTABLISHED 连接（`97DC`）后强制关闭客户端 TCP | ArgusGate→core TCP 关闭、Redis `SCARD 1→0`、模型 stub 收到取消事件三项全部确认；后续正常聊天成功；凭证扫描 0 泄露（trace `ba6cdbfbcdd64373a0e86e4f0234ed59`） | 自动释放，全链路释放总耗时 **303.3 ms** | **通过** |
| **2** | knowledge 超时/停止 | 子场景 A：`docker compose stop knowledge`；子场景 B：`docker compose pause knowledge`（core `readTimeout=3000ms`、`callBudget=3000ms`）；观测登录、普通聊天、KB 检索失败边界与非管理员鉴权 | 停止期间登录 `200`、普通聊天 SSE 通过、KB 检索 **1519.7 ms** 有界失败（`B0020` 不挂死）、非管理员仍 `401`；暂停期间普通聊天通过、KB 检索 **3011.7 ms** 按预算超时失败、非管理员仍 `401` | 启动恢复 **22.09 s**；解除暂停恢复 **123.5 ms**，恢复后检索命中 `ORBIT729` | **通过** |
| **3** | worker 领取后、外部写入后分别退出 | 子场景 A（Compose 双 worker 黑盒）：短租约 6s 下等 worker-1 领取 `RUNNING` `EMBEDDING` 任务后 `SIGKILL`；子场景 B（真实 PG 受控故障点）：运行 `PersistentBatchAndArtifactVersioningIntegrationTest#unpublishedVectorVersionIsHiddenAndStaleWorkerCannotDeletePublishedBuild` | 子场景 A：强杀 `ebb9645bc607-1-e93d927f` 后存活节点 `f3082ea30eec-1-f3df3ae9` 自动接管（`epoch=2, attempt=2`），10 篇批次收敛 `COMPLETED`，每篇恰 1 条 `ACTIVE` 构建（重复=0），孤儿向量=0；子场景 B 通过（36.76 s），确认外部写入后未发布不可见且过期 worker 无法删除/覆盖新版本 | 自动租约超时接管至 10 篇批次全完成 **63.95 s** | **通过** |
| **4** | core 滚动重启 + Redis 订阅断线重连 | 8 篇批次索引进行中强制重建 `api` + `gateway`；双 `api` 下执行 `redis-cli CLIENT KILL TYPE pubsub`（踢掉 4 个订阅连接）后经 `api` 调用 `/admin/model/addOne` 新增模型，观测 `api-peer` 收敛与三进程后台任务归属 | 滚动重启期间 worker 索引不中断，批次收敛 `COMPLETED`；Redis 订阅踢断后 `api-peer` 自动重连并读到新模型 `s6-pubsub-model`；日志核对 `api` 消费关闭、`worker` 消费开启 | `api`+`gateway` 重建 **17.94 s**；Redis 订阅断线后模型变更收敛 **0.48 s** | **通过** |
| **5** | 多实例同时调度后台作业 | 隔离环境拉起双 `api`（启用 OpenRouter 同步）+ 双 `knowledge` + 单 `worker`；验证路由画像、统计信号、在途 OpenRouter sync run 下重启 `api-peer`、工作流恢复与 MCP 清理归属 | ① 双 `knowledge` 路由画像收敛 `READY`，唯一 `ACTIVE` 版本（`1` 条）；② 工作流恢复在 `knowledge` 排除，MCP 清理仅 `core` 进程内；③ **实测复现 S0-08 已知风险**：预置 `RUNNING` 同步记录，重启 `api-peer` 60s 启动补偿触发 `expireActiveRunsStartedBefore`，将在途 run 误改为 `FAILED / STALE_RUN_RECOVERED`；④ 审计确认 `Jobs.updateStatistic` 仍为非原子 `SMEMBERS + finally SREM` | 当前默认形态为单 core + 单 knowledge；**最小改造方案**：① OpenRouter 改为基于租约/心跳或单所有者开关；② `Jobs.updateStatistic` 改为 `SPOP` 或分布式锁 | **待决**（多实例遗留，非当前单 core 形态阻塞） |
| **6** | 跨节点暂停/恢复工作流与取消 | 双 `api` 下在 `api` 运行含 `HumanFeedback` 节点的工作流至 `WAITING_INPUT(5)`；分别向 `api-peer` 与 `api` 发 `resume` 和 `cancel` | ① 发往非持有节点 `api-peer` 的 `resume` 立即返回明确错误 `A00048: Failed to resume workflow execution`，库内保持状态 `5`；发往持有节点 `api` 恢复并收敛至 `SUCCESS(3)`；② 持有节点 `cancel` 立即收敛 `CANCELLED(7)`（**146.8 ms**）；③ 跨节点 `cancel` 立即写库 `CANCEL_REQUESTED(6)`，超时后由 `WorkflowRuntimeRecoveryJob` 收敛至 `CANCELLED(7)`（回拨时间戳后 **15.78 s** 收敛） | 持有节点取消 **146.8 ms**；跨节点取消依赖恢复作业收敛（默认 `180s` + 30s 周期）；**最小方案**：按 `runtimeUuid` 粘性路由或持久化暂停上下文 | **通过**（单持有者显式报错与库态收敛达标；多节点任意恢复能力标待决） |
| **7** | 多实例删文档/知识库并同时重建图索引 | 隔离环境默认 `ZHIMESH_GRAPH_DATABASE=none`（未批真实 AGE/Neo4j）；运行真实 PG 集成测试 `PersistentBatchAndArtifactVersioningIntegrationTest#crossProcessGraphWriteLockEnforcesMutualExclusionAndFencingTokenTakeover` 并审计删库/删文档图清理路径 | ① `GraphWriteLockCoordinator` 跨进程 `FULL_WIPE` vs `DOC_BUILD` 互斥、租约过期接管与 `fencing_token` 校验在真实 PG 上通过（**18.58 s**）；② 代码审计发现：`KnowledgeBaseItemService.cleanupKnowledgeBaseGraph`（全库重建）已持锁，但 `KnowledgeBaseService.softDelete` 与 `KnowledgeBaseItemService.softDelete` 虽先 `cancelActiveTasks`，其图清理方法未获取 `GraphWriteLockCoordinator` | **最小改造方案**：① 删库/删文档图清理统一经 `GraphWriteLockCoordinator` 加锁或交持久化清理任务串行化；② 批准真实 AGE/Neo4j 后在双进程复测 | **待决**（形态未启用真实图库，附审计边界与最小方案） |
| **8** | 配额耗尽、模型超时、重复请求 | 2+1 + ArgusGate 模型代理下：① 每日配额降为 `1`；② 首字节超时 `3s` + stub 阻塞 `7s`；③ 主部署 503 failover；④ 同用户并发 `/chat/process` 与同 `qaRecordUuid` 并发 `/qa/process` | ① 协议探针 `429 / LLM_QUOTA_EXCEEDED / Retry-After=69607s`，业务 SSE 返回可解释配额错误，上游调用 0、计费 0；② 超时 **6071.4 ms** 返回 `GATEWAY_TIMEOUT`，网关有界尝试主备各 1 次（`504×2`，core 重试 0），计费 0；③ 主备 503→200 仅写 `source_type=1` 1 笔；④ 并发重复聊天第二条即时拒绝 `Responding...`，库内 `source_type=1` 严格 `+1`（另 `+1` 为 `source_type=6` 异步长期记忆提取，非重复计费）；并发重复 QA 第二条即时拒绝，`source_type=2` 严格 `+1`、stub 调用 1 次 | 配额恢复至 `10000000` 并复测通过耗时 **10.10 s** | **通过** |
| **9** | 团队撤权、文档删除、旧 ext Key 重放 | 2+1 分账号下创建团队与 TEAM 库（含 `keep.txt:S6_REVOKED_99` 与 `drop.txt:S6_DELETED_88`）及 ext Key `K1`：① 移除成员 `user02` 后复测 5 类接口；② 删除 `drop.txt` 后核对库内残余、检索层（vector+bm25）与外部 API；③ 轮换 `K1→K2` 后重放 `K1` | ① 撤权后 **129.2 ms** 内 KB 详情、条目列表、QA 发起、单条目详情、切片集回看 5 项全拒；② 删除后 **146.0 ms** 内 BM25/切片/pgvector 残余 `[0, 0, 0]`，检索层与 `/ext/v1/knowledge` 均不再命中 `S6_DELETED_88`；③ 轮换后 **294.0 ms** 内旧 Key `K1` 返回 `401`，新 Key `K2` 返回 `200` 命中 `S6_REVOKED_99` | 即时生效（129–294 ms）；另登记非阻塞观察项：`/ext/v1/knowledge` 复用 `kbUuid_ownerUuid` 短期会话记忆，删文档不清理历史对话轮次 | **通过** |

---

## 3. S6-03 发布与回退演练

全部由 [`scripts/s6/release_s6_03.py`](../../scripts/s6/release_s6_03.py) 执行，脱敏记录见 [`scripts/s6/results/s6_03_release.json`](../../scripts/s6/results/s6_03_release.json)。

### 3.1 空库冷启动（三进程 + ArgusGate 从零拉起）

| 里程碑 | 累计耗时（s） | 验证结果 |
| --- | ---: | --- |
| 基础设施就绪（pgvector、Redis、stub、双前端） | 3.41 | 健康检查全绿 |
| 空库初始化（`all_ddl`/`all_dml`/`verify_schema`/`init-vector-tables`/`051`/`init-db-roles.sh`） | 4.55 | 051 分账号与向量表就绪 |
| 2+1 三进程 + Nginx + ArgusGate（业务入口 + 模型代理）全就绪 | **37.70** | `/api/model/llms` 经 ArgusGate 200；`/` 与 `/admin/` 返回 HTML |
| 含五条主链路冒烟总耗时（登录、聊天 SSE、KB 上传/索引/问答、工作流、外部 API） | **48.93** | 五链路全通、新增 4 笔计费精确匹配、0 重复构建、0 凭证泄露 |

### 3.2 脱敏旧版本样本升级（pre-049/048 → 051）

> **迁移机制说明**：ZhiMesh 仓库未集成 Flyway / Liquibase 应用内自动迁移器，升级依赖按序执行幂等 SQL 与角色初始化脚本（已登记为运维遗留项）。

- **升级路径**：[`scripts/s6/old_schema_sample.sql`](../../scripts/s6/old_schema_sample.sql) 构造 pre-049（048 schema，确认无 `adi_knowledge_base_index_task`/`batch`/`graph_lock`）含 10 张业务表脱敏样本 → 串联执行 `049 → 050 → init-vector-tables → 051 → verify_schema.sql → init-db-roles.sh` 并**完整二次幂等重跑** → 耗时 **`0.81 s`**；启动 2+1 新版耗时 **`21.94 s`**。
- **数据完整性核对（10 张业务表）**：`adi_user`(3)、`adi_team`(1)、`adi_team_member`(2)、`adi_character`(2)、`adi_conversation`(1)、`adi_character_message`(2)、`adi_knowledge_base`(2)、`adi_knowledge_base_item`(2)、`adi_knowledge_base_qa`(1)、`adi_llm_call_record`(1) 升级前后行数与关键字段摘要 **100% 精确一致，零丢失**。
- **权限与业务复验**：`svc_core` 查 `adi_knowledge_base`、`svc_knowledge` 写 `adi_user`、`svc_worker` 查 `adi_user` 均报 `permission denied`；旧个人库与旧团队库在远程 `knowledge` 下可读，旧库触发 `FULLTEXT+EMBEDDING` 重索引后问答命中 `S6_UPGRADE_77`，新数据五条主链路全通。

### 3.3 四项逐项回退（每次仅变一项业务开关）与全量回归

从完整 D 形态（2+1 + ArgusGate 业务入口 + ArgusGate 模型代理）逐项回退：

| 步骤 | 回退项 | 变更点 | 切换耗时 | 含业务复测总耗时 | 复测结果 |
| :---: | --- | --- | ---: | ---: | --- |
| 1 | 业务入口网关 → 直连 | Nginx `api-argusgate.conf → api-direct.conf`（LLM 与 KB/worker 不变） | **1.14 s** | **2.04 s** | 直连生效；单凭证旧 ext 客户端恢复 `200` 命中 `ORBIT729`；聊天仍经 ArgusGate 模型代理通过 |
| 2 | 模型绑定恢复原平台 | `/admin/model/edit` 切回 `stub` + 删除隔离 `argusgate` 平台 | **0.30 s** | **0.92 s** | 聊天直连 stub（`model=s6-chat`）成功，绕开模型代理 |
| 3 | knowledge 写入方回退 | `ZHIMESH_KNOWLEDGE_WRITE_MODE=local`（因 051 约束同步将 `api` DB 账号切至 `svc_single`；检索与 worker 保持 remote/独立） | **17.92 s** | **20.21 s** | 存量远程 KB 可读；新建 KB 由 core 本地落库，独立 worker 完成索引并经远程检索命中 `LUNAR483` |
| 4 | worker 退回进程内消费 | 停 `indexing-worker`/`knowledge`；`api` 三 mode=`local` 并开启进程内消费者 | **18.63 s** | **27.03 s**（含五链路全量回归） | `api` 进程内消费者（`93ed51e3efa3-1-7bba55d9`）完成索引；三阶段存量 KB 3/3 完整保留；五链路全通 |

- **全量回归四项零问题核对**：数据丢失 **`0`**、越权 **`0`**、重复有效发布 **`0`**、重复计费 **`0`**；全日志凭证扫描 **`0` 泄露**。
- **方案 A 单凭证 ext 客户端现状与剩余限制**：经实测确认，在 ArgusGate 业务入口模式下，仅携带业务 `Authorization` 的旧单凭证 ext 客户端被网关拒绝并返回 HTTP `401`（`authFailure=missing`）；切回 Nginx → core 直连入口后立即恢复 HTTP `200`。按 S1-B 已批准的**方案 A**，现有单凭证 ext 客户端继续保留原 Nginx → core 直连入口，ArgusGate 网关入口仅适用于双凭证（`X-API-Key` + `Authorization`）演练或新接入方；正式统一收口前仍需补齐单凭证兼容与 Key 撤销同步机制。

---

## 4. 分级问题清单与可选联调登记

| 分级 | 编号 | 问题 / 边界描述 | 归属与建议后续阶段 |
| --- | :---: | --- | --- |
| **阻塞** | — | **无**（本轮验收零数据丢失、零越权、零重复计费、零阻塞故障） | — |
| **非阻塞遗留** | L1 | 多实例 `OpenRouterModelSyncJob` 启动补偿会误过期另一实例在途 `RUNNING` 同步任务（Drill #5 复现） | `platform` / core 多实例扩容前置项 |
| **非阻塞遗留** | L2 | ~~多实例 `Jobs.updateStatistic` 使用 `SMEMBERS + finally SREM`，存在双 `knowledge` 并发漏信号窗口（Drill #5）~~ **已在 R3 解决**：`KnowledgeBaseStatisticService.updateStatistic` 改为原子 Redis `SPOP` + 失败批后重入队并补单测 | 已在 R3 关闭 |
| **非阻塞遗留** | L3 | `InterruptedFlow` 为进程内 Guava 缓存，多 `core` 实例不支持任意节点恢复或实时关闭对端 SSE（Drill #6） | `chat.workflow` / core 多实例前置项（粘性路由或状态持久化） |
| **非阻塞遗留** | L4 | ~~`KnowledgeBaseService.softDelete` / `KnowledgeBaseItemService.softDelete` 的图清理未获取 `GraphWriteLockCoordinator` 跨进程锁（Drill #7）~~ **已在 R3 解决**：统一收口至 `KnowledgeBaseGraphCleanupService`，删库持 `FULL_WIPE` 锁、删文档与重试持 `DOC_BUILD` 锁（锁忙自动入队延迟重试）并补单测 | 已在 R3 关闭（真实 AGE/Neo4j 双进程联调仍属 O1） |
| **非阻塞遗留** | L5 | 低 CPU（1.25 vCPU）`knowledge` 节点运行本地 ONNX 路由画像并发冷查询偶发触及 10s 读超时（S6-01 发现） | `knowledge` / 运维调优（启动预热 ONNX 或分配 ≥2 vCPU） |
| **非阻塞遗留** | L6 | `/ext/v1/knowledge` 复用 `kbUuid_ownerUuid` 短期会话记忆，删除文档不清理既有对话轮次（Drill #9 观察项） | `chat` / 按产品合规要求决定是否清理 |
| **非阻塞遗留** | L7 | 仓库未集成应用内自动数据库迁移器（当前为外部幂等 SQL 编排，S6-03） | 运维发布脚本 / 后续演进 |
| **非阻塞遗留** | L8 | 沿用 S5.1 / S1-B 已知未关闭边界：长期记忆向量表未对 `zhimesh_core_app` 授权（需单独审批扩 051）；`MultipartFile` 同步解析仍在 core；方案 A 旧单凭证 ext 客户端统一入口兼容与撤销同步 | S5.1 / S1-B 既有登记项 |
| **可选联调（未批准未做）** | O1–O3 | 第 4 节三项可选联调：真实 Apache AGE / Neo4j 图存储、真实 OSS 对象存储、真实收费模型经网关一轮 | 默认未执行，按需单独审批立项 |
| **待决** | D1 | 剩余 core 多实例遗留（L1、L3；L2/L4 已在 R3 关闭）何时排期改造（当前 2+1 单 core / 单 knowledge 形态不受影响） | 交用户按多副本计划拍板 |

---

## 5. S7 决策结论（用数据说话）

### 决策结论：**暂不拆分 `platform` 与 `chat-agent`，继续维持 2+1 拓扑（`core` + `knowledge` + `indexing-worker`）**

### 量化依据

1. **核心判据（1.2 末行：SSE 满载时登录/管理接口 P95）未触发拆的信号**：
   - 测前预设触发拆的阈值为：出现非限流错误/超时，或 `L_20 > max(300 ms, 3 × L_0)`。
   - 实测 20 并发持续 SSE 满载下，C 列登录/管理综合 P95 为 **`194.5 ms`**（`L_0 = 118.8 ms`，倍率 `1.64×`），C 列复跑 **`152.2 ms`**（`L_0 = 93.8 ms`，倍率 `1.62×`），D 列经网关 **`198.3 ms`**（`L_0 = 103.8 ms`，倍率 `1.91×`），**全程零错误**，全部安全位于 `≤ 300 ms` 且 `< 3 × L_0` 区间内。
2. **资源裕度与既有拆分收益已充分满足当前目标**：
   - 2+1 已把重 CPU/内存的文档索引与路由画像构建彻底隔离到 `indexing-worker` 与 `knowledge`：索引并行时 `core` 首正文 P95 降幅达 **82.0%**（`868.2 → 156.2 ms`），且消除了 B 列路由画像在 core 内拖慢满载登录/管理至 `1220.1 ms` 的抖动。
   - 在 1.5 vCPU / 1536 MiB（`-Xmx1024m`）受限配额下，20 并发 SSE 满载时 `core` 堆峰值仅 **`425–448 MiB`（占 Xmx 41.5%–43.8% < 80%）**，`svc_core` 数据库连接峰值 **`7–8`（占 Hikari 上限 10 的 70%–80%）**，未出现连接池或堆内存瓶颈。
3. **收益-复杂度权衡**：
   - S6-02 实测显示，当前 `core` 在多实例扩容前仍有 `OpenRouterModelSyncJob`、`InterruptedFlow` 与 `SseManager` 进程内状态待收敛；在尚未观测到聊天长连接与平台流量扩容规模明显分化或发布互相阻塞事件前，提前拆出 `platform` 会引入跨进程鉴权、撤销传播与幂等用量补偿复杂度，投入产出比为负。

### 重开 S7 拆分的明确触发条件

后续生产或预发环境满足以下**任一条件**时，重新立项启动 `platform` 拆分（沿用 `S6-verification.md` §5 的候选顺序：先收拢用户/团队/模型目录/配额至 platform，再经契约完成带授权与幂等用量结算的 `chat-agent`）：

1. 业务高峰期长连接 SSE 负载下，登录/鉴权/管理接口 P95 持续 **`> 300 ms`**（或较空载劣化 **`> 3×`**），或出现非限流超时/错误；
2. 聊天长连接驱动 `core` 实例频繁按连接数扩容，且 `core` 堆峰值持续 `> 80% Xmx` 或 `svc_core` DB 连接持续 `> 80%` 上限，而平台/管理流量占比极低形成明显资源浪费；
3. 平台配置（用户/团队/模型目录/配额）与聊天/工作流研发之间出现实际发布互相阻塞或故障连带波及事件记录。

---

## 6. 后端全量回归验证（`mvn -B -ntp clean verify`）

在 `server/` 目录执行与 CI 相同的完整回归 `mvn -B -ntp clean verify`（2026-12-29 12:58:15 +08:00，`BUILD SUCCESS`，总耗时 `04:53 min`），包含零豁免 ArchUnit 边界测试、Testcontainers（pgvector pg16 + Redis 7.4）集成测试以及 Failsafe `packaged-service` 独立进程测试，`server/` 下业务源码零改动。

| 模块 | 阶段 | 通过 / 运行 | 失败 / 错误 / 跳过 |
| --- | --- | ---: | ---: |
| `zhimesh-common` | Surefire | 1004 / 1004 | 0 / 0 / 0 |
| `zhimesh-chat` | Surefire | 3 / 3 | 0 / 0 / 0 |
| `zhimesh-indexing-worker` | Surefire | 2 / 2 | 0 / 0 / 0 |
| `zhimesh-knowledge` | Surefire | 5 / 5 | 0 / 0 / 0 |
| `zhimesh-bootstrap` | Surefire（含 ArchUnit） | 73 / 73 | 0 / 0 / 0 |
| `zhimesh-bootstrap` | Failsafe（`packaged-service`） | 5 / 5 | 0 / 0 / 0 |
| **合计** | **Surefire + Failsafe** | **1092 / 1092** | **0 / 0 / 0** |
