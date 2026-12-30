package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.helper.CharacterChatHelper;
import com.pppp.zhimesh.common.chat.helper.PromptUtil;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.rag.Bm25EvidenceRetriever;
import com.pppp.zhimesh.platform.rag.CompositeContentRetriever;
import com.pppp.zhimesh.platform.rag.GraphEvidenceRetriever;
import com.pppp.zhimesh.platform.rag.KnowledgeWrapperReferenceExtractor;
import com.pppp.zhimesh.platform.rag.VectorEvidenceRetriever;
import com.pppp.zhimesh.platform.service.SysConfigService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.PROMPT_EXTRA_AUDIO;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.PROMPT_EXTRA_AUDIO_EN;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RAG_RETRIEVE_MIN_SCORE_DEFAULT;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RetrieveContentFrom;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSEEventData;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSEEventName;

/**
 * Character chat pre-retrieval, prompt context assembly, and tool/preflight reference merging.
 */
@Slf4j
@Service
public class CharacterChatRetrievalService {

    private final CharacterService characterService;
    private final EmbeddingModel embeddingModel;
    private final KnowledgeRetrievalPort knowledgeRetrievalPort;

    @Autowired
    public CharacterChatRetrievalService(CharacterService characterService,
                                         EmbeddingModel embeddingModel,
                                         @Nullable KnowledgeRetrievalPort knowledgeRetrievalPort) {
        this.characterService = characterService;
        this.embeddingModel = embeddingModel;
        this.knowledgeRetrievalPort = knowledgeRetrievalPort;
    }

    public record RetrievalTurnContext(
            boolean portBacked,
            KnowledgeRetrievalResult knowledgeResult,
            List<RetrieverWrapper> retrieverWrappers,
            List<KbInfoResp> filteredKb,
            List<AuthorizedKnowledgeBase> authorizedKbsForTools,
            Set<Long> allowedSystemKbIdsForTools) {
    }

    public record MergedReferenceOutcome(
            List<RetrieverWrapper> effectiveRetrievers,
            KnowledgeTypedReferences effectiveKnowledgeRefs,
            boolean isRefEmbedding,
            boolean isRefGraph,
            boolean isRefMemoryEmbedding,
            boolean isRefBm25) {
    }

    private record CharacterRetrievalOutcome(
            KnowledgeRetrievalResult knowledgeResult,
            List<RetrieverWrapper> memoryWrappers) {
    }

    /**
     * Resolve authorized KBs and execute hybrid pre-retrieval through {@link KnowledgeRetrievalPort}
     * (or the legacy wrapper fallback when no candidate binding / port is present).
     */
    public RetrievalTurnContext retrieveForTurn(boolean resumed,
                                                boolean agenticEffective,
                                                User user,
                                                Character character,
                                                AbstractLLMService llmService,
                                                String rawPrompt,
                                                String shortTermMemoryId,
                                                String modelPlatform,
                                                String modelName,
                                                String sseUuid) {
        List<KbInfoResp> filteredKb = new ArrayList<>();
        List<RetrieverWrapper> retrieverWrappers;
        KnowledgeRetrievalResult knowledgeResult = null;
        boolean usedKnowledgePort = false;
        List<AuthorizedKnowledgeBase> authorizedKbsForTools = List.of();
        Set<Long> allowedSystemKbIdsForTools = Set.of();

        if (null != knowledgeRetrievalPort) {
            CharacterService.CandidateKbBinding candidateBinding = characterService.resolveCandidateKbBinding(character);
            if (null != candidateBinding) {
                usedKnowledgePort = true;
                allowedSystemKbIdsForTools = candidateBinding.allowedSystemKbIds();
                CharacterRetrievalOutcome outcome = retrieveCharacterKnowledge(
                        resumed, user, character, candidateBinding, llmService, rawPrompt,
                        shortTermMemoryId, modelPlatform, modelName, sseUuid);
                knowledgeResult = outcome.knowledgeResult();
                retrieverWrappers = outcome.memoryWrappers();
                if (agenticEffective && knowledgeResult != null) {
                    authorizedKbsForTools = knowledgeResult.authorizedKnowledgeBases();
                    filteredKb = toToolKbScope(authorizedKbsForTools);
                }
            } else {
                filteredKb = characterService.filterEnableKb(user, character);
                retrieverWrappers = assembleRetrieverWrappers(resumed, character.getId(),
                        filteredKb, llmService, embeddingModel, rawPrompt,
                        shortTermMemoryId, sseUuid);
            }
        } else {
            filteredKb = characterService.filterEnableKb(user, character);
            retrieverWrappers = assembleRetrieverWrappers(resumed, character.getId(),
                    filteredKb, llmService, embeddingModel, rawPrompt,
                    shortTermMemoryId, sseUuid);
        }

        return new RetrievalTurnContext(
                usedKnowledgePort,
                knowledgeResult,
                retrieverWrappers,
                filteredKb,
                authorizedKbsForTools,
                allowedSystemKbIdsForTools);
    }

