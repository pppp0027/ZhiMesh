package com.pppp.zhimesh.common.platform.config;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Configuration
@ConfigurationProperties("zhimesh")
@Data
public class ZhiMeshProperties {

    private String host;

    private String frontendUrl;

    private String backendUrl;

    private Proxy proxy;

    /**
     * 按平台名注入的额外 HTTP 请求头（平台名 → 头名 → 头值），仅作用于
     * OpenAI 兼容 LLM 请求。用于兼容平台要求非标准头的场景，例如 OpenCode
     * Go 端点要求稳定的 x-opencode-session 会话头，缺失时直接返回 400。
     * <p>
     * Extra HTTP headers injected per platform name (platform → header → value),
     * applied only to OpenAI-compatible LLM requests. Needed when a compatible
     * platform requires a non-standard header, e.g. the OpenCode Go endpoint
     * rejects requests without a stable x-opencode-session header (HTTP 400).
     */
    private Map<String, Map<String, String>> platformHeaders = new LinkedHashMap<>();

    private String embeddingModel;

    private String vectorDatabase;

    private String graphDatabase;

    private Datasource datasource;

    private Encrypt encrypt;

    private Indexing indexing = new Indexing();

    private Retrieval retrieval = new Retrieval();

    /** Apache AGE graph-store connection pool; replaces per-statement driver connections. */
    private GraphStore graphStore = new GraphStore();

    /** Bounded application executors tuned for a 4-core/4-GB deployment. */
    private AsyncExecution async = new AsyncExecution();

    /** Daily OpenRouter free-model catalog synchronization. */
    private OpenRouterSync openrouterSync = new OpenRouterSync();

    /** Safe, incremental intent-routing rollout. */
    private IntentRouting intentRouting = new IntentRouting();

    /** High-recall gate that can skip the complete document-KB routing pipeline. */
    private KnowledgeScopeGate knowledgeScopeGate = new KnowledgeScopeGate();

    /**
     * 长期记忆相关配置 | Long-term memory settings.
     */
    private Memory memory = new Memory();

    private Conversation conversation = new Conversation();

    /** LLM agent tool-calling loop settings. */
    private Agent agent = new Agent();

    /** MCP client pool / background maintenance settings. */
    private Mcp mcp = new Mcp();

    @Data
    public static class Mcp {
        /** Whether periodic eviction of idle cached MCP clients runs in this process. */
        private boolean idleSweepEnabled = true;
    }

    /**
     * Authentication settings. Demo registration is intentionally opt-in so a
     * production deployment cannot accidentally bypass email verification.
     */
    private Auth auth = new Auth();

    @Data
    public static class Auth {
        private boolean demoRegisterEnabled = false;
    }

    @Data
    public static class Proxy {
        private boolean enable;
        private String host;
        private int httpPort;
    }

    @Data
    public static class Datasource {
        private Neo4j neo4j;
    }

    @Data
    public static class Neo4j {
        private String host;
        private int port;
        private String username;
        private String password;
        private String database;
    }

    @Data
    public static class Encrypt {
        private String aesKey;
    }

    @Data
    public static class Indexing {
        /** Disabled in plain unit construction; application.yml enables shared canonical chunks. */
        private boolean canonicalChunkEnabled = false;
        /** Concurrent document-level graph extraction requests. */
        private int graphConcurrency = 2;
        /** Maximum graph segments extracted in parallel inside one document. */
        private int graphSegmentConcurrency = 4;
        /** Process-wide cap for actual graph-extraction LLM HTTP requests. */
        private int graphRequestConcurrency = 4;
        /** A graph JSON response can be slower than an interactive chat response. */
        private long graphRequestTimeoutSeconds = 120L;
        /** Total attempts, including the first request, for timeout/rate-limit failures. */
        private int graphRequestMaxAttempts = 3;
        /** Initial exponential retry delay after a transient graph request failure. */
        private long graphRetryInitialBackoffMs = 2000L;
        /** Upper bound for one graph request retry delay. */
        private long graphRetryMaxBackoffMs = 10000L;
        /** Total quality-self-healing attempts per segment (first extraction + repairs). */
        private int graphExtractionQualityMaxAttempts = 3;
        /**
         * A DOING graphical status older than this is considered abandoned
         * (crashed process, lost executor) and is recovered to FAIL so the
         * document can be re-indexed. Generous by design: a live but slow
         * ingestion must not be failed while it is still writing.
         */
        private long graphDoingTimeoutMinutes = 60L;
        /**
         * Same abandoned-DOING recovery semantics as graphDoingTimeoutMinutes,
         * applied to the embedding status. Tighter than the graph timeout
         * because embedding ingestion has no LLM-extraction stage that could
         * legitimately run for an hour.
         * 与 graphDoingTimeoutMinutes 同款恢复语义，作用于向量化状态；无 LLM 抽取阶段故更短。
         */
        private long embeddingDoingTimeoutMinutes = 30L;
        /**
         * Same abandoned-DOING recovery semantics as graphDoingTimeoutMinutes,
         * applied to the fulltext (BM25) status.
         * 与 graphDoingTimeoutMinutes 同款恢复语义，作用于全文（BM25）状态。
         */
        private long fulltextDoingTimeoutMinutes = 30L;
        /** Concurrent document-level embedding jobs. */
        private int embeddingConcurrency = 2;
        /** S3 persistent indexing task queue & in-process consumer settings. */
        private Persistent persistent = new Persistent();

