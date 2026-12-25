# R2 结构优化：kernel 瘦身与冻结桥接清零

## 背景

R1 已完成域分组与 ArchUnit 守边界，留下两处显式记录的欠账：

1. **kernel 依赖偏重**：`zhimesh-kernel` 53 个类，但 pom 挂着 spring-web、mybatis-plus、langchain4j-core、jsoup、postgresql 等重型依赖。原因是搬入的工具类用到了这些库（`MPPageUtil`、`BizPager`、`EntityRefreshUtil`、`BaseEntity`、`MemoryType`、`ZhiMeshConstant` 等）。任何模块依赖 kernel 都被动带上整串框架，kernel 名义是内核、实际是杂物间。
2. **冻结桥接白名单**：`ArchitectureBoundaryTest` 中两份存量跨域依赖白名单——`FROZEN_KNOWLEDGE_TO_CHAT` 5 个类（CompositeRag、EmbeddingRag、ContextualQueryRewriter、KnowledgeBaseService、EmbeddingUtil）、`FROZEN_CORE_TO_KNOWLEDGE` 15 个类（Jobs、Initializer、SearchKnowledgeTool、ToolContext、CharacterChatHelper、CharacterChatService、CharacterMessageRef*、CharacterMessageService、CharacterService、KnowledgeBaseQaRecordReferenceService、LocalAgentService、两个 Neo4j 记忆 embedding 服务、KnowledgeRetrievalNode）。规则禁止新增，但存量桥接还在，边界不是真干净。

目标：kernel 只留纯基础依赖；冻结白名单清零或每条剩余都有书面阻塞理由。完成后结构从“清晰”进到“干净”。

## 非目标

- 不改业务行为、接口、表结构、权限、mode 语义；不拆 platform 进程。
- 不为了清零白名单而改检索/记忆的业务语义；语义必须变的停下来报告（见停止点）。
- 不引入新框架；依赖只减不增（ArchUnit 已有除外）。

## 实施顺序

每步一个提交，每步结束 `cd server && mvn -B -ntp clean verify` 全绿才进下一步。

### K1 kernel 依赖审计

- 列出 kernel 每个类实际用到的外部库，产出“类 → 依赖”清单写入本文档末尾。
- 定 kernel 依赖白名单目标：JDK、lombok、commons-lang3、jackson 注解类轻量依赖可留；spring-web、mybatis-plus 全家桶、langchain4j、jsoup、postgresql 必须清出或逐项书面说明保留理由。

### K2 kernel 瘦身

- 用到重型库的工具类按归属迁回对应域（分页/MyBatis 相关归 platform 或 common 域包，HTML 解析归使用方域，记忆类型枚举归 chat 域等），kernel 只留纯基础类。
- `BaseEntity` 的 MyBatis 注解依赖单独决策：能用注解级轻量依赖解决就不带全家桶；不能则把 BaseEntity 迁出 kernel 并记录理由。
- 瘦身后 `mvn dependency:tree -pl zhimesh-kernel` 记录在文档，pom 依赖与 K1 白名单一致。

### K3 knowledge → chat 桥接清零（5 个类）

- 逐个分析 CompositeRag、EmbeddingRag、ContextualQueryRewriter、KnowledgeBaseService、EmbeddingUtil 依赖 chat 域的什么：共享类型上移 contract/kernel，行为依赖改经 Port 或回调接口反转。
- 每消掉一个，从白名单删一个；禁止把依赖藏到反射、字符串类名或新包绕过 ArchUnit。

### K4 core → knowledge 桥接清零（15 个类，按组推进）

- 记忆 embedding 组（CharacterMessageRef*、两个 Neo4j 记忆服务）：共享向量存储抽象上移 contract 或独立包，chat 不再直连 knowledge 实现。
- 工具组（SearchKnowledgeTool、ToolContext、KnowledgeRetrievalNode、LocalAgentService）：统一只经 KnowledgeRetrievalPort，删除对 knowledge 域类的直接引用。
- 聊天服务组（CharacterChatHelper、CharacterChatService、CharacterMessageService、CharacterService、KnowledgeBaseQaRecordReferenceService）：引用快照与 QA 记录走 contract DTO，来源回看走内部接口语义。
- 生命周期组（Jobs、Initializer）：统计与初始化中涉及知识库的部分改经 Port 或事件，不直连 knowledge 域。
- 每组一个提交，白名单同步删减；组内消不掉的写明阻塞点（缺什么契约、要改什么语义），不硬凑。

### K5 规则收紧与文档收口

- 白名单清零后，ArchUnit 规则去掉冻结例外，改为无条件禁止；未清零的，剩余每条在 ARCHITECTURE.md 登记阻塞理由与后续归属阶段。
- 更新 `docs/ARCHITECTURE.md`（kernel 依赖、边界规则现状）、AGENTS.md 如有涉及、`docs/tasks/README.md` 状态。

## 停止点（遇到先停，报告用户）

- 清桥接必须改变检索、记忆、QA 回看的业务语义或数据格式。
- kernel 瘦身需要改实体映射、SQL 或序列化格式。
- 出现循环依赖且 contract 接口解不开（记录环路清单）。
- clean verify 失败且与本次改动关系定位不清。

## 提交拆分

1. `docs: R2 kernel 依赖审计清单`
2. `refactor(kernel): 迁出重型依赖工具类，kernel 瘦身`
3. `refactor(boundary): 清除 knowledge 到 chat 冻结桥接`
4. `refactor(boundary): 清除 core 到 knowledge 冻结桥接（按组拆分多个提交）`
5. `test(architecture): 边界规则去掉冻结例外`
6. `docs: R2 收口与状态更新`

每个提交写明验证命令与通过数，PR 描述写清每步证据。分支 + PR 合并，不直接推 `main`。

## 验收标准

- [ ] kernel pom 依赖与 K1 白名单一致，spring-web/mybatis-plus/langchain4j/jsoup/postgresql 清出或逐项有书面保留理由；dependency:tree 记录入文档。
- [ ] 两份冻结白名单清零；未清零的每条有阻塞理由与后续归属，ArchUnit 规则与实际一致且禁止新增。
- [ ] 无反射/字符串类名等绕过 ArchUnit 的手法（grep 记录）。
- [ ] 每步 clean verify 全绿，最终通过数不低于 1089；默认 remote、分账号、契约版本行为不变，Compose 冷启动冒烟通过。
- [ ] ARCHITECTURE.md 与整理后实测一致。

## 回滚

每步独立提交，revert 单步即可；不涉及数据与配置迁移。K4 按组提交，任一组出问题只回滚该组，白名单恢复对应条目。