    /**
     * Format retrieved memory and knowledge fragments (plus the authorized KB catalog) into the user prompt.
     */
    public String buildProcessedPrompt(User user,
                                       String rawPrompt,
                                       boolean answerToAudio,
                                       RetrievalTurnContext retrievalContext) {
        String effectiveLocale = StringUtils.isNotBlank(user.getLocale())
                ? user.getLocale()
                : Objects.toString(SysConfigService.getByKey(ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE), "zh-CN");
        String memoryText;
        String knowledgeContext;
        if (retrievalContext.portBacked()) {
            Pair<String, String> memoryOnly = CharacterChatHelper.buildMemoryAndKnowledge(retrievalContext.retrieverWrappers());
            memoryText = memoryOnly.getLeft();
            boolean labelingEnabled = SpringUtil.getBean(ZhiMeshProperties.class)
                    .getRetrieval().isEvidenceLabelingEnabled();
            KnowledgeRetrievalResult knowledgeResult = retrievalContext.knowledgeResult();
            List<AuthorizedKnowledgeBase> authorizedKbs = knowledgeResult == null
                    ? List.of() : knowledgeResult.authorizedKnowledgeBases();
            String retrievedKnowledge = knowledgeResult == null
                    ? "None\n"
                    : CharacterChatHelper.formatKnowledgeFragments(labelingEnabled, knowledgeResult.fragments());
            knowledgeContext = appendKnowledgeScopeCatalogFromAuthorized(retrievedKnowledge, authorizedKbs);
        } else {
            Pair<String, String> memoryAndKnowledge =
                    CharacterChatHelper.buildMemoryAndKnowledge(retrievalContext.retrieverWrappers());
            memoryText = memoryAndKnowledge.getLeft();
            knowledgeContext = appendKnowledgeScopeCatalog(memoryAndKnowledge.getRight(), retrievalContext.filteredKb());
        }
        String audioExtra = answerToAudio
                ? (effectiveLocale.startsWith("zh") ? PROMPT_EXTRA_AUDIO : PROMPT_EXTRA_AUDIO_EN)
                : "";
        return PromptUtil.createPrompt(rawPrompt, memoryText, knowledgeContext, audioExtra, effectiveLocale);
    }