        @Data
        public static class Persistent {
            /** S3-01: route manual single-document FULLTEXT indexing through PostgreSQL persistent tasks. */
            private boolean bm25SingleDocEnabled = true;
            /** S3-03: route EMBEDDING indexing tasks through PostgreSQL persistent tasks with versioned publish. */
            private boolean embeddingEnabled = true;
            /** S3-03: route GRAPH indexing tasks through PostgreSQL persistent tasks with cross-process lock. */
            private boolean graphEnabled = true;
            /** S3-03: route multi-item and full-KB indexing batches through PostgreSQL persistent batches. */
            private boolean batchEnabled = true;
            /** Lease duration in seconds for cross-process graph write locks. */
            private long graphLockLeaseSeconds = 180L;
            /** Wait timeout in seconds when acquiring a cross-process graph write lock. */
            private long graphLockWaitSeconds = 10L;
            /** Whether the in-process persistent task consumer polls & claims tasks (set false during drain/rollback or crash tests). */
            private boolean consumerEnabled = true;
            /**
             * S4-01: task types this process is allowed to claim (e.g. {@code FULLTEXT},
             * {@code EMBEDDING}, {@code GRAPH}). Empty list disables claiming while leaving
             * optional recovery/reconciliation active.
             */
            private List<String> claimTypes = new ArrayList<>(List.of("FULLTEXT", "EMBEDDING", "GRAPH"));
            /** S4-01/S4-02: whether this process runs expired persistent lease recovery scans. */
            private boolean recoveryEnabled = true;
            /** S4-01/S4-02: whether this process runs open persistent batch reconciliation scans. */
            private boolean reconcileEnabled = true;
            /** S4-01/S4-02: whether legacy non-leased timeout recovery and graph cleanup retries run in this process. */
            private boolean legacyRecoveryEnabled = true;
            /** Poll interval in milliseconds for claiming due tasks. */
            private long pollIntervalMs = 500L;
            /** Lease duration in seconds calculated on PostgreSQL DB time. */
            private long leaseSeconds = 60L;
            /** Periodic lease renewal heartbeat interval in milliseconds while executing a task. */
            private long leaseRenewIntervalMs = 20_000L;
            /** Maximum execution attempts before terminal FAILED. */
            private int maxAttempts = 3;
            /** Base retry backoff in seconds for transient failures. */
            private long retryBaseDelaySeconds = 5L;
            /** Retry delay in seconds when an expired lease is returned to RETRY_WAIT. */
            private long leaseExpiredRetryDelaySeconds = 2L;
            /** S4-02: bounded wait in milliseconds for an in-flight task to finish after stopping new claims on shutdown. */
            private long shutdownDrainTimeoutMs = 15_000L;
        }
    }

    @Data
    public static class AsyncExecution {
        private Executor chat = new Executor(4, 8, 20);
        /** Dedicated batch-indexing workers; graph writes remain independently serialized. */
        private Executor indexing = new Executor(2, 2, 50);
        private Executor background = new Executor(1, 2, 20);
        private Executor workflow = new Executor(1, 2, 10);
        private Executor images = new Executor(1, 2, 10);
        private int taskSchedulerPoolSize = 2;
        private int lockRenewSchedulerPoolSize = 2;
    }

    @Data
    public static class Executor {
        private int corePoolSize = 1;
        private int maxPoolSize = 1;
        private int queueCapacity = 0;

        public Executor() {
        }

        public Executor(int corePoolSize, int maxPoolSize, int queueCapacity) {
            this.corePoolSize = corePoolSize;
            this.maxPoolSize = maxPoolSize;
            this.queueCapacity = queueCapacity;
        }
    }

