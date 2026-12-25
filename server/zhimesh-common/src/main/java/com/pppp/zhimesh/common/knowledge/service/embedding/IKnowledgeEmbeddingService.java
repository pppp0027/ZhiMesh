package com.pppp.zhimesh.common.knowledge.service.embedding;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;

import java.util.List;

public interface IKnowledgeEmbeddingService {
    List<KbItemEmbeddingDto> listByEmbeddingIds(List<String> embeddingIds);

    Page<KbItemEmbeddingDto> listByItemUuid(String kbItemUuid, int currentPage, int pageSize);

    boolean deleteByItemUuid(String kbItemUuid);

    /**
     * S3-03：仅删除某文档某个 chunk set 版本的向量（版本化产物清理，不波及其他版本）。
     * Deletes only the vectors written for one canonical chunk-set version of an item.
     */
    boolean deleteByItemUuidAndChunkSet(String kbItemUuid, String chunkSetUuid);

    /**
     * S3-03：发布后清理文档中非当前已发布版本的旧向量。
     * Removes vectors of every chunk-set version except the one just published.
     */
    boolean deleteByItemUuidExceptChunkSet(String kbItemUuid, String keepChunkSetUuid);

    Integer countByItemUuidAndChunkSet(String kbItemUuid, String chunkSetUuid);

    /**
     * S3-03：按独立构建版本 UUID 清理单次失败/过期任务的临时向量产物，绝不波及新任务或已发布版本。
     */
    boolean deleteByItemUuidAndBuildUuid(String kbItemUuid, String buildUuid);

    /**
     * S3-03：发布成功后清理除当前已发布构建 UUID 以外的所有旧向量版本。
     */
    boolean deleteByItemUuidExceptBuildUuid(String kbItemUuid, String keepBuildUuid);

    Integer countByItemUuidAndBuildUuid(String kbItemUuid, String buildUuid);

    /**
     * 删除{kbUuid}这个知识库的全部向量
     * Delete every embedding of the whole knowledge base {kbUuid}.
     *
     * @param kbUuid 知识库uuid
     * @return
     */
    boolean deleteByKbUuid(String kbUuid);

    Integer countByKbUuid(String kbUuid);
}