    /**
     * Merge pre-retrieval and tool-collected evidence and compute the citation flags shared by META and DB persistence.
     */
    public MergedReferenceOutcome mergeAndEvaluateReferences(RetrievalTurnContext retrievalContext,
                                                             ToolContext toolContext) {
        List<RetrieverWrapper> effectiveRetrievers;
        KnowledgeTypedReferences effectiveKnowledgeRefs;
        boolean isRefEmbedding;
        boolean isRefGraph;
        boolean isRefMemoryEmbedding = false;
        boolean isRefBm25;

        if (retrievalContext.portBacked()) {
            KnowledgeTypedReferences preflightKnowledgeRefs = retrievalContext.knowledgeResult() == null
                    ? null : retrievalContext.knowledgeResult().references();
            effectiveKnowledgeRefs = mergeToolCollectedKnowledgeRefs(preflightKnowledgeRefs, toolContext);
            effectiveRetrievers = mergeMemoryOnlyToolRefs(retrievalContext.retrieverWrappers(), toolContext);
            isRefEmbedding = effectiveKnowledgeRefs.hasVectorRefs();
            isRefGraph = effectiveKnowledgeRefs.hasGraphRefs();
            isRefBm25 = effectiveKnowledgeRefs.hasBm25Refs();
            isRefMemoryEmbedding = hasMemoryVectorHits(effectiveRetrievers);
        } else {
            effectiveRetrievers = mergeToolCollectedRefs(retrievalContext.retrieverWrappers(), toolContext);
            effectiveKnowledgeRefs = null;
            isRefEmbedding = false;
            isRefGraph = false;
            isRefBm25 = false;
            for (RetrieverWrapper wrapper : effectiveRetrievers) {
                if (RetrieveContentFrom.KNOWLEDGE_BASE.equals(wrapper.getContentFrom())) {
                    for (ContentRetriever sourceRetriever : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                        if (sourceRetriever instanceof VectorEvidenceRetriever embeddingStoreContentRetriever) {
                            isRefEmbedding = isRefEmbedding
                                    || !embeddingStoreContentRetriever.getRetrievedEmbeddingToScore().isEmpty();
                        } else if (sourceRetriever instanceof GraphEvidenceRetriever graphStoreContentRetriever) {
                            RefGraphDto graphDto = graphStoreContentRetriever.getGraphRef();
                            isRefGraph = isRefGraph
                                    || !graphDto.getVertices().isEmpty() || !graphDto.getEdges().isEmpty();
                        } else if (sourceRetriever instanceof Bm25EvidenceRetriever bm25ContentRetriever) {
                            isRefBm25 = isRefBm25 || !bm25ContentRetriever.getRetrievedHits().isEmpty();
                        }
                    }
                } else if (isCharacterMemoryChannel(wrapper.getContentFrom())) {
                    for (ContentRetriever sourceRetriever
                            : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                        if (sourceRetriever instanceof VectorEvidenceRetriever memoryRetriever) {
                            isRefMemoryEmbedding = isRefMemoryEmbedding
                                    || !memoryRetriever.getRetrievedEmbeddingToScore().isEmpty();
                        }
                    }
                }
            }
        }
        return new MergedReferenceOutcome(
                effectiveRetrievers, effectiveKnowledgeRefs,
                isRefEmbedding, isRefGraph, isRefMemoryEmbedding, isRefBm25);
    }

    /**
     * Single entry of legacy pre-retrieval assembly: resumed rounds and zero-KB roles skip retrieval entirely.
     */
    static List<RetrieverWrapper> assembleRetrieverWrappers(boolean resumed, Long characterId,
                                                            List<KbInfoResp> filteredKb,
                                                            AbstractLLMService llmService,
                                                            EmbeddingModel embeddingModel, String prompt,
                                                            String shortTermMemoryId, String sseUuid) {
        if (resumed || CollectionUtils.isEmpty(filteredKb)) {
            return new ArrayList<>();
        }
        return CharacterChatHelper.retrieve(
                characterId, filteredKb, llmService, embeddingModel, prompt,
                shortTermMemoryId, false, sseUuid);
    }