    @Data
    public static class OpenRouterSync {
        private boolean enabled = true;
        private String platformName = "OpenRouter";
        private String cron = "0 0 4 * * *";
        private String zone = "Asia/Shanghai";
        /** Lightweight probes after the daily catalog synchronization. */
        private boolean healthCheckEnabled = true;
        /** One low-volume checkpoint per day; the catalog sync remains at 04:00. */
        private String healthCheckCron = "0 0 16 * * *";
        /** Trigger full discovery when fewer than this many free text models remain usable. */
        private int healthCheckMinActiveModels = 5;
        /** Safety cap for one lightweight health-check batch. */
        private int healthCheckMaxProbesPerRun = 5;
        /** QUEUED/RUNNING audit rows older than this cannot still own the 30-minute lock. */
        private int activeRunTimeoutMinutes = 35;
        /** Delay a recovery catalog request after OpenRouter responds with 429. */
        private int rateLimitBackoffMinutes = 60;
        /** Do not immediately retry a rate-limited provider by default. */
        private boolean rateLimitRetryEnabled = false;
        private int minContextTokens = 8192;
        private int maxCatalogP50LatencyMs = 4000;
        private double minCatalogThroughputTps = 12D;
        private double minCatalogUptime1d = 98D;
        private int maxProbeTtftMs = 6000;
        private int maxProbeTotalMs = 15000;
        private int connectTimeoutMs = 5000;
        private int requestTimeoutMs = 20000;
        private int probeIntervalMs = 10000;
        private int maxProbesPerRun = 20;
        private int minActiveModels = 10;
        private int catchUpAfterHours = 26;
        private List<String> protectedModels = new ArrayList<>();
    }

    @Data
    public static class GraphStore {
        /**
         * Emergency rollback switch: false restores the legacy per-statement
         * DriverManager connection path (no pooling, one fresh connection per
         * Cypher statement).
         */
        private boolean poolEnabled = true;
        /**
         * Pool ceiling. Graph writes are globally serialized (one connection)
         * and retrieval graph-route concurrency is bounded by the retrieval
         * executor, so a small pool covers the peak with headroom.
         */
        private int poolMaxSize = 4;
        private int poolMinIdle = 1;
        private long poolConnectionTimeoutMs = 8000;
        private long poolMaxLifetimeMs = 1800000;
    }

    @Data
    public static class Retrieval {
        /** Maximum number of vector/graph retrieval tasks running concurrently. */
        private int concurrency = 4;
        /**
         * Bounded backlog for retrieval tasks. A small bounded queue makes
         * overload fail fast instead of letting timed-out work accumulate.
         */
        private int queueCapacity = 8;
        /** Maximum wait for pgvector retrieval. */
        private long vectorTimeoutMs = 5000;
        /** Maximum wait for graph retrieval, including entity extraction by LLM. */
        private long graphTimeoutMs = 30000;
        /** PostgreSQL-backed BM25 branch. Disabled in plain unit construction; application.yml enables it. */
        private Bm25 bm25 = new Bm25();
        /** Retries for transient route failures; empty results are never retried. */
        private int retryCount = 1;
        /** Maximum time spent waiting for a rerank service. */
        private long rerankTimeoutMs = 3000;
        /** Maximum candidates sent to the cross-encoder reranker. */
        private int rerankCandidateLimit = 15;
        /** Consecutive rerank failures before opening the circuit. */
        private int rerankFailureThreshold = 3;
        /** Rerank circuit-open duration. */
        private long rerankCircuitOpenMs = 60000;
        /**
         * Keep reranked candidates whose score reaches this fraction of the
         * top score. A relative threshold is stable across score calibrations.
         */
        private double rerankRelativeScoreThreshold = 0.30D;
        /** Minimum candidates retained after applying the rerank score cutoff. */
        private int rerankMinCandidates = 0;
        /** Absolute cross-encoder relevance floor; open chat must be able to reject every candidate. */
        private double rerankAbsoluteScoreThreshold = 0.30D;
        /** Fail-open is unsafe for open chat because an unavailable reranker can inject unrelated context. */
        private boolean relevanceGateFailOpen = false;
        /** Raw vector evidence above this score may survive when the reranker is unavailable. */
        private double fallbackHighConfidenceVectorScore = 0.82D;
        /** CPU-only candidate gate before the remote reranker call. */
        private boolean preRerankGateEnabled = true;
        /** Weak vector-only candidates below this score need informative lexical overlap. */
        private double preRerankVectorScoreFloor = 0.70D;
        /**
         * Graph candidates at or above this route rank survive the no-reranker
         * fallback gate: their route already applied lexical and diversity
         * selection, while rephrased evidence has no literal query overlap.
         */
        private int fallbackGraphRankFloor = 2;
        /** Cap on graph candidates exempted by the fallback rank floor. */
        private int fallbackGraphMaxExemptions = 2;
        /** Label evidence (document chunk vs. inferred graph relation) when injecting context. */
        private boolean evidenceLabelingEnabled = true;
        /** Recency share used only after episodic candidates pass semantic relevance checks. */
        private double episodicRecencyWeight = 0.20D;
        /** Age at which the episodic recency contribution decays to one half. */
        private double episodicRecencyHalfLifeDays = 30D;
        /** Small importance tie-breaker used only for explicit temporal episodic queries. */
        private double episodicImportanceWeight = 0.05D;
        /** Hard upper bound for retrieved context tokens. */
        private int contextMaxTokens = 4000;
        /** Tokens reserved for the generated answer. */
        private int contextReservedOutputTokens = 1800;
        /** Conservative reserve for the two-message chat window. */
        private int contextReservedHistoryTokens = 1000;
        /** Fraction of model input kept as a safety margin. */
        private double contextSafetyRatio = 0.08D;
        /** Soft maximum selected chunks from one document before refill. */
        private int contextPerDocumentLimit = 2;
        /** Maximum fraction of context tokens used by graph relation summaries. */
        private double graphDescriptionTokenRatio = 0.20D;
        /** Maximum graph relation descriptions returned before fusion. */
        private int graphDescriptionLimit = 3;
        /**
         * Number of top vector candidates protected from RRF eviction when
         * hybrid retrieval has no successful reranker.
         */
        private int hybridProtectedVectorCount = 1;
        /** Minimum vector score lead over rank 2 required for protection. */
        private double hybridVectorProtectionMinMargin = 0.05D;

