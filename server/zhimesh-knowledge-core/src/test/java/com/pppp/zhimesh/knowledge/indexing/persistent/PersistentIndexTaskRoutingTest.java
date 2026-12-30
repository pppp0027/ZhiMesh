package com.pppp.zhimesh.knowledge.indexing.persistent;

import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.knowledge.indexing.port.LocalIndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseMapper;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseLegacyIndexingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * S3-01 unit tests verifying single scheduling path routing for manual
 * single-document FULLTEXT indexing and error sanitization.
 */
class PersistentIndexTaskRoutingTest {

    private KnowledgeBaseMapper kbMapper;
    private KnowledgeBaseItemService itemService;
    private KnowledgeBaseLegacyIndexingService legacyIndexingService;
    private KnowledgeBaseAccessService accessService;
    private StringRedisTemplate redisTemplate;
    private PersistentIndexTaskDispatcher dispatcher;
    private PersistentIndexTaskRepository repository;
    private ZhiMeshProperties properties;
    private LocalIndexingTaskPort port;

    private User user;
    private KnowledgeBase kb;

    @BeforeEach
    void setUp() {
        kbMapper = mock(KnowledgeBaseMapper.class);
        itemService = mock(KnowledgeBaseItemService.class);
        legacyIndexingService = mock(KnowledgeBaseLegacyIndexingService.class);
        accessService = mock(KnowledgeBaseAccessService.class);
        redisTemplate = mock(StringRedisTemplate.class);
        dispatcher = mock(PersistentIndexTaskDispatcher.class);
        repository = mock(PersistentIndexTaskRepository.class);
        properties = new ZhiMeshProperties();
        properties.getRetrieval().getBm25().setEnabled(true);
        properties.getIndexing().getPersistent().setBm25SingleDocEnabled(true);

        port = new LocalIndexingTaskPort(
                kbMapper, itemService, legacyIndexingService, accessService, redisTemplate,
                dispatcher, repository, properties);

        user = new User();
        user.setId(5L);
        user.setUuid("u-5");
        user.setIsAdmin(false);
        ThreadContext.setCurrentUser(user);

        kb = new KnowledgeBase();
        kb.setId(10L);
        kb.setUuid("kb-10");
        kb.setOwnerId(5L);
        kb.setIsSystem(false);

        when(kbMapper.getByItemUuid("item-1")).thenReturn(kb);
        when(accessService.canWrite(user, kb)).thenReturn(true);
        when(redisTemplate.hasKey(anyString())).thenReturn(false);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
    }

    @Test
    void manualSingleDocFulltextUsesPersistentQueueExclusively() {
        PersistentIndexTask task = new PersistentIndexTask(
                1L, "task-uuid-1", "batch-uuid-1", 10L, "kb-10", 5L, 100L, "item-1",
                "ver-1", 1L, IndexTaskType.FULLTEXT, "cfg-1", "idem-1",
                5L, "u-5", false, "trace-1", IndexTaskStatus.PENDING, 0, 3,
                LocalDateTime.now(), "", null, 0L, "", null, null, null, null,
                LocalDateTime.now(), LocalDateTime.now());
        when(dispatcher.enqueueManualFulltextTask(any(), eq(kb), eq("item-1"), eq("idem-1"), eq("trace-1")))
                .thenReturn(new PersistentIndexEnqueueResult(task, true, "batch-uuid-1"));

        IndexingSubmissionResult result = port.submitItems(KnowledgeItemsIndexingCommand.builder()
                .principal(KnowledgePrincipal.from(user))
                .itemUuids(List.of("item-1"))
                .indexTypes(List.of("fulltext"))
                .userWorkspaceOnly(true)
                .traceId("trace-1")
                .idempotencyKey("idem-1")
                .build());

        assertThat(result.submitted()).isTrue();
        assertThat(result.taskUuid()).isEqualTo("task-uuid-1");
        assertThat(result.batchUuid()).isEqualTo("batch-uuid-1");
        assertThat(result.deduplicated()).isFalse();
        verify(dispatcher).enqueueManualFulltextTask(any(), eq(kb), eq("item-1"), eq("idem-1"), eq("trace-1"));
        verifyNoInteractions(itemService, legacyIndexingService);
    }

    @Test
    void rollbackToggleReturnsManualSingleDocFulltextToLegacyPath() {
        properties.getIndexing().getPersistent().setBm25SingleDocEnabled(false);

        IndexingSubmissionResult result = port.submitItems(KnowledgeItemsIndexingCommand.builder()
                .principal(KnowledgePrincipal.from(user))
                .itemUuids(List.of("item-1"))
                .indexTypes(List.of("fulltext"))
                .userWorkspaceOnly(true)
                .build());

        assertThat(result.submitted()).isTrue();
        verify(legacyIndexingService).checkAndIndexing(eq(kb), eq(List.of("item-1")), eq(List.of("fulltext")));
        verify(dispatcher, never()).enqueueManualFulltextTask(any(), any(), any(), any(), any());
    }

    @Test
    void sanitizesSecretsAndTruncatesLongErrorMessages() {
        String raw = "Failed calling endpoint with Bearer secret.jwt.token and ext-abcdef12345 and sk-999999\nline2";
        String sanitized = PersistentIndexTaskDispatcher.sanitizeErrorMessage(raw);
        assertThat(sanitized).doesNotContain("secret.jwt.token");
        assertThat(sanitized).doesNotContain("ext-abcdef12345");
        assertThat(sanitized).doesNotContain("sk-999999");
        assertThat(sanitized).doesNotContain("\n");
        assertThat(sanitized).contains("[REDACTED]");

        String huge = "x".repeat(700);
        assertThat(PersistentIndexTaskDispatcher.sanitizeErrorMessage(huge)).hasSize(500);
    }
}