    private CharacterRetrievalOutcome retrieveCharacterKnowledge(
            boolean resumed,
            User user,
            Character character,
            CharacterService.CandidateKbBinding candidateBinding,
            AbstractLLMService llmService,
            String rawPrompt,
            String shortTermMemoryId,
            String modelPlatform,
            String modelName,
            String sseUuid) {
        if (candidateBinding.isEmpty()) {
            return new CharacterRetrievalOutcome(null, new ArrayList<>());
        }
        if (resumed) {
            KnowledgeRetrievalResult authOnly = KnowledgeRetrievalPort.call(
                    knowledgeRetrievalPort,
                    KnowledgeRetrievalCaller.CHARACTER_CHAT,
                    KnowledgeRetrievalRequest.builder()
                            .principal(KnowledgePrincipal.from(user))
                            .candidateKbIds(candidateBinding.boundKbIds())
                            .allowedSystemKbIds(candidateBinding.allowedSystemKbIds())
                            .rawQuery("")
                            .query("")
                            .strategy(KnowledgeRetrievalStrategy.builder()
                                    .routes(Set.of())
                                    .scopePreflightEnabled(false)
                                    .intentRoutingEnabled(false)
                                    .build())
                            .traceId(TraceContext.current())
                            .build());
            return new CharacterRetrievalOutcome(authOnly, new ArrayList<>());
        }

        MemoryRetrievalPolicy memoryPolicy = SpringUtil.getBean(MemoryRetrievalPolicy.class);
        boolean skipExternalSearch = CharacterChatHelper.shouldSkipAllExternalSources(rawPrompt, memoryPolicy);
        String retrievalQuery = skipExternalSearch
                ? ""
                : CharacterChatHelper.resolveStandaloneOrContextualQuery(rawPrompt, shortTermMemoryId, llmService)
                .retrievalQuery();

        if (!skipExternalSearch && StringUtils.isNotBlank(sseUuid)) {
            SseManager.sendPartial(sseUuid, SSEEventName.STATE_CHANGED, SSEEventData.STATE_KNOWLEDGE_SEARCHING);
        }

        KnowledgeRetrievalStrategy strategy = KnowledgeRetrievalStrategy.builder()
                .routes(Set.of())
                .maxResults(3)
                .minScore(RAG_RETRIEVE_MIN_SCORE_DEFAULT)
                .rerankSingleCandidate(true)
                .relevanceGateEnabled(true)
                .strict(false)
                .scopePreflightEnabled(true)
                .intentRoutingEnabled(true)
                .maxInputTokens(llmService.getAiModel() == null ? null : llmService.getAiModel().getMaxInputTokens())
                .modelPlatform(modelPlatform)
                .modelName(modelName)
                .build();

        KnowledgeRetrievalResult kbResult = KnowledgeRetrievalPort.call(
                knowledgeRetrievalPort,
                KnowledgeRetrievalCaller.CHARACTER_CHAT,
                KnowledgeRetrievalRequest.builder()
                        .principal(KnowledgePrincipal.from(user))
                        .candidateKbIds(candidateBinding.boundKbIds())
                        .allowedSystemKbIds(candidateBinding.allowedSystemKbIds())
                        .rawQuery(rawPrompt)
                        .query(retrievalQuery)
                        .strategy(strategy)
                        .traceId(TraceContext.current())
                        .build());

        if (kbResult == null || kbResult.status() == KnowledgeRetrievalStatus.UNAUTHORIZED) {
            return new CharacterRetrievalOutcome(kbResult, new ArrayList<>());
        }
        if (kbResult.status() == KnowledgeRetrievalStatus.FAILED) {
            log.warn("Character knowledge retrieval failed, status:FAILED, code:{}, authorizedKbCount:{}",
                    kbResult.failureCode(), kbResult.authorizedKnowledgeBases().size());
        }
        List<RetrieverWrapper> memoryWrappers = (!skipExternalSearch && !kbResult.authorizedKnowledgeBases().isEmpty())
                ? CharacterChatHelper.retrieveMemory(
                        character.getId(), llmService, embeddingModel, rawPrompt, retrievalQuery)
                : new ArrayList<>();
        return new CharacterRetrievalOutcome(kbResult, memoryWrappers);
    }

    /**
     * Merges pre-retrieval knowledge references with multi-turn tool-collected references.
     */
    KnowledgeTypedReferences mergeToolCollectedKnowledgeRefs(KnowledgeTypedReferences preflightRefs,
                                                             ToolContext toolContext) {
        List<KnowledgeTypedReferences> additions = new ArrayList<>();
        if (toolContext != null) {
            if (CollectionUtils.isNotEmpty(toolContext.getKnowledgeRefCollector())) {
                additions.addAll(toolContext.getKnowledgeRefCollector());
            }
            if (CollectionUtils.isNotEmpty(toolContext.getRefCollector())) {
                KnowledgeTypedReferences fromLegacyWrappers =
                        KnowledgeWrapperReferenceExtractor.extractFromKnowledgeWrappers(toolContext.getRefCollector());
                if (fromLegacyWrappers.hasVectorRefs()
                        || fromLegacyWrappers.hasGraphRefs()
                        || fromLegacyWrappers.hasBm25Refs()) {
                    additions.add(fromLegacyWrappers);
                }
            }
        }
        return KnowledgeTypedReferences.merge(preflightRefs, additions);
    }

