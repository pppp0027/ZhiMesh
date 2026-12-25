package com.pppp.zhimesh.common.chat.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.common.chat.dto.RefEmbeddingDto;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageRefEmbedding;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageRefEmbeddingMapper;
import com.pppp.zhimesh.common.knowledge.util.EmbeddingUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
public class CharacterMessageRefEmbeddingService extends ServiceImpl<CharacterMessageRefEmbeddingMapper, CharacterMessageRefEmbedding> {

    @Resource
    @org.springframework.context.annotation.Lazy
    private KnowledgeRetrievalPort retrieval;

    public List<RefEmbeddingDto> listRefEmbeddings(String msgUuid) {
        List<CharacterMessageRefEmbedding> recordReferences = this.getBaseMapper().listByMsgUuid(msgUuid);
        if (CollectionUtils.isEmpty(recordReferences)) {
            return Collections.emptyList();
        }
        List<String> embeddingIds = recordReferences.stream()
                .filter(Objects::nonNull)
                .map(CharacterMessageRefEmbedding::getEmbeddingId)
                .filter(StringUtils::isNotBlank)
                .distinct()
                .toList();
        if (CollectionUtils.isEmpty(embeddingIds)) {
            return Collections.emptyList();
        }
        List<KbItemEmbeddingDto> embeddings = retrieval.catalog().listByEmbeddingIds(embeddingIds);
        if (CollectionUtils.isEmpty(embeddings)) {
            return Collections.emptyList();
        }
        return EmbeddingUtil.itemToRefEmbeddingDto(embeddings);
    }

}
