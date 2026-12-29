package com.pppp.zhimesh.common.platform.rag;

import com.pppp.zhimesh.common.platform.languagemodel.SyncChatModelHandle;
import com.pppp.zhimesh.common.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import dev.langchain4j.model.embedding.EmbeddingModel;

import java.util.List;

/**
 * Optional dependency-inversion boundary for legacy combined character-memory +
 * knowledge-base fallback retrieval when callers run in local rollback mode
 * without {@code KnowledgeRetrievalPort}. Core-owned character memory retrieval
 * runs directly in {@code common.chat.memory.CharacterMemoryVectorRetriever}.
 */
public interface CharacterRagExecutor {

    record MemoryChannelRequest(boolean includeSemantic, boolean includeEpisodic, boolean autoProbe) {
        public boolean isEmpty() {
            return !includeSemantic && !includeEpisodic;
        }
    }

    /**
     * Executes legacy combined character-memory + knowledge-base retrieval when
     * callers run without {@code KnowledgeRetrievalPort}.
     */
    List<RetrieverWrapper> retrieveCombinedLegacy(Long characterId,
                                                  List<KbInfoResp> filteredKb,
                                                  SyncChatModelHandle modelHandle,
                                                  EmbeddingModel embeddingModel,
                                                  String rawQuery,
                                                  String retrievalQuery,
                                                  boolean queryRewritten,
                                                  MemoryChannelRequest memoryRequest,
                                                  Runnable onKnowledgeSearching);
}
