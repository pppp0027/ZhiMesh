# R5 模型路由收口 ArgusGate、推理强度、多模态与语音清理及库表重构

状态：**设计方案与停止点 #1/#2 已确认，准备分阶段实施（仍不操作服务器数据库）**
已锁定决策（2027-01-02）：
1. 第 1 节库表结构设计已通过；前后端同步实现坚持**极简务实原则**（做减法、保持现有主要路由与基础字段命名稳定、避免过度设计与不必要重命名）。
2. 停止点 #2 决策为**方案 1**：生图模型（`image_gen`）一并收口至 ArgusGate `POST /v1/images/generations`，彻底清理 `DashScopeWanxService`、`SiliconflowImageModelService`、`TongyiwanxNode`、`wanx`/`siliconflow` 前端绘图分支，并**彻底卸载 `langchain4j-community-dashscope`（含 `dashscope-sdk`）与 `langchain4j-ollama`**。
前置：R4 上帝类拆分收口（`1132 / 1132` 通过，5 套件 21 条 ArchUnit 零豁免）、S1-C ArgusGate 模型代理隔离验收（ArgusGate 基线 `86c20dffbe80a6f6fe0a95cb6e84ed043a268b79`）、S6 联合验收完成。
跨仓库范围：
- **ArgusGate 仓库**（`R5-A`）：补齐统一模型路由的协议归一化（思考强度翻译与统一思考流、多模态图片、`/v1/models` 能力目录、embedding/rerank/image 端点）。
- **ZhiMesh 仓库**（`R5-B` ~ `R5-G`）：库表结构完善与去臃肿、语音全栈删除、清理各家直连与 OpenRouter 同步、GPT 风格思考强度全栈闭环、多模态图片与管理/用户端重塑。

执行约束（遵循 `AGENTS.md`）：
1. **先设计、后编码、最后迁服务器库**：当前**不清理也不操作任何服务器数据库**；先评审并锁定第 1 节库表设计与第 2 节 ArgusGate 契约，在本地/隔离环境完成全部代码、自动化测试与双路径迁移演练，整体确认无问题后再单独走第 5 节服务器数据迁移割接。
2. 动手实施每个子阶段前，须先列出拟修改文件清单、提交拆分与歧义点并经用户确认。
3. 严守 2+1 架构红线（`zhimesh-platform-core` 三进程共享、`051_split_service_db_roles.sql` 最小权限、21 条 ArchUnit 零豁免、Redis pub/sub 缓存失效、不引入真实密钥与收费模型测试调用）。

---

## 0. 背景、核心目标与边界

### 0.1 现存问题总览（代码实测证据）

| 痛点域 | 当前现状与根因 | 代表性代码位置 |
| --- | --- | --- |
| **模型平台与直连适配臃肿** | `adi_model_platform` 仅 1 个 `is_openai_api_compatible` 布尔列，初始化靠硬编码平台名分支（`deepseek`/`openai`/`dashscope`/`ollama`/`siliconflow`）且在 `AiModelInitializer` 与 `SyncChatModelRegistry` 双份维护；`api_key varchar(100)` 明文存库且管理接口明文返回给浏览器；缺平台总开关 `is_enable`；OpenRouter 自动同步（2 张表 + 10+ 类 + 定时任务）侵入业务库 | `server/db_migration/all_ddl.sql`、`AiModelInitializer.java`、`SyncChatModelRegistry.java`、`ModelPlatformController.java`、`common.platform.openrouter.*` |
| **用途与能力打架，识图模型不可见** | `adi_ai_model.type` 把 `vision` 当独立模型类型（DML 预置和 OpenRouter 同步均写 `vision`），但 `/model/llms` 只查 `type='text'`、前端 `setLLMs` 二次过滤 `type==='text'`、管理端下拉框无 `vision`，导致视觉模型在用户端消失；`ImageUtil` 用 `MimetypesFileTypeMap` 易误判 MIME 且不支持 OSS 读取 | `ModelController.java`、`OpenRouterEligibilityService.java`、`user-web/src/store/modules/app/index.ts`、`admin-web/src/utils/constants.ts`、`ImageUtil.java` |
| **思考模式三层割裂且跨平台失效** | `adi_ai_model` 叠 3 个级联布尔列（`is_reasoner`/`is_thinking_closable`/`is_default_close_thinking`），`adi_character` 残留废弃列 `is_enable_thinking` 且前端角色编辑页仍显示无效单选框；`OpenAiLLMService`（涵盖 OpenAI/OpenRouter/SiliconFlow/ArgusGate）既未设 `returnThinking/sendThinking` 又静默丢弃 `ENABLE_THINKING`，除 DeepSeek/DashScope 原生 SDK 外全部不生效 | `CharacterChatHelper.java`、`OpenAiLLMService.java`、`user-web/src/views/chat/components/Header/EditConvDetail.vue`、`047_model_default_close_thinking.sql` |
| **语音功能半死不活且极其臃肿** | TTS 已在后端下线但构造器仍强依赖 `tts_setting`（缺则抛错）；ASR/TTS 占用 22 个后端类、2 张管理页、4 个前端组件、`adi_character`/`adi_character_message` 6 个列、`all_dml.sql` 240+ 行音色 JSON，并把巨型 FFmpeg 包装依赖 `ws.schild:jave-all-deps` 打进 `zhimesh-platform-core` 与 `zhimesh-common` | `SysConfigController.java`、`AbstractLLMService.java`、`LocalFileUtil.java`、`admin-web/src/views/system/audio/*`、`user-web/src/components/AudioRecorder.vue` |
| **库表历史漂移与僵尸列** | `020_remove_logical_delete.sql` 已移除 `is_deleted` 且 `BaseEntity` 无此字段，但 `all_ddl.sql` 仍残留 61 处 `is_deleted` 列和索引；`adi_character` 残留 `understand_context_enable` 等永不读取的死列；模型引用在 ID 与 `(platform, model_name)` 间口径分裂 | `server/db_migration/all_ddl.sql`、`020_remove_logical_delete.sql`、`BaseEntity.java` |

### 0.2 本次目标

1. **完善目标库表设计**：一次性对齐 `all_ddl.sql`、增量迁移、`verify_schema.sql` 与 `051_split_service_db_roles.sql`，明确“结构定稿 → 隔离验证 → 服务器迁库”的严格分期。
2. **模型接入全面收口至 ArgusGate**：ZhiMesh 只通过统一的 ArgusGate 网关协议访问远端模型（聊天、向量、重排、可选生图），彻底清理直连厂商 SDK 与 OpenRouter 同步模块；同时定义 ArgusGate 侧必须补齐的协议归一化与模型目录能力。
3. **GPT 风格思考强度（`none / low / medium / high`）**：模型能力与强度配置结构化（协议值统一为 `none / low / medium / high`，前端“关闭”文案对应协议值 `none`），用户在聊天输入框按需切换思考强度，后端经 LangChain4j 1.14.1 原生 `reasoningEffort` + `returnThinking`/`sendThinking` 下发 ArgusGate，由网关翻译至各上游模型。
4. **多模态图片上传与模型选择闭环**：合并 `vision → chat`，以结构化 `capabilities` 驱动识图、思考、联网、工具调用等全部能力展示与校验，修复图片 MIME/OSS 传输缺陷，升级用户端与管理端选型与配置体验。
5. **彻底删除语音功能（ASR + TTS + 音频消息）**：前后端、数据库 Schema、种子数据与 `jave-all-deps` 依赖全栈清零。

### 0.3 明确非目标（防扩围）

- **不改变 2+1 进程拓扑与服务边界**：不拆 platform、不改 `KnowledgeRetrievalPort` / `KnowledgeWritePort` / `IndexingTaskPort` 契约、不改三个 `ZHIMESH_KNOWLEDGE_*_MODE` 默认值、不让服务间内部调用走 ArgusGate。
- **不在代码与隔离验收完成前动服务器数据库**：服务器库迁移与旧列/旧表物理清理单列为最终阶段 `R5-G`，须另行确认执行窗口。
- **本次不重构以下邻近历史表**（已纳入第 1.8 节后续治理登记，不与 R5 混做）：
  - `adi_knowledge_base`（42 列）与 `adi_knowledge_base_item`（29 列）字段收敛；
  - `adi_character_message_ref_*`（5 张溯源表）与 `adi_knowledge_base_qa*`（3 张独立问答表）合并；
  - `adi_character.kb_ids` / `mcp_ids` 逗号字符串拆独立关联表；
  - 全库表前缀 `adi_` 重命名。
- **测试不调用真实收费模型或真实 OSS**：全部单元、集成与隔离演练均基于 fake/stub 上游与 Testcontainers。

---

## 1. 目标库表结构设计（先定稿，暂不动服务器库）

> 本节为 R5 库表设计的唯一事实来源。所有变更必须按 `AGENTS.md` 同步四处：`server/db_migration/all_ddl.sql`、编号幂等迁移脚本（`053` / `054`）、Java 实体与 Mapper、`server/db_migration/verify_schema.sql`，并同步更新 `server/db_migration/051_split_service_db_roles.sql`。

### 1.1 修正 `all_ddl.sql` 历史漂移（与 `020` 严格对齐）

- 清理 `server/db_migration/all_ddl.sql` 中全部 61 处已由 `020_remove_logical_delete.sql` 移除的 `is_deleted` 列、注释以及 `WHERE is_deleted = false` 部分索引定义。
- 在 `verify_schema.sql` 增加断言：全库任何表不得存在 `is_deleted` 列，保证“空库执行 `all_ddl.sql`”与“旧库依次执行 `001~054`”的 Schema 100% 同构。

