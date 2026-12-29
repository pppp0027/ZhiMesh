package com.pppp.zhimesh.knowledge.indexing.port;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseLegacyIndexingService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LocalIndexingTaskPortFullSelectionGraphWipeTest {

    private LocalIndexingTaskPort port;
    private KnowledgeBaseMapper mapper;
    private KnowledgeBaseItemService itemService;
    private KnowledgeBaseLegacyIndexingService legacyIndexingService;
    private List<String> wipedKbUuids;
    private KnowledgeBase knowledgeBase;

    @BeforeEach
    void setUp() {
        mapper = mock(KnowledgeBaseMapper.class);
        itemService = mock(KnowledgeBaseItemService.class);
        legacyIndexingService = mock(KnowledgeBaseLegacyIndexingService.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        port = new LocalIndexingTaskPort(mapper, itemService, legacyIndexingService, null, redisTemplate);
        when(redisTemplate.hasKey(anyString())).thenReturn(false);

        knowledgeBase = new KnowledgeBase();
        knowledgeBase.setId(1L);
        knowledgeBase.setUuid("kb-uuid-1");
        knowledgeBase.setOwnerId(7L);
        when(mapper.getByItemUuid(anyString())).thenReturn(knowledgeBase);

        wipedKbUuids = new ArrayList<>();
        doAnswer(invocation -> {
            wipedKbUuids.add(invocation.getArgument(0));
            return null;
        }).when(legacyIndexingService).cleanupKnowledgeBaseGraph(anyString());
    }

    private void stubItemCount(long count) {
        when(itemService.count(any(Wrapper.class))).thenReturn(count);
    }

    private KnowledgeItemsIndexingCommand command(List<String> itemUuids, List<String> indexTypes) {
        return KnowledgeItemsIndexingCommand.builder()
                .principal(new KnowledgePrincipal(7L, "owner-7", false))
                .itemUuids(itemUuids)
                .indexTypes(indexTypes)
                .userWorkspaceOnly(false)
                .build();
    }

    @Test
    void fullSelectionWithGraphicalWipesGraphBeforeScheduling() {
        stubItemCount(2);

        boolean result = port.submitItems(command(
                List.of("item-a", "item-b"), List.of("graphical", "embedding"))).submitted();

        assertTrue(result);
        assertEquals(List.of("kb-uuid-1"), wipedKbUuids);
        InOrder order = inOrder(legacyIndexingService);
        // The wipe must happen before any document task is scheduled, otherwise
        // the first rebuilt document would be cleaned away again by the wipe.
        order.verify(legacyIndexingService).cleanupKnowledgeBaseGraph("kb-uuid-1");
        order.verify(legacyIndexingService).checkAndIndexing(any(KnowledgeBase.class), any(), any());
    }

    @Test
    void partialSelectionKeepsIncrementalPath() {
        stubItemCount(2);

        port.submitItems(command(List.of("item-a"), List.of("graphical")));

        assertTrue(wipedKbUuids.isEmpty());
        verify(legacyIndexingService).checkAndIndexing(any(KnowledgeBase.class), any(), any());
    }

    @Test
    void fullSelectionWithoutGraphicalDoesNotWipe() {
        stubItemCount(2);

        port.submitItems(command(List.of("item-a", "item-b"), List.of("embedding", "fulltext")));

        assertTrue(wipedKbUuids.isEmpty());
        verify(legacyIndexingService).checkAndIndexing(any(KnowledgeBase.class), any(), any());
    }

    @Test
    void duplicateSelectionStillCountsAsFullSelection() {
        stubItemCount(2);

        assertTrue(port.selectsAllKnowledgeBaseItems("kb-uuid-1",
                List.of("item-a", "item-a", "item-b")));
    }

    @Test
    void selectsAllKnowledgeBaseItemsRejectsEmptyAndStaleSelections() {
        stubItemCount(2);

        assertFalse(port.selectsAllKnowledgeBaseItems("kb-uuid-1", List.of()));
        assertFalse(port.selectsAllKnowledgeBaseItems("kb-uuid-1", List.of("item-a")));
        assertFalse(port.selectsAllKnowledgeBaseItems("kb-uuid-1",
                List.of("item-a", "item-b", "item-c")));
    }
}
