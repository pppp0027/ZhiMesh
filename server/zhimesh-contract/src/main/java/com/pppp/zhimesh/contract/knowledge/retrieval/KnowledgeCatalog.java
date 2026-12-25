package com.pppp.zhimesh.contract.knowledge.retrieval;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbSearchReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbStarInfoResp;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunk;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunkSet;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.dto.KbStatistic;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Typed read operations exposed through KnowledgeRetrievalPort.catalog(). */
public interface KnowledgeCatalog {
    String PATH = "/internal/v1/knowledge/catalog/";

    enum Access { WORKSPACE, ADMIN, EXTERNAL_OWNER }
    enum Scope { MINE, TEAM, COMPANY, ADMIN }

    record Detail(String kbUuid, Access access) {}
    record Pagination(int current, int size) {}
    record Search(Scope scope, String keyword, boolean includeVisible, KbSearchReq filters, Pagination page) {}
    record ItemSearch(String kbUuid, String keyword, Pagination page, boolean admin) {}
    record Item(String itemUuid) {}
    record Chunks(String itemUuid, String chunkSetUuid) {}
    record Embeddings(String itemUuid, Pagination page, boolean admin) {}
    record Graph(String itemUuid, long maxVertexId, long maxEdgeId, int limit, boolean admin) {}

    KnowledgeBase detail(Detail detail);

    Page<KbInfoResp> search(Search search);

    Page<KbStarInfoResp> stars(Pagination stars);

    Page<KbItemDto> items(ItemSearch items);

    KnowledgeBaseItem item(Item item);

    List<KnowledgeBaseChunkSet> chunkSets(Item chunkSets);

    List<KnowledgeBaseChunk> chunks(Chunks chunks);

    Page<KbItemEmbeddingDto> embeddings(Embeddings embeddings);

    Map<String, Object> graph(Graph graph);

    Set<String> readyKnowledgeBases(Collection<String> kbUuids);

    List<KbItemEmbeddingDto> listByEmbeddingIds(List<String> ids);

    List<KbInfoResp> listByIds(List<Long> ids);

    List<Long> filterEnabledSystemIds(List<Long> ids);

    long countForTeam(Long teamId);

    KbStatistic statistics();
}
