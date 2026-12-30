package com.pppp.zhimesh.knowledge.retrieval;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbStarInfoResp;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunk;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunkSet;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25ReadinessService;
import com.pppp.zhimesh.knowledge.indexing.service.CanonicalChunkQueryService;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.knowledge.graph.KnowledgeBaseGraphService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseAuthorizationService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseQueryService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseStarService;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;
import com.pppp.zhimesh.contract.knowledge.dto.GraphVertex;
import com.pppp.zhimesh.contract.knowledge.dto.KbStatistic;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.commons.lang3.tuple.Triple;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;

@Component
public class LocalKnowledgeCatalog implements KnowledgeCatalog {
    private final KnowledgeBaseQueryService kbQuery;
    private final KnowledgeBaseAuthorizationService kbAuth;
    private final KnowledgeBaseItemService items;
    private final KnowledgeBaseStarService stars;
    private final CanonicalChunkQueryService chunks;
    private final IKnowledgeEmbeddingService embeddings;
    private final KnowledgeBaseGraphService graphs;
    private final KnowledgeBaseAccessService access;
    private final Bm25ReadinessService readiness;

    public LocalKnowledgeCatalog(KnowledgeBaseQueryService kbQuery,
                                 KnowledgeBaseAuthorizationService kbAuth,
                                 KnowledgeBaseItemService items,
                                 KnowledgeBaseStarService stars,
                                 CanonicalChunkQueryService chunks,
                                 IKnowledgeEmbeddingService embeddings,
                                 KnowledgeBaseGraphService graphs,
                                 KnowledgeBaseAccessService access,
                                 Bm25ReadinessService readiness) {
        this.kbQuery = kbQuery;
        this.kbAuth = kbAuth;
        this.items = items;
        this.stars = stars;
        this.chunks = chunks;
        this.embeddings = embeddings;
        this.graphs = graphs;
        this.access = access;
        this.readiness = readiness;
    }

    @Override
    public KnowledgeBase detail(Detail detail) {
        User user = ThreadContext.getExistCurrentUser();
        KnowledgeBase kb = kbAuth.getOrThrow(detail.kbUuid());
        switch (detail.access()) {
            case ADMIN -> requireAdmin();
            case WORKSPACE -> {
                if (!access.canRead(user, kb)) {
                    throw new BaseException(A_DATA_NOT_FOUND);
                }
            }
            case EXTERNAL_OWNER -> {
                if (!user.getId().equals(kb.getOwnerId())) {
                    throw new BaseException(A_DATA_NOT_FOUND);
                }
            }
        }
        kb.setApiKey(null);
        return kb;
    }

    @Override
    public Page<KbInfoResp> search(Search search) {
        int current = search.page().current();
        int size = search.page().size();
        return switch (search.scope()) {
            case MINE -> kbQuery.searchMine(search.keyword(), search.includeVisible(), current, size);
            case TEAM -> kbQuery.searchTeamForUser(search.keyword(), current, size);
            case COMPANY -> kbQuery.searchCompanyForUserWorkspace(search.keyword(), current, size);
            case ADMIN -> {
                requireAdmin();
                yield kbQuery.search(search.filters(), current, size);
            }
        };
    }

    @Override
    public Page<KbStarInfoResp> stars(Pagination page) {
        return stars.listStarInfo(ThreadContext.getExistCurrentUser(), page.current(), page.size());
    }

    @Override
    public Page<KbItemDto> items(ItemSearch search) {
        if (search.admin()) {
            requireAdmin();
        } else {
            kbAuth.checkReadPrivilege(search.kbUuid());
        }
        return items.search(search.kbUuid(), search.keyword(), search.page().current(), search.page().size());
    }

    @Override
    public KnowledgeBaseItem item(Item item) {
        return requireItem(item.itemUuid(), false);
    }

    @Override
    public List<KnowledgeBaseChunkSet> chunkSets(Item item) {
        requireItem(item.itemUuid(), false);
        return chunks.listChunkSets(item.itemUuid());
    }

    @Override
    public List<KnowledgeBaseChunk> chunks(Chunks request) {
        requireItem(request.itemUuid(), false);
        return chunks.listChunks(request.itemUuid(), request.chunkSetUuid());
    }

