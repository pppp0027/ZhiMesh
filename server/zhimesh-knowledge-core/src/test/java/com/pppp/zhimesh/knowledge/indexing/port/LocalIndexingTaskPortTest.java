package com.pppp.zhimesh.knowledge.indexing.port;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingProgressResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseMapper;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseLegacyIndexingService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.text.MessageFormat;
import java.util.List;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_INDEXING;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DOC_INDEX_DOING;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S2-04 unit tests for {@link LocalIndexingTaskPort}:
 * verifies workspace privilege gating, creator-keyed concurrency locking,
 * full-selection graphical wipe ordering, batch completion, and progress queries.
 */
class LocalIndexingTaskPortTest {

    private KnowledgeBaseMapper knowledgeBaseMapper;
    private KnowledgeBaseItemService itemService;
    private KnowledgeBaseLegacyIndexingService legacyIndexingService;
    private KnowledgeBaseAccessService accessService;
    private StringRedisTemplate redisTemplate;
    private LocalIndexingTaskPort port;
    private ApplicationContext previousContext;

    private User contributor;
    private KnowledgePrincipal contributorPrincipal;
    private KnowledgeBase teamKb;
    private KnowledgeBase systemKb;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, KnowledgeBase.class);
    }

    @BeforeEach
    void setUp() {
        knowledgeBaseMapper = mock(KnowledgeBaseMapper.class);
        itemService = mock(KnowledgeBaseItemService.class);
        legacyIndexingService = mock(KnowledgeBaseLegacyIndexingService.class);
        accessService = mock(KnowledgeBaseAccessService.class);
        redisTemplate = mock(StringRedisTemplate.class);
        port = new LocalIndexingTaskPort(knowledgeBaseMapper, itemService, legacyIndexingService,
                accessService, redisTemplate);

        ApplicationContext ctx = mock(ApplicationContext.class);
        MessageSource messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(), any(), any())).thenReturn("Error");
        when(ctx.getBean(MessageSource.class)).thenReturn(messageSource);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", ctx);

        contributor = new User();
        contributor.setId(22L);
        contributor.setUuid("contrib-uuid");
        contributor.setIsAdmin(false);
        contributorPrincipal = KnowledgePrincipal.from(contributor);
        ThreadContext.setCurrentUser(contributor);

        teamKb = new KnowledgeBase();
        teamKb.setId(10L);
        teamKb.setUuid("kb-team-1");
        teamKb.setOwnerId(100L);
        teamKb.setIsSystem(false);

        systemKb = new KnowledgeBase();
        systemKb.setId(11L);
        systemKb.setUuid("kb-sys-1");
        systemKb.setOwnerId(1L);
        systemKb.setIsSystem(true);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void submitItemsEnforcesOwnerConcurrencyLockAcrossTeamMembers() {
        when(knowledgeBaseMapper.getByItemUuid("item-1")).thenReturn(teamKb);
        when(accessService.canWrite(contributor, teamKb)).thenReturn(true);
        String ownerLockKey = MessageFormat.format(USER_INDEXING, 100L);
        when(redisTemplate.hasKey(ownerLockKey)).thenReturn(true);

        assertThatThrownBy(() -> port.submitItems(KnowledgeItemsIndexingCommand.builder()
                .principal(contributorPrincipal)
                .itemUuids(List.of("item-1"))
                .indexTypes(List.of("embedding"))
                .userWorkspaceOnly(true)
                .build()))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_DOC_INDEX_DOING.getCode());

        verify(legacyIndexingService, never()).checkAndIndexing(any(), any(), any());
    }

    @Test
    void submitItemsRejectsSystemKbInUserWorkspaceMode() {
        when(knowledgeBaseMapper.getByItemUuid("sys-item-1")).thenReturn(systemKb);

        assertThatThrownBy(() -> port.submitItems(KnowledgeItemsIndexingCommand.builder()
                .principal(contributorPrincipal)
                .itemUuids(List.of("sys-item-1"))
                .indexTypes(List.of("embedding"))
                .userWorkspaceOnly(true)
                .build()))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_DATA_NOT_FOUND.getCode());
    }

    @Test
    void submitItemsUpgradesFullSelectionGraphicalRebuildToGraphWipeBeforeScheduling() {
        when(knowledgeBaseMapper.getByItemUuid("item-1")).thenReturn(teamKb);
        when(knowledgeBaseMapper.getByItemUuid("item-2")).thenReturn(teamKb);
        when(accessService.canWrite(contributor, teamKb)).thenReturn(true);
        when(redisTemplate.hasKey(MessageFormat.format(USER_INDEXING, 100L))).thenReturn(false);
        when(itemService.count(any(Wrapper.class))).thenReturn(2L);

        IndexingSubmissionResult result = port.submitItems(KnowledgeItemsIndexingCommand.builder()
                .principal(contributorPrincipal)
                .itemUuids(List.of("item-1", "item-2"))
                .indexTypes(List.of("graphical", "embedding"))
                .userWorkspaceOnly(true)
                .build());

        assertThat(result.submitted()).isTrue();
        assertThat(result.itemCount()).isEqualTo(2);
        assertThat(result.affectedKbUuids()).containsExactly("kb-team-1");

        InOrder order = inOrder(legacyIndexingService);
        order.verify(legacyIndexingService).cleanupKnowledgeBaseGraph("kb-team-1");
        order.verify(legacyIndexingService).checkAndIndexing(eq(teamKb), eq(List.of("item-1", "item-2")),
                eq(List.of("graphical", "embedding")));
    }

    @Test
    void checkKnowledgeBaseProgressFollowsCreatorLockAndEnforcesWritePrivilege() {
        when(knowledgeBaseMapper.selectOne(any())).thenReturn(teamKb);
        when(accessService.canWrite(contributor, teamKb)).thenReturn(true);
        when(redisTemplate.hasKey(MessageFormat.format(USER_INDEXING, 100L))).thenReturn(true);

        IndexingProgressResult inProgress = port.checkKnowledgeBaseProgress(contributorPrincipal, "kb-team-1");
        assertThat(inProgress.finished()).isFalse();
        assertThat(inProgress.ownerId()).isEqualTo(100L);

        when(accessService.canWrite(contributor, teamKb)).thenReturn(false);
        assertThatThrownBy(() -> port.checkKnowledgeBaseProgress(contributorPrincipal, "kb-team-1"))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_USER_NOT_AUTH.getCode());
    }

    @Test
    void submitKnowledgeBaseShortCircuitsEmptyKbAndRejectsSystemKbFromUserWorkspace() {
        when(knowledgeBaseMapper.selectOne(any())).thenReturn(teamKb);
        when(accessService.canWrite(contributor, teamKb)).thenReturn(true);
        when(itemService.count(any(Wrapper.class))).thenReturn(0L);

        IndexingSubmissionResult emptyResult = port.submitKnowledgeBase(KnowledgeBaseIndexingCommand.builder()
                .principal(contributorPrincipal)
                .kbUuid("kb-team-1")
                .indexTypes(List.of("embedding"))
                .userWorkspaceOnly(true)
                .build());
        assertThat(emptyResult.submitted()).isTrue();
        assertThat(emptyResult.itemCount()).isZero();
        verify(legacyIndexingService, never()).beginIndexBatch(any(), any());

        when(knowledgeBaseMapper.selectOne(any())).thenReturn(systemKb);
        assertThatThrownBy(() -> port.submitKnowledgeBase(KnowledgeBaseIndexingCommand.builder()
                .principal(contributorPrincipal)
                .kbUuid("kb-sys-1")
                .indexTypes(List.of("embedding"))
                .userWorkspaceOnly(true)
                .build()))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_DATA_NOT_FOUND.getCode());
    }
}