    private List<RetrieverWrapper> mergeMemoryOnlyToolRefs(List<RetrieverWrapper> preflightMemoryWrappers,
                                                           ToolContext toolContext) {
        if (toolContext == null || CollectionUtils.isEmpty(toolContext.getRefCollector())) {
            return preflightMemoryWrappers;
        }
        List<RetrieverWrapper> memoryToolWrappers = toolContext.getRefCollector().stream()
                .filter(w -> w != null && isCharacterMemoryChannel(w.getContentFrom()))
                .toList();
        if (memoryToolWrappers.isEmpty()) {
            return preflightMemoryWrappers;
        }
        ToolContext memoryOnlyContext = ToolContext.builder()
                .refCollector(new ArrayList<>(memoryToolWrappers))
                .build();
        return mergeToolCollectedRefs(preflightMemoryWrappers, memoryOnlyContext);
    }

    /**
     * Merge tool-retrieved evidence ({@code ToolContext.refCollector}) into the pre-retrieval set,
     * deduplicating per channel by embeddingId (vector) or chunkUuid (BM25).
     */
    List<RetrieverWrapper> mergeToolCollectedRefs(List<RetrieverWrapper> preflightWrappers,
                                                  ToolContext toolContext) {
        if (null == toolContext || CollectionUtils.isEmpty(toolContext.getRefCollector())) {
            return preflightWrappers;
        }
        Map<String, Set<String>> channelToSeenIds = new HashMap<>();
        collectSeenEvidenceIds(preflightWrappers, channelToSeenIds);
        for (RetrieverWrapper toolWrapper : toolContext.getRefCollector()) {
            Set<String> seenIds = channelToSeenIds.computeIfAbsent(
                    StringUtils.defaultString(toolWrapper.getContentFrom()), key -> new HashSet<>());
            for (ContentRetriever sourceRetriever
                    : CompositeContentRetriever.unwrap(toolWrapper.getRetriever())) {
                if (sourceRetriever instanceof VectorEvidenceRetriever embeddingSource) {
                    Map<String, Double> hits = embeddingSource.getRetrievedEmbeddingToScore();
                    if (null == hits || hits.isEmpty()) {
                        continue;
                    }
                    Set<String> freshIds = hits.keySet().stream()
                            .filter(embeddingId -> !seenIds.contains(embeddingId))
                            .collect(Collectors.toSet());
                    embeddingSource.retainRetrievedEmbeddings(freshIds);
                    seenIds.addAll(freshIds);
                } else if (sourceRetriever instanceof Bm25EvidenceRetriever bm25Source) {
                    List<KnowledgeTypedReferences.Bm25HitReference> hits = bm25Source.getRetrievedHits();
                    if (CollectionUtils.isEmpty(hits)) {
                        continue;
                    }
                    Set<String> freshChunkUuids = hits.stream()
                            .map(KnowledgeTypedReferences.Bm25HitReference::chunkUuid)
                            .filter(chunkUuid -> !seenIds.contains(chunkUuid))
                            .collect(Collectors.toSet());
                    bm25Source.retainRetrievedHits(freshChunkUuids);
                    seenIds.addAll(freshChunkUuids);
                }
            }
        }
        List<RetrieverWrapper> merged = new ArrayList<>(preflightWrappers);
        merged.addAll(toolContext.getRefCollector());
        return merged;
    }

