package com.pppp.zhimesh.common.knowledge.rag;
import com.pppp.zhimesh.common.platform.rag.RetrievedCandidate;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.rag.VectorEvidenceRetriever;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.indexing.persistent.IndexTaskType;
import com.pppp.zhimesh.common.indexing.persistent.PublishedIndexBuildLookup;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.spi.model.embedding.EmbeddingModelFactory;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;

import java.util.*;
import java.util.function.Function;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_BREAK_SEARCH;
import static dev.langchain4j.internal.Utils.getOrDefault;
import static dev.langchain4j.internal.ValidationUtils.*;
import static dev.langchain4j.spi.ServiceHelper.loadFactories;

/**
 * 复制dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever并做了少许改动；
 * 增加支持：缓存命中的向量以便后续记录到数据库中
 */
@Slf4j
public class ZhiMeshEmbeddingStoreContentRetriever implements VectorEvidenceRetriever {

    public static final Function<Query, Integer> DEFAULT_MAX_RESULTS = (query) -> 3;
    public static final Function<Query, Double> DEFAULT_MIN_SCORE = (query) -> 0.0;
    public static final Function<Query, Filter> DEFAULT_FILTER = (query) -> null;

    public static final String DEFAULT_DISPLAY_NAME = "Default";

    private final EmbeddingStore<TextSegment> embeddingStore;
    private final EmbeddingModel embeddingModel;
    private final Embedding queryEmbedding;
    private final List<Content> prefetchedContents;

    private final Function<Query, Integer> maxResultsProvider;
    private final Function<Query, Double> minScoreProvider;
    private final Function<Query, Filter> filterProvider;

    private final String displayName;

    /**
     * 新增的特性: 命中的向量及对应的分数
     */
    private final Map<String, Double> embeddingToScore = new HashMap<>();

    private final boolean breakIfSearchMissed;
    private final Set<String> knowledgeBaseUuids;

    public ZhiMeshEmbeddingStoreContentRetriever(EmbeddingStore<TextSegment> embeddingStore,
                                             EmbeddingModel embeddingModel) {
        this(
                DEFAULT_DISPLAY_NAME,
                embeddingStore,
                embeddingModel,
                null,
                null,
                DEFAULT_MAX_RESULTS,
                DEFAULT_MIN_SCORE,
                DEFAULT_FILTER,
                false
        );
    }

    public ZhiMeshEmbeddingStoreContentRetriever(EmbeddingStore<TextSegment> embeddingStore,
                                             EmbeddingModel embeddingModel,
                                             int maxResults) {
        this(
                DEFAULT_DISPLAY_NAME,
                embeddingStore,
                embeddingModel,
                null,
                null,
                (query) -> maxResults,
                DEFAULT_MIN_SCORE,
                DEFAULT_FILTER,
                false
        );
    }

    public ZhiMeshEmbeddingStoreContentRetriever(EmbeddingStore<TextSegment> embeddingStore,
                                             EmbeddingModel embeddingModel,
                                             Integer maxResults,
                                             Double minScore) {
        this(
                DEFAULT_DISPLAY_NAME,
                embeddingStore,
                embeddingModel,
                null,
                null,
                (query) -> maxResults,
                (query) -> minScore,
                DEFAULT_FILTER,
                false
        );
    }

    private ZhiMeshEmbeddingStoreContentRetriever(String displayName,
                                              EmbeddingStore<TextSegment> embeddingStore,
                                              EmbeddingModel embeddingModel,
                                              Embedding queryEmbedding,
                                              List<Content> prefetchedContents,
                                              Function<Query, Integer> dynamicMaxResults,
                                              Function<Query, Double> dynamicMinScore,
                                              Function<Query, Filter> dynamicFilter,
                                              Boolean breakIfSearchMissed) {
        this(
                displayName,
                embeddingStore,
                embeddingModel,
                queryEmbedding,
                prefetchedContents,
                dynamicMaxResults,
                dynamicMinScore,
                dynamicFilter,
                breakIfSearchMissed,
                Set.of()
        );
    }

