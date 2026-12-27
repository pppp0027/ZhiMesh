# S1-B 业务入口配置与路由清单

ArgusGate 固定在 `86c20dffbe80a6f6fe0a95cb6e84ed043a268b79`。隔离环境中 Nginx 服务名为 `gateway`，core 为 `api`，网关为 `argusgate`。两个前端继续使用 `/api`。knowledge 和 worker 只使用原有内部链路。

## 切换与回滚

在 `docker/` 使用同一个隔离项目的 `COMPOSE_PROJECT_NAME`、`COMPOSE_FILE` 和环境变量。基础文件列表包含 `docker-compose.yml` 和隔离环境文件。启动前确保服务已就绪，网关使用下述配置。切换时才由脚本追加 `docker-compose.argusgate.yml`。

| 操作 | 命令 | `/api/chat/process` 的转发 |
| --- | --- | --- |
| 默认直连、回滚 | `./s1b-entry.sh direct` | Nginx → `http://api:9999/chat/process` |
| 切到网关 | `./s1b-entry.sh gateway` | Nginx → `http://argusgate:8080/api/chat/process` → `http://api:9999/chat/process` |

Compose 按容器挂载目标替换同一份 `/etc/nginx/api.conf`。直连的 proxy_pass 带尾斜杠，网关模式保留整个 URI，网关统一剥一段。这样地址与改写规则一起生效。脚本先校验 Compose、Nginx 和目标上游的模型列表，再按需重建入口容器并探测 `/api/model/llms`。切换失败时尝试恢复直连。重建入口会中断在途连接，演练在两轮回放之间执行。旧客户端只带 Authorization 时使用直连入口。

## 网关参数

加载 [application-s1b.yml](../../docker/argusgate/application-s1b.yml) 作为 Spring 额外配置。静态上游均为 `http://api:9999`，`strip-prefix: 1`，仅允许 GET 和 POST。最长前缀先匹配，方法超出该路由集合时返回 405。同一前缀内各端点的 GET / POST 差异由 core 的 Spring MVC 映射处理。

| 路由 | 路径 | 网关鉴权 | core 鉴权 | 隔离测试限流（容量，补充速度） |
| --- | --- | --- | --- | --- |
| zhimesh-ext | `/api/ext/v1/**` | API_KEY | ExtApiAuthFilter 校验 Authorization 和资源归属 | Key 12，2/s；Nginx IP 10/s、burst 20 |
| zhimesh-admin | `/api/admin/**` | NONE | TokenFilter 校验 Redis 登录态及管理员身份 | IP 10，2/s |
| zhimesh-user | `/api/**` | NONE | TokenFilter 根据公开路径和 Redis 登录态处理 | IP 100，30/s |

- 每条路由只有一个 RateLimitPolicy。RateLimitBucketKey 按 routeId、维度和维度值分桶，用户路径粒度为整条路由。ext 的 IP 限流由 Nginx 在网关模式按客户端地址执行。ArgusGate 使用隔离 Redis 的 DB 1 和 FAIL_CLOSED。管理入口随实验环境只发布至宿主机回环地址。
- `S1B_KEY_HASH` 取客户端环境变量中临时网关 Key 的 SHA-256 小写十六进制值，授权范围限 zhimesh-ext。该客户端同时发送 X-API-Key 和业务 Authorization。浏览器只发送原有用户凭证。网关剥离 X-API-Key 并保留 Authorization。Nginx API 访问日志仅记录地址、方法、路径、状态和耗时。
- `S1B_TRUSTED_PROXY` 指定隔离网络上的 Nginx 地址。Nginx 用 TCP 对端覆写 X-Forwarded-For 和 X-Real-IP。网关按可信代理解析来源并重建转发头。核对 TokenFilter、ExtApiAuthFilter、TraceFilter、IPAddressUtil 和 InternalKnowledgeHeaders 后，需剥离的身份头包括 X-User-*、X-Team 及其子项、X-Role、X-Roles、X-Role-*、X-Admin、X-Is-Admin、X-Caller-*、X-Internal-*、X-Remaining-Budget-Ms、X-Operation-Id、X-Gateway-* 和 X-Route-Id。网关重建路由标识，X-Trace-Id 校验后透传或生成。
- 三条路由均允许 22 MiB（23068672 字节），给 core 的 20 MiB 请求上限预留 2 MiB multipart 余量。单文件限制为 10 MiB。网关大请求在途正文预算 128 MiB。隔离环境将 api 的 `SERVER_TOMCAT_MAX_SWALLOW_SIZE` 设为 `22MB`，让 Tomcat 能在拒绝超限上传后读完剩余请求体，避免上游连接提前关闭导致网关返回 502。
- Nginx 关闭响应缓冲，读写超时 600 秒。网关的 upstream.response-timeout 和 sse-idle-timeout 均为 600 秒，分别覆盖首块与流内空闲时间。普通 HTTP 2xx 的 text/event-stream 由固定版本自动流式透传。路由级 resilience.timeout 上限 30 秒，使用全局上游超时。
- SDK 已核对固定提交的 `gateway-sdk/pom.xml`、`docs/config-reference.md` 和 demo-provider。坐标为 `com.pppp:gateway-sdk:0.1.0-SNAPSHOT`，通过 `@ArgusGateService` 和 argusgate.sdk 在 Ready 后注册 Nacos 实例。此次只接静态上游，SDK 自动注册与 Nacos 发现留在可选第二阶段。

