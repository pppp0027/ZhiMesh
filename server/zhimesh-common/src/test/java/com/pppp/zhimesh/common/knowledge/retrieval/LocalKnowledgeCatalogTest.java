package com.pppp.zhimesh.common.knowledge.retrieval;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbStarInfoResp;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunk;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunkSet;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Access;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Chunks;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Detail;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Embeddings;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Item;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.ItemSearch;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Pagination;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Search;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Scope;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25ReadinessService;
import com.pppp.zhimesh.common.indexing.service.CanonicalChunkQueryService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseGraphService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseItemService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseStarService;
import com.pppp.zhimesh.common.knowledge.service.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.contract.knowledge.dto.KbStatistic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LocalKnowledgeCatalogTest {

    private KnowledgeBaseService bases;
    private KnowledgeBaseItemService items;
    private KnowledgeBaseStarService stars;
    private CanonicalChunkQueryService chunks;
    private IKnowledgeEmbeddingService embeddings;
    private KnowledgeBaseGraphService graphs;
    private KnowledgeBaseAccessService access;
    private Bm25ReadinessService readiness;
    private LocalKnowledgeCatalog catalog;
    private User user;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private ApplicationContext previousContext;

    @BeforeEach
    void setUp() {
        bases = mock(KnowledgeBaseService.class);
        items = mock(KnowledgeBaseItemService.class);
        stars = mock(KnowledgeBaseStarService.class);
        chunks = mock(CanonicalChunkQueryService.class);
        embeddings = mock(IKnowledgeEmbeddingService.class);
        graphs = mock(KnowledgeBaseGraphService.class);
        access = mock(KnowledgeBaseAccessService.class);
        readiness = mock(Bm25ReadinessService.class);
        catalog = new LocalKnowledgeCatalog(bases, items, stars, chunks, embeddings, graphs, access, readiness);
        user = new User();
        user.setId(7L);
        user.setUuid("user-7");
        user.setIsAdmin(false);
        ThreadContext.setCurrentUser(user);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(
                SpringUtil.class, "applicationContext");
        ApplicationContext context = mock(ApplicationContext.class);
        MessageSource messageSource = mock(MessageSource.class);
        when(context.getBean(MessageSource.class)).thenReturn(messageSource);
        when(messageSource.getMessage(anyString(), isNull(), any(Locale.class)))
                .thenReturn("test-message");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void readyKnowledgeBasesDelegatesToKnowledgeReadiness() {
        Set<String> scope = Set.of("kb-1", "kb-2");
        when(readiness.readyKnowledgeBases(scope)).thenReturn(Set.of("kb-1"));

        assertThat(catalog.readyKnowledgeBases(scope)).containsExactly("kb-1");
        verify(readiness).readyKnowledgeBases(scope);
    }

    @Test
    void listByEmbeddingIdsFiltersRevokedKnowledgeBasesAndStripsMetadata() throws Exception {
        KbInfoResp owned = kbInfo(1L, "kb-owned", "user-7", false);
        KbInfoResp foreign = kbInfo(2L, "kb-foreign", "other-user", false);
        when(embeddings.listByEmbeddingIds(List.of("e1", "e2", "e3", "e4"))).thenReturn(List.of(
                embedding("e1", "kb-owned", "owned-secret"),
                embedding("e2", "kb-foreign", "foreign-secret"),
                embedding("e3", "missing", "missing-secret"),
                embeddingWithoutMetadata("e4")));
        when(bases.listByUuids(Set.of("kb-owned", "kb-foreign", "missing")))
                .thenReturn(List.of(owned, foreign));
        when(access.canRead(user, owned)).thenReturn(true);
        when(access.canRead(user, foreign)).thenReturn(false);

        List<KbItemEmbeddingDto> result = catalog.listByEmbeddingIds(List.of("e1", "e2", "e3", "e4"));

        assertThat(result).extracting(KbItemEmbeddingDto::getEmbeddingId).containsExactly("e1");
        assertThat(result.get(0).getText()).isEqualTo("text-e1");
        assertThat(result.get(0).getEmbedding()).containsExactly(0.25f, 0.75f);
        assertThat(result.get(0).getMetadata()).isNull();
    }

    @Test
    void listByIdsHidesRevokedNonSystemMetadataButPreservesSystemKnowledgeBases() {
        KbInfoResp readable = kbInfo(1L, "kb-readable", "user-7", false);
        KbInfoResp revoked = kbInfo(2L, "kb-revoked", "other-user", false);
        KbInfoResp system = kbInfo(3L, "kb-system", "admin", true);
        when(bases.listByIds(List.of(1L, 2L, 3L))).thenReturn(List.of(readable, revoked, system));
        when(access.canRead(user, readable)).thenReturn(true);
        when(access.canRead(user, revoked)).thenReturn(false);

        List<KbInfoResp> result = catalog.listByIds(List.of(1L, 2L, 3L));

        assertThat(result).hasSize(3);
        assertThat(result.get(0).getUuid()).isEqualTo("kb-readable");
        assertThat(result.get(1).getId()).isEqualTo(2L);
        assertThat(result.get(1).getUuid()).isNull();
        assertThat(result.get(1).getTitle()).isNull();
        assertThat(result.get(1).getIsEnabled()).isFalse();
        assertThat(result.get(2).getUuid()).isEqualTo("kb-system");
        assertThat(result.get(2).getTitle()).isEqualTo("title-kb-system");
    }

    @Test
    void detailEnforcesAccessModeAndNeverReturnsApiKey() {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setUuid("kb-1");
        kb.setOwnerId(8L);
        kb.setApiKey("encrypted-key-material");
        when(bases.getOrThrow("kb-1")).thenReturn(kb);
        when(access.canRead(user, kb)).thenReturn(true);

        KnowledgeBase workspace = catalog.detail(new Detail("kb-1", Access.WORKSPACE));
        assertThat(workspace.getApiKey()).isNull();

        assertThatThrownBy(() -> catalog.detail(new Detail("kb-1", Access.EXTERNAL_OWNER)))
                .isInstanceOf(BaseException.class)
                .extracting(exception -> ((BaseException) exception).getCode())
                .isEqualTo(A_DATA_NOT_FOUND.getCode());

        user.setIsAdmin(true);
        assertThat(catalog.detail(new Detail("kb-1", Access.ADMIN)).getApiKey()).isNull();
        user.setIsAdmin(false);

        when(access.canRead(user, kb)).thenReturn(false);
        assertThatThrownBy(() -> catalog.detail(new Detail("kb-1", Access.WORKSPACE)))
                .isInstanceOf(BaseException.class)
                .extracting(exception -> ((BaseException) exception).getCode())
                .isEqualTo(A_DATA_NOT_FOUND.getCode());
    }

    @Test
    void readContractsDelegateWithAuthorizationChecks() {
        Page<KbInfoResp> mine = new Page<>(1, 10);
        when(bases.searchMine("mine", true, 1, 10)).thenReturn(mine);
        assertThat(catalog.search(new Search(Scope.MINE, "mine", true, null, new Pagination(1, 10))))
                .isSameAs(mine);

        Page<KbStarInfoResp> starPage = new Page<>(1, 20);
        when(stars.listStarInfo(user, 1, 20)).thenReturn(starPage);
        assertThat(catalog.stars(new Pagination(1, 20))).isSameAs(starPage);

        Page<KbItemDto> itemPage = new Page<>(1, 10);
        when(items.search("kb-1", "doc", 1, 10)).thenReturn(itemPage);
        assertThat(catalog.items(new ItemSearch("kb-1", "doc", new Pagination(1, 10), false)))
                .isSameAs(itemPage);
        verify(bases).checkReadPrivilege("kb-1");

        KnowledgeBaseItem item = new KnowledgeBaseItem();
        item.setUuid("item-1");
        item.setKbUuid("kb-1");
        when(items.getEnable("item-1")).thenReturn(item);
        assertThat(catalog.item(new Item("item-1"))).isSameAs(item);
        List<KnowledgeBaseChunkSet> sets = List.of(new KnowledgeBaseChunkSet());
        when(chunks.listChunkSets("item-1")).thenReturn(sets);
        assertThat(catalog.chunkSets(new Item("item-1"))).isSameAs(sets);
        List<KnowledgeBaseChunk> chunkRows = List.of(new KnowledgeBaseChunk());
        when(chunks.listChunks("item-1", "set-1")).thenReturn(chunkRows);
        assertThat(catalog.chunks(new Chunks("item-1", "set-1"))).isSameAs(chunkRows);
        Page<KbItemEmbeddingDto> embeddingPage = new Page<>(1, 5);
        when(embeddings.listByItemUuid("item-1", 1, 5)).thenReturn(embeddingPage);
        assertThat(catalog.embeddings(new Embeddings("item-1", new Pagination(1, 5), false)))
                .isSameAs(embeddingPage);

        when(bases.filterEnabledSystemIds(List.of(1L, 2L))).thenReturn(List.of(2L));
        assertThat(catalog.filterEnabledSystemIds(List.of(1L, 2L))).containsExactly(2L);
        @SuppressWarnings("unchecked")
        LambdaQueryChainWrapper<KnowledgeBase> chain = mock(LambdaQueryChainWrapper.class);
        when(bases.lambdaQuery()).thenReturn(chain);
        when(chain.eq(any(), any())).thenReturn(chain);
        when(chain.count()).thenReturn(4L);
        assertThat(catalog.countForTeam(9L)).isEqualTo(4L);

        when(bases.countTodayCreated()).thenReturn(3);
        when(bases.countAllCreated()).thenReturn(11);
        when(items.countTodayCreated()).thenReturn(5);
        when(items.countAllCreated()).thenReturn(17);
        user.setIsAdmin(true);
        KbStatistic statistics = catalog.statistics();
        assertThat(statistics.getKbTodayCreated()).isEqualTo(3);
        assertThat(statistics.getKbTotal()).isEqualTo(11);
        assertThat(statistics.getItemTodayCreated()).isEqualTo(5);
        assertThat(statistics.getItemTotal()).isEqualTo(17);
        user.setIsAdmin(false);

        assertThatThrownBy(catalog::statistics)
                .isInstanceOf(BaseException.class)
                .extracting(exception -> ((BaseException) exception).getCode())
                .isEqualTo(A_USER_NOT_AUTH.getCode());
    }

    private KbItemEmbeddingDto embedding(String id, String kbUuid, String extra) throws Exception {
        return KbItemEmbeddingDto.builder()
                .embeddingId(id)
                .text("text-" + id)
                .embedding(new float[]{0.25f, 0.75f})
                .metadata(objectMapper.readTree(
                        "{\"kb_uuid\":\"" + kbUuid + "\",\"chunk_uuid\":\"" + extra + "\"}"))
                .build();
    }

    private static KbItemEmbeddingDto embeddingWithoutMetadata(String id) {
        return KbItemEmbeddingDto.builder()
                .embeddingId(id)
                .text("text-" + id)
                .embedding(new float[]{0.25f, 0.75f})
                .build();
    }

    private static KbInfoResp kbInfo(Long id, String uuid, String ownerUuid, boolean system) {
        KbInfoResp kb = new KbInfoResp();
        kb.setId(id);
        kb.setUuid(uuid);
        kb.setTitle("title-" + uuid);
        kb.setOwnerUuid(ownerUuid);
        kb.setIsSystem(system);
        kb.setIsEnabled(true);
        return kb;
    }
}