    public ZhiMeshEmbeddingStoreContentRetriever(String displayName,
                                                 EmbeddingStore<TextSegment> embeddingStore,
                                                 EmbeddingModel embeddingModel,
                                                 Embedding queryEmbedding,
                                                 List<Content> prefetchedContents,
                                                 Function<Query, Integer> dynamicMaxResults,
                                                 Function<Query, Double> dynamicMinScore,
                                                 Function<Query, Filter> dynamicFilter,
                                                 Boolean breakIfSearchMissed,
                                                 Set<String> knowledgeBaseUuids) {
        this.displayName = getOrDefault(displayName, DEFAULT_DISPLAY_NAME);
        this.embeddingStore = ensureNotNull(embeddingStore, "embeddingStore");
        this.embeddingModel = ensureNotNull(
                getOrDefault(embeddingModel, ZhiMeshEmbeddingStoreContentRetriever::loadEmbeddingModel),
                "embeddingModel"
        );
        this.queryEmbedding = queryEmbedding;
        this.prefetchedContents = prefetchedContents == null ? null : List.copyOf(prefetchedContents);
        this.maxResultsProvider = getOrDefault(dynamicMaxResults, DEFAULT_MAX_RESULTS);
        this.minScoreProvider = getOrDefault(dynamicMinScore, DEFAULT_MIN_SCORE);
        this.filterProvider = getOrDefault(dynamicFilter, DEFAULT_FILTER);
        this.breakIfSearchMissed = Boolean.TRUE.equals(breakIfSearchMissed);
        this.knowledgeBaseUuids = knowledgeBaseUuids == null ? Set.of() : Set.copyOf(knowledgeBaseUuids);
    }

    private static EmbeddingModel loadEmbeddingModel() {
        Collection<EmbeddingModelFactory> factories = loadFactories(EmbeddingModelFactory.class);
        if (factories.size() > 1) {
            throw new RuntimeException("Conflict: multiple embedding models have been found in the classpath. " +
                    "Please explicitly specify the one you wish to use.");
        }

        for (EmbeddingModelFactory factory : factories) {
            return factory.create();
        }

        return null;
    }

    public static ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder builder() {
        return new ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder();
    }

    public static class ZhiMeshEmbeddingStoreContentRetrieverBuilder {

        private String displayName;
        private EmbeddingStore<TextSegment> embeddingStore;
        private EmbeddingModel embeddingModel;
        private Embedding queryEmbedding;
        private List<Content> prefetchedContents;
        private Function<Query, Integer> dynamicMaxResults;
        private Function<Query, Double> dynamicMinScore;
        private Function<Query, Filter> dynamicFilter;

        private Boolean breakIfSearchMissed;
        private Set<String> knowledgeBaseUuids = Set.of();