### 1.2 `adi_model_platform`：瘦身为「模型网关通道表」

收口到 ArgusGate 后，ZhiMesh 不再需要管理五花八门的厂商原生 SDK 协议，该表定位收敛为**网关通道凭证与连接配置**（生产通常仅 1 条 `argusgate` 记录；支持多通道用于灰度/租户隔离/隔离测试 stub，并支持管理端热更新 + Redis pub/sub 三进程同步）。

**目标 DDL：**

```sql
CREATE TABLE adi_model_platform
(
    id              bigserial primary key,
    name            varchar(64)   not null,
    title           varchar(100)  default ''                not null,
    base_url        varchar(255)  default ''                not null,
    api_key         varchar(512)  default ''                not null,
    is_enable       boolean       default true              not null,
    is_proxy_enable boolean       default false             not null,
    config          jsonb         default '{}'::jsonb       not null,
    remark          varchar(1000) default ''                not null,
    create_time     timestamp     default CURRENT_TIMESTAMP not null,
    update_time     timestamp     default CURRENT_TIMESTAMP not null,
    CONSTRAINT uk_model_platform_name UNIQUE (name),
    CONSTRAINT ck_model_platform_name_not_empty CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_model_platform_config_object CHECK (jsonb_typeof(config) = 'object')
);
```

**变更明细与约束：**
1. **新增 `uk_model_platform_name` 唯一约束**：此前表上无唯一索引，仅靠应用层防重。
2. **新增 `is_enable`**：一键停用/恢复整个网关通道（停用后其下模型对用户端与运行时全部不可选）。
3. **移除 `is_openai_api_compatible`**：所有远端模型通道统一走 ArgusGate OpenAI 兼容协议，不再区分原生厂商分支。
4. **安全加固 `api_key`**：扩容至 `varchar(512)`，强制经 `com.pppp.zhimesh.kernel.util.AesUtil`（密钥 `ZHIMESH_ENCRYPT_AES_KEY`，三进程均已注入）AES 加密存储；管理端 API 改为返回 `ModelPlatformDto`（含 `hasApiKey: boolean` 与掩码 `apiKeyMasked`，**永不回传明文**；编辑时 `apiKey` 为空/未传则保持原密文不变）。
5. **新增 `config jsonb`**：替代写死在 Java 代码里的 `"argusgate".equals(platform.getName())` 和 `application.yml` 中的 `platform-headers`，结构化声明通道行为，例如：
   ```json
   {
     "gateway_kind": "argusgate",
     "models_path": "/models",
     "max_retries": 0,
     "trace_child_prefix": "llm_",
     "timeout_seconds": 120,
     "custom_headers": {}
   }
   ```

### 1.3 `adi_ai_model`：彻底分离“端点类型”与“能力契约”

**目标 DDL：**

```sql
CREATE TABLE adi_ai_model
(
    id           bigserial primary key,
    platform_id  bigint        not null REFERENCES adi_model_platform (id),
    name         varchar(255)  not null,
    title        varchar(255)  default ''                not null,
    type         varchar(32)   default 'chat'            not null,
    capabilities jsonb         default '{}'::jsonb       not null,
    spec         jsonb         default '{}'::jsonb       not null,
    source       varchar(16)   default 'MANUAL'          not null,
    is_free      boolean       default false             not null,
    is_enable    boolean       default false             not null,
    sort_order   integer       default 0                 not null,
    remark       varchar(1000) default ''                not null,
    create_time  timestamp     default CURRENT_TIMESTAMP not null,
    update_time  timestamp     default CURRENT_TIMESTAMP not null,
    CONSTRAINT uk_ai_model_platform_id_name UNIQUE (platform_id, name),
    CONSTRAINT ck_ai_model_name_not_empty CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_ai_model_type CHECK (type IN ('chat', 'embedding', 'rerank', 'image_gen')),
    CONSTRAINT ck_ai_model_source CHECK (source IN ('MANUAL', 'GATEWAY_SYNC')),
    CONSTRAINT ck_ai_model_capabilities_object CHECK (jsonb_typeof(capabilities) = 'object'),
    CONSTRAINT ck_ai_model_spec_object CHECK (jsonb_typeof(spec) = 'object')
);

CREATE INDEX idx_ai_model_type_enable_sort
    ON adi_ai_model (type, is_enable, sort_order, id);
```

**旧列 → 新结构映射对照：**

| 旧列（`adi_ai_model`） | 处置 | 新位置 / 新语义 |
| --- | --- | --- |
| `platform varchar(45)` | **移除** | 改为 `platform_id bigint REFERENCES adi_model_platform(id)`（彻底消除字符串弱关联） |
| `type`（原 `text/vision/image/embedding/rerank/asr/tts`） | **收敛** | 仅 4 类：`chat`（合并 `text`+`vision`）、`embedding`、`rerank`、`image_gen`（原 `image`）；彻底删除 `vision`/`asr`/`tts` |
| `max_input_tokens` | **迁入 JSONB** | `capabilities.context_window`（同时补回 `capabilities.max_output_tokens`） |
| `input_types`（逗号串） | **迁入 JSONB** | `capabilities.input_modalities`（JSON 数组，如 `["text", "image"]`） |
| `response_format_types`（逗号串） | **迁入 JSONB** | `capabilities.structured_output`（JSON 数组，如 `["json_object", "json_schema"]`） |
| `is_support_web_search` | **迁入 JSONB** | `capabilities.web_search`（boolean） |
| `is_reasoner`、`is_thinking_closable`、`is_default_close_thinking` | **三合一重构** | `capabilities.thinking`（见下方强类型契约） |
| `properties`（混杂规格与 OpenRouter 状态） | **拆清** | 改名 `spec jsonb`，仅存端点专属规格（如 embedding `{"dimension": 1536}`，image_gen `{"max_images": 4, "sizes": [...]}`） |
| 无 | **新增** | `source`（`MANUAL`/`GATEWAY_SYNC`）、`sort_order`（列表展示优先级） |

**`capabilities jsonb` 强类型 Schema（Java 侧对应 `com.pppp.zhimesh.platform.model.ModelCapabilities` Record，带默认构造与校验）：**

```json
{
  "input_modalities": ["text", "image"],
  "output_modalities": ["text"],
  "context_window": 128000,
  "max_output_tokens": 16384,
  "tool_calling": true,
  "structured_output": ["json_object", "json_schema"],
  "web_search": false,
  "thinking": {
    "mode": "OPTIONAL",
    "supported_efforts": ["low", "medium", "high"],
    "default_effort": "none",
    "compatible_with_tools": true
  }
}
```

`thinking` 字段不变量（入库与同步时均须强校验）：
- `mode = "NONE"`：`supported_efforts` 必须为空 `[]`，`default_effort` 必须为 `"none"`。
- `mode = "ALWAYS_ON"`：`supported_efforts` 非空且为 `["low", "medium", "high"]` 的非空子集，`default_effort` 必须属于 `supported_efforts`（禁止 `"none"`）。
- `mode = "OPTIONAL"`：`supported_efforts` 非空且为 `["low", "medium", "high"]` 的非空子集，`default_effort` 必须属于 `["none"] ∪ supported_efforts`。
- `compatible_with_tools`：默认 `true`；仅当上游推理流与工具调用不兼容时置 `false`（由 ArgusGate 目录或管理员声明，取代代码里写死的平台名特判）。

### 1.4 场景默认模型路由（`adi_sys_config`）

取代当前 `LLMContext.getFirstEnableAndFree()` 依赖数据库未排序首行的黑盒回退：
- `adi_sys_config.value` 由 `varchar(1000)` 扩为 `text`。
- 新增系统配置项 `default_models`（走现有 Redis pub/sub 缓存失效，不新增表）：
  ```json
  {
    "chat_model_id": 1,
    "kb_ingest_model_id": 2,
    "intent_router_model_id": 2,
    "rerank_model_id": 3,
    "image_gen_model_id": 4
  }
  ```
- 删除 `adi_sys_config` 中的 `asr_setting`、`tts_setting`，同时清理 `ZhiMeshConstant.SysConfigKey` 里早已废弃的 `deepseek_setting` / `openai_setting` / `dashscope_setting` / `ollama_setting` / `siliconflow_setting`。

### 1.5 对话、角色与调用记录表瘦身

| 表名 | 删除列 | 新增/调整列 | 说明 |
| --- | --- | --- | --- |
| `adi_character` | `understand_context_enable`、`is_enable_thinking`、`answer_content_type`、`is_autoplay_answer`、`audio_config`（共删 5 列，20 → 15 列） | 无 | 彻底清理已下线的上下文开关、角色级思考假开关与语音配置 |
| `adi_character_message` | `content_type`、`audio_uuid`、`audio_duration`（共删 3 列） | 新增 `reasoning_effort varchar(16) default '' not null`（带 `CHECK (reasoning_effort IN ('', 'none', 'low', 'medium', 'high'))`） | 消息均为文本（可带图片附件），记录本轮助手回答实际生效的思考强度（`""`/`none`/`low`/`medium`/`high`） |
| `adi_llm_call_record` | 无 | 新增 `ai_model_id bigint default 0 not null`、`reasoning_effort varchar(16) default '' not null`（带 `CHECK` 约束）、`reasoning_tokens integer default 0 not null` | 兼顾 `ai_model_id` 关联与 `(model_platform, model_name)` 历史审计快照，支持思考 token 计量对账 |

### 1.6 计划下线的整表清单

