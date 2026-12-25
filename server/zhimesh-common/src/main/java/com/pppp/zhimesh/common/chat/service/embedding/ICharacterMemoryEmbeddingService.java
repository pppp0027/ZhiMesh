package com.pppp.zhimesh.common.chat.service.embedding;

import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;

import java.util.List;

public interface ICharacterMemoryEmbeddingService {
    List<KbItemEmbeddingDto> listByEmbeddingIds(List<String> embeddingIds);
}
