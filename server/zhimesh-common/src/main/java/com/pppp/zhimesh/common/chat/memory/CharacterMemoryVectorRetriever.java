package com.pppp.zhimesh.common.chat.memory;

import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.rag.BgeReranker;
import com.pppp.zhimesh.platform.rag.CharacterRagExecutor;
import com.pppp.zhimesh.platform.rag.EpisodicRecencyRanker;
import com.pppp.zhimesh.platform.rag.RerankResult;
import com.pppp.zhimesh.platform.rag.RetrievalRelevanceGate;
import com.pppp.zhimesh.platform.rag.RetrievedCandidate;
import com.pppp.zhimesh.platform.rag.VectorEvidenceRetriever;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsNotEqualTo;
import dev.langchain4j.store.embedding.filter.logical.And;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.CHARACTER_ID;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.MEMORY_TYPE;

/**
 * Core-owned character long-term memory vector retriever (semantic & episodic channels).
 *
 * <p>Operates directly on the shared {@code semanticEmbeddingStore} /
 * {@code episodicEmbeddingStore} beans and platform rerank/relevance/recency utilities,
 * completely decoupled from {@code zhimesh-knowledge-core}.</p>
 */
@Slf4j
@Component
public class CharacterMemoryVectorRetriever {

    private static final String MEMORY_TYPE_EPISODIC_DESC = "episodic";

    private final EmbeddingStore<TextSegment> semanticEmbeddingStore;
    private final EmbeddingStore<TextSegment> episodicEmbeddingStore;

    @Autowired
    public CharacterMemoryVectorRetriever(
            @Lazy @Autowired(required = false) @Qualifier("semanticEmbeddingStore") EmbeddingStore<TextSegment> semanticEmbeddingStore,
            @Lazy @Autowired(required = false) @Qualifier("episodicEmbeddingStore") EmbeddingStore<TextSegment> episodicEmbeddingStore) {
        this.semanticEmbeddingStore = semanticEmbeddingStore;
        this.episodicEmbeddingStore = episodicEmbeddingStore;
    }

    public List<RetrieverWrapper> retrieve(Long characterId,
                                           EmbeddingModel embeddingModel,
                                           String retrievalQuery,
                                           CharacterRagExecutor.MemoryChannelRequest memoryRequest) {
        if (memoryRequest == null || memoryRequest.isEmpty()) {
            return List.of();
        }
        boolean hasSemantic = memoryRequest.includeSemantic() && semanticEmbeddingStore != null;
        boolean hasEpisodic = memoryRequest.includeEpisodic() && episodicEmbeddingStore != null;
        if (!hasSemantic && !hasEpisodic) {
            return List.of();
        }

        Embedding queryEmbedding = embeddingModel.embed(retrievalQuery).content();
        ZhiMeshProperties properties = SpringUtil.getBean(ZhiMeshProperties.class);
        BgeReranker reranker = resolveReranker();
        int candidateResults = memoryRequest.autoProbe()
                ? Math.max(1, properties.getMemory().getAutoProbeCandidateResults())
                : Math.max(1, properties.getMemory().getExplicitCandidateResults());
        int maxResults = memoryRequest.autoProbe()
                ? Math.max(1, properties.getMemory().getAutoProbeMaxResults())
                : Math.max(1, properties.getMemory().getExplicitMaxResults());
        maxResults = Math.min(maxResults, candidateResults);
        double minScore = memoryRequest.autoProbe()
                ? clampScore(properties.getMemory().getAutoProbeMinScore())
                : clampScore(properties.getMemory().getRetrieveMinScore());

        List<RetrieverWrapper> wrappers = new ArrayList<>(2);
        if (hasSemantic) {
            Filter semanticFilter = new And(
                    new IsEqualTo(CHARACTER_ID, characterId),
                    new IsNotEqualTo(MEMORY_TYPE, MEMORY_TYPE_EPISODIC_DESC));
            wrappers.add(RetrieverWrapper.builder()
                    .contentFrom(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY)
                    .retriever(new MemoryChannelRetriever(
                            semanticEmbeddingStore, queryEmbedding, semanticFilter,
                            candidateResults, maxResults, minScore, reranker, properties.getRetrieval(), false))
                    .response(new ArrayList<>())
                    .build());
        }
        if (hasEpisodic) {
            Filter episodicFilter = new IsEqualTo(CHARACTER_ID, characterId);
            wrappers.add(RetrieverWrapper.builder()
                    .contentFrom(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC)
                    .retriever(new MemoryChannelRetriever(
                            episodicEmbeddingStore, queryEmbedding, episodicFilter,
                            candidateResults, maxResults, minScore, reranker, properties.getRetrieval(), true))
                    .response(new ArrayList<>())
                    .build());
        }

        executeWrappers(wrappers, retrievalQuery, properties);
        return wrappers;
    }