| 表名 | 所属服务（051） | 下线原因 | 下线前提 |
| --- | --- | --- | --- |
| `adi_openrouter_sync_run` | `core` | OpenRouter 同步全套下沉至 ArgusGate | R5-C 移除全部 OpenRouter 同步代码 |
| `adi_openrouter_model_state` | `core` | 同上 | 同上 |
| `adi_conversation_backfill` | `core` | 旧版单角色无会话的一次性历史回填表 | 服务器迁库前核对无 `status IN ('PENDING','RUNNING','FAILED')` 记录且旧回填逻辑已移除（见停止点 #3） |

### 1.7 DB 角色权限（`051`）与 Schema 校验同步清单

- **`051_split_service_db_roles.sql`**：
  - `zhimesh_core_app` 列表移除已下线的 `adi_openrouter_model_state`、`adi_openrouter_sync_run`（及确认下线后的 `adi_conversation_backfill`）。
  - `zhimesh_knowledge_app` 与 `zhimesh_worker_app` 维持对 `adi_ai_model`、`adi_model_platform`、`adi_sys_config` 的**只读 SELECT** 权限，不新增任何写权限。
- **`verify_schema.sql`**：
  - 校验 `adi_ai_model` 必须存在 `platform_id`/`capabilities`/`spec`/`source`/`sort_order`，不得存在旧列（`platform`/`input_types`/`response_format_types`/`is_reasoner`/`is_thinking_closable`/`is_default_close_thinking`/`is_support_web_search`/`max_input_tokens`/`properties`）；
  - 校验 `adi_model_platform` 必须存在 `is_enable`/`config` 与 `uk_model_platform_name`，不得存在 `is_openai_api_compatible`；
  - 校验 `adi_character`、`adi_character_message` 不得存在已删语音与死列，存在 `reasoning_effort`；
  - 校验全库 0 张表含 `is_deleted` 列；
  - 校验 `adi_openrouter_*` 表不存在（在 `054` 清理迁移后生效）。

### 1.8 全库其余臃肿项登记（本次不改，留作后续独立评估）

| 表 / 现象 | 现状描述 | 暂缓理由 |
| --- | --- | --- |
| `adi_knowledge_base`（42 列）与 `adi_knowledge_base_item`（29 列） | 切分/检索/路由画像/索引状态大量平铺列 | 位于 `knowledge` / `worker` 跨进程核心链路，改动影响面大、与本次模型路由主题正交 |
| `adi_character_message_ref_*`（5 张）与 `adi_knowledge_base_qa*`（3 张） | 溯源表碎片化且与旧版独立 KB 问答并存 | 独立问答入口仍有前端与外部调用使用，需单独产品决策 |
| `adi_character.kb_ids` / `mcp_ids` | `varchar(1000)` 逗号拼 ID | 属角色绑定存储优化，可单独做无感迁移 |
| `adi_user_day_cost.day` / `adi_agent_pending_checkpoint.created_at` | `integer` 日期、时间列命名不统一 | 历史兼容面广，收益低 |
| 全库 `adi_` 前缀 | 沿用早期开源项目表前缀 | 重命名破坏面极大、零业务收益 |

### 1.9 迁移脚本双阶段策略（保护存量服务器数据）

为落实“先完善库表设计、本地验证无误后再迁服务器数据”，数据库迁移拆为两份幂等脚本：
- **`053_r5_model_gateway_and_capabilities_expand.sql`（扩展 + 回填，不删旧数据）**：
  - 扩展 `adi_model_platform`（`is_enable`、`config`、`api_key` 扩容至 512、唯一索引）与 `adi_ai_model`（`platform_id`、`capabilities`、`spec`、`source`、`sort_order`）；
  - 自动按旧列回填 `platform_id`、将 `type='vision'` 归并为 `'chat'` 并合并旧能力字段到 `capabilities jsonb`（`is_reasoner`/`is_thinking_closable`/`is_default_close_thinking` 精确映射为 `thinking.{mode, supported_efforts, default_effort}`）；
  - 扩展 `adi_sys_config.value` 为 `text`、为 `adi_character_message` / `adi_llm_call_record` 补齐 `reasoning_effort` / `reasoning_tokens` / `ai_model_id`。
- **`054_r5_drop_legacy_model_voice_and_openrouter.sql`（收缩与物理清理，验证通过后执行）**：
  - 删除 `adi_ai_model` 旧散列与 `asr`/`tts` 行、删除 `adi_model_platform.is_openai_api_compatible`；
  - 删除 `adi_character` 5 个死/语音列、`adi_character_message` 3 个语音列、`adi_sys_config` 语音键；
  - `DROP TABLE IF EXISTS adi_openrouter_model_state, adi_openrouter_sync_run`（及确认后的 `adi_conversation_backfill`）；
  - `all_ddl.sql` 直接体现 `054` 之后的终态干净结构。

> 注：`adi_model_platform.api_key` 从明文升级为 AES 密文无法在纯 SQL 中安全完成（遵循密钥不进 SQL 规范），由独立的幂等运维命令 / Java 迁移工具（读取环境变量 `ZHIMESH_ENCRYPT_AES_KEY`，对未加密行加前缀标记如 `enc:v1:` 后加密回写）在割接阶段执行。

---

## 2. ArgusGate 侧完善规范（`R5-A`，ArgusGate 仓库独立交付）

> ArgusGate 在独立仓库实施与评审，完成后固定提交号并回填本节。ZhiMesh 侧 `R5-C` / `R5-D` 按以下契约并行开发与 stub 联调。

### 2.1 `POST /v1/chat/completions` 协议归一化

1. **统一推理强度输入（`reasoning_effort`）**：
   - 请求体接收标准字段 `reasoning_effort`，合法值：`"none"` | `"low"` | `"medium"` | `"high"`（省略时按部署默认策略处理）。
   - ArgusGate 按上游部署类型完成翻译，业务方不再关心厂商差异：

| 上游类型 | `reasoning_effort = "none"` | `reasoning_effort = "low" / "medium" / "high"` | 说明 |
| --- | --- | --- | --- |
| **OpenAI (GPT-5 / o3 / o4-mini)** | 透传 `"none"`（不支援 `"none"` 的旧推理模型按模型策略剥离或报错） | 透传 `"low"` / `"medium"` / `"high"` | 标准 OpenAI 参数 |
| **DeepSeek** | `{"thinking": {"type": "disabled"}}` | `{"thinking": {"type": "enabled"}}` | 若上游模型为强制推理（如 R1）且不可关，忽略或返回明确错误；多轮工具调用时正确回传 `reasoning_content` |
| **DashScope (compatible-mode)** | `{"enable_thinking": false}` | `{"enable_thinking": true, "thinking_budget": <low/med/high 配置预算>}` | 预算档位在网关部署配置中可调 |
| **Anthropic / Claude** | 关闭 thinking（不发或 `{"type": "disabled"}`） | `{"thinking": {"type": "enabled", "budget_tokens": <档位预算>}}` 或 `effort` | 自动保障 `max_tokens > budget_tokens` |
| **Google Gemini** | `thinking_budget = 0`（可关闭模型） | 映射对应 `thinking_level` / `thinking_budget` | 遵循各代 Gemini 能力声明 |
| **OpenRouter** | `{"reasoning": {"enabled": false}}` | `{"reasoning": {"effort": "low"|"medium"|"high"}}` | 统一屏蔽上游变体差异 |
| **Ollama / vLLM** | `{"think": false}` / `chat_template_kwargs` | `{"think": true}` | 按部署适配模板配置 |

2. **统一思考流与多轮回传**：
   - 流式 SSE：统一将上游思考增量（`delta.reasoning_content`、`delta.reasoning`、Anthropic `thinking_delta`、Gemini thought parts）归一输出为标准 **`choices[0].delta.reasoning_content`**。
   - 阻塞响应：统一输出为 **`choices[0].message.reasoning_content`**。
   - 多轮工具调用：当客户端消息历史中的 assistant 消息携带 `reasoning_content`（LangChain4j `sendThinking(true)`）时，ArgusGate 按上游协议透传或转换（不支持该字段的上游则静默剥离，绝不导致上游 400）。
3. **多模态图片输入**：
   - 透传/转换标准 OpenAI `messages[].content` 中的 `{"type": "image_url", "image_url": {"url": "data:image/...;base64,..."}}` 至各多模态上游，校验上游部署支持 `image` 模态，不支持时返回统一 `400 INVALID_CAPABILITY` 规范错误体。
4. **流式 Usage 与思考 Token 计量**：
   - `stream_options.include_usage=true` 时，末帧补齐 `usage.prompt_tokens`、`usage.completion_tokens`，并在上游提供时透传 `usage.completion_tokens_details.reasoning_tokens`；成本记录同步入账。

### 2.2 `GET /v1/models` 逻辑模型目录与能力元数据（核心新增）

供 ZhiMesh 管理端一键拉取和同步，避免在网关和业务端手工维护两套能力表：