## core 公开控制器映射

从 ZhiMesh `ca171d3f` 的 zhimesh-chat、zhimesh-admin 控制器 Java 语法树提取类和方法映射，合并路径并加上 Nginx 入口前缀。共 202 个处理方法，GET 88、POST 114。去除 Servlet 上下文参数，DTO 按请求类型列出。索引批量提交的两个同路径方法分别接 JSON（无 uuids 查询参数）和表单（uuids、indexTypes）。

“公开”表示 TokenFilter 允许匿名进入控制器。文件和缩略图在缺少 Authorization 时还会读取查询参数 token。表中 ext 均按双凭证回放。

| 方法 | 入口 | 鉴权 | 参数 |
| --- | --- | --- | --- |
| POST | `/api/admin/character-preset/addOne` | 管理员 | `@RequestBody CharacterPresetAddReq presetAddReq` |
| POST | `/api/admin/character-preset/del/{uuid}` | 管理员 | `@PathVariable String uuid` |
| POST | `/api/admin/character-preset/edit/{uuid}` | 管理员 | `@PathVariable String uuid, @RequestBody CharacterPresetEditReq editReq` |
| POST | `/api/admin/character-preset/search` | 管理员 | `@RequestBody CharacterPresetSearchReq keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/character/del/{uuid}` | 管理员 | `@PathVariable String uuid` |
| POST | `/api/admin/character/edit/{uuid}` | 管理员 | `@PathVariable String uuid, @RequestBody CharacterEditReq editReq` |
| POST | `/api/admin/character/search` | 管理员 | `@RequestBody CharacterSearchReq searchReq, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/kb/del/{uuid}` | 管理员 | `@PathVariable String uuid` |
| POST | `/api/admin/kb/edit` | 管理员 | `@RequestBody KbEditReq kbEditReq` |
| GET | `/api/admin/kb/indexing/check` | 管理员 | `@RequestParam String kbUuid` |
| GET | `/api/admin/kb/items/embeddings/{kbItemUuid}` | 管理员 | `@PathVariable String kbItemUuid, @RequestParam(defaultValue = "1") Integer currentPage, @RequestParam(defaultValue = "10") Integer pageSize` |
| GET | `/api/admin/kb/items/graph/{kbItemUuid}` | 管理员 | `@PathVariable String kbItemUuid, @RequestParam(defaultValue = "9223372036854775807") Long maxVertexId, @RequestParam(defaultValue = "9223372036854775807") Long maxEdgeId, @RequestParam(defaultValue = "-1") int limit` |
| POST | `/api/admin/kb/items/indexing-list` | 管理员 | `@RequestParam String[] uuids, @RequestParam(defaultValue = "embedding") String[] indexTypes` |
| GET | `/api/admin/kb/items/search` | 管理员 | `@RequestParam String kbUuid, @RequestParam(defaultValue = "") String keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/kb/search` | 管理员 | `@RequestBody KbSearchReq kbSearchReq, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/kb/uploadDocs/{uuid}` | 管理员 | `@PathVariable String uuid, @RequestParam(value = "indexAfterUpload", defaultValue = "true") Boolean indexAfterUpload, @RequestParam(defaultValue = "") String indexTypes, @RequestParam("files") MultipartFile[] docs` |
| POST | `/api/admin/mcp/add` | 管理员 | `@RequestBody McpAddOrEditReq commentAddReq` |
| POST | `/api/admin/mcp/del/{uuid}` | 管理员 | `@PathVariable String uuid` |
| POST | `/api/admin/mcp/edit` | 管理员 | `@RequestBody McpAddOrEditReq commentAddReq` |
| POST | `/api/admin/mcp/enable` | 管理员 | `@RequestParam String uuid, @RequestParam Boolean isEnable` |
| POST | `/api/admin/mcp/search` | 管理员 | `@RequestBody McpSearchReq req, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/model-platform/add` | 管理员 | `@RequestBody ModelPlatform modelPlatform` |
| POST | `/api/admin/model-platform/del/{id}` | 管理员 | `@PathVariable Long id` |
| POST | `/api/admin/model-platform/edit` | 管理员 | `@RequestBody ModelPlatform modelPlatform` |
| POST | `/api/admin/model-platform/search` | 管理员 | `@RequestBody ModelPlatformSearchReq searchReq, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/model/addOne` | 管理员 | `@RequestBody AiModelDto aiModelDto` |
| POST | `/api/admin/model/del/{id}` | 管理员 | `@PathVariable Long id` |
| POST | `/api/admin/model/edit` | 管理员 | `@RequestBody AiModelDto aiModelDto` |
| POST | `/api/admin/model/search` | 管理员 | `@RequestBody AiModelSearchReq aiModelSearchReq, Integer currentPage, Integer pageSize` |
| GET | `/api/admin/openrouter-model-sync/latest` | 管理员 | `—` |
| GET | `/api/admin/openrouter-model-sync/models` | 管理员 | `—` |
| POST | `/api/admin/openrouter-model-sync/run` | 管理员 | `—` |
| GET | `/api/admin/openrouter-model-sync/runs/{runId}` | 管理员 | `@PathVariable String runId` |
| POST | `/api/admin/rag-evaluation/ask/{kbUuid}` | 管理员 | `@PathVariable String kbUuid, @RequestBody RagEvaluationAskReq request` |
| GET | `/api/admin/statistic/info` | 管理员 | `—` |
| POST | `/api/admin/sys-config/del/{id}` | 管理员 | `@PathVariable Long id` |
| POST | `/api/admin/sys-config/edit` | 管理员 | `@RequestBody SysConfigEditDto sysConfigDto` |
| POST | `/api/admin/sys-config/search` | 管理员 | `@RequestBody SysConfigSearchReq searchReq, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/user/active/{uuid}` | 管理员 | `@PathVariable String uuid` |
| POST | `/api/admin/user/addOne` | 管理员 | `@RequestBody UserAddReq addUserReq` |
| POST | `/api/admin/user/edit` | 管理员 | `@RequestBody UserEditReq userEditReq` |
| POST | `/api/admin/user/freeze/{uuid}` | 管理员 | `@PathVariable String uuid` |
| GET | `/api/admin/user/info/{uuid}` | 管理员 | `@PathVariable String uuid` |
| POST | `/api/admin/user/search` | 管理员 | `@RequestBody UserSearchReq userSearchReq, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/workflow/component/addOrUpdate` | 管理员 | `@RequestBody WfComponentReq req` |
| POST | `/api/admin/workflow/component/del/{uuid}` | 管理员 | `@PathVariable String uuid` |
| POST | `/api/admin/workflow/component/enable` | 管理员 | `@RequestParam String uuid, @RequestParam Boolean isEnable` |
| POST | `/api/admin/workflow/component/search` | 管理员 | `@RequestBody WfComponentSearchReq searchReq, Integer currentPage, Integer pageSize` |
| POST | `/api/admin/workflow/enable` | 管理员 | `@RequestParam String uuid, @RequestParam Boolean isEnable` |
| POST | `/api/admin/workflow/search` | 管理员 | `@RequestBody WfSearchReq req, @RequestParam Integer currentPage, @RequestParam Integer pageSize` |
| GET | `/api/auth/active` | 公开 | `@RequestParam("code") String activeCode` |
| POST | `/api/auth/login` | 公开 | `@RequestBody LoginReq loginReq` |
| GET | `/api/auth/login/captcha` | 公开 | `@RequestParam String captchaId` |
| POST | `/api/auth/password/forgot` | 公开 | `@RequestParam String email` |
| GET | `/api/auth/password/reset` | 公开 | `@RequestParam String code` |
| POST | `/api/auth/register` | 公开 | `@RequestBody RegisterReq registerReq` |
| GET | `/api/auth/register/captcha` | 公开 | `@RequestParam String captchaId` |
| GET | `/api/auth/search-engine/list` | 公开 | `—` |
| GET | `/api/character-preset-rel/mine` | 用户 | `@RequestParam(defaultValue = "100") Integer limit` |
| POST | `/api/character-preset/search` | 用户 | `@RequestBody CharacterPresetSearchReq searchReq, Integer currentPage, Integer pageSize` |
| POST | `/api/character/add` | 用户 | `@RequestBody CharacterAddReq characterAddReq` |
| POST | `/api/character/addByPreset` | 用户 | `@RequestParam String presetUuid` |
| POST | `/api/character/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/character/edit/{uuid}` | 用户 | `@PathVariable String uuid, @RequestBody CharacterEditReq characterEditReq` |
| GET | `/api/character/list` | 用户 | `—` |
| POST | `/api/character/message/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/character/message/graph-ref/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/character/message/keyword-ref/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/character/message/knowledge-embedding-ref/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/character/message/memory-embedding-ref/{msgUuid}` | 用户 | `@PathVariable String msgUuid` |
| GET | `/api/character/message/text/{audioUuid}` | 用户 | `@PathVariable String audioUuid` |
| GET | `/api/character/{uuid}` | 用户 | `@PathVariable String uuid, @RequestParam String maxMsgUuid, @RequestParam int pageSize` |
| POST | `/api/chat/process` | 用户 | `@RequestBody AskReq askReq` |
| POST | `/api/conversation/add` | 用户 | `@RequestBody ConversationCreateReq req` |
| GET | `/api/conversation/default` | 用户 | `@RequestParam String characterUuid` |
| POST | `/api/conversation/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/conversation/edit/{uuid}` | 用户 | `@PathVariable String uuid, @RequestBody ConversationEditReq req` |
| GET | `/api/conversation/list` | 用户 | `@RequestParam(defaultValue = "1") int currentPage, @RequestParam(defaultValue = "20") int pageSize` |
| GET | `/api/conversation/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/conversation/{uuid}/messages` | 用户 | `@PathVariable String uuid, @RequestParam(defaultValue = "") String maxMsgUuid, @RequestParam(defaultValue = "20") int pageSize` |
| POST | `/api/draw/comment/add` | 用户 | `@RequestBody DrawCommentAddReq commentAddReq` |
| POST | `/api/draw/comment/del` | 用户 | `@RequestParam Long id` |
| GET | `/api/draw/comment/list/{uuid}` | 公开 | `@PathVariable String uuid, @RequestParam(defaultValue = "1") Integer currentPage, Integer pageSize` |
| POST | `/api/draw/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/draw/detail/newer-mine/{uuid}` | 公开 | `@PathVariable String uuid` |
| GET | `/api/draw/detail/newer-public/{uuid}` | 公开 | `@PathVariable String uuid` |
| GET | `/api/draw/detail/newer-starred/{uuid}` | 公开 | `@PathVariable String uuid` |
| GET | `/api/draw/detail/older-mine/{uuid}` | 公开 | `@PathVariable String uuid` |
| GET | `/api/draw/detail/older-public/{uuid}` | 公开 | `@PathVariable String uuid` |
| GET | `/api/draw/detail/older-starred/{uuid}` | 公开 | `@PathVariable String uuid` |
| GET | `/api/draw/detail/{uuid}` | 公开 | `@PathVariable String uuid` |
| POST | `/api/draw/file/del/{fileUuid}` | 用户 | `@RequestParam String uuid, @PathVariable String fileUuid` |
| POST | `/api/draw/generation` | 用户 | `@RequestBody GenerateImageReq generateImageReq` |
| GET | `/api/draw/list` | 用户 | `@RequestParam Long maxId, @RequestParam int pageSize` |
| GET | `/api/draw/public/image/{drawUuid}/{imageUuidWithExt}` | 公开 | `@PathVariable String drawUuid, @PathVariable String imageUuidWithExt` |
| GET | `/api/draw/public/list` | 公开 | `@RequestParam Long maxId, @RequestParam int pageSize` |
| GET | `/api/draw/public/thumbnail/{drawUuid}/{imageUuidWithExt}` | 公开 | `@PathVariable String drawUuid, @PathVariable String imageUuidWithExt` |
| POST | `/api/draw/regenerate/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/draw/set-public/{uuid}` | 用户 | `@PathVariable String uuid, @RequestParam(defaultValue = "false") Boolean isPublic, @RequestParam(required = false) Boolean withWatermark` |
| GET | `/api/draw/star/mine` | 用户 | `@RequestParam Long maxId, @RequestParam int pageSize` |
| POST | `/api/draw/star/toggle/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/ext/v1/character` | ext | `@RequestBody ExtApiChatReq req` |
| POST | `/api/ext/v1/draw/generation` | ext | `@RequestBody ExtApiDrawReq req` |
| GET | `/api/ext/v1/draw/{uuid}` | ext | `@PathVariable String uuid` |
| POST | `/api/ext/v1/knowledge` | ext | `@RequestBody ExtApiKbQaReq req` |
| GET | `/api/ext/v1/mcp/active` | ext | `—` |
| GET | `/api/ext/v1/mcp/supported` | ext | `—` |
| POST | `/api/ext/v1/workflow/run` | ext | `@RequestBody ExtApiWfRunReq req` |
| GET | `/api/external-api-key/user/{type}` | 用户 | `@PathVariable String type` |
| POST | `/api/external-api-key/user/{type}` | 用户 | `@PathVariable String type` |
| POST | `/api/external-api-key/user/{type}/reveal` | 用户 | `@PathVariable String type` |
| GET | `/api/external-api-key/{type}/{uuid}` | 用户 | `@PathVariable String type, @PathVariable String uuid` |
| POST | `/api/external-api-key/{type}/{uuid}` | 用户 | `@PathVariable String type, @PathVariable String uuid` |
| POST | `/api/external-api-key/{type}/{uuid}/reveal` | 用户 | `@PathVariable String type, @PathVariable String uuid` |
| POST | `/api/file/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/file/upload` | 用户 | `@RequestPart(value = "file") MultipartFile file` |
| GET | `/api/file/{uuidWithExt}` | 用户 | `@PathVariable String uuidWithExt` |
| POST | `/api/image/upload` | 用户 | `@RequestPart(value = "file") MultipartFile file` |
| GET | `/api/knowledge-base-embedding/list/{kbItemUuid}` | 用户 | `@PathVariable String kbItemUuid, int currentPage, int pageSize` |
| GET | `/api/knowledge-base-graph/list/{kbItemUuid}` | 用户 | `@PathVariable String kbItemUuid, @RequestParam(defaultValue = Long.MAX_VALUE + "") Long maxVertexId, @RequestParam(defaultValue = Long.MAX_VALUE + "") Long maxEdgeId, @RequestParam(defaultValue = "-1") int limit` |
| POST | `/api/knowledge-base-item/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/knowledge-base-item/info/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/knowledge-base-item/saveOrUpdate` | 用户 | `@RequestBody KbItemEditReq itemEditReq` |
| GET | `/api/knowledge-base-item/search` | 用户 | `String kbUuid, String keyword, Integer currentPage, Integer pageSize` |
| GET | `/api/knowledge-base-item/{itemUuid}/chunk-sets` | 用户 | `@PathVariable String itemUuid` |
| GET | `/api/knowledge-base-item/{itemUuid}/chunk-sets/{chunkSetUuid}/chunks` | 用户 | `@PathVariable String itemUuid, @PathVariable String chunkSetUuid` |
| GET | `/api/knowledge-base/company/search` | 用户 | `@RequestParam(defaultValue = "") String keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/knowledge-base/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/knowledge-base/indexing/check` | 用户 | `@RequestParam(required = false) String kbUuid` |
| POST | `/api/knowledge-base/indexing/{uuid}` | 用户 | `@PathVariable String uuid, @RequestParam(defaultValue = "") String indexTypes` |
| GET | `/api/knowledge-base/info/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/knowledge-base/item/indexing-list` | 用户 | `@RequestBody KbItemIndexBatchReq req` |
| POST | `/api/knowledge-base/item/indexing-list` | 用户 | `@RequestParam String[] uuids, @RequestParam(defaultValue = "embedding") String[] indexTypes` |
| GET | `/api/knowledge-base/mine/search` | 用户 | `@RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "false") Boolean includeVisible, Integer currentPage, Integer pageSize` |
| POST | `/api/knowledge-base/qa/add/{kbUuid}` | 用户 | `@PathVariable String kbUuid, @RequestBody QARecordReq req` |
| POST | `/api/knowledge-base/qa/clear/{kbUuid}` | 用户 | `@PathVariable String kbUuid` |
| POST | `/api/knowledge-base/qa/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/knowledge-base/qa/embedding-ref/{uuid}` | 用户 | `@PathVariable String uuid` |
| GET | `/api/knowledge-base/qa/graph-ref/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/knowledge-base/qa/process/{qaRecordUuid}` | 用户 | `@PathVariable String qaRecordUuid` |
| GET | `/api/knowledge-base/qa/search` | 用户 | `String kbUuid, String keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/knowledge-base/saveOrUpdate` | 用户 | `@RequestBody KbEditReq kbEditReq` |
| GET | `/api/knowledge-base/star/mine` | 用户 | `int currentPage, int pageSize` |
| POST | `/api/knowledge-base/star/toggle` | 用户 | `@RequestParam String kbUuid` |
| GET | `/api/knowledge-base/team/search` | 用户 | `@RequestParam(defaultValue = "") String keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/knowledge-base/transfer` | 用户 | `@RequestBody KbTransferReq transferReq` |
| POST | `/api/knowledge-base/upload/{uuid}` | 用户 | `@PathVariable String uuid, @RequestParam(value = "indexAfterUpload", defaultValue = "true") Boolean indexAfterUpload, @RequestParam(defaultValue = "") String indexTypes, @RequestParam("file") MultipartFile doc` |
| POST | `/api/knowledge-base/uploadDocs/{uuid}` | 用户 | `@PathVariable String uuid, @RequestParam(value = "indexAfterUpload", defaultValue = "true") Boolean indexAfterUpload, @RequestParam(defaultValue = "") String indexTypes, @RequestParam("files") MultipartFile[] docs` |
| POST | `/api/mcp/public/list` | 公开 | `@RequestBody McpListReq mcpListReq` |
| GET | `/api/mcp/public/search` | 公开 | `@RequestParam String keyword, Integer currentPage, Integer pageSize` |
| GET | `/api/model/imageModels` | 公开 | `—` |
| GET | `/api/model/llms` | 公开 | `—` |
| GET | `/api/model/platforms` | 公开 | `—` |
| GET | `/api/model/rerankModels` | 公开 | `—` |
| GET | `/api/my-thumbnail/{uuidWithExt}` | 用户 | `@PathVariable String uuidWithExt` |
| POST | `/api/prompt/del/{id}` | 用户 | `@PathVariable Long id` |
| POST | `/api/prompt/edit/{id}` | 用户 | `@PathVariable Long id, @RequestBody PromptEditReq promptEditReq` |
| GET | `/api/prompt/my/all` | 用户 | `—` |
| GET | `/api/prompt/my/autocomplete` | 用户 | `String keyword` |
| GET | `/api/prompt/my/listByUpdateTime` | 用户 | `@RequestParam(required = false) LocalDateTime minUpdateTime` |
| GET | `/api/prompt/my/search` | 用户 | `String keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/prompt/save` | 用户 | `@RequestBody PromptsSaveReq savePromptsReq` |
| GET | `/api/prompt/search` | 用户 | `SearchReq searchReq` |
| GET | `/api/sys/config/public/info` | 公开 | `—` |
| POST | `/api/team/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/team/leave/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/team/member/add` | 用户 | `@RequestBody TeamMemberAddReq addReq` |
| GET | `/api/team/member/list` | 用户 | `@RequestParam String teamUuid` |
| POST | `/api/team/member/remove/{teamUuid}/{userId}` | 用户 | `@PathVariable String teamUuid, @PathVariable Long userId` |
| POST | `/api/team/member/updateRole` | 用户 | `@RequestBody TeamMemberUpdateReq updateReq` |
| GET | `/api/team/my/lite` | 用户 | `—` |
| GET | `/api/team/my/search` | 用户 | `@RequestParam(defaultValue = "") String keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/team/saveOrUpdate` | 用户 | `@RequestBody TeamEditReq teamEditReq` |
| GET | `/api/user/avatar/{uuid}` | 公开 | `@PathVariable String uuid, @RequestParam(defaultValue = "64") Integer width, @RequestParam(defaultValue = "64") Integer height` |
| GET | `/api/user/config` | 用户 | `—` |
| POST | `/api/user/edit` | 用户 | `@RequestBody UserUpdateReq userUpdateReq` |
| POST | `/api/user/logout` | 用户 | `—` |
| GET | `/api/user/mcp/list` | 用户 | `Integer currentPage, Integer pageSize` |
| POST | `/api/user/mcp/saveOrUpdate` | 用户 | `@RequestBody UserMcpUpdateReq userMcpUpdateReq` |
| GET | `/api/user/myAvatar` | 用户 | `—` |
| POST | `/api/user/password/modify` | 用户 | `@RequestBody ModifyPasswordReq modifyPasswordReq` |
| GET | `/api/user/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/workflow/add` | 用户 | `@RequestBody WfAddReq addReq` |
| POST | `/api/workflow/base-info/update` | 用户 | `@RequestBody WfBaseInfoUpdateReq req` |
| POST | `/api/workflow/copy/{wfUuid}` | 用户 | `@PathVariable String wfUuid` |
| POST | `/api/workflow/del/{uuid}` | 用户 | `@PathVariable String uuid` |
| POST | `/api/workflow/enable/{uuid}` | 用户 | `@PathVariable String uuid, @RequestParam Boolean enable` |
| GET | `/api/workflow/mine/search` | 用户 | `@RequestParam(defaultValue = "") String keyword, @RequestParam(required = false) Boolean isPublic, Integer currentPage, Integer pageSize` |
| GET | `/api/workflow/public/component/list` | 公开 | `—` |
| GET | `/api/workflow/public/operators` | 公开 | `—` |
| GET | `/api/workflow/public/search` | 公开 | `@RequestParam(defaultValue = "") String keyword, Integer currentPage, Integer pageSize` |
| POST | `/api/workflow/run/{wfUuid}` | 用户 | `@PathVariable String wfUuid, @RequestBody WorkflowRunReq runReq` |
| POST | `/api/workflow/runtime/cancel/{runtimeUuid}` | 用户 | `@PathVariable String runtimeUuid` |
| POST | `/api/workflow/runtime/clear` | 用户 | `@RequestParam String wfUuid` |
| POST | `/api/workflow/runtime/del/{wfRuntimeUuid}` | 用户 | `@PathVariable String wfRuntimeUuid` |
| GET | `/api/workflow/runtime/nodes/{runtimeUuid}` | 用户 | `@PathVariable String runtimeUuid` |
| GET | `/api/workflow/runtime/nodes/{runtimeUuid}/{runtimeNodeUuid}` | 用户 | `@PathVariable String runtimeUuid, @PathVariable String runtimeNodeUuid` |
| GET | `/api/workflow/runtime/page` | 用户 | `@RequestParam String wfUuid, Integer currentPage, Integer pageSize` |
| POST | `/api/workflow/runtime/resume/{runtimeUuid}` | 用户 | `@PathVariable String runtimeUuid, @RequestBody WorkflowResumeReq resumeReq` |
| GET | `/api/workflow/runtime/{runtimeUuid}` | 用户 | `@PathVariable String runtimeUuid` |
| POST | `/api/workflow/set-public/{wfUuid}` | 用户 | `@PathVariable String wfUuid, @RequestParam(defaultValue = "true") Boolean isPublic` |
| POST | `/api/workflow/update` | 用户 | `@RequestBody WorkflowUpdateReq req` |
