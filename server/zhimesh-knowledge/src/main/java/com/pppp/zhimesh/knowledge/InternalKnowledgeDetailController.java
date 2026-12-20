package com.pppp.zhimesh.knowledge;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.common.base.ThreadContext;
import com.pppp.zhimesh.common.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.common.entity.KnowledgeBase;
import com.pppp.zhimesh.common.entity.KnowledgeBaseItem;
import com.pppp.zhimesh.common.entity.User;
import com.pppp.zhimesh.common.exception.BaseException;
import com.pppp.zhimesh.common.knowledge.remote.InternalKnowledgeHeaders;
import com.pppp.zhimesh.common.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.common.service.KnowledgeBaseGraphService;
import com.pppp.zhimesh.common.service.KnowledgeBaseItemService;
import com.pppp.zhimesh.common.service.KnowledgeBaseService;
import com.pppp.zhimesh.common.service.UserService;
import com.pppp.zhimesh.common.service.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.common.vo.GraphEdge;
import com.pppp.zhimesh.common.vo.GraphVertex;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.commons.lang3.tuple.Triple;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.common.enums.ErrorEnum.A_DATA_NOT_FOUND;

/**
 * S5-02 batch 3 & 4 internal read endpoints on {@code zhimesh-knowledge}:
 * graph details, embedding details, and external-key KB ownership verification.
 */
@Slf4j
@RestController
public class InternalKnowledgeDetailController {

    public static final String GRAPH_LIST_PATH = "/internal/v1/knowledge/graph/list/";
    public static final String EMBEDDING_LIST_PATH = "/internal/v1/knowledge/embedding/list/";
    public static final String EXT_KEY_VERIFY_PATH = "/internal/v1/knowledge/ext-key/verify";

    private final KnowledgeBaseGraphService graphService;
    private final IKnowledgeEmbeddingService embeddingService;
    private final KnowledgeBaseItemService itemService;
    private final KnowledgeBaseService kbService;
    private final UserService userService;

    public InternalKnowledgeDetailController(KnowledgeBaseGraphService graphService,
                                             IKnowledgeEmbeddingService embeddingService,
                                             KnowledgeBaseItemService itemService,
                                             KnowledgeBaseService kbService,
                                             UserService userService) {
        this.graphService = graphService;
        this.embeddingService = embeddingService;
        this.itemService = itemService;
        this.kbService = kbService;
        this.userService = userService;
    }

    @GetMapping(GRAPH_LIST_PATH + "{kbItemUuid}")
    public ResponseEntity<Map<String, Object>> listGraph(
            @PathVariable String kbItemUuid,
            @RequestParam(defaultValue = "9223372036854775807") Long maxVertexId,
            @RequestParam(defaultValue = "9223372036854775807") Long maxEdgeId,
            @RequestParam(defaultValue = "-1") int limit,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, () -> {
            checkReadPrivilegeForItem(kbItemUuid);
            List<GraphVertex> vertices = new ArrayList<>(
                    graphService.listVerticesByKbItemUuid(kbItemUuid, maxVertexId, limit));
            List<Triple<GraphVertex, GraphEdge, GraphVertex>> edgeWithVertices =
                    graphService.listEdgesByKbItemUuid(kbItemUuid, maxEdgeId, limit);
            Pair<List<GraphVertex>, List<GraphEdge>> pair = graphService.getFromTriple(edgeWithVertices);
            vertices.addAll(pair.getLeft());
            List<GraphVertex> deduplicated = vertices.stream()
                    .collect(Collectors.toMap(GraphVertex::getId, Function.identity(), (a, b) -> a))
                    .values()
                    .stream()
                    .toList();
            return ResponseEntity.ok(Map.of("vertices", deduplicated, "edges", pair.getRight()));
        });
    }

    @GetMapping(EMBEDDING_LIST_PATH + "{kbItemUuid}")
    public ResponseEntity<Page<KbItemEmbeddingDto>> listEmbeddings(
            @PathVariable String kbItemUuid,
            @RequestParam(defaultValue = "1") int currentPage,
            @RequestParam(defaultValue = "20") int pageSize,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, () -> {
            checkReadPrivilegeForItem(kbItemUuid);
            return ResponseEntity.ok(embeddingService.listByItemUuid(kbItemUuid, currentPage, pageSize));
        });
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
            KnowledgeBase kb = kbService.getOrThrow(kbUuid);
            if (!Boolean.TRUE.equals(kb.getIsEnabled())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            kbService.checkReadPrivilege(kbUuid);
            return ResponseEntity.ok(new ExtKeyKbSummary(
                    kb.getId(), kb.getUuid(), kb.getTitle(), kb.getOwnerId(), Boolean.TRUE.equals(kb.getIsEnabled())));
        });
    }

    private void checkReadPrivilegeForItem(String kbItemUuid) {
        KnowledgeBaseItem item = itemService.getEnable(kbItemUuid);
        if (item == null) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        kbService.checkReadPrivilege(item.getKbUuid());
    }

    private <T> ResponseEntity<T> withVerifiedUser(HttpServletRequest httpRequest,
                                                   Supplier<ResponseEntity<T>> action) {
        Object attr = httpRequest.getAttribute(InternalKnowledgeHeaders.VERIFIED_PRINCIPAL_ATTR);
        if (!(attr instanceof KnowledgePrincipal principal) || !principal.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        User user = userService.getById(principal.userId());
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