- **鉴权**：沿用该业务 Key 的 `Authorization: Bearer <gateway_key>`，仅返回当前 Key 被授权路由的逻辑模型。
- **响应契约**（完全兼容 OpenAI `/v1/models` 结构，扩展 `zhimesh` / `capabilities` 字段）：
  ```json
  {
    "object": "list",
    "data": [
      {
        "id": "gpt-5.4-mini",
        "object": "model",
        "owned_by": "openai",
        "display_name": "GPT-5.4 Mini",
        "model_type": "chat",
        "status": "healthy",
        "capabilities": {
          "input_modalities": ["text", "image"],
          "output_modalities": ["text"],
          "context_window": 272000,
          "max_output_tokens": 16384,
          "tool_calling": true,
          "structured_output": ["json_object", "json_schema"],
          "web_search": false,
          "thinking": {
            "mode": "OPTIONAL",
            "supported_efforts": ["low", "medium", "high"],
            "default_effort": "none",
            "compatible_with_tools": true
          }
        },
        "spec": {}
      },
      {
        "id": "text-embedding-3-small",
        "object": "model",
        "owned_by": "openai",
        "display_name": "Embedding Small",
        "model_type": "embedding",
        "status": "healthy",
        "capabilities": {
          "input_modalities": ["text"],
          "context_window": 8191
        },
        "spec": { "dimension": 1536 }
      }
    ]
  }
  ```

### 2.3 非聊天端点统一路由

- `POST /v1/embeddings`：统一代理远端向量模型，纳入追踪（`X-Trace-Id`）、故障转移、限流与计量。
- `POST /v1/rerank`：统一代理重排模型（如 BGE / Jina / Cohere / DashScope rerank），对外保持标准 `{model, query, documents, top_n}` → `{results: [{index, relevance_score}]}` 契约。
- `POST /v1/images/generations`（生图模型，**已确定纳入本次 R5 同步收口**）：对外保持标准 OpenAI Images API 契约（`model`/`prompt`/`n`/`size`/`quality`/`response_format`），网关内部翻译至上游生图供应商（OpenAI / 通义万相 / SiliconFlow 等），统一返回标准 URL 或 `b64_json` 列表，纳入追踪与计量。

### 2.4 可观测与容错契约延续

- 沿用 S1-C 已验证契约：`X-Trace-Id` 接受 `llm_<callId>`（≤64 字符）、生成前 5xx 主备切换、429 返回 `{"error":{"code":"LLM_QUOTA_EXCEEDED",...}}`、SSE 客户端断开即时取消上游。

### 2.5 ZhiMesh 专属 ArgusGate 路由配置与 Nacos 清单（保留在 ZhiMesh 仓维护）

> ArgusGate 仓库只维护通用网关能力与通用示例配置；ZhiMesh 专属的路由 ID、API Key 授权范围、配额上限、Nacos 动态配置骨架以及多模态大请求体配置统一保留在 ZhiMesh 仓库内维护。

- **YAML 启动配置模板**：见 [docker/argusgate/application-r5.yml](../../docker/argusgate/application-r5.yml)（与 `application-s1b.yml` / `application-s1c.yml` / `application-s6.yml` 同目录管理）。
- **ZhiMesh 模型路由清单**（同时适用于 ArgusGate Nacos / Config Center `schemaVersion: 1` 动态发布；`argusgate.llm.providers` 仅放启动配置与环境变量，绝不进 Nacos）：

| 路由 ID | 路径与方法 | 目标类型 | `max-request-size-bytes` | ZhiMesh 消费方 | 备注 |
| --- | --- | --- | --- | --- | --- |
| `zhimesh-llm-models` | `GET /v1/models` | `llm-catalog: true` | — | `GatewayCatalogSyncService`（管理端测试连接与一键同步） | 仅返回 `zhimesh-app` 授权交集模型 |
| `zhimesh-llm-chat` | `POST /v1/chat/completions` | `llm`（`model-type: chat`） | `23068672`（22 MiB） | `GatewayLlmService`、`SyncChatModelHandle`（聊天/工作流/记忆/构图） | 覆盖多模态 Base64 图片载荷，透传 `X-Trace-Id: llm_<callId>` |
| `zhimesh-llm-embeddings` | `POST /v1/embeddings` | `llm`（`model-type: embedding`） | 默认或按批大小显式配置 | `GatewayClientFactory.buildEmbeddingModel`（`knowledge` / `indexing-worker`） | 远端向量切片与查询 |
| `zhimesh-llm-rerank` | `POST /v1/rerank` | `llm`（`model-type: rerank`） | 默认或按候选数显式配置 | `BgeReranker`（`knowledge` / `core`） | 统一 `{model, query, documents, top_n}` 契约 |
| `zhimesh-llm-images` | `POST /v1/images/generations` | `llm`（`model-type: image_gen`） | — | `GatewayImageService`（聊天绘图页与通用生图工作流节点） | 配额按每日生图张数计量 |

- **Nacos / Config Center 动态配置 JSON 骨架（`schemaVersion: 1`）**：
  ```json
  {
    "schemaVersion": 1,
    "routes": [
      { "route-id": "zhimesh-llm-models", "path-pattern": "/v1/models", "methods": ["GET"], "auth-policy": "API_KEY", "llm-catalog": true },
      { "route-id": "zhimesh-llm-chat", "path-pattern": "/v1/chat/completions", "methods": ["POST"], "auth-policy": "API_KEY", "max-request-size-bytes": 23068672, "llm": { "models": [ /* model-type: chat */ ] } },
      { "route-id": "zhimesh-llm-embeddings", "path-pattern": "/v1/embeddings", "methods": ["POST"], "auth-policy": "API_KEY", "llm": { "models": [ /* model-type: embedding */ ] } },
      { "route-id": "zhimesh-llm-rerank", "path-pattern": "/v1/rerank", "methods": ["POST"], "auth-policy": "API_KEY", "llm": { "models": [ /* model-type: rerank */ ] } },
      { "route-id": "zhimesh-llm-images", "path-pattern": "/v1/images/generations", "methods": ["POST"], "auth-policy": "API_KEY", "llm": { "models": [ /* model-type: image_gen */ ] } }
    ],
    "api-keys": [
      {
        "key-id": "zhimesh-app",
        "owner": "zhimesh",
        "key-hash": "<ZHIMESH_GATEWAY_KEY_SHA256>",
        "status": "ACTIVE",
        "allowed-routes": [
          "zhimesh-llm-models",
          "zhimesh-llm-chat",
          "zhimesh-llm-embeddings",
          "zhimesh-llm-rerank",
          "zhimesh-llm-images"
        ]
      }
    ]
  }
  ```

---

## 3. ZhiMesh 后端重构与清理（`R5-B` ~ `R5-E`）

### 3.1 `R5-B`：语音功能全栈彻底删除

**后端删除清单（22 个类 + 重型依赖）：**
- 删除 `zhimesh-common` 中 `com.pppp.zhimesh.common.platform`:
  - `languagemodel/`: `AbstractAsrModelService`, `AbstractTtsModelService`, `DashScopeAsrService`, `DashScopeTtsService`, `OpenAiAsrService`, `OpenAiTtsService`, `SiliconflowAsrService`, `SiliconflowTtsService`
  - `languagemodel/data/`: `ModelVoice`, `OpenAiTtsReq`, `SiliconflowTtsReq`, `TtsJobData`
  - `helper/`: `AsrModelContext`, `TtsModelContext`
  - `util/`: `TtsUtil`
  - `vo/`: `AsrSetting`, `TtsSetting`, `AudioConfig`, `AudioInfo`, `TtsJobInfo`
  - `config/`: `AudioConfigTypeHandler`
- 清理控制器、服务与 DTO 中的全部音频残留：
  - `CharacterMessageController` 移除 `GET /character/message/text/{audioUuid}`；`CharacterMessageService` 移除 `getTextByAudioUuid`。
  - `SysConfigController` 移除 `asrSetting`/`ttsSetting`/`availableVoices` 读取与强校验（彻底解除缺失 `asr_setting`/`tts_setting` 时启动/首页报错的耦合）。
  - `AbstractLLMService` 移除 `ttsSetting`、`ttsJobCache`、`ttsOnPartialMessage`、`ttsOnComplete`。
  - `AskReq`、`AskReqValidator`、`CharacterMsgDto`、`SseAskParam`、`ChatMeta`、`LLMResponseContent`、`SseManager`、`CharacterChatService`、`CharacterChatRetrievalService`、`CharacterChatPersistenceService`、`Character`、`CharacterDto`/`AddReq`/`EditReq`、`AiModelInitializer`、`ZhiMeshConstant`（`ASR`/`TTS`/`TtsConstant`/`PROMPT_EXTRA_AUDIO*`/`SSEEventName.AUDIO`/`ANSWER_CONTENT_TYPE_*`）全面清理音频字段与分支。
  - `LocalFileUtil` 移除依赖 `ws.schild.jave` 的音频时长解析方法。
- **Maven 依赖瘦身**：从 `server/zhimesh-platform-core/pom.xml` 与 `server/zhimesh-common/pom.xml` 移除 `ws.schild:jave-all-deps`。
- **种子数据瘦身**：清理 `all_dml.sql` 中 `asr_setting`/`tts_setting` 及 240+ 行 ASR/TTS 模型与音色数据。

### 3.2 `R5-C`：模型接入收口 ArgusGate 与清理直连/OpenRouter

1. **彻底移除 OpenRouter 自动同步体系**：
   - 删除 `common.platform.openrouter.**`（含 `OpenRouterClient`、`OpenRouterEligibilityService`、`OpenRouterModelSyncJob`、`OpenRouterModelSyncService`、`OpenRouterSyncPersistenceService` 及 `data/*`）、`OpenRouterModelState`、`OpenRouterSyncRun`、对应 Mapper/Service、`AdminOpenRouterModelSyncController`、对应全部单测、`ZhiMeshProperties.OpenRouterSync` 及 `application*.yml` 中 `zhimesh.openrouter-sync.*` 配置。
   - 同步更新 `docs/ARCHITECTURE.md` 中的 `@Scheduled` 定时任务清单（移除 `OpenRouterModelSyncJob`）。
