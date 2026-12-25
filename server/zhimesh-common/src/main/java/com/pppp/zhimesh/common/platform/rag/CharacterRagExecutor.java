package com.pppp.zhimesh.common.platform.rag;

import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import dev.langchain4j.model.embedding.EmbeddingModel;

import java.util.List;

/**
 * Dependency-inversion boundary allowing {@code common.chat} to invoke character
 * memory vector retrieval (and legacy combined fallback retrieval) without
 * directly referencing {@code common.knowledge} implementation classes.
 */
public interface CharacterRagExecutor {

    record MemoryChannelRequest(boolean includeSemantic, boolean includeEpisodic, boolean autoProbe) {
        public boolean isEmpty() {
            return !includeSemantic && !includeEpisodic;
        }
    }

    /**
     * Executes core-owned semantic and/or episodic character memory retrieval.
     */
    List<RetrieverWrapper> retrieveMemory(Long characterId,
                                          AbstractLLMService llmService,
                                          EmbeddingModel embeddingModel,
                                          String retrievalQuery,
                                          MemoryChannelRequest memoryRequest);

    /**
     * Executes legacy combined character-memory + knowledge-base retrieval when
     * callers run without {@code KnowledgeRetrievalPort}.
     */
    List<RetrieverWrapper> retrieveCombinedLegacy(Long characterId,
                                                  List<KbInfoResp> filteredKb,
                                                  AbstractLLMService llmService,
                                                  EmbeddingModel embeddingModel,
                                                  String rawQuery,
                                                  String retrievalQuery,
                                                  boolean queryRewritten,
                                                  MemoryChannelRequest memoryRequest,
                                                  Runnable onKnowledgeSearching);
}