        @Data
        public static class Bm25 {
            /** Master switch for indexing, readiness and online retrieval. */
            private boolean enabled = false;
            /** Build the lexical index whenever a knowledge document is indexed. */
            private boolean autoIndex = false;
            /** Independent route timeout; BM25 must not inherit the vector timeout. */
            private long timeoutMs = 5000;
            /** Per-route candidate cap before RRF/reranking. */
            private int topK = 5;
            /** Okapi BM25 term-frequency saturation parameter. */
            private double k1 = 1.2D;
            /** Okapi BM25 document-length normalization parameter. */
            private double b = 0.75D;
            /** Defensive query expansion bound for CJK n-grams and identifiers. */
            private int maxQueryTerms = 128;
            /** Terms above this scoped document-frequency ratio do not contribute to BM25. */
            private double maxDocumentFrequencyRatio = 0.85D;
            /** Avoid document-frequency suppression in very small corpora. */
            private int documentFrequencyFilterMinDocuments = 20;
            /** Stored with each index build so analyzer changes force a rebuild. */
            private String analyzerVersion = "cjk-bigram-trigram-ident-v1";
            /**
             * 就绪门控本地缓存 TTL。该门控在每个聊天请求的关键路径上执行，
             * 不缓存时每次都要一趟远程 SQL（跨境/内网 WAN 下百毫秒级）；
             * 索引构建低频，短 TTL 的两个陈旧方向都安全：未就绪→少走一路
             * BM25（VECTOR 仍可用）；已就绪但索引失效→检索器报错被通道
             * 失败兜底吞掉。0 或负数 = 关闭缓存（每次直查）。
             * Local cache TTL for the readiness gate evaluated on every chat
             * request's critical path; without it each turn pays one remote SQL
             * round trip. Both staleness directions are safe under a short TTL.
             * Zero or negative disables caching (query every time).
             */
            private long readinessCacheTtlMs = 30_000L;
        }
    }

    @Data
    public static class IntentRouting {
        /** Master switch for production intent routing. */
        private boolean enabled = true;
        /**
         * 意图不明确（识别弃权，或有分数但未激活任何路由能力而兜底）时的回退宽度。
         * false（默认）= 窄回退：只走最便宜最稳的 VECTOR；BM25 仅在
         * EXACT_IDENTIFIER 明确信号时附加；GRAPH 只在确定 RELATIONSHIP 意图
         * （GRAPH_REQUIRED 激活）时执行。GRAPH 锚点未命中会触发远程 LLM 实体
         * 抽取（秒级）且实测普遍返回空，不应进入"不确定"的默认套餐。
         * true = 旧版宽回退（V+G+B 有什么查什么），仅供回滚对照。
         * Fallback width when the intent is ambiguous (recognizer abstained, or
         * scores present but no routing capability activated). false (default)
         * is the narrow fallback: VECTOR only — the cheapest safe route; BM25
         * joins only on an explicit EXACT_IDENTIFIER signal and GRAPH only on a
         * confident RELATIONSHIP intent. true restores the legacy wide
         * baseline for rollback comparison.
         */
        private boolean graphOnUncertain = false;
        /** Keep the trained three-head classifier available for a later release, but off by default. */
        private boolean classifierEnabled = false;
        /** Versioned multi-label routing classifier artifact. */
        private String classifierResource = "classpath:rag/retrieval-router-v1.json";
        /** Optional deployment-pinned SHA-256. Blank still performs structural/model checks. */
        private String classifierSha256 = "";
        /** Route-plan prototype catalog used while classifierEnabled is false. */
        private String routePrototypeResource = "classpath:rag/retrieval-route-prototypes.zh-CN.json";
        /** Legacy intent prototype settings retained for compatibility with offline tooling. */
        private String prototypeResource = "classpath:rag/intent-prototypes.zh-CN.json";
        private double minTopScore = 0.78D;
        private double minScoreMargin = 0.05D;
    }

