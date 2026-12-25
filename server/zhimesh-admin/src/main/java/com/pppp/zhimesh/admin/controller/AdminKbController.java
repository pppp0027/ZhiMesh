package com.pppp.zhimesh.admin.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbSearchReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Embeddings;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Graph;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.ItemSearch;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Pagination;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Scope;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Search;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Knowledge Base
 */
@Tag(name = "知识库管理 | Knowledge Base Management", description = "知识库管理 | Knowledge Base Management")
@RestController
@RequestMapping("/admin/kb")
@Validated
public class AdminKbController {

    @Resource
    private KnowledgeRetrievalPort retrieval;

    @Resource
    private KnowledgeWritePort knowledgeWritePort;

    @Resource
    private IndexingTaskPort indexingTaskPort;

    @Operation(summary = "搜索知识库 | Search Knowledge Bases")
    @PostMapping("/search")
    public Page<KbInfoResp> search(@RequestBody KbSearchReq kbSearchReq, @NotNull @Min(1) Integer currentPage, @NotNull @Min(10) Integer pageSize) {
        return retrieval.catalog().search(new Search(Scope.ADMIN, null, false, kbSearchReq,
                new Pagination(currentPage, pageSize)));
    }

    @Operation(summary = "删除知识库 | Delete Knowledge Base")
    @PostMapping("/del/{uuid}")
    public boolean delete(@PathVariable String uuid) {
        return knowledgeWritePort.deleteKnowledgeBase(uuid, false);
    }

    @Operation(summary = "编辑知识库 | Edit Knowledge Base")
    @PostMapping("/edit")
    public boolean edit(@RequestBody KbEditReq kbEditReq) {
        knowledgeWritePort.saveOrUpdateKnowledgeBase(kbEditReq, false);
        return true;
    }

    /** Administration-only document workbench endpoints for system KBs. */
    @PostMapping(path = "/uploadDocs/{uuid}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public List<KbUploadResult> uploadDocs(@PathVariable String uuid,
                                            @RequestParam(value = "indexAfterUpload", defaultValue = "true") Boolean indexAfterUpload,
                                            @RequestParam(defaultValue = "") String indexTypes,
                                            @RequestParam("files") MultipartFile[] docs) {
        return knowledgeWritePort.uploadDocuments(uuid, indexAfterUpload, docs,
                normalizeIndexTypes(indexAfterUpload, indexTypes), false);
    }

    @GetMapping("/items/search")
    public Page<KbItemDto> searchItems(@RequestParam String kbUuid,
                                        @RequestParam(defaultValue = "") String keyword,
                                        @NotNull @Min(1) Integer currentPage,
                                        @NotNull @Min(10) Integer pageSize) {
        return retrieval.catalog().items(new ItemSearch(kbUuid, keyword, new Pagination(currentPage, pageSize), true));
    }

    /**
     * Management-only vector inspection. System knowledge bases deliberately do
     * not pass the user-workspace read check used by the public chat endpoints.
     */
    @GetMapping("/items/embeddings/{kbItemUuid}")
    public Page<KbItemEmbeddingDto> listItemEmbeddings(@PathVariable String kbItemUuid,
                                                        @RequestParam(defaultValue = "1") @Min(1) Integer currentPage,
                                                        @RequestParam(defaultValue = "10") @Min(1) Integer pageSize) {
        return retrieval.catalog().embeddings(new Embeddings(kbItemUuid, new Pagination(currentPage, pageSize), true));
    }

    /** Management-only graph inspection for both system and user knowledge bases. */
    @GetMapping("/items/graph/{kbItemUuid}")
    public Map<String, Object> listItemGraph(@PathVariable String kbItemUuid,
                                             @RequestParam(defaultValue = "9223372036854775807") Long maxVertexId,
                                             @RequestParam(defaultValue = "9223372036854775807") Long maxEdgeId,
                                             @RequestParam(defaultValue = "-1") int limit) {
        return retrieval.catalog().graph(new Graph(kbItemUuid, maxVertexId, maxEdgeId, limit, true));
    }

    @PostMapping(value = "/items/indexing-list", params = {"uuids", "indexTypes"})
    public boolean indexItems(@RequestParam String[] uuids,
                              @RequestParam(defaultValue = "embedding") String[] indexTypes) {
        return indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                        .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                        .itemUuids(List.of(uuids))
                        .indexTypes(List.of(indexTypes))
                        .userWorkspaceOnly(false)
                        .traceId(TraceContext.current())
                        .build())
                .submitted();
    }

    @GetMapping("/indexing/check")
    public boolean checkIndexing(@RequestParam String kbUuid) {
        return indexingTaskPort.checkKnowledgeBaseProgress(
                KnowledgePrincipal.from(ThreadContext.getCurrentUser()), kbUuid).finished();
    }

    private List<String> normalizeIndexTypes(Boolean indexAfterUpload, String indexTypes) {
        List<String> result = Arrays.stream(indexTypes.split(","))
                .map(String::trim)
                .filter(type -> !type.isEmpty())
                .toList();
        if (Boolean.TRUE.equals(indexAfterUpload) && result.isEmpty()) {
            return List.of("embedding");
        }
        return result;
    }
}
