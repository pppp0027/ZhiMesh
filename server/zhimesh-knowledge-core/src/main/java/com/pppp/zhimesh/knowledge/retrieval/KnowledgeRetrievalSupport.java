package com.pppp.zhimesh.knowledge.retrieval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseQueryService;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25ReadinessService;
import com.pppp.zhimesh.knowledge.retrieval.intent.IntentRoutingService;
import com.pppp.zhimesh.knowledge.retrieval.intent.KnowledgeSourceType;
import com.pppp.zhimesh.knowledge.retrieval.intent.RetrievalPlan;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelHandle;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelRegistry;
import com.pppp.zhimesh.platform.rag.BgeReranker;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Resolves authorized candidate knowledge bases, effective retrieval routes,
 * rerankers, and graph-query models for {@link LocalKnowledgeRetrievalPort}
 * and {@link KnowledgeEvaluationExecutor}.
 */
@Slf4j
final class KnowledgeRetrievalSupport {

    private final KnowledgeBaseQueryService knowledgeBaseQueryService;
    private final KnowledgeBaseItemService knowledgeBaseItemService;
    private final KnowledgeBaseAccessService knowledgeBaseAccessService;
    private final IntentRoutingService intentRoutingService;
    private final Bm25ReadinessService bm25ReadinessService;
    private final AiModelService aiModelService;
    private final ModelPlatformService modelPlatformService;

    KnowledgeRetrievalSupport(KnowledgeBaseQueryService knowledgeBaseQueryService,
                              KnowledgeBaseItemService knowledgeBaseItemService,
                              KnowledgeBaseAccessService knowledgeBaseAccessService,
                              IntentRoutingService intentRoutingService,
                              Bm25ReadinessService bm25ReadinessService,
                              AiModelService aiModelService,
                              ModelPlatformService modelPlatformService) {
        this.knowledgeBaseQueryService = knowledgeBaseQueryService;
        this.knowledgeBaseItemService = knowledgeBaseItemService;
        this.knowledgeBaseAccessService = knowledgeBaseAccessService;
        this.intentRoutingService = intentRoutingService;
        this.bm25ReadinessService = bm25ReadinessService;
        this.aiModelService = aiModelService;
        this.modelPlatformService = modelPlatformService;
    }

    /**
     * Intersects candidate KBs with caller permissions via {@link KnowledgeBaseAccessService},
     * preserving system-KB whitelist handling, system-first ordering, and MAX_KNOWLEDGE_BASES cap.
     */
    List<KbInfoResp> resolveAuthorizedKnowledgeBases(KnowledgeRetrievalRequest request) {
        LinkedHashMap<Long, KbInfoResp> candidatesById = new LinkedHashMap<>();
        LinkedHashSet<Long> requestedIds = new LinkedHashSet<>(request.candidateKbIds());
        requestedIds.addAll(request.allowedSystemKbIds());
        if (!requestedIds.isEmpty()) {
            List<KbInfoResp> byIds = knowledgeBaseQueryService.listByIds(new ArrayList<>(requestedIds));
            if (byIds != null) {
                for (KbInfoResp kb : byIds) {
                    if (kb != null && kb.getId() != null) {
                        candidatesById.putIfAbsent(kb.getId(), kb);
                    }
                }
            }
        }
        if (!request.candidateKbUuids().isEmpty()) {
            List<KbInfoResp> byUuids = knowledgeBaseQueryService.listByUuids(request.candidateKbUuids());
            if (byUuids != null) {
                for (KbInfoResp kb : byUuids) {
                    if (kb != null && kb.getId() != null) {
                        candidatesById.putIfAbsent(kb.getId(), kb);
                    }
                }
            }
        }
        if (candidatesById.isEmpty()) {
            return List.of();
        }

        User principalUser = toAccessUser(request.principal());
        Set<Long> allowedSystemIds = request.allowedSystemKbIds();
        return candidatesById.values().stream()
                .filter(KnowledgeRetrievalSupport::isEnabled)
                .filter(kb -> isAuthorized(principalUser, kb, allowedSystemIds))
                .sorted(Comparator.comparing((KbInfoResp kb) -> !allowedSystemIds.contains(kb.getId())))
                .limit(ZhiMeshConstant.CharacterConstant.MAX_KNOWLEDGE_BASES)
                .toList();
    }

