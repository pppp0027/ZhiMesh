package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.service.CharacterMessageService;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.common.chat.enums.MemoryType;
import com.pppp.zhimesh.platform.rag.CompositeContentRetriever;
import com.pppp.zhimesh.platform.rag.VectorEvidenceRetriever;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CharacterChatServiceReferenceTest {

    @Test
    void persistsSemanticAndEpisodicRefsFromDeduplicatingWrappers() {
        CharacterChatService chatService = new CharacterChatService();
        CharacterMessageService messageService = mock(CharacterMessageService.class);
        ReflectionTestUtils.setField(chatService, "characterMessageService", messageService);
        User user = new User();
        user.setId(7L);

        RetrieverWrapper semantic = memoryWrapper(
                ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY,
                Map.of("semantic-id", 0.88D));
        RetrieverWrapper episodic = memoryWrapper(
                ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC,
                Map.of("episodic-id", 0.86D));

        ReflectionTestUtils.invokeMethod(chatService, "createRef",
                List.of(semantic, episodic), user, 99L);

        verify(messageService).createMemoryRefs(
                user, 99L, Map.of("semantic-id", 0.88D), MemoryType.SEMANTIC);
        verify(messageService).createMemoryRefs(
                user, 99L, Map.of("episodic-id", 0.86D), MemoryType.EPISODIC);
    }

    private static RetrieverWrapper memoryWrapper(String contentFrom, Map<String, Double> refs) {
        VectorEvidenceRetriever source = mock(VectorEvidenceRetriever.class);
        when(source.getRetrievedEmbeddingToScore()).thenReturn(refs);
        CompositeContentRetriever merged = mock(CompositeContentRetriever.class);
        when(merged.getSourceRetrievers()).thenReturn(List.of(source));
        return RetrieverWrapper.builder()
                .contentFrom(contentFrom)
                .retriever(merged)
                .build();
    }
}
