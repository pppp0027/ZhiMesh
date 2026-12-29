package com.pppp.zhimesh.knowledge.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbStarInfoResp;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunk;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunkSet;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Chunks;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Detail;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Embeddings;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Graph;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Item;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.ItemSearch;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Pagination;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Search;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.knowledge.retrieval.LocalKnowledgeCatalog;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseAuthorizationService;
import com.pppp.zhimesh.platform.mapper.UserMapper;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths;
import com.pppp.zhimesh.contract.knowledge.dto.KbStatistic;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * S5-02 batch 3 & 4 internal read endpoints on {@code zhimesh-knowledge}:
 * graph details, embedding details, external-key KB ownership verification, and
 * catalog reads.
 */
@RestController
public class InternalKnowledgeDetailController {

    public static final String GRAPH_LIST_PATH = InternalKnowledgePaths.GRAPH_LIST_PATH;
    public static final String EMBEDDING_LIST_PATH = InternalKnowledgePaths.EMBEDDING_LIST_PATH;
    public static final String EXT_KEY_VERIFY_PATH = InternalKnowledgePaths.EXT_KEY_VERIFY_PATH;

    private final LocalKnowledgeCatalog catalog;
    private final KnowledgeBaseAuthorizationService kbAuthorizationService;
    private final UserMapper userMapper;

    public InternalKnowledgeDetailController(LocalKnowledgeCatalog catalog,
                                             KnowledgeBaseAuthorizationService kbAuthorizationService,
                                             UserMapper userMapper) {
        this.catalog = catalog;
        this.kbAuthorizationService = kbAuthorizationService;
        this.userMapper = userMapper;
    }

    @GetMapping(GRAPH_LIST_PATH + "{kbItemUuid}")
    public ResponseEntity<Map<String, Object>> listGraph(
            @PathVariable String kbItemUuid,
            @RequestParam(defaultValue = "9223372036854775807") Long maxVertexId,
            @RequestParam(defaultValue = "9223372036854775807") Long maxEdgeId,
            @RequestParam(defaultValue = "-1") int limit,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, () -> ResponseEntity.ok(catalog.graph(
                new Graph(kbItemUuid, maxVertexId, maxEdgeId, limit, false))));
    }

    @GetMapping(EMBEDDING_LIST_PATH + "{kbItemUuid}")
    public ResponseEntity<Page<KbItemEmbeddingDto>> listEmbeddings(
            @PathVariable String kbItemUuid,
            @RequestParam(defaultValue = "1") int currentPage,
            @RequestParam(defaultValue = "20") int pageSize,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, () -> ResponseEntity.ok(catalog.embeddings(
                new Embeddings(kbItemUuid, new Pagination(currentPage, pageSize), false))));
    }

    /**
     * Verifies a knowledge-base UUID exists, is enabled, and is readable by the
     * verified caller identity for {@code /ext/v1/knowledge} authorization checks.
     * Never returns credentials or API key material.
     */
    @GetMapping(EXT_KEY_VERIFY_PATH)
    public ResponseEntity<ExtKeyKbSummary> verifyExtKeyKnowledgeBase(
            @RequestParam String kbUuid,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, () -> {
            KnowledgeBase kb = kbAuthorizationService.getOrThrow(kbUuid);
            if (!Boolean.TRUE.equals(kb.getIsEnabled())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            kbAuthorizationService.checkReadPrivilege(kbUuid);
            return ResponseEntity.ok(new ExtKeyKbSummary(
                    kb.getId(), kb.getUuid(), kb.getTitle(), kb.getOwnerId(), Boolean.TRUE.equals(kb.getIsEnabled())));
        });
    }

    @PostMapping(KnowledgeCatalog.PATH + "detail")
    public ResponseEntity<KnowledgeBase> detail(
            @RequestBody Detail detail, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.detail(detail)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "search")
    public ResponseEntity<Page<KbInfoResp>> search(
            @RequestBody Search search, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.search(search)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "stars")
    public ResponseEntity<Page<KbStarInfoResp>> stars(
            @RequestBody Pagination stars, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.stars(stars)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "items")
    public ResponseEntity<Page<KbItemDto>> items(
            @RequestBody ItemSearch items, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.items(items)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "item")
    public ResponseEntity<KnowledgeBaseItem> item(
            @RequestBody Item item, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.item(item)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "chunk-sets")
    public ResponseEntity<List<KnowledgeBaseChunkSet>> chunkSets(
            @RequestBody Item chunkSets, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.chunkSets(chunkSets)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "chunks")
    public ResponseEntity<List<KnowledgeBaseChunk>> chunks(
            @RequestBody Chunks chunks, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.chunks(chunks)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "embeddings")
    public ResponseEntity<Page<KbItemEmbeddingDto>> embeddings(
            @RequestBody Embeddings embeddings, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.embeddings(embeddings)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "graph")
    public ResponseEntity<Map<String, Object>> graph(
            @RequestBody Graph graph, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.graph(graph)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "bm25-ready")
    public ResponseEntity<Set<String>> readyKnowledgeBases(
            @RequestBody List<String> kbUuids, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.readyKnowledgeBases(kbUuids)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "references")
    public ResponseEntity<List<KbItemEmbeddingDto>> listByEmbeddingIds(
            @RequestBody List<String> ids, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.listByEmbeddingIds(ids)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "bindings")
    public ResponseEntity<List<KbInfoResp>> listByIds(
            @RequestBody List<Long> ids, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.listByIds(ids)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "system-ids")
    public ResponseEntity<List<Long>> filterEnabledSystemIds(
            @RequestBody List<Long> ids, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.filterEnabledSystemIds(ids)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "team-count")
    public ResponseEntity<Long> countForTeam(
            @RequestBody Long teamId, HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.countForTeam(teamId)));
    }

    @PostMapping(KnowledgeCatalog.PATH + "statistics")
    public ResponseEntity<KbStatistic> statistics(
            HttpServletRequest request) {
        return withVerifiedUser(request, () -> ResponseEntity.ok(catalog.statistics()));
    }

    @ExceptionHandler(BaseException.class)
    public ResponseEntity<String> businessError(BaseException failure) {
        return ResponseEntity.unprocessableEntity().body(failure.getCode());
    }

    private <T> ResponseEntity<T> withVerifiedUser(HttpServletRequest httpRequest,
                                                   Supplier<ResponseEntity<T>> action) {
        Object attr = httpRequest.getAttribute(InternalKnowledgeHeaders.VERIFIED_PRINCIPAL_ATTR);
        if (!(attr instanceof KnowledgePrincipal principal) || !principal.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        User user = userMapper.selectById(principal.userId());
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            ThreadContext.setCurrentUser(user);
            return action.get();
        } finally {
            ThreadContext.unload();
        }
    }

    public record ExtKeyKbSummary(Long id, String uuid, String title, Long ownerId, boolean enabled) {
    }
}