    Set<RetrievalRoute> resolveEffectiveRoutes(String query,
                                               Embedding queryEmbedding,
                                               Set<String> activeKbUuids,
                                               KnowledgeRetrievalStrategy strategy,
                                               Predicate<RetrievalRoute> isRouteConfigured) {
        EnumSet<RetrievalRoute> requested = KnowledgeReferenceExtractor.toInternalRoutes(strategy.routes());
        if (!strategy.intentRoutingEnabled()) {
            if (strategy.useAllAvailableRoutes()) {
                return Set.copyOf(discoverAvailableRoutes(activeKbUuids, isRouteConfigured));
            }
            if (requested.isEmpty()) {
                return Set.of(RetrievalRoute.VECTOR);
            }
            return Set.copyOf(requested);
        }

        EnumSet<RetrievalRoute> availableRoutes = EnumSet.noneOf(RetrievalRoute.class);
        if (requested.isEmpty()) {
            availableRoutes.addAll(discoverAvailableRoutes(activeKbUuids, isRouteConfigured));
        } else {
            availableRoutes.addAll(requested);
            if (availableRoutes.contains(RetrievalRoute.BM25)) {
                try {
                    if (!isRouteConfigured.test(RetrievalRoute.BM25)
                            || bm25ReadinessService == null
                            || !bm25ReadinessService.readyKnowledgeBases(activeKbUuids).containsAll(activeKbUuids)) {
                        availableRoutes.remove(RetrievalRoute.BM25);
                    }
                } catch (RuntimeException exception) {
                    availableRoutes.remove(RetrievalRoute.BM25);
                    log.warn("Unable to check BM25 readiness; continuing without BM25: {}", exception.getMessage());
                }
            }
            if (availableRoutes.contains(RetrievalRoute.GRAPH) && !isRouteConfigured.test(RetrievalRoute.GRAPH)) {
                availableRoutes.remove(RetrievalRoute.GRAPH);
            }
        }
        if (availableRoutes.isEmpty()) {
            availableRoutes.add(RetrievalRoute.VECTOR);
        }
        if (intentRoutingService == null) {
            return Set.copyOf(availableRoutes);
        }
        RetrievalPlan plan = intentRoutingService.route(
                query, queryEmbedding, null,
                Set.of(KnowledgeSourceType.DOCUMENT_KB), availableRoutes);
        return intentRoutingService.effectiveRoutes(plan);
    }

    EnumSet<RetrievalRoute> discoverAvailableRoutes(Set<String> activeKbUuids,
                                                    Predicate<RetrievalRoute> isRouteConfigured) {
        EnumSet<RetrievalRoute> availableRoutes = EnumSet.noneOf(RetrievalRoute.class);
        if (isRouteConfigured.test(RetrievalRoute.VECTOR)) {
            availableRoutes.add(RetrievalRoute.VECTOR);
        }
        if (isRouteConfigured.test(RetrievalRoute.GRAPH)) {
            availableRoutes.add(RetrievalRoute.GRAPH);
        }
        if (isRouteConfigured.test(RetrievalRoute.BM25)) {
            try {
                if (bm25ReadinessService != null
                        && bm25ReadinessService.readyKnowledgeBases(activeKbUuids).containsAll(activeKbUuids)) {
                    availableRoutes.add(RetrievalRoute.BM25);
                }
            } catch (RuntimeException exception) {
                log.warn("Unable to check BM25 readiness; continuing without BM25: {}", exception.getMessage());
            }
        }
        if (availableRoutes.isEmpty()) {
            availableRoutes.add(RetrievalRoute.VECTOR);
        }
        return availableRoutes;
    }

    BgeReranker resolveReranker(List<KbInfoResp> authorizedKbs) {
        if (aiModelService == null || modelPlatformService == null) {
            return null;
        }
        try {
            Long configuredId = authorizedKbs.stream()
                    .map(KbInfoResp::getRerankModelId)
                    .filter(id -> id != null && id > 0)
                    .findFirst()
                    .orElse(null);
            AiModel model = configuredId == null
                    ? aiModelService.listEnabledByType(ZhiMeshConstant.ModelType.RERANK).stream()
                    .findFirst().orElse(null)
                    : aiModelService.getById(configuredId);
            if (model == null || !Boolean.TRUE.equals(model.getIsEnable())
                    || !ZhiMeshConstant.ModelType.RERANK.equals(model.getType())) {
                return null;
            }
            ModelPlatform platform = model.getPlatformId() != null
                    ? modelPlatformService.getById(model.getPlatformId())
                    : modelPlatformService.getByName(model.getPlatform());
            return platform == null || !Boolean.TRUE.equals(platform.getIsEnable())
                    ? null : new BgeReranker(model, platform);
        } catch (RuntimeException exception) {
            log.warn("Unable to configure request reranker; relevance gate will use conservative fallback: {}",
                    exception.getMessage());
            return null;
        }
    }

