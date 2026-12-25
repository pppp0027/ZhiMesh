package com.pppp.zhimesh.common.knowledge.service.embedding.pgvector;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.common.knowledge.entity.KnowledgeBaseEmbedding;
import com.pppp.zhimesh.common.knowledge.mapper.KnowledgeBaseEmbeddingMapper;
import com.pppp.zhimesh.common.knowledge.service.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.common.platform.util.ZhiMeshPropertiesUtil;
import com.pppp.zhimesh.common.platform.util.MPPageUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@ConditionalOnProperty(value = "zhimesh.vector-database", havingValue = "pgvector")
public class KnowledgeEmbeddingService extends ServiceImpl<KnowledgeBaseEmbeddingMapper, KnowledgeBaseEmbedding> implements IKnowledgeEmbeddingService {

    @Override
    public List<KbItemEmbeddingDto> listByEmbeddingIds(List<String> embeddingIds) {
        if (embeddingIds == null || embeddingIds.isEmpty()) {
            return List.of();
        }
        List<UUID> validUuids = new java.util.ArrayList<>();
        for (String id : embeddingIds) {
            if (id == null || id.isBlank()) {
                continue;
            }
            try {
                validUuids.add(UUID.fromString(id.trim()));
            } catch (IllegalArgumentException ignored) {
                log.warn("Ignoring malformed legacy embedding_id in reference lookup");
            }
        }
        if (validUuids.isEmpty()) {
            return List.of();
        }
        LambdaQueryWrapper<KnowledgeBaseEmbedding> lambdaQueryWrapper = new LambdaQueryWrapper<>();
        lambdaQueryWrapper.in(KnowledgeBaseEmbedding::getEmbeddingId, validUuids);
        List<KnowledgeBaseEmbedding> embeddingList = baseMapper.selectList(lambdaQueryWrapper);
        return MPPageUtil.convertToList(embeddingList, KbItemEmbeddingDto.class, (s, t) -> {
            t.setEmbedding(s.getEmbedding().toArray());
            return t;
        });
    }

    @Override
    public Page<KbItemEmbeddingDto> listByItemUuid(String kbItemUuid, int currentPage, int pageSize) {
        Page<KnowledgeBaseEmbedding> sourcePage = baseMapper.selectByItemUuid(new Page<>(currentPage, pageSize), kbItemUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
        Page<KbItemEmbeddingDto> result = new Page<>();
        MPPageUtil.convertToPage(sourcePage, result, KbItemEmbeddingDto.class, (source, target) -> {
            target.setEmbedding(source.getEmbedding().toArray());
            return target;
        });
        return result;
    }

    /**
     * 删除{kbItemUuid}这个知识库条目的向量
     *
     * @param kbItemUuid 知识库条目uuid
     * @return
     */
    @Override
    public boolean deleteByItemUuid(String kbItemUuid) {
        return baseMapper.deleteByItemUuid(kbItemUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    @Override
    public boolean deleteByItemUuidAndChunkSet(String kbItemUuid, String chunkSetUuid) {
        return baseMapper.deleteByItemUuidAndChunkSet(kbItemUuid, chunkSetUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    @Override
    public boolean deleteByItemUuidExceptChunkSet(String kbItemUuid, String keepChunkSetUuid) {
        return baseMapper.deleteByItemUuidExceptChunkSet(kbItemUuid, keepChunkSetUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    @Override
    public Integer countByItemUuidAndChunkSet(String kbItemUuid, String chunkSetUuid) {
        return baseMapper.countByItemUuidAndChunkSet(kbItemUuid, chunkSetUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    @Override
    public boolean deleteByItemUuidAndBuildUuid(String kbItemUuid, String buildUuid) {
        return baseMapper.deleteByItemUuidAndBuildUuid(kbItemUuid, buildUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    @Override
    public boolean deleteByItemUuidExceptBuildUuid(String kbItemUuid, String keepBuildUuid) {
        return baseMapper.deleteByItemUuidExceptBuildUuid(kbItemUuid, keepBuildUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    @Override
    public Integer countByItemUuidAndBuildUuid(String kbItemUuid, String buildUuid) {
        return baseMapper.countByItemUuidAndBuildUuid(kbItemUuid, buildUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    /**
     * 删除{kbUuid}这个知识库的全部向量
     * Delete every embedding of the whole knowledge base {kbUuid}.
     *
     * @param kbUuid 知识库uuid
     * @return
     */
    @Override
    public boolean deleteByKbUuid(String kbUuid) {
        return baseMapper.deleteByKbUuid(kbUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }

    @Override
    public Integer countByKbUuid(String kbUuid) {
        return baseMapper.countByKbUuid(kbUuid, ZhiMeshPropertiesUtil.EMBEDDING_TABLE_SUFFIX);
    }
}