    private void collectSeenEvidenceIds(List<RetrieverWrapper> wrappers, Map<String, Set<String>> channelToSeenIds) {
        if (CollectionUtils.isEmpty(wrappers)) {
            return;
        }
        for (RetrieverWrapper wrapper : wrappers) {
            Set<String> seenIds = channelToSeenIds.computeIfAbsent(
                    StringUtils.defaultString(wrapper.getContentFrom()), key -> new HashSet<>());
            for (ContentRetriever sourceRetriever
                    : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                if (sourceRetriever instanceof VectorEvidenceRetriever embeddingSource) {
                    Map<String, Double> hits = embeddingSource.getRetrievedEmbeddingToScore();
                    if (null != hits) {
                        seenIds.addAll(hits.keySet());
                    }
                } else if (sourceRetriever instanceof Bm25EvidenceRetriever bm25Source) {
                    List<KnowledgeTypedReferences.Bm25HitReference> hits = bm25Source.getRetrievedHits();
                    if (null != hits) {
                        hits.stream().map(KnowledgeTypedReferences.Bm25HitReference::chunkUuid).forEach(seenIds::add);
                    }
                }
            }
        }
    }

    private static boolean hasMemoryVectorHits(List<RetrieverWrapper> effectiveRetrievers) {
        for (RetrieverWrapper wrapper : effectiveRetrievers) {
            if (isCharacterMemoryChannel(wrapper.getContentFrom())) {
                for (ContentRetriever sourceRetriever : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                    if (sourceRetriever instanceof VectorEvidenceRetriever memoryRetriever
                            && !memoryRetriever.getRetrievedEmbeddingToScore().isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isCharacterMemoryChannel(String contentFrom) {
        return RetrieveContentFrom.CHARACTER_MEMORY.equals(contentFrom)
                || RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC.equals(contentFrom);
    }

    private static List<KbInfoResp> toToolKbScope(List<AuthorizedKnowledgeBase> authorizedKbs) {
        if (authorizedKbs == null || authorizedKbs.isEmpty()) {
            return new ArrayList<>();
        }
        List<KbInfoResp> scope = new ArrayList<>(authorizedKbs.size());
        for (AuthorizedKnowledgeBase kb : authorizedKbs) {
            KbInfoResp dto = new KbInfoResp();
            dto.setId(kb.id());
            dto.setUuid(kb.uuid());
            dto.setTitle(kb.title());
            dto.setRemark(kb.remark());
            dto.setIsSystem(kb.system());
            dto.setIsEnabled(true);
            dto.setRerankTopN(kb.rerankTopN());
            dto.setIsStrict(kb.strict());
            dto.setItemCount(kb.itemCount());
            scope.add(dto);
        }
        return scope;
    }

    private static String appendKnowledgeScopeCatalogFromAuthorized(String retrievedKnowledge,
                                                                    List<AuthorizedKnowledgeBase> knowledgeBases) {
        if (knowledgeBases == null || knowledgeBases.isEmpty()) {
            return retrievedKnowledge;
        }
        StringBuilder catalog = new StringBuilder("[Attached knowledge bases]\n");
        knowledgeBases.stream()
                .filter(Objects::nonNull)
                .filter(kb -> !kb.system())
                .forEach(kb -> catalog.append("- ")
                        .append(StringUtils.defaultIfBlank(kb.title(), kb.uuid()))
                        .append(StringUtils.isBlank(kb.remark()) ? "" : ": " + kb.remark())
                        .append("\n"));
        catalog.append("\n[Retrieved knowledge]\n").append(StringUtils.defaultString(retrievedKnowledge));
        return catalog.toString();
    }

    private static String appendKnowledgeScopeCatalog(String retrievedKnowledge, List<KbInfoResp> knowledgeBases) {
        if (knowledgeBases == null || knowledgeBases.isEmpty()) {
            return retrievedKnowledge;
        }
        StringBuilder catalog = new StringBuilder("[Attached knowledge bases]\n");
        knowledgeBases.stream()
                .filter(Objects::nonNull)
                .filter(kb -> !Boolean.TRUE.equals(kb.getIsSystem()))
                .forEach(kb -> catalog.append("- ")
                        .append(StringUtils.defaultIfBlank(kb.getTitle(), kb.getUuid()))
                        .append(StringUtils.isBlank(kb.getRemark()) ? "" : ": " + kb.getRemark())
                        .append("\n"));
        catalog.append("\n[Retrieved knowledge]\n").append(StringUtils.defaultString(retrievedKnowledge));
        return catalog.toString();
    }
}