    BgeReranker requireEvaluationReranker(KbInfoResp kb) {
        if (kb.getRerankModelId() == null || kb.getRerankModelId() <= 0) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        AiModel rerankModel = aiModelService.getByIdOrThrow(kb.getRerankModelId());
        if (!ZhiMeshConstant.ModelType.RERANK.equals(rerankModel.getType())) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        ModelPlatform platform = rerankModel.getPlatformId() != null
                ? modelPlatformService.getById(rerankModel.getPlatformId())
                : modelPlatformService.getByName(rerankModel.getPlatform());
        return new BgeReranker(rerankModel, platform);
    }

    ChatModel buildGraphQueryModel(SyncChatModelHandle modelHandle, List<KbInfoResp> activeKbs) {
        if (modelHandle != null) {
            return modelHandle.buildChatLLM(ChatModelBuilderProperties.builder()
                    .temperature(ZhiMeshConstant.LLM_TEMPERATURE_DEFAULT)
                    .build());
        }
        KbInfoResp primaryKb = activeKbs.isEmpty() ? null : activeKbs.get(0);
        if (primaryKb != null && primaryKb.getIngestModelId() != null && primaryKb.getIngestModelId() > 0) {
            return SyncChatModelRegistry.getHandleById(primaryKb.getIngestModelId(), true)
                    .buildChatLLM(ChatModelBuilderProperties.builder()
                            .temperature(primaryKb.getQueryLlmTemperature() == null
                                    ? ZhiMeshConstant.LLM_TEMPERATURE_DEFAULT
                                    : primaryKb.getQueryLlmTemperature())
                            .build());
        }
        return null;
    }

    SyncChatModelHandle resolveModelHandle(KnowledgeRetrievalStrategy strategy) {
        if (StringUtils.isBlank(strategy.modelPlatform()) && StringUtils.isBlank(strategy.modelName())) {
            return null;
        }
        try {
            return SyncChatModelRegistry.getHandleOrDefault(strategy.modelPlatform(), strategy.modelName());
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    Map<String, String> getKnowledgeItemNames(List<String> itemUuids) {
        if (knowledgeBaseItemService == null || itemUuids == null || itemUuids.isEmpty()) {
            return Map.of();
        }
        return knowledgeBaseItemService.list(new LambdaQueryWrapper<KnowledgeBaseItem>()
                        .in(KnowledgeBaseItem::getUuid, itemUuids))
                .stream()
                .collect(Collectors.toMap(
                        KnowledgeBaseItem::getUuid,
                        KnowledgeBaseItem::getTitle,
                        (left, right) -> left,
                        LinkedHashMap::new));
    }

    static AuthorizedKnowledgeBase toAuthorizedProjection(KbInfoResp kb) {
        return new AuthorizedKnowledgeBase(
                kb.getId(),
                kb.getUuid(),
                kb.getTitle(),
                kb.getRemark(),
                Boolean.TRUE.equals(kb.getIsSystem()),
                kb.getRerankTopN(),
                Boolean.TRUE.equals(kb.getIsStrict()),
                kb.getItemCount());
    }

    static int candidateCount(KnowledgeRetrievalRequest request) {
        return request.candidateKbIds().size()
                + request.allowedSystemKbIds().size()
                + request.candidateKbUuids().size();
    }

    private boolean isAuthorized(User principalUser, KbInfoResp kb, Set<Long> allowedSystemIds) {
        if (Boolean.TRUE.equals(kb.getIsSystem())) {
            return allowedSystemIds.contains(kb.getId());
        }
        return knowledgeBaseAccessService.canRead(principalUser, kb);
    }

    private static User toAccessUser(KnowledgePrincipal principal) {
        if (principal == null || !principal.isAuthenticated()) {
            return null;
        }
        User user = new User();
        user.setId(principal.userId());
        user.setUuid(principal.userUuid());
        user.setIsAdmin(principal.admin());
        return user;
    }

    private static boolean isEnabled(KbInfoResp kb) {
        return kb != null && !Boolean.FALSE.equals(kb.getIsEnabled());
    }
}