2. **统一网关协议适配器（消除直连分支与双份维护）**：
   - 在 `zhimesh-platform-core` 提取共享的 **OpenAI-Compatible Gateway 客户端工厂**（`GatewayClientFactory`），统一承接：`baseUrl`、AES 解密后的 `apiKey`、代理配置（`is_proxy_enable` 且强校验全局代理不可静默直连）、`config.max_retries`（ArgusGate 默认 `0`，避免重试风暴放大计费与 429）、`config.custom_headers`、`TraceContext` 子追踪 `llm_<callId>` 透传、`returnThinking`/`sendThinking` 开关。
   - `SyncChatModelHandle`（`zhimesh-platform-core`，供 `knowledge`/`worker`/`core` 同步调用）与 `GatewayLlmService`（原 `OpenAiLLMService` 重构，位于 `zhimesh-common` `platform.llm`）复用同一套客户端工厂与配置解析，**彻底删除 `DashScopeLLMService`、`DeepSeekLLMService`、`OllamaLLMService`、`SiliconflowLLMService`、`OpenAiCompatibleLLMService` 与 `DashScopeEmbeddingModelService`**。
   - `BeanConfig.initEmbeddingModel()`：保留本地 ONNX（`local:bge-small-zh-v1.5`、`local:all-minilm-l6-v2`）用于离线/测试；所有远端 Embedding 模型统一经 `OpenAiEmbeddingModelService` 对接 ArgusGate `/v1/embeddings`（不再按平台名判断 `DASHSCOPE`/`OPENAI`）。
   - `BgeReranker`：统一读取 `platform_id` 对应网关通道的 `baseUrl`（兼容 `/v1` 前缀避免拼出 `/v1/v1/rerank`！）与 AES 解密后的 `apiKey`，接入 `X-Trace-Id` 与统一代理配置。
   - **生图服务与工作流节点全面收口（已确认方案 1，彻底卸载 DashScope / Ollama SDK）**：
     - 后端仅保留单一 `GatewayImageService`（原 `OpenAiImageService` 重构，统一调用 ArgusGate `/v1/images/generations`），彻底删除 `DashScopeWanxService`、`ZhiMeshWanxImageModel`、`ZhiMeshImageGenerationModel`、`SiliconflowImageModel`、`SiliconflowImageModelService`、`WanxBackgroundGenerationParams`、`DashscopeUtil`；
     - 清理 `ImageUtil` 中对 `com.alibaba.dashscope.*`（`ImageGenerationResult`、`ImageSynthesisResult`、`OSSUtils`）的遗留引用，以及 `CharacterMessageRefGraphService` / `KnowledgeBaseQaRefGraphService` 中误引的 `com.alibaba.dashscope.utils.JsonUtils`（替换为 `zhimesh-kernel` 的 `JsonUtil`）；
     - 工作流绘图节点：`OpenAiImageNode` 改造为通用生图节点（按节点配置的 `model_name` 从 `ImageModelContext` 取启用中的 `image_gen` 模型，移除写死的 `"openai"` 平台名）；下线 `TongyiwanxNode` / `TongyiwanxNodeConfig`（迁移 `054` 中停用/清理 `adi_workflow_component` 对应组件）；
     - **Maven 依赖彻底瘦身**：从 `zhimesh-platform-core/pom.xml` 与 `zhimesh-common/pom.xml` 卸载 `langchain4j-community-dashscope`（连带 `dashscope-sdk`）与 `langchain4j-ollama`（加上 `R5-B` 卸载的 `ws.schild:jave-all-deps`，三大重型依赖全部清零）。
3. **网关连接测试与一键目录同步服务（替代 OpenRouter 同步）**：
   - 新增管理端接口：
     - `POST /admin/model-platform/{id}/test`：携带解密后的 Key 调用 `<baseUrl>/models` 验证连通性与鉴权，返回耗时、HTTP 状态与可见模型数。
     - `POST /admin/model-platform/{id}/sync-models`：从 ArgusGate `GET /v1/models` 拉取授权模型清单：
       - 支持 **预览模式（`dryRun=true`）** 返回「新增 / 能力变更 / 网关已下线」差异列表；
       - 支持 **确认导入/同步（`dryRun=false`）**：按 `(platform_id, name)` upsert `adi_ai_model`（`source='GATEWAY_SYNC'`），自动写入网关声明的 `type`、`capabilities`、`spec`，**保留管理员手工修改的 `title`、`is_enable`、`is_free`、`sort_order` 与 `default_effort` 不被盲目覆盖**；网关中消失的模型标为不可用或提示，不粗暴物理删除以免破坏历史消息外键参照。
4. **平台凭证加密与脱敏**：
   - `ModelPlatformService` 在 `addOne`/`edit` 落库前使用 `AesUtil` 加密 `api_key`（统一 `enc:v1:` 前缀以便区分并支持幂等迁移）；读取组装运行时客户端时解密；Controller 统一返回 `ModelPlatformDto`（脱敏掩码，无明文）。
5. **移除旧黑盒默认选型**：
   - `LLMContext` 与 `SyncChatModelRegistry` 优先读取 `adi_sys_config.default_models` 中对应场景的 `model_id`，仅在未配置或该模型不健康时按 `sort_order` 回退到首个健康的启用模型（并在日志明确告警）。

### 3.3 `R5-D`：GPT 风格思考强度（`none / low / medium / high`）全链路实现

1. **领域值对象（位于 `zhimesh-platform-core`）**：
   - `ThinkingMode` 枚举：`NONE`、`OPTIONAL`、`ALWAYS_ON`。
   - `ReasoningEffort` 枚举：`NONE("none")`、`LOW("low")`、`MEDIUM("medium")`、`HIGH("high")`（协议值与网关线协议完全统一，前端展示文案可译为“关闭 / 低 / 中 / 高”）。
   - `ReasoningPolicyResolver`（纯函数，单测全矩阵覆盖）：
     - 输入：`ModelCapabilities.ThinkingCapability`、`requestedEffort`（可空）、`toolsActive`。
     - 规则：
       1. `mode == NONE` → `ReasoningDecision(sendWireEffort=false, wireEffort=null, effectiveEffort="", captureThinking=false)`。
       2. `toolsActive && !compatibleWithTools` → 强制降级 `ReasoningDecision(sendWireEffort=true, wireEffort="none", effectiveEffort="none", captureThinking=false, downgraded=true)`。
       3. 目标档位 `target = requestedEffort != null ? requestedEffort : defaultEffort`；
          - 若 `mode == ALWAYS_ON` 且 `target == NONE` → 钳位为 `defaultEffort`；
          - 若 `target != NONE` 且 `target ∉ supportedEfforts` → 钳位至 `supportedEfforts` 中最接近档位（`low < medium < high`）或 `defaultEffort`。
       4. 最终 `target == NONE` → `sendWireEffort=true, wireEffort="none", effectiveEffort="none", captureThinking=false`；
          `target ∈ {LOW, MEDIUM, HIGH}` → `sendWireEffort=true, wireEffort=target.wireValue(), effectiveEffort=target.code(), captureThinking=true`。
2. **LangChain4j 1.14.1 精确接线**（已实测 `OpenAiChatRequestParameters$Builder` 与 `OpenAiStreamingChatModelBuilder` 字节码）：
   - `GatewayLlmService`（流式与阻塞）：
     - `decision.captureThinking() == true` 时在 Builder 上显式设置 `.returnThinking(true).sendThinking(true)`；
     - 在 `LlmChatRequestAssembler` 中构造 `OpenAiChatRequestParameters`（或通过 `GatewayLlmService.doCreateChatRequestParameters`）：当 `decision.sendWireEffort() == true` 时直接调用原生 `.reasoningEffort(decision.wireEffort())`，彻底告别向被丢弃的 `customParameters` 塞私有键。
   - **同步后台任务默认零思考税**：`SyncChatModelHandle`（用于知识库图谱抽取、摘要、上下文改写、记忆提取、意图分类等）默认显式传入 `reasoningEffort = "none"`（当模型 `mode == OPTIONAL` 时），避免后台批处理任务耗费高昂思考 token 与拖慢索引吞吐。
3. **接口与落库**：
   - `AskReq` 新增 `reasoningEffort`（允许 `null`/`none`/`low`/`medium`/`high`）；`CharacterChatService` 经 `ReasoningPolicyResolver` 解析后传入 `ChatModelRequest` 与 `ChatModelBuilderProperties`。
   - `LlmStreamingLoopExecutor` 继续将 `onPartialThinking` 经 `[THINKING]` SSE 事件推送，并将最终 `thinkingContent`、`effectiveEffort` 写入 `adi_character_message`；`adi_llm_call_record` 同步记录 `ai_model_id`、`reasoning_effort`、`reasoning_tokens`。
   - 工作流节点（`LLMAnswerNodeConfig` / `AgentNodeConfig`）支持可选 `reasoning_effort` 配置，默认继承模型 `default_effort`。

### 3.4 `R5-E`：多模态图片上传与模型选择闭环

- **模型列表 API（`ModelController`）**：
  - `GET /model/llms` 改为查询 `type = 'chat'` 且所属网关 `is_enable = true` 且模型 `is_enable = true` 的模型，按 `sort_order ASC, id ASC` 排序；DTO 直接下发强类型 `capabilities`（`inputModalities`、`contextWindow`、`toolCalling`、`webSearch`、`thinking`）及 `healthStatus`。
  - 保留 `/model/imageModels`（查 `type = 'image_gen'`）与 `/model/rerankModels`（查 `type = 'rerank'`），均补齐网关 `is_enable = true` 过滤。
