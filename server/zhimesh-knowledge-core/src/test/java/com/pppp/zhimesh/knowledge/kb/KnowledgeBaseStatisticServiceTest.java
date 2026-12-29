package com.pppp.zhimesh.knowledge.kb;

import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.service.MybatisTableInfoTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KnowledgeBaseStatisticService}, focusing on S6 L2:
 * atomic {@code SPOP} draining so concurrent signals are never lost and
 * failed updates are requeued cleanly after the tick.
 */
class KnowledgeBaseStatisticServiceTest {

    private KnowledgeBaseMapper knowledgeBaseMapper;
    private KnowledgeBaseAuthorizationService authorizationService;
    private KnowledgeBaseStarService starService;
    private IKnowledgeEmbeddingService embeddingService;
    private StringRedisTemplate stringRedisTemplate;
    private SetOperations<String, String> setOps;
    private KnowledgeBaseStatisticService service;

    @BeforeAll
    static void initTableInfo() {
        MybatisTableInfoTestSupport.init(KnowledgeBase.class);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        knowledgeBaseMapper = mock(KnowledgeBaseMapper.class);
        authorizationService = mock(KnowledgeBaseAuthorizationService.class);
        starService = mock(KnowledgeBaseStarService.class);
        embeddingService = mock(IKnowledgeEmbeddingService.class);
        stringRedisTemplate = mock(StringRedisTemplate.class);
        setOps = mock(SetOperations.class);
        when(stringRedisTemplate.opsForSet()).thenReturn(setOps);
        service = new KnowledgeBaseStatisticService(
                knowledgeBaseMapper, authorizationService, starService, embeddingService, stringRedisTemplate);
    }

    @Test
    void updateStatisticUsesAtomicSpopInsteadOfMembersPlusRemove() {
        when(setOps.pop(KB_STATISTIC_RECALCULATE_SIGNAL))
                .thenReturn("kb-1", "kb-2", null);
        when(embeddingService.countByKbUuid("kb-1")).thenReturn(12);
        when(embeddingService.countByKbUuid("kb-2")).thenReturn(5);

        service.updateStatistic();

        verify(setOps, never()).members(any());
        verify(setOps, never()).remove(any(), any());
        verify(knowledgeBaseMapper).updateStatByUuid("kb-1", 12);
        verify(knowledgeBaseMapper).updateStatByUuid("kb-2", 5);
        verify(setOps, never()).add(eq(KB_STATISTIC_RECALCULATE_SIGNAL), any(String[].class));
    }

    @Test
    void concurrentSignalAddedDuringRecalculationIsPreservedAndNotDropped() {
        Deque<String> redisSet = new ArrayDeque<>(List.of("kb-1"));
        when(setOps.pop(KB_STATISTIC_RECALCULATE_SIGNAL)).thenAnswer(inv -> redisSet.pollFirst());
        // Simulate a concurrent indexing completion signaling kb-1 mid-update:
        // with SPOP (unlike SMEMBERS + finally SREM), the new signal remains in Redis.
        when(embeddingService.countByKbUuid("kb-1"))
                .thenAnswer(inv -> {
                    redisSet.addLast("kb-1");
                    return 7;
                })
                .thenReturn(9);

        service.updateStatistic();

        verify(knowledgeBaseMapper).updateStatByUuid("kb-1", 7);
        verify(knowledgeBaseMapper).updateStatByUuid("kb-1", 9);
        assertThat(redisSet).isEmpty();
    }

    @Test
    void failedStatisticRecalculationIsRequeuedAfterLoopWithoutTightRetry() {
        when(setOps.pop(KB_STATISTIC_RECALCULATE_SIGNAL))
                .thenReturn("kb-fail", "kb-ok", null);
        doThrow(new IllegalStateException("transient pg error"))
                .when(embeddingService).countByKbUuid("kb-fail");
        when(embeddingService.countByKbUuid("kb-ok")).thenReturn(4);

        service.updateStatistic();

        verify(knowledgeBaseMapper, never()).updateStatByUuid(eq("kb-fail"), anyInt());
        verify(knowledgeBaseMapper).updateStatByUuid("kb-ok", 4);
        verify(setOps, times(1)).add(KB_STATISTIC_RECALCULATE_SIGNAL, new String[]{"kb-fail"});
    }

    @Test
    void toggleStarForUserWorkspaceChecksReadPrivilegeAndTogglesStarRecord() {
        User user = new User();
        user.setId(3L);
        user.setUuid("user-3");
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(42L);
        kb.setUuid("kb-42");
        kb.setStarCount(1);
        when(authorizationService.getOrThrow("kb-42")).thenReturn(kb);
        when(starService.getRecord(3L, "kb-42")).thenReturn(null);

        boolean starred = service.toggleStarForUserWorkspace(user, "kb-42");

        assertThat(starred).isTrue();
        verify(authorizationService).checkReadPrivilege("kb-42");
        verify(starService).save(any(KnowledgeBaseStar.class));
        verify(knowledgeBaseMapper).update(any(), any());
    }
}