    private static void executeWrappers(List<RetrieverWrapper> wrappers,
                                        String retrievalQuery,
                                        ZhiMeshProperties properties) {
        if (wrappers.isEmpty()) {
            return;
        }
        AsyncTaskExecutor channelExecutor = null;
        try {
            channelExecutor = SpringUtil.getBean("ragChannelExecutor", AsyncTaskExecutor.class);
        } catch (Exception ignored) {
            // Unit tests without Spring context fall back to sequential execution.
        }
        if (channelExecutor == null) {
            for (RetrieverWrapper wrapper : wrappers) {
                try {
                    wrapper.setResponse(wrapper.getRetriever().retrieve(Query.from(retrievalQuery)));
                } catch (Exception e) {
                    log.error("Retrieve character memory error", e);
                }
            }
            return;
        }
        long outerBudgetMs = Math.max(properties.getRetrieval().getGraphTimeoutMs(),
                properties.getRetrieval().getVectorTimeoutMs()) * 2
                + properties.getRetrieval().getRerankTimeoutMs() + 5000L;
        List<Future<?>> futures = new ArrayList<>(wrappers.size());
        for (RetrieverWrapper wrapper : wrappers) {
            futures.add(channelExecutor.submit(() -> {
                try {
                    wrapper.setResponse(wrapper.getRetriever().retrieve(Query.from(retrievalQuery)));
                } catch (Exception e) {
                    log.error("Retrieve character memory error", e);
                }
            }));
        }
        for (int i = 0; i < futures.size(); i++) {
            try {
                futures.get(i).get(outerBudgetMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                futures.get(i).cancel(true);
                log.error("Memory retrieve channel exceeded outer budget {}ms, contentFrom:{}",
                        outerBudgetMs, wrappers.get(i).getContentFrom());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                futures.forEach(future -> future.cancel(true));
                log.error("Memory retrieve channels interrupted", interrupted);
                break;
            } catch (ExecutionException executed) {
                log.error("Retrieve character memory error", executed.getCause());
            }
        }
    }

    private static BgeReranker resolveReranker() {
        try {
            AiModelService aiModelService = SpringUtil.getBean(AiModelService.class);
            AiModel model = aiModelService.listEnabledByType(ZhiMeshConstant.ModelType.RERANK).stream()
                    .findFirst().orElse(null);
            if (model == null || !Boolean.TRUE.equals(model.getIsEnable())
                    || !ZhiMeshConstant.ModelType.RERANK.equals(model.getType())) {
                return null;
            }
            ModelPlatform platform = model.getPlatformId() != null
                    ? SpringUtil.getBean(ModelPlatformService.class).getById(model.getPlatformId())
                    : SpringUtil.getBean(ModelPlatformService.class).getByName(model.getPlatform());
            return platform == null || !Boolean.TRUE.equals(platform.getIsEnable())
                    ? null : new BgeReranker(model, platform);
        } catch (RuntimeException exception) {
            log.warn("Unable to configure memory reranker; relevance gate will use conservative fallback: {}",
                    exception.getMessage());
            return null;
        }
    }

    private static double clampScore(double score) {
        return Math.max(0D, Math.min(1D, score));
    }

    /**
     * Single-channel vector retriever for character semantic/episodic memory,
     * implementing {@link VectorEvidenceRetriever} so {@code CharacterChatService}
     * persists retrieved memory references identically.
     */
    static final class MemoryChannelRetriever implements VectorEvidenceRetriever {

        private final EmbeddingStore<TextSegment> store;
        private final Embedding queryEmbedding;
        private final Filter filter;
        private final int candidateResults;
        private final int maxResults;
        private final double minScore;
        private final BgeReranker reranker;
        private final ZhiMeshProperties.Retrieval retrievalProps;
        private final boolean episodic;
        private final Map<String, Double> embeddingToScore = new HashMap<>();

        MemoryChannelRetriever(EmbeddingStore<TextSegment> store,
                               Embedding queryEmbedding,
                               Filter filter,
                               int candidateResults,
                               int maxResults,
                               double minScore,
                               BgeReranker reranker,
                               ZhiMeshProperties.Retrieval retrievalProps,
                               boolean episodic) {
            this.store = store;
            this.queryEmbedding = queryEmbedding;
            this.filter = filter;
            this.candidateResults = candidateResults;
            this.maxResults = maxResults;
            this.minScore = minScore;
            this.reranker = reranker;
            this.retrievalProps = retrievalProps == null ? new ZhiMeshProperties.Retrieval() : retrievalProps;
            this.episodic = episodic;
        }

        @Override
        public List<Content> retrieve(Query query) {
            EmbeddingSearchRequest searchRequest = EmbeddingSearchRequest.builder()
                    .queryEmbedding(queryEmbedding)
                    .maxResults(candidateResults)
                    .minScore(minScore)
                    .filter(filter)
                    .build();
            EmbeddingSearchResult<TextSegment> result = store.search(searchRequest);
            List<EmbeddingMatch<TextSegment>> matches = result == null || result.matches() == null
                    ? List.of() : result.matches();
            if (matches.isEmpty()) {
                return List.of();
            }

            List<RetrievedCandidate> candidates = new ArrayList<>(matches.size());
            Map<String, Double> rawScores = new HashMap<>();
            int rank = 0;
            for (EmbeddingMatch<TextSegment> match : matches) {
                if (match.embedded() == null) {
                    continue;
                }
                rank++;
                Map<String, Object> meta = new LinkedHashMap<>(match.embedded().metadata().toMap());
                meta.put("embedding_id", match.embeddingId());
                meta.put(RetrievedCandidate.VECTOR_SCORE, match.score());
                meta.put(RetrievedCandidate.VECTOR_RANK, rank);
                meta.put(RetrievedCandidate.ROUTE, "vector");
                Content content = Content.from(TextSegment.from(match.embedded().text(), new Metadata(meta)));
                RetrievedCandidate candidate = RetrievedCandidate.from(content, "vector", rank);
                candidate.calculateRrfScore();
                candidates.add(candidate);
                if (match.embeddingId() != null) {
                    rawScores.put(match.embeddingId(), match.score());
                }
            }
            if (candidates.isEmpty()) {
                return List.of();
            }

            String queryText = query == null ? "" : query.text();
            candidates = RetrievalRelevanceGate.preFilter(queryText, candidates, retrievalProps);
            if (candidates.isEmpty()) {
                return List.of();
            }

            boolean rerankSuccessful = false;
            boolean rerankerConfigured = reranker != null;
            List<RetrievedCandidate> ranked = candidates;
            if (rerankerConfigured) {
                List<Content> rerankInputs = candidates.stream().map(RetrievedCandidate::toContent).toList();
                RerankResult rerankResult = reranker.rerank(
                        queryText,
                        rerankInputs,
                        Math.max(1, maxResults),
                        retrievalProps.getRerankTimeoutMs(),
                        retrievalProps.getRerankFailureThreshold(),
                        retrievalProps.getRerankCircuitOpenMs(),
                        false);
                if (rerankResult.successful() && !rerankResult.scores().isEmpty()) {
                    rerankSuccessful = true;
                    List<RetrievedCandidate> rescored = new ArrayList<>(rerankResult.scores().size());
                    for (RerankResult.RerankScore score : rerankResult.scores()) {
                        RetrievedCandidate item = candidates.get(score.index());
                        item.setRerankScore(score.score());
                        rescored.add(item);
                    }
                    ranked = rescored;
                }
            }
            if (!rerankSuccessful) {
                ranked = candidates.stream()
                        .sorted(Comparator.comparingDouble(
                                (RetrievedCandidate c) -> c.vectorScore() == null ? 0D : c.vectorScore()).reversed())
                        .toList();
            }

            List<RetrievedCandidate> gated = RetrievalRelevanceGate.filter(
                    queryText, ranked, rerankSuccessful, rerankerConfigured, retrievalProps);
            if (episodic && !gated.isEmpty()) {
                gated = EpisodicRecencyRanker.rank(
                        queryText,
                        gated,
                        retrievalProps.getEpisodicRecencyWeight(),
                        retrievalProps.getEpisodicRecencyHalfLifeDays(),
                        retrievalProps.getEpisodicImportanceWeight(),
                        java.time.LocalDateTime.now());
            }
            List<RetrievedCandidate> selected = gated.size() > maxResults ? gated.subList(0, maxResults) : gated;

            List<Content> output = new ArrayList<>(selected.size());
            Set<String> retainedIds = new java.util.HashSet<>();
            for (RetrievedCandidate candidate : selected) {
                Content content = candidate.toContent();
                output.add(content);
                Object embId = candidate.metadataValue("embedding_id");
                if (embId != null) {
                    String id = String.valueOf(embId);
                    retainedIds.add(id);
                    Double score = rawScores.get(id);
                    if (score != null) {
                        embeddingToScore.put(id, score);
                    }
                }
            }
            retainRetrievedEmbeddings(retainedIds);
            return output;
        }

        @Override
        public Map<String, Double> getRetrievedEmbeddingToScore() {
            return embeddingToScore;
        }

        @Override
        public void retainRetrievedEmbeddings(Set<String> retainedEmbeddingIds) {
            if (retainedEmbeddingIds == null || retainedEmbeddingIds.isEmpty()) {
                embeddingToScore.clear();
                return;
            }
            embeddingToScore.keySet().retainAll(retainedEmbeddingIds);
        }
    }
}