    @Data
    public static class KnowledgeScopeGate {
        /** Master switch; failures always degrade to UNCERTAIN and continue retrieval. */
        private boolean enabled = true;
        /** S4-01/S4-02: whether this process runs scheduled route-profile rebuild/recovery/warm-up scans. */
        private boolean schedulerEnabled = true;
        /** Bounded immutable profiles generated for one knowledge base. */
        /** Maximum adaptive profile count; the server hard cap is applied after this setting. */
        private int profileLimit = ZhiMeshConstant.CharacterConstant.MAX_KNOWLEDGE_SCOPE_PROFILE_VECTORS;
        /** Maximum deterministic candidate texts embedded by one background build. */
        private int candidatePoolLimit = 256;
        /** Defensive character limit before a candidate is embedded. */
        private int profileTextMaxChars = 1000;
        /** Redis MGET hard wait; timeout always fails open. */
        private long redisTimeoutMs = 50L;
        /** Versioned Redis bundle lifetime. Active bundles are refreshed before expiry. */
        private long redisTtlHours = 24L;
        /** Coalesces concurrent item indexing completions into one KB-level rebuild. */
        private long rebuildDebounceMs = 5000L;
        /** Lease for the cross-instance profile build lock. */
        private long buildLockSeconds = 300L;
        /** Stored in each immutable release so algorithm changes force rebuilding. */
        private String generatorVersion = "kb-route-profile-v1";
        /** Redis failures before online profile reads temporarily short-circuit. */
        private int cacheFailureThreshold = 3;
        /** Circuit-open duration after repeated Redis failures. */
        private long cacheCircuitOpenMs = 30000L;
        /** Below this maximum profile score, a fresh complete scope is clearly unrelated. */
        private double unrelatedMaxScore = 0.60D;
        /** Above this score the request is related; stale profiles may only use this positive outcome. */
        private double relatedMinScore = 0.82D;
        /** Minimum number of valid profile vectors required before a KB may be negatively excluded. */
        private int minProfilesForNegativeDecision = 3;
    }

    /**
     * 长期记忆配置项。
     * <p>
     * Long-term memory configuration.
     */
    @Data
    public static class Memory {
        /**
         * 向量检索旧记忆时的最低相似度阈值。默认 {@link ZhiMeshConstant#LONG_TERM_MEMORY_MIN_SCORE_DEFAULT}。
         * <p>
         * Minimum similarity score for retrieving existing memories during extraction.
         */
        private double minScore = ZhiMeshConstant.LONG_TERM_MEMORY_MIN_SCORE_DEFAULT;
        /** Minimum similarity used when recalling semantic or episodic memory for a new answer. */
        private double retrieveMinScore = 0.65D;
        /** Higher threshold for bounded AUTO probes on implicit memory requests. */
        private double autoProbeMinScore = 0.72D;
        /** Candidates fetched from each memory store before AUTO reranking. */
        private int autoProbeCandidateResults = 5;
        /** Final accepted memories per store for AUTO after relevance checks. */
        private int autoProbeMaxResults = 2;
        /** Candidates fetched from the selected memory store(s) for explicit recall. */
        private int explicitCandidateResults = 5;
        /** Final accepted memories per store for explicit recall. */
        private int explicitMaxResults = 3;
        /** Near-duplicate episodic events at or above this score are not written again. */
        private double episodicDedupMinScore = 0.92D;
        /** Maximum time an async semantic-memory task waits for the character lock. */
        private long updateLockWaitMs = 120000L;
        /** Renewable lease used by the cross-instance semantic-memory update lock. */
        private long updateLockLeaseMs = 60000L;
    }