- **修复 `ImageUtil.urlsToImageContent`**：
  - 废弃 `MimetypesFileTypeMap`，改为按文件扩展名/魔数精准映射 MIME（`png → image/png`、`jpg/jpeg → image/jpeg`、`webp → image/webp`、`gif → image/gif`）；
  - 使用 `Files.readAllBytes` 替代不安全的 `FileInputStream.read(byte[])`；
  - 经 `FileService` / `FileOperatorContext` 统一读取字节（同时兼容本地存储与阿里云 OSS，不再假定本地磁盘路径）。
- **后端能力守卫**：
  - `CharacterChatService.validateModelCapabilities` 直接使用 `aiModel.getCapabilities().supportsImageInput()` 与 `supportsWebSearch()`，统一校验口径。

---

## 4. 管理端与用户端重构（`R5-F`，极简同步原则）

> **简化实现原则**：不做无谓的页面重排或大面积 DTO 字段改名；`/model/llms` 与 `/model/imageModels` 继续保留 `modelId`、`modelName`、`modelTitle`、`modelPlatform`、`enable`、`isFree`、`healthStatus`、`healthReason` 等基础字段，仅新增结构化 `capabilities`（与 `spec`）字段替代旧散列，最大化减少 `user-web` 与 `admin-web` 的机械改动，并通过**直接做减法**（删旧厂商分支与死开关）让前端更轻。

### 4.1 全量前端同步清单（防漏改）

| 所属端 | 涉及页面 / 模块 | 同步改造点（极简做法） |
| --- | --- | --- |
| **`admin-web`** | `views/ai-model/platform.vue`、`platformColumns.ts`、`api/modelPlatform.ts` | 沿用原页面：删「兼容 OpenAI / 原生协议」单选；API Key 改为掩码展示 + 编辑留空不覆盖；增 `isEnable` 开关、折叠高级 `config`、**「测试连接」**与**「同步模型」**按钮 |
| **`admin-web`** | `views/ai-model/index.vue`、`columns.ts`、`api/aiModel.ts` | 沿用原页面：删除 OpenRouter 状态栏、`api/openRouterModelSync.ts` 及 `platform === 'OpenRouter'/'dashscope'` 硬编码；`type` 收敛为 `chat/embedding/rerank/image_gen`；表单按 `type` 渲染结构化能力区（多模态、上下文、思考模式+支持档位+默认档位、工具/联网）与 `spec`（dimension / sizes），移除裸 `JsonEditorVue` 主路径 |
| **`admin-web`** | 系统配置（`views/system/` + `router/modules/system.ts` + `utils/constants.ts`） | 删除 `audio/Asr.vue`、`audio/Tts.vue` 及对应菜单路由与常量；新增一屏轻量**「默认场景模型」**表单写入 `adi_sys_config.default_models` |
| **`user-web`** | `store/modules/app/index.ts`、`typings/global.d.ts`、`utils/functions/index.ts` | `setLLMs` 改为按 `type === 'chat'` 过滤（放行原 `vision` 模型）；`AiModelInfo` 改为挂载 `capabilities` / `spec`；移除 `asrSetting`/`ttsSetting`/`availableVoices` |
| **`user-web`** | `components/common/LLMSelector.vue` | 沿用现有下拉组件：每项旁加轻量化能力图标（识图 / 思考 / 联网 / 免费），不重造复杂大弹窗 |
| **`user-web`** | `views/chat/InputToolbar.vue`、`InputEditor.vue`、`views/chat/index.vue` | 工具栏新增紧凑的 **GPT 风格思考强度下拉胶囊**（按 `capabilities.thinking` 动态呈现 `关闭/低/中/高`，本地按 `modelId` 记偏好，随 `/chat/process` 与重生成传 `reasoningEffort`）；上传图片读 `capabilities.inputModalities.includes('image')`，扩展 `webp/gif` + 粘贴截图 + 切模型防呆；移除 `AudioMessage` 与全部音频播放/录制分支 |
| **`user-web`** | `views/chat/components/Header/EditConvDetail.vue`、`typings/chat.d.ts`、`store/modules/chat/index.ts` | 删除已失效的「深度思考」单选框；删除 `understandContextEnable`、`isEnableThinking`、`answerContentType`、`isAutoplayAnswer`、`audioConfig`、`audioPlayState`、`audioUuid`/`audioDuration`/`contentType`；删除 `AudioRecorder.vue`、`AudioWave.vue`、`AudioQueue.ts`、`AudioMessage.vue` |
| **`user-web`** | `views/draw/*`、`components/common/ImageModelSelector.vue` | **大幅做减法**：删除 `views/draw/components/wanx/`、`views/draw/components/siliconflow/` 与 `gpt-image/` 三套厂商分裂面板，收敛为**单一通用文生图面板**，尺寸与张数直接由 `selectedImageModel.spec`（`sizes`/`max_images`）驱动 |
| **`user-web`** | `views/workflow/components/WfLLMSelector.vue`、`WfImageModelSelector.vue`、`nodes/AgentNodeProperty.vue`、`nodes/OpenAiImageNode*`、`nodes/TongyiwanxNode*` | `WfLLMSelector` 默认 `modelType = 'chat'`；`AgentNodeProperty` 改为读 `currentLLM.capabilities.webSearch`；`AnswerNodeProperty`/`AgentNodeProperty` 可选配 `reasoning_effort`；`WfImageModelSelector` 去掉按 `platform` 硬过滤，直接展示全部 `image_gen` 模型；移除 `TongyiwanxNode*` 组件注册 |
| **`user-web`** | `views/knowledge-base/index.vue` | 检查 KB 问答选模型处与 `appStore.selectedLLM`（`type === 'chat'`）保持一致，无需改动独立交互 |

### 4.2 管理端核心交互细节（`admin-web/`）

1. **网关通道管理**：密码框编辑留空不覆盖、列表中只显示「已配置 (`sk-****xxxx`) / 未配置」；点击「测试连接」显示耗时与模型数量；点击「同步模型」弹出差异预览表（新增 / 能力变更 / 网关下线），勾选确认后落库。
2. **模型目录管理**：表单根据 `type` 仅展示相关项：
   - `chat`：输入模态（文本 / 图片）、上下文与输出上限、思考模式（`NONE` / `OPTIONAL` / `ALWAYS_ON`）+ 支持档位复选（`低 / 中 / 高`）+ 默认档位下拉（`关闭 / 低 / 中 / 高`）+ 工具兼容开关、工具调用/JSON/联网开关；
   - `embedding`：`dimension` 数字输入；
   - `image_gen`：`max_images` 与 `sizes` 选项列表；
   - `rerank`：基础信息与启用开关即可。

### 4.3 用户端核心交互细节（`user-web/`）

1. **思考强度胶囊（GPT 风格）**：
   - `thinking.mode === 'NONE'`：不显示；
   - `thinking.mode === 'ALWAYS_ON'`：显示「深度思考」徽章；支持多档位时允许切 `低 / 中 / 高`（无关闭项）；
   - `thinking.mode === 'OPTIONAL'`：单个紧凑下拉/分段胶囊（`关闭` + `supportedEfforts` 中的 `低 / 中 / 高`），默认取 `defaultEffort`。
2. **图片上传防呆**：已挂载图片后若切换到不支持 `image` 输入的模型，工具栏显示内联提示并提供「移除图片」快捷按钮，同时禁用发送避免请求打到后端才失败。

---

## 5. 数据迁移与服务器割接 SOP（`R5-G`，独立闸门，延后执行）

> **强制前提**：本节仅在 `R5-A` ~ `R5-F` 全部开发完成、`mvn -B -ntp clean verify` 全绿、隔离环境双路径迁库与业务回放验收全部通过、且获得用户明确割接授权后执行。**当前禁止执行服务器库清理。**

### 5.1 隔离环境双路径等价演练（上线前必过）

1. **路径 1（新装库）**：空库执行更新后的 `all_ddl.sql` → `all_dml.sql` → `051_split_service_db_roles.sql` → `verify_schema.sql`（全部异常计数 = 0）。
2. **路径 2（存量升级库）**：构造含真实形态旧数据的库（执行升级前 `001~052` + 植入多平台明文 Key、混合 `text/vision/asr/tts` 模型、旧角色与语音消息、OpenRouter 状态行）→ 执行 `053` 扩展回填 → 执行 API Key AES 加密迁移命令 → 核对行数、能力字段与密文可读性 → 执行 `054` 物理清理 → 执行 `051` → 执行 `verify_schema.sql`。
3. **结构等价比对**：对比路径 1 与路径 2 的 `pg_dump --schema-only` 差异，除序列当前值外必须完全一致。

### 5.2 ZhiMesh ↔ ArgusGate 隔离联合验收门禁（进入服务器正式迁库前置条件）

在 ArgusGate 完成 `R5-A` 后，于本地隔离环境加载 [docker/argusgate/application-r5.yml](../../docker/argusgate/application-r5.yml) / [scripts/r5/application-r5-test.yml](../../scripts/r5/application-r5-test.yml)（挂本地 fake provider [scripts/r5/model_stub.py](../../scripts/r5/model_stub.py)，严禁真实收费调用）并启动 ZhiMesh（`core` + `knowledge` + `indexing-worker` + `admin-web` + `user-web`），经自动化实测脚本 [scripts/r5/verify.py](../../scripts/r5/verify.py) 逐项验证：