        ZhiMeshEmbeddingStoreContentRetrieverBuilder() {
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder maxResults(Integer maxResults) {
            if (maxResults != null) {
                dynamicMaxResults = (query) -> ensureGreaterThanZero(maxResults, "maxResults");
            }
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder minScore(Double minScore) {
            if (minScore != null) {
                dynamicMinScore = (query) -> ensureBetween(minScore, 0, 1, "minScore");
            }
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder filter(Filter filter) {
            if (filter != null) {
                dynamicFilter = (query) -> filter;
            }
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder displayName(String displayName) {
            this.displayName = displayName;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder embeddingStore(EmbeddingStore<TextSegment> embeddingStore) {
            this.embeddingStore = embeddingStore;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder embeddingModel(EmbeddingModel embeddingModel) {
            this.embeddingModel = embeddingModel;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder queryEmbedding(Embedding queryEmbedding) {
            this.queryEmbedding = queryEmbedding;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetrieverBuilder prefetchedContents(List<Content> prefetchedContents) {
            this.prefetchedContents = prefetchedContents;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder dynamicMaxResults(Function<Query, Integer> dynamicMaxResults) {
            this.dynamicMaxResults = dynamicMaxResults;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder dynamicMinScore(Function<Query, Double> dynamicMinScore) {
            this.dynamicMinScore = dynamicMinScore;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder dynamicFilter(Function<Query, Filter> dynamicFilter) {
            this.dynamicFilter = dynamicFilter;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetrieverBuilder breakIfSearchMissed(boolean breakIfSearchMissed) {
            this.breakIfSearchMissed = breakIfSearchMissed;
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetrieverBuilder knowledgeBaseUuids(Set<String> knowledgeBaseUuids) {
            this.knowledgeBaseUuids = knowledgeBaseUuids == null ? Set.of() : Set.copyOf(knowledgeBaseUuids);
            return this;
        }

        public ZhiMeshEmbeddingStoreContentRetriever build() {
            return new ZhiMeshEmbeddingStoreContentRetriever(this.displayName, this.embeddingStore,
                    this.embeddingModel, this.queryEmbedding, this.prefetchedContents,
                    this.dynamicMaxResults, this.dynamicMinScore, this.dynamicFilter,
                    this.breakIfSearchMissed, this.knowledgeBaseUuids);
        }


        public String toString() {
            return "ZhiMeshEmbeddingStoreContentRetriever.ZhiMeshEmbeddingStoreContentRetrieverBuilder(displayName=" + this.displayName + ", embeddingStore=" + this.embeddingStore + ", embeddingModel=" + this.embeddingModel + ", hasQueryEmbedding=" + (this.queryEmbedding != null) + ", dynamicMaxResults=" + this.dynamicMaxResults + ", dynamicMinScore=" + this.dynamicMinScore + ", dynamicFilter=" + this.dynamicFilter + ", breakIfSearchMissed=" + this.breakIfSearchMissed + ")";
        }
    }

    /**
     * Creates an instance of an {@code EmbeddingStoreContentRetriever} from the specified {@link EmbeddingStore}
     * and {@link EmbeddingModel} found through SPI (see {@link EmbeddingModelFactory}).
     */
    public static ZhiMeshEmbeddingStoreContentRetriever from(EmbeddingStore<TextSegment> embeddingStore) {
        return builder().embeddingStore(embeddingStore).build();
    }

    @Override
    public List<Content> retrieve(Query query) {

        if (prefetchedContents != null && !prefetchedContents.isEmpty()) {
            int maxResults = maxResultsProvider.apply(query);
            double minScore = minScoreProvider.apply(query);
            List<Content> result = prefetchedContents.stream()
                    .filter(content -> vectorScore(content) >= minScore)
                    .limit(maxResults)
                    .toList();
            for (Content content : result) {
                Object embeddingId = content.textSegment().metadata().toMap().get("embedding_id");
                if (embeddingId != null) {
                    embeddingToScore.put(String.valueOf(embeddingId), vectorScore(content));
                }
            }
            if (breakIfSearchMissed && result.isEmpty()) {
                throw new BaseException(B_BREAK_SEARCH);
            }
            if (result.isEmpty()) {
                // B4 空返回插桩：预取路径的门后为空时，列出预取集的门前分数分布——
                // 区分「预取集本身空」与「minScore 门杀了全部候选」
                // B4 empty-return instrumentation: when the prefetched path is
                // empty past the gate, list the pre-gate score distribution of
                // the prefetched set — distinguishes "the prefetched set was
                // empty" from "minScore killed every candidate"
                List<Double> preGateScores = prefetchedContents.stream()
                        .map(ZhiMeshEmbeddingStoreContentRetriever::vectorScore)
                        .filter(score -> score > -1D)
                        .sorted(Comparator.reverseOrder())
                        .limit(5)
                        .toList();
                log.info("EMPTY_VECTOR_RETURN, retriever:{}, source:prefetched, minScore:{}, maxResults:{}, prefetchedCount:{}, preGateTopScores:{}",
                        displayName, minScore, maxResults, prefetchedContents.size(), preGateScores);
            }
            return result;
        }

        Embedding embeddedQuery = queryEmbedding != null
                ? queryEmbedding
                : embeddingModel.embed(query.text()).content();

        int requestedMaxResults = maxResultsProvider.apply(query);
        PublishedIndexBuildLookup buildLookup = resolveBuildLookup();
        boolean hasUnpublished = buildLookup != null && !knowledgeBaseUuids.isEmpty()
                && buildLookup.hasUnpublishedBuilds(knowledgeBaseUuids, IndexTaskType.EMBEDDING);
        int fetchLimit = hasUnpublished
                ? Math.max(requestedMaxResults * 4, requestedMaxResults + 16)
                : requestedMaxResults;

        EmbeddingSearchRequest searchRequest = EmbeddingSearchRequest.builder()
                .queryEmbedding(embeddedQuery)
                .maxResults(fetchLimit)
                .minScore(minScoreProvider.apply(query))
                .filter(filterProvider.apply(query))
                .build();

        EmbeddingSearchResult<TextSegment> searchResult = embeddingStore.search(searchRequest);
        List<EmbeddingMatch<TextSegment>> visibleMatches = filterPublishedMatches(
                searchResult.matches(), buildLookup, requestedMaxResults);

        List<Content> result = new ArrayList<>();
        int rank = 0;
        for (EmbeddingMatch<TextSegment> match : visibleMatches) {
            rank++;
            embeddingToScore.put(match.embeddingId(), match.score());
            log.info("embeddingToScore,embeddingId:{},score:{}", match.embeddingId(), match.score());
            TextSegment embedded = match.embedded();
            Map<String, Object> metadata = new LinkedHashMap<>(embedded.metadata().toMap());
            metadata.put(RetrievedCandidate.ROUTE, "vector");
            metadata.put(RetrievedCandidate.CONTENT_TYPE, RetrievedCandidate.ORIGINAL_SEGMENT);
            metadata.put(RetrievedCandidate.VECTOR_SCORE, match.score());
            metadata.put(RetrievedCandidate.VECTOR_RANK, rank);
            metadata.put("embedding_id", match.embeddingId());
            result.add(Content.from(TextSegment.from(embedded.text(), new Metadata(metadata))));
        }

//Determine whether to forcibly interrupt the query, if no match then stop further operations
        //判断是否要强行中断查询，没有命中则不再进行下一步操作（比如说请求LLM），直接抛出异常中断流程
        if (CollectionUtils.isEmpty(result)) {
            // B4 空返回插桩：门后为空时补一次去门对照查询（仅空返回时多一次检索，
            // 诊断期临时手段，调参完成后应移除或降级）——「库真没有」与「minScore 门
            // 杀了全部候选（附门前 top 分数）」在此对账；kB 作用域看 filter 表达式
            // B4 empty-return instrumentation: when the gated result is empty,
            // run one ungated probe search (one extra retrieval on empty only;
            // a temporary diagnostic-phase measure — remove or downgrade after
            // tuning) — reconciles "the store truly has nothing" against
            // "minScore killed every candidate" (with the pre-gate top scores);
            // the KB scope is visible in the filter expression
            double emptyMinScore = minScoreProvider.apply(query);
            List<Double> ungatedTopScores = embeddingStore.search(EmbeddingSearchRequest.builder()
                            .queryEmbedding(embeddedQuery)
                            .maxResults(maxResultsProvider.apply(query))
                            .minScore(0D)
                            .filter(filterProvider.apply(query))
                            .build())
                    .matches().stream()
                    .map(EmbeddingMatch::score)
                    .toList();
            log.info("EMPTY_VECTOR_RETURN, retriever:{}, source:store, minScore:{}, maxResults:{}, filter:{}, ungatedTopScores:{}",
                    displayName, emptyMinScore, maxResultsProvider.apply(query), filterProvider.apply(query), ungatedTopScores);
        }
        if (breakIfSearchMissed && CollectionUtils.isEmpty(result)) {
            log.warn("Embedding search missed,query:{}", query.text());
            throw new BaseException(B_BREAK_SEARCH);
        }
        return result;
    }

    private List<EmbeddingMatch<TextSegment>> filterPublishedMatches(
            List<EmbeddingMatch<TextSegment>> matches,
            PublishedIndexBuildLookup buildLookup,
            int maxResults) {
        if (matches == null || matches.isEmpty()) {
            return List.of();
        }
        if (buildLookup == null) {
            return matches.size() > maxResults ? matches.subList(0, maxResults) : matches;
        }
        Set<String> scope = new LinkedHashSet<>(knowledgeBaseUuids);
        if (scope.isEmpty()) {
            for (EmbeddingMatch<TextSegment> match : matches) {
                String kbUuid = match.embedded().metadata().getString(ZhiMeshConstant.MetadataKey.KB_UUID);
                if (kbUuid != null && !kbUuid.isBlank()) {
                    scope.add(kbUuid);
                }
            }
        }
        Map<String, String> activeByItem = scope.isEmpty()
                ? Map.of()
                : buildLookup.findActiveBuildUuids(scope, IndexTaskType.EMBEDDING);
        List<EmbeddingMatch<TextSegment>> filtered = new ArrayList<>(Math.min(matches.size(), maxResults));
        for (EmbeddingMatch<TextSegment> match : matches) {
            Metadata md = match.embedded().metadata();
            String itemUuid = md.getString(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID);
            String buildUuid = md.getString(ZhiMeshConstant.MetadataKey.INDEX_BUILD_UUID);
            if (PublishedIndexBuildLookup.isArtifactVisible(itemUuid, buildUuid, activeByItem)) {
                filtered.add(match);
                if (filtered.size() >= maxResults) {
                    break;
                }
            }
        }
        return filtered;
    }

    private static PublishedIndexBuildLookup resolveBuildLookup() {
        try {
            return SpringUtil.getBean(PublishedIndexBuildLookup.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static double vectorScore(Content content) {
        Object value = content.textSegment().metadata().toMap().get(RetrievedCandidate.VECTOR_SCORE);
        if (value instanceof Number number) return number.doubleValue();
        if (value == null) return -1D;
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return -1D;
        }
    }

    /**
     * zhimesh新增方法
     *
     * @return
     */
    public Map<String, Double> getRetrievedEmbeddingToScore() {
        return this.embeddingToScore;
    }

    /** Removes raw matches that were rejected by the request-level relevance gate. */
    public void retainRetrievedEmbeddings(Set<String> acceptedEmbeddingIds) {
        if (acceptedEmbeddingIds == null || acceptedEmbeddingIds.isEmpty()) {
            embeddingToScore.clear();
            return;
        }
        embeddingToScore.keySet().retainAll(acceptedEmbeddingIds);
    }

    @Override
    public String toString() {
        return "ZhiMeshEmbeddingStoreContentRetriever{" +
                "displayName='" + displayName + '\'' +
                '}';
    }
}