    @Override
    public Page<KbItemEmbeddingDto> embeddings(Embeddings request) {
        requireItem(request.itemUuid(), request.admin());
        return embeddings.listByItemUuid(request.itemUuid(), request.page().current(), request.page().size());
    }

    @Override
    public Map<String, Object> graph(Graph request) {
        String kbItemUuid = request.itemUuid();
        requireItem(kbItemUuid, request.admin());
        long maxVertexId = request.maxVertexId();
        long maxEdgeId = request.maxEdgeId();
        int limit = request.limit();
        List<GraphVertex> vertices = new ArrayList<>(
                graphs.listVerticesByKbItemUuid(kbItemUuid, maxVertexId, limit));
        List<Triple<GraphVertex, GraphEdge, GraphVertex>> edgeWithVertices =
                graphs.listEdgesByKbItemUuid(kbItemUuid, maxEdgeId, limit);
        Pair<List<GraphVertex>, List<GraphEdge>> pair = graphs.getFromTriple(edgeWithVertices);
        vertices.addAll(pair.getLeft());
        List<GraphVertex> deduplicated = vertices.stream()
                .collect(Collectors.toMap(GraphVertex::getId, Function.identity(), (a, b) -> a))
                .values()
                .stream()
                .toList();
        return Map.of("vertices", deduplicated, "edges", pair.getRight());
    }

    @Override
    public Set<String> readyKnowledgeBases(Collection<String> kbUuids) {
        return readiness.readyKnowledgeBases(kbUuids);
    }

    @Override
    public List<KbItemEmbeddingDto> listByEmbeddingIds(List<String> ids) {
        User user = ThreadContext.getExistCurrentUser();
        List<KbItemEmbeddingDto> references = embeddings.listByEmbeddingIds(ids);
        Set<String> kbUuids = references.stream()
                .map(LocalKnowledgeCatalog::sourceKb)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<String> readable = kbQuery.listByUuids(kbUuids).stream()
                .filter(kb -> access.canRead(user, kb))
                .map(KbInfoResp::getUuid)
                .collect(Collectors.toSet());
        return references.stream()
                .filter(reference -> readable.contains(sourceKb(reference)))
                .map(reference -> KbItemEmbeddingDto.builder()
                        .embeddingId(reference.getEmbeddingId())
                        .text(reference.getText())
                        .embedding(reference.getEmbedding())
                        .build())
                .toList();
    }

    private static String sourceKb(KbItemEmbeddingDto reference) {
        return reference.getMetadata() == null ? null : reference.getMetadata().path(MetadataKey.KB_UUID).asText(null);
    }

    @Override
    public List<KbInfoResp> listByIds(List<Long> ids) {
        User user = ThreadContext.getExistCurrentUser();
        List<KbInfoResp> rows = new ArrayList<>(kbQuery.listByIds(ids));
        for (int i = 0; i < rows.size(); i++) {
            KbInfoResp kb = rows.get(i);
            if (!Boolean.TRUE.equals(kb.getIsSystem()) && !access.canRead(user, kb)) {
                // Keep revoked bindings removable without exposing their metadata.
                KbInfoResp hidden = new KbInfoResp();
                hidden.setId(kb.getId());
                hidden.setIsEnabled(false);
                rows.set(i, hidden);
            }
        }
        return rows;
    }

    @Override
    public List<Long> filterEnabledSystemIds(List<Long> ids) {
        return kbQuery.filterEnabledSystemIds(ids);
    }

    @Override
    public long countForTeam(Long teamId) {
        return kbQuery.countForTeam(teamId);
    }

    @Override
    public KbStatistic statistics() {
        requireAdmin();
        KbStatistic result = new KbStatistic();
        result.setKbTodayCreated(kbQuery.countTodayCreated());
        result.setKbTotal(kbQuery.countAllCreated());
        result.setItemTodayCreated(items.countTodayCreated());
        result.setItemTotal(items.countAllCreated());
        return result;
    }

    private KnowledgeBaseItem requireItem(String uuid, boolean admin) {
        KnowledgeBaseItem item = items.getEnable(uuid);
        if (item == null) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        if (admin) {
            requireAdmin();
        } else {
            kbAuth.checkReadPrivilege(item.getKbUuid());
        }
        return item;
    }

    private void requireAdmin() {
        if (!Boolean.TRUE.equals(ThreadContext.getExistCurrentUser().getIsAdmin())) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
    }
}