- [x] **管理端网关同步与 Key 加密闭环**（Gate 1 & Gate 2，实测通过）：`POST /admin/model-platform/encrypt-legacy-keys` 幂等（首调 `encryptedCount=1`、复调 `0`，库内为 `enc:v1:`）；`/sys/config/public/info` 零 `asrSetting`/`ttsSetting`；`POST /admin/model-platform/{id}/test`（HTTP 200，`modelCount=5`）+ `sync-models?dryRun=true/false` 写入 4 类 5 项模型，`default_effort` 统一为 `"none"`，`gpt-image-1.spec.sizes` 为 `["1024x1024","1024x1536","1536x1024"]`，接口全程零明文 API Key。
- [x] **用户端思考强度流式、异构 Failover 与落库闭环**（Gate 3，实测通过）：非法旧值 `"off"` 被拒绝；`none` 无 `[THINKING]`；`high` 推送 `[THINKING]`（`step-1`/`step-2`）且 `adi_llm_call_record` 落库 `ai_model_id=5|high|reasoning_tokens=80|input=25|output=120`；异构 `OPENAI(503) -> DASHSCOPE(enable_thinking=true, thinking_budget=16384)` 透传同一 `X-Trace-Id`（`llm_41cd3aebad894795b7d3a247cabb3b80`）且 `source_type=1` 仅计费 1 条；后台异步同步调用全部自动强制 `"none"` / `enable_thinking=false`（`bgSyncNone=2`）。
- [x] **多模态图片与防呆闭环**（Gate 4，实测通过）：上传 `1,250,200 B`（~1.25 MiB）PNG 经 `gpt-5.4-mini` 在严格 `100,000` token 日配额下放行并完整透传上游（`image_decoded_bytes=[1250200]`）；纯文本模型 `text-only-chat` 在 ZhiMesh 能力守卫拦截且直调 ArgusGate 返回 `400 INVALID_CAPABILITY`。
- [x] **非聊天全链路、大体积生图与计量/日志零泄露贯通**（Gate 5 ~ Gate 7，实测通过）：知识库切片调用 `/v1/embeddings`（`dimensions=1536`，2 次）+ 混合召回调用 DashScope 原生 `/v1/rerank` 翻译（1 次）命中 `ORBIT729`；`DrawService` 经 `/v1/images/generations` 出图，直探 `4,800,190 B`（>4.5 MiB）`b64_json` 返回 HTTP 200，非法尺寸 `"auto"` 返回 `400 INVALID_CAPABILITY`；ArgusGate 日志确认 `promptTokens=25 completionTokens=120 totalTokens=145 reasoningTokens=80` 无重复计费，全容器日志与 `/data/zhimesh-logs/app.log` 零密钥明文泄露。
- [ ] **固定 ArgusGate 提交号**：本次实测使用 ArgusGate `feat/r5-a-llm-protocol-and-catalog`（基线 `86c20df` + 工作区实测构建的 `gateway-core-0.1.0-SNAPSHOT.jar`）；待 ArgusGate 侧按用户授权正式提交后，将固定提交 SHA 回填本任务文档第 2 节与第 9 节，方可进入 `R5-G` 正式割接。

> **联调实测捕获并修复的启动问题与 `R5-G` 关注项**（项目 `zhimesh-r5-df5df70e`，55s 全绿）：
> 1. **已修复**：`BeanConfig.initEmbeddingModel` 在配置远端网关嵌入模型（`argusgate:text-embedding-3-small`）时过早调用 `SpringUtil.getBean(...)` 导致 `knowledge` / `indexing-worker` 启动 NPE，已改为 Spring `@Bean` 参数注入 `(ModelPlatformService, AiModelService)`。
> 2. **已修复**：`PgVectorEmbeddingStoreConfig` 三个向量库 `@Bean` 遗漏 `@DependsOn("initializer")`，远端嵌入模型启动时与 `Initializer` 竞态，已全部补齐并新增 `RemoteEmbeddingStartupConfigTest` 回归锁定。
> 3. **`R5-G` 割接前关注项（不擅自修改 `051` 权限范围）**：若生产环境由本地嵌入切换至远端网关嵌入模型（动态后缀表如 `adi_character_*memory_embedding_argusgate_1536`），`051_split_service_db_roles.sql` 当前仅动态向 `knowledge`/`worker` 授权 `adi_knowledge_base_embedding%`，尚未涵盖 `core` 的远端后缀角色记忆向量表；如割接期切换远端嵌入模型，需在用户确认后同步评估补齐对应表授权。

### 5.3 服务器正式迁移与切流步骤

1. **停服前准备**：在 ArgusGate 生产环境配齐所有需要承接的逻辑模型与上游部署，通过 `GET /v1/models` 验证健康。
2. **全量备份 + 恢复演练**：`pg_dump -Fc` 导出服务器库并在影子库验证可完整恢复；导出存量模型与平台清单留档。
3. **影子库预演**：将备份恢复到影子库，试跑 `053` → 启动新包后调用幂等运维接口 `POST /admin/model-platform/encrypt-legacy-keys` 完成存量明文 API Key AES 加密 → 试跑 `054` + `051` + `verify_schema.sql`，核对：
   - 存量有效模型均正确关联至 `argusgate` 通道且 `capabilities` / `spec.sizes` 映射准确；
   - 历史消息 `adi_character_message.ai_model_id` 与 `adi_llm_call_record` 审计完整性零丢失；
   - 确认 `adi_conversation_backfill` 无未完成记录后清理。
4. **生产窗口执行**：停写（停止 core/knowledge/worker）→ 生产库执行 `053` → 发布新镜像并调用 `POST /admin/model-platform/encrypt-legacy-keys`（验证返回加密条数且二次调用为 `0`）→ 验证核心链路（聊天、思考强度、识图、知识库检索与索引、生图、工作流、计费对账）→ 观察稳定无误后再执行 `054` 物理清理旧列/旧表与 `051` 权限刷新。
5. **回滚预案**：在执行 `054` 之前，`053` 不删旧列，如新版本异常可直接回退旧镜像并切回旧库状态；一旦需回滚已执行 `054` 的库，直接从步骤 2 的 `pg_dump` 备份恢复。

---

## 6. 停止点（遇到必须停下，向用户报告决策）

1. **库表设计审批闸门（已通过，2027-01-02）**：第 1 节目标 DDL 与 `capabilities` Schema 已获确认，可进入编码与隔离库演练；后续若需新增/修改表字段须重新报告确认。
2. **生图模型（`image_gen`）与工作流 `TongyiwanxNode` 处置（已锁定方案 1，2027-01-02）**：ArgusGate 同期补齐 `POST /v1/images/generations`，ZhiMesh 统一经 `GatewayImageService` 对接 ArgusGate，彻底清理 `DashScopeWanxService`、`SiliconflowImageModelService`、`TongyiwanxNode`、`user-web` 的 `wanx`/`siliconflow` 绘图分支，并卸载 `langchain4j-community-dashscope` 与 `langchain4j-ollama`（若服务器存量工作流中存在正在使用的 `Tongyiwanx` 节点定义，割接前须导出清单确认转换为通用生图节点或归档）。
3. **历史遗留数据清理边界**：服务器预演若发现 `adi_conversation_backfill` 仍有未完成任务，或线上仍有需要留档的历史纯语音消息（无转写文本 `remark`），须立即停止 `054` 清理并报告处置方案。
4. **架构与安全红线**：任何需要放宽 `051` 最小 DB 权限、修改三大 Knowledge Port 契约、削弱 `InternalServiceAuthFilter` 或绕过 21 条 ArchUnit 规则的方案，一律先停报告。
5. **服务器生产迁移与真实收费模型**：未获用户单独确认前，禁止操作服务器生产库、切换生产流量或调用产生费用的真实模型/OSS。
6. **ArgusGate 阻塞**：若 `R5-A` 某上游协议（如特定模型的多轮 `reasoning_content` 回传或 `reasoning_effort="none"`）在网关侧存在 SDK/协议限制，记录实测证据并停下协商降级策略，不在 ZhiMesh 侧偷加厂商硬编码绕过。

---

## 7. 实施顺序与 PR / 提交拆分

```mermaid
flowchart LR
    P0["Step 0: 评审定稿本任务文档<br/>(确认库表设计与停止点 #2)"] --> PA["R5-A (ArgusGate 仓)<br/>协议归一化 + /v1/models + 非聊天端点"]
    P0 --> PB["R5-B (ZhiMesh PR1)<br/>语音全栈彻底删除 + 移除 jave"]
    PB --> PC["R5-C (ZhiMesh PR2)<br/>库表 053/054/all_ddl + 收口 ArgusGate<br/>清理直连/OpenRouter + Key 加密与同步"]
    PC --> PD["R5-D & R5-E (ZhiMesh PR3)<br/>GPT 思考强度全链路 + 多模态识图闭环<br/>+ 修复 ImageUtil"]
    PA --> PF["R5-F (ZhiMesh PR4)<br/>admin-web & user-web 全量升级<br/>+ 隔离联调验收"]
    PD --> PF
    PF --> PG["R5-G (独立确认窗口)<br/>服务器影子库预演与正式数据迁移"]
```

建议提交与 PR 拆分（分支 + PR + squash 合并，每个 PR 须带完整验证命令与通过/失败统计）：

1. **ArgusGate 仓 PR（`R5-A`）**：
   - `feat(llm): normalize reasoning_effort and thinking stream across upstream providers`
   - `feat(models): expose /v1/models with capability and spec metadata`
   - `feat(routing): support /v1/embeddings, /v1/rerank (and /v1/images/generations)`