    @Data
    public static class Conversation {
        /** Legacy rollout flag; stateful chat now always resolves a Conversation. */
        private boolean enabled = true;
        /** Legacy rollout flag; characterUuid-only chat now always resolves the default Conversation. */
        private boolean autoCreateDefault = true;
        /** Legacy rollout flag; new chat messages now always persist Conversation ownership. */
        private boolean messageDualWrite = true;
        /** Maximum tokens retained from previous messages in one conversation. */
        private int shortMemoryMaxHistoryTokens = 8192;
        /** Tokens reserved for the model response instead of short-term memory. */
        private int shortMemoryReservedOutputTokens = 2048;
        /** Fraction of the model input kept for estimation error and non-message overhead. */
        private double shortMemorySafetyRatio = 0.08D;
        /** Sliding TTL refreshed on successful Redis writes; zero keeps explicit-delete semantics. */
        private Duration shortMemoryTtl = Duration.ZERO;
        /** Defensive maximum for one serialized memory value. */
        private int shortMemoryMaxValueBytes = 1_048_576;
        /** Fail a concurrent turn after this wait instead of silently losing messages. */
        private Duration shortMemoryTurnLockWait = Duration.ofSeconds(2);
        /** Lease used by the renewable distributed turn lock. */
        private Duration shortMemoryTurnLockLease = Duration.ofSeconds(30);
    }

