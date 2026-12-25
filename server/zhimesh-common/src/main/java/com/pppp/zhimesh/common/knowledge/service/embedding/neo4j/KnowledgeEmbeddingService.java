package com.pppp.zhimesh.common.knowledge.service.embedding.neo4j;

import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.common.platform.storage.neo4j.ZhiMeshNeo4jEmbeddingStore;
import com.pppp.zhimesh.common.knowledge.service.embedding.IKnowledgeEmbeddingService;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsNotEqualTo;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;


@Slf4j
@Service
@ConditionalOnProperty(value = "zhimesh.vector-database", havingValue = "neo4j")
public class KnowledgeEmbeddingService implements IKnowledgeEmbeddingService {

    @Resource
    @Qualifier("kbEmbeddingStore")
    private EmbeddingStore<TextSegment> embeddingStore;

    @Override
    public List<KbItemEmbeddingDto> listByEmbeddingIds(List<String> embeddingIds) {
        if (embeddingIds.isEmpty()) {
            log.warn("listByEmbeddingIds embeddingIds is empty");
            return new ArrayList<>();
        }
        EmbeddingSearchResult<TextSegment> searchResult = ((ZhiMeshNeo4jEmbeddingStore) embeddingStore).searchByIds(embeddingIds);
        List<KbItemEmbeddingDto> result = new ArrayList<>();
        for (EmbeddingMatch<TextSegment> embeddingMatch : searchResult.matches()) {
            result.add(
                    KbItemEmbeddingDto
                            .builder()
                            .embeddingId(embeddingMatch.embeddingId())
                            .embedding(embeddingMatch.embedding().vector())
                            .text(embeddingMatch.embedded().text())
                            .metadata(JsonUtil.getObjectMapper().valueToTree(embeddingMatch.embedded().metadata().toMap()))
                            .build()
            );
        }
        return result;
    }

    @Override
    public Page<KbItemEmbeddingDto> listByItemUuid(String kbItemUuid, int currentPage, int pageSize) {
        EmbeddingSearchResult<TextSegment> searchResult = ((ZhiMeshNeo4jEmbeddingStore) embeddingStore).searchByMetadata(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid), 1000);

        List<EmbeddingMatch<TextSegment>> ss = searchResult.matches();

        int total = ss.size();
        int fromIndex = (currentPage - 1) * pageSize;
        if (total <= fromIndex) {
            Page<KbItemEmbeddingDto> result = new Page<>();
            result.setRecords(new ArrayList<>());
            result.setTotal(total);
            result.setPages((int) (double) (total / pageSize));
            result.setSize(pageSize);
            result.setCurrent(currentPage);
            return result;
        }
        int endIndex = Math.min(total, fromIndex + pageSize);
        List<EmbeddingMatch<TextSegment>> pageSearchResult;
        if (total <= pageSize) {
            pageSearchResult = ss;
        } else {
            pageSearchResult = ss.subList(fromIndex, endIndex);
        }
        List<KbItemEmbeddingDto> records = new ArrayList<>();
        for (EmbeddingMatch<TextSegment> embeddingMatch : pageSearchResult) {
            records.add(
                    KbItemEmbeddingDto
                            .builder()
                            .embeddingId(embeddingMatch.embeddingId())
                            .embedding(embeddingMatch.embedding().vector())
                            .text(embeddingMatch.embedded().text())
                            .build()
            );
        }
        Page<KbItemEmbeddingDto> result = new Page<>();
        result.setRecords(records);
        result.setTotal(total);
        result.setPages((int) (double) (total / pageSize));
        result.setSize(pageSize);
        result.setCurrent(currentPage);
        return result;
    }

    @Override
    public boolean deleteByItemUuid(String kbItemUuid) {
        embeddingStore.removeAll(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid));
        return true;
    }

    @Override
    public boolean deleteByItemUuidAndChunkSet(String kbItemUuid, String chunkSetUuid) {
        embeddingStore.removeAll(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid)
                .and(new IsEqualTo(ZhiMeshConstant.MetadataKey.CHUNK_SET_UUID, chunkSetUuid)));
        return true;
    }

    @Override
    public boolean deleteByItemUuidExceptChunkSet(String kbItemUuid, String keepChunkSetUuid) {
        embeddingStore.removeAll(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid)
                .and(new IsNotEqualTo(ZhiMeshConstant.MetadataKey.CHUNK_SET_UUID, keepChunkSetUuid)));
        return true;
    }

    @Override
    public Integer countByItemUuidAndChunkSet(String kbItemUuid, String chunkSetUuid) {
        return ((ZhiMeshNeo4jEmbeddingStore) embeddingStore).countByMetadata(
                new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid)
                        .and(new IsEqualTo(ZhiMeshConstant.MetadataKey.CHUNK_SET_UUID, chunkSetUuid)));
    }

    @Override
    public boolean deleteByItemUuidAndBuildUuid(String kbItemUuid, String buildUuid) {
        embeddingStore.removeAll(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid)
                .and(new IsEqualTo(ZhiMeshConstant.MetadataKey.INDEX_BUILD_UUID, buildUuid)));
        return true;
    }

    @Override
    public boolean deleteByItemUuidExceptBuildUuid(String kbItemUuid, String keepBuildUuid) {
        embeddingStore.removeAll(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid)
                .and(new IsNotEqualTo(ZhiMeshConstant.MetadataKey.INDEX_BUILD_UUID, keepBuildUuid)));
        return true;
    }

    @Override
    public Integer countByItemUuidAndBuildUuid(String kbItemUuid, String buildUuid) {
        return ((ZhiMeshNeo4jEmbeddingStore) embeddingStore).countByMetadata(
                new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItemUuid)
                        .and(new IsEqualTo(ZhiMeshConstant.MetadataKey.INDEX_BUILD_UUID, buildUuid)));
    }

    @Override
    public boolean deleteByKbUuid(String kbUuid) {
        embeddingStore.removeAll(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_UUID, kbUuid));
        return true;
    }

    @Override
    public Integer countByKbUuid(String kbUuid) {
        return ((ZhiMeshNeo4jEmbeddingStore) embeddingStore).countByMetadata(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_UUID, kbUuid));
    }
}