2. **ZhiMesh PR1（`R5-B` 语音全栈清理）**：
   - `refactor(voice): remove backend ASR/TTS services, controllers, DTOs and jave dependency`
   - `refactor(web): remove voice input, audio playback and admin audio settings`
3. **ZhiMesh PR2（`R5-C` Schema 重构与模型网关收口）**：
   - `feat(db): align all_ddl, add 053/054 model-gateway migrations, update 051 and verify_schema`
   - `refactor(platform): remove OpenRouter sync and direct provider adapters, unify GatewayClientFactory`
   - `feat(platform): encrypt gateway api_key with AES and add gateway test + /v1/models sync`
4. **ZhiMesh PR3（`R5-D` + `R5-E` 思考强度与多模态闭环）**：
   - `feat(llm): implement ReasoningPolicyResolver and LangChain4j reasoningEffort/thinking wiring`
   - `feat(chat): unify vision into chat capabilities, fix ImageUtil MIME/OSS and default model routing`
5. **ZhiMesh PR4（`R5-F` 前端升级与隔离全链路验收）**：
   - `feat(admin-web): redesign gateway channel, model sync and structured capability editor`
   - `feat(user-web): add GPT-style reasoning effort selector, capability-badged model picker and vision upload guards`
   - `test: add R5 isolated ArgusGate E2E verification and dual-path migration rehearsal`
   - `docs: update ARCHITECTURE.md and docs/tasks/README.md`

---

## 8. 验收标准（全部基于实测证据，不接受占位或“应该没问题”）

### 8.1 库表与迁移验收
- [x] `all_ddl.sql` 残留的 61 处 `is_deleted` 清零；空库 `all_ddl.sql` 与升级库 `053` + AES Key 加密 + `054` 经 `R5SchemaMigrationEquivalenceIntegrationTest` 验证列级结构完全一致，`verify_schema.sql` 全部异常项为 `0`。
- [x] `051_split_service_db_roles.sql` 更新并经 `ServiceDbRoleIsolationIntegrationTest` 实测三账号最小权限：`core` 无 KB 内部表权限、`knowledge`/`worker` 对 `adi_ai_model`/`adi_model_platform` 仅只读。
- [x] `adi_model_platform.api_key` 数据库内均为 `enc:v1:` AES 密文；管理端所有接口响应经 `ModelPlatformDto` 脱敏掩码输出，零明文泄露。

### 8.2 ArgusGate 收口与协议归一化验收（隔离 stub + 固定提交 ArgusGate）
- [x] ZhiMesh 侧直连厂商适配（DashScope/DeepSeek/Ollama/SiliconFlow chat/embedding/image）与 OpenRouter 同步代码、配置及定时任务全部清除，`pom.xml` 中 `langchain4j-community-dashscope`、`langchain4j-ollama` 与 `ws.schild:jave-all-deps` 全部卸载。
- [x] 管理端「测试连接」与「从网关同步模型」接口与 UI 均已实现并经 `GatewayCatalogSyncServiceTest` 验证 `dryRun` 差异预览与真实导入（保留管理员自定义的 `title`/`is_enable`/`is_free`/`sort_order`/`default_effort`）。
- [x] **隔离环境真实 ArgusGate 实例联合实测（`scripts/r5/verify.py`，项目 `zhimesh-r5-df5df70e`，55s 全绿）**：使用 ArgusGate `feat/r5-a-llm-protocol-and-catalog`（基线 `86c20df` + 工作区实测 JAR）完成 7 项端到端门禁，覆盖聊天流式、异构 `OPENAI -> DASHSCOPE` failover、>1.25 MiB 多模态 PNG 配额放行与 `400 INVALID_CAPABILITY`、知识库 `/v1/embeddings` + DashScope `/v1/rerank`、文生图 + >4.5 MiB `b64_json`、`reasoningTokens` 无重复计费与日志零密钥泄露。
- [ ] **待回填 ArgusGate 固定提交号**：ArgusGate `feat/r5-a-llm-protocol-and-catalog` 尚未提交，待其提交后回填固定 SHA 至本节及第 9 节。

### 8.3 思考强度（`none / low / medium / high`）端到端验收
- [x] 后端单测全矩阵覆盖 `ReasoningPolicyResolverTest`（`NONE`/`OPTIONAL`/`ALWAYS_ON` × `none/low/medium/high` × `compatible_with_tools` × 子集钳位 × `resolveForBackgroundSync`）；`ModelCapabilitiesTest` 与 `AskReqValidatorTest` 锁定拒绝旧值 `"off"`。
- [x] 本地 HTTP 桩（`GatewayReasoningEffortWireTest`）与隔离真实 ArgusGate 联调（Gate 3）双双实测：请求体准确发送 `reasoning_effort`（`"none"`/`"low"`/`"medium"`/`"high"`），流式输出捕获 `delta.reasoning_content`，提取 `completion_tokens_details.reasoning_tokens`，异构 failover 自动翻译为 DashScope `enable_thinking=true, thinking_budget=16384`，后台同步调用对 `OPTIONAL` 模型强制 `"none"` / `enable_thinking=false`；`adi_character_message.reasoning_effort` 与 `adi_llm_call_record.{ai_model_id, reasoning_effort, reasoning_tokens}` 落库核对无误。

### 8.4 多模态图片上传与语音清零验收
- [x] `vision` 类型彻底归并至 `chat`，多模态聊天模型在 `user-web` 下拉框正常可见并展示识图/思考/联网/免费徽章；`ImageUtil` 已修复为魔数 MIME 识别 + `FileService.readFileBytes`（本地/OSS 统一字节读取）并经 `ImageUtilTest` 覆盖；前端支持 `png`/`jpeg`/`webp`/`gif`（含粘贴截图）并在切至非识图模型时自动提示清理。
- [x] 语音功能前后端、库表、DML、`jave-all-deps`、`extendable-media-recorder*` 零残留；`/sys/config/public/info` 在无 `asr_setting`/`tts_setting` 时正常返回；角色编辑页假“深度思考”开关已移除。

### 8.5 自动化回归与构建验收
- [x] `cd server && mvn -B -ntp clean verify` 全绿：**11/11 模块，`1131 / 1131` 通过**（Surefire `1126` + Failsafe `5`，0 failures / 0 errors / 0 skipped，含 5 套件 21 条零豁免 ArchUnit 边界测试、独立进程测试及新增 `RemoteEmbeddingStartupConfigTest`）。
- [x] 前端构建全绿：
  - `cd admin-web && pnpm build`（exit 0）
  - `cd user-web && pnpm type-check && pnpm build-only`（exit 0，`vue-tsc --noEmit` 0 错误 + `vite build` 成功）
- [ ] **服务器数据迁移（`R5-G`）**：待 ArgusGate 固定提交号并经用户单独审批后执行，执行记录单独追加到本文档末尾。

---

## 9. 阶段执行记录（ZhiMesh 仓，2027-01-02）

| 阶段 | 分支 | 提交 | 验证命令与结果 |
| --- | --- | --- | --- |
| `R5-B` 语音全栈清理 | `refactor/r5-b-remove-voice` | `7ae2a43f`, `37651e0f`, `1798b45a` | `mvn -B -ntp clean verify`: `1132/1132`；`admin-web` & `user-web` build exit 0 |
| `R5-C` 库表重构与网关收口 | `refactor/r5-c-gateway-schema` | `e16fcb04`, `ebfa595c`, `5eaa9975` | `mvn -B -ntp clean verify`: `1109/1109`（含 `R5SchemaMigrationEquivalenceIntegrationTest` 与 21 条 ArchUnit） |
| `R5-D` + `R5-E` 思考强度与多模态修复 | `refactor/r5-d-e-reasoning-multimodal` | `77e6369e`, `d877eb8e` | `mvn -B -ntp clean verify`: `1129/1129`（新增 `ReasoningPolicyResolverTest`、`GatewayReasoningEffortWireTest`、`ImageUtilTest` 等 20 项用例） |
| `R5-F` 前后端极简同步 | `refactor/r5-model-gateway-redesign` | PR #29 (`a1e6d95d`) | `cd admin-web && pnpm build` (exit 0)；`cd user-web && pnpm type-check && pnpm build-only` (exit 0)；后端沿用 `1129/1129` 全绿 |
| `R5` 协议统一（`"off"->"none"`）、契约/运维缺口补齐与隔离实测联调 | `refactor/r5-model-gateway-redesign` | 工作区待提交（基于 `a1e6d95d`） | `cd docker && R5_DIR=... python3 -Bu ../scripts/r5/verify.py`: **7/7 Gate PASS**（`zhimesh-r5-df5df70e`，55s，捕获并修复 `BeanConfig.initEmbeddingModel` 与 `PgVectorEmbeddingStoreConfig` 两处远端 Embedding 启动缺陷）；`cd server && mvn -B -ntp clean verify`: **11/11 模块 `1131/1131` PASS**（Surefire `1126` + Failsafe `5`）；`admin-web` & `user-web` 构建 exit 0 |
| `R5-A` ArgusGate 仓 | `feat/r5-a-llm-protocol-and-catalog` | 基线 `86c20df` + 工作区实测（待提交后回填 SHA） | 已用该工作区打包 `gateway-core-0.1.0-SNAPSHOT.jar` 通过 ZhiMesh 7 项全链路实测门禁 |
| `R5-G` 生产库影子演练与割接 | 待审批 | — | 禁止在未授权前操作服务器生产库 |