    /**
     * LLM 工具调用循环配置。
     * <p>
     * LLM tool-calling loop settings. Guardrails (timeout/truncation) apply to
     * builtin tools; MCP tools opt in via mcpGuardrailsEnabled (default on).
     */
    @Data
    public static class Agent {
        /** Maximum recursive tool-call rounds for one chat request. */
        private int maxToolIterations = 8;
        /** Maximum execution time for one builtin (non-MCP) tool call. */
        private long toolTimeoutMs = 60000;
        /** Maximum characters of a builtin tool result injected back into the model. */
        private int toolResultMaxChars = 4000;
        /**
         * 同一请求内同一工具的连续失败熔断阈值：达到后本请求不再执行该工具，
         * 熔断说明作为工具结果回喂模型（成功一次即清零）。防止模型每轮重试
         * 一个已死的外部工具（实测 fetch 连续失败 13 次仍被重试）。0=关闭。
         * Consecutive-failure breaker per tool within one request: at the cap
         * the tool is no longer executed and a breaker notice is fed back to
         * the model instead (one success resets the count). Zero disables it.
         */
        private int maxToolFailuresPerTool = 3;
        /** Global fallback for the agentic switch: effective agentic = this flag AND character.is_agentic; false restores the pre-agentic single-shot chat for everyone (rollback path for migration 044). */
        private boolean defaultAgenticEnabled = true;
        /**
         * 调用者身份注入开关：agentic 生效路径的 system message 是否在 dateContext
         * 之后追加当前对话用户身份行（"当前对话用户：{name}…"，供模型解析"我/本人"
         * 的指代并以该身份办理业务）。false 时不追加，system message 与注入改造前
         * 逐字节一致（独立回退开关）；与 default-agentic-enabled（整体 agentic
         * 回退）正交，仅控制身份行这一处追加。
         * Whether the caller identity line is appended to the agentic system
         * message (after dateContext) so the model can resolve "I/myself"
         * references and act for the current chat user. false skips the line
         * and the system message stays byte-for-byte identical to the
         * pre-injection state (standalone rollback switch); orthogonal to
         * default-agentic-enabled, which rolls back the whole agentic path.
         */
        private boolean callerIdentityInjectionEnabled = true;
        /**
         * 实际工具清单注入开关：agentic 生效路径的 system message 是否在末尾追加
         * 一行「当前实际可用工具：…；未列出的工具不可用，不要尝试调用。」（清单 =
         * 本请求实际装配的工具名，空装配时显式告知「无」）。角色提示词的【能力清单】
         * 是静态文案，用户未启用 MCP 时被点名的工具并未装配，模型据此幻觉调用并
         * 重试（2026-10-30 生产实测同一请求 229.8s）；本行在工具发现之后注入，从
         * 源头告知真实清单。false 时不追加，system message 与注入前逐字节一致
         * （独立回退开关）；与 caller-identity-injection-enabled 同款契约，仅控制
         * 清单行这一处追加。
         * Whether the actually-assembled tool manifest line is appended to the
         * end of the agentic system message ("currently available tools: …;
         * tools not listed are unavailable, do not attempt to call them";
         * the manifest lists the tools actually wired for this request, and
         * an empty assembly is stated as "none"). The prompt's capability
         * list is static copy: when the user has not enabled MCP the named
         * tools are not wired, and the model hallucinated calls and retried
         * on them (229.8s measured on one production request, 2026-10-30);
         * injected after tool discovery, this line tells the truth at the
         * source. false skips the line and the system message stays
         * byte-for-byte identical to the pre-injection state (standalone
         * rollback switch); same contract as caller-identity-injection-enabled,
         * controlling this one appended line only.
         */
        private boolean toolManifestInjectionEnabled = true;
        /**
         * data_query 快路径开关（C 项，v1）：命中「查本人假期余额」一类高置信只读
         * 问答时，跳过模型决策轮，服务端以 @caller 直通执行白名单只读工具
         * （get_leave_balance）并把结果注入消息链，把 2~3 轮 LLM 压到 1 轮（free 档
         * 每轮排队+慢吐字，2026-10-30 生产实测同一问题 229.8s）。未命中/工具未装配/
         * 执行失败/恢复轮一律回退正常循环，行为与改造前逐字节一致；只读白名单硬编码
         * 在 DataQueryFastPath（写入类永不进入，非配置）。false = 整条快路径关闭
         * （独立回退开关）；与 tool-manifest-injection-enabled 同组，仅控制这一处分流。
         * The data_query fast-path switch (item C, v1): when a high-confidence
         * read-only question of the "check my own leave balance" family hits,
         * the model's decision round is skipped — the server directly executes
         * the whitelisted read-only tool (get_leave_balance) as @caller and
         * injects the result into the message chain, compressing 2-3 LLM
         * rounds into 1 (every round on the free tier queues and streams
         * slowly; 229.8s measured for this very question in production,
         * 2026-10-30). No hit / tool not wired / execution failure / a resumed
         * round always fall back to the normal loop, byte-for-byte as before
         * the change; the read-only whitelist is hardcoded in
         * DataQueryFastPath (write-shaped tools never enter, not a
         * configuration). false disables the whole fast path (standalone
         * rollback switch); same group as tool-manifest-injection-enabled,
         * controlling this one diversion only.
         */
        private boolean dataQueryFastpathEnabled = true;
        /**
         * Agentic 循环控制层总闸（ForcedToolFirst 强制工具优先 / VerifyGate 两级
         * 验证续环 / LoopProfile 档案分级）：控制层三块逻辑是否生效由它统一裁决，
         * 下方三个子开关仅在总闸为 true 时才被读取。false = 循环控制层整体关闭，
         * 流式/阻塞双路径与控制层落地前逐字节一致（一键回退开关，沿用
         * default-agentic-enabled 的回退先例）；与 default-agentic-enabled 正交：
         * 后者回退整个 agentic 路径，本开关只回退循环控制层这一层。
         * Master switch for the agentic loop-control layer (ForcedToolFirst /
         * VerifyGate / LoopProfile): it gates the whole layer and the three
         * sub-switches below are consulted only when it is true. false turns
         * the layer off entirely and both the streaming and blocking paths
         * stay byte-for-byte identical to the pre-loop-control state (one-shot
         * rollback switch, following the default-agentic-enabled precedent);
         * orthogonal to default-agentic-enabled, which rolls back the whole
         * agentic path — this one rolls back only the loop-control layer.
         */
        private boolean loopControlEnabled = true;
        /**
         * 强制工具优先开关（ForcedToolFirst）：问题命中个人数据特征（第一人称
         * 必要 + 假期/工单/报销等保守词表硬编码，守卫风格同 DataQueryFastPath）
         * 且本请求装配了 MCP 工具时，system message 追加一行策略指令（涉及当前
         * 用户个人数据且可用工具可查的，必须先调用工具查询，禁止凭记忆或常识
         * 作答）；循环以 tool_calls=0 收敛且特征命中且工具在场时打回一次（合成
         * nudge 消息回喂，至多 1 次）。动机：数据类问题是否调工具此前完全取决于
         * 模型自觉（实测 deepseek-flash 无工具直出并打太极）。data_query 快路径
         * 命中优先于此机制（fastpath 本身就是工具调用，天然满足）。false = 该
         * 策略整体关闭（指令追加与打回都不发生，独立回退开关），仅控制这一处
         * 策略；受 loop-control-enabled 总闸约束，总闸 false 时本开关不被读取。
         * The forced-tool-first switch (ForcedToolFirst): when the question
         * hits the personal-data signature (first-person required plus a
         * conservative hardcoded domain lexicon — leave/ticket/expense…,
         * guard style as in DataQueryFastPath) and MCP tools are wired for
         * the request, one policy line is appended to the system message
         * (any current-user personal data answerable by an available tool
         * must be queried first; answering from memory or common knowledge is
         * forbidden), and a loop that converges with tool_calls=0 while the
         * signature hits and tools are present is nudged back once (a
         * synthesized nudge message fed back, at most once). Motivation:
         * whether data questions call tools at all previously depended on
         * model discipline (deepseek-flash measured answering toollessly and
         * deflecting). A data_query fast-path hit takes precedence over this
         * mechanism (the fast path is itself a tool call and trivially
         * satisfies it). false disables the whole policy (neither the
         * appended line nor the nudge happens; standalone rollback switch),
         * controlling this one policy only; gated by the loop-control-enabled
         * master switch — when the master is false this switch is not
         * consulted.
         */
        private boolean forcedToolFirstEnabled = true;
        /**
         * Tier1 可疑升级验证开关（VerifyGate Tier1）：终答出现可疑信号（任一工具
         * success=false 或结果空/极短，或终答含缺口措辞——无法确认/以…为准/建议
         * 咨询……——而可用工具未穷尽）时，发起一次独立小判定调用（小 max_tokens，
         * v1 用当前角色模型）判「终答是否有工具结果支撑」，无支撑则回喂判词续环
         * 一轮（计入 depth，受 max-tool-iterations 约束）；每问至多 1 次，判定
         * 调用异常 fail-open（视为通过）。Tier0 同请求自检指令不走本开关：随
         * loop-control-enabled 总闸恒启用于 agentic 工具轮。false = Tier1 判定
         * 调用与判词回喂整体关闭（独立回退开关）；受总闸约束，总闸 false 时本
         * 开关不被读取。
         * The Tier1 suspicious-escalation switch (VerifyGate Tier1): when the
         * final answer shows a suspicious signal (any tool success=false or an
         * empty/very short result, or gap wording — cannot confirm / subject
         * to … / please consult … — while usable tools are not exhausted),
         * one separate small verification call is made (small max_tokens, v1
         * uses the current character model) to judge whether the final answer
         * is supported by tool results; if not, the verdict is fed back to
         * loop one more round (counted in depth, bounded by
         * max-tool-iterations); at most once per question, and a failed
         * verification call fails open (treated as passed). The Tier0
         * same-request self-check instruction is NOT governed by this switch:
         * it follows the loop-control-enabled master and always applies to
         * agentic tool rounds. false disables the Tier1 verification call
         * and verdict feedback entirely (standalone rollback switch); gated
         * by the master switch — when the master is false this switch is
         * not consulted.
         */
        private boolean verifyEscalationEnabled = true;
        /**
         * DEEP 档计划指令注入开关（LoopProfile DEEP）：问题命中多步信号（多分句/
         * 多动词 + 工具在场，或显式「先…再…」编排）时，system message 追加计划
         * 指令（先内部列 ≤3 步计划再执行，计划不作为正文输出）。FAST /
         * TOOL_FIRST 档不受本开关影响；轮次上限沿用 max-tool-iterations 现值，
         * 不另设。false = 不注入计划指令（独立回退开关），仅控制这一处注入；受
         * loop-control-enabled 总闸约束，总闸 false 时本开关不被读取。
         * The DEEP-profile plan-directive switch (LoopProfile DEEP): when the
         * question hits a multi-step signature (multiple clauses/verbs with
         * tools present, or an explicit "first … then …" orchestration), a
         * plan directive is appended to the system message (list an internal
         * plan of at most 3 steps before executing; the plan is not emitted
         * as body text). FAST / TOOL_FIRST profiles are unaffected by this
         * switch; the round ceiling stays at the existing max-tool-iterations
         * value, no separate cap. false skips the plan-directive injection
         * (standalone rollback switch), controlling this one injection only;
         * gated by the loop-control-enabled master switch — when the master
         * is false this switch is not consulted.
         */
        private boolean planDirectiveEnabled = true;
        /**
         * MCP 工具是否纳入超时/截断护栏。默认 true：MCP fetch 这类外呼工具
         * 不设超时会拖满传输层自身上限，抓回的大网页全文回喂也会撑爆输入
         * token。false = 旧版直连行为（回滚开关）。
         * Whether MCP tool calls join the timeout/truncation guardrails.
         * Default true: without a cap an MCP fetch runs to the transport's own
         * limit and a large fetched page re-enters the model untruncated.
         * false keeps the legacy direct-call behavior (rollback switch).
         */
        private boolean mcpGuardrailsEnabled = true;
        /** Lazy TTL (hours) for pending suspension checkpoints; expiry is judged on read, without a scheduled job. */
        private int pendingTtlHours = 24;
        /** Maximum suspensions (ask_user / approval) within one tool chain before the model must wrap up instead of suspending again. Wired since the T4 suspend/resume kernel: consumed via ToolContext.suspensionCount, inherited across resumes. */
        private int maxSuspensions = 3;
    }
}
