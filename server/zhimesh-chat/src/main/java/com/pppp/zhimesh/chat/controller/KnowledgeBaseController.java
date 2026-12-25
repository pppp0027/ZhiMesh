package com.pppp.zhimesh.chat.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemIndexBatchReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Access;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Detail;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Pagination;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Scope;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Search;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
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
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.DOC_INDEX_TYPE_EMBEDDING;

@RestController
@RequestMapping("/knowledge-base")
@Validated
public class KnowledgeBaseController {

    @Resource
    private KnowledgeRetrievalPort retrieval;

    @Resource
    private KnowledgeWritePort knowledgeWritePort;

    @Resource
    private IndexingTaskPort indexingTaskPort;

    @PostMapping("/saveOrUpdate")
    public KnowledgeBase saveOrUpdate(@RequestBody KbEditReq kbEditReq) {
        return knowledgeWritePort.saveOrUpdateKnowledgeBase(kbEditReq, true);
    }

    @PostMapping(path = "/uploadDocs/{uuid}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public List<KbUploadResult> uploadDocs(@PathVariable String uuid,
                              @RequestParam(value = "indexAfterUpload", defaultValue = "true") Boolean indexAfterUpload,
                               @RequestParam(defaultValue = "") String indexTypes,
                               @RequestParam("files") MultipartFile[] docs) {
        List<String> indexTypeList = normalizeUploadIndexTypes(indexAfterUpload, indexTypes);
        return knowledgeWritePort.uploadDocuments(uuid, indexAfterUpload, docs, indexTypeList, true);
    }

    /**
* Upload, parse and index documents
     * 上传、解析并索引文档
     *
* @param uuid             知识库uuid / Knowledge base UUID
* @param indexAfterUpload 是否上传完接着索引文档 / Whether to index documents after upload
* @param doc              二进制文件 / Binary file
     * @return 上传成功的文件信息
     */
    @PostMapping(path = "/upload/{uuid}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ZhiMeshFile upload(@PathVariable String uuid,
                          @RequestParam(value = "indexAfterUpload", defaultValue = "true") Boolean indexAfterUpload,
                           @RequestParam(defaultValue = "") String indexTypes,
                           @RequestParam("file") MultipartFile doc) {
        // 防止前端传过来的indexTypes不干净，这里用List处理一下
        List<String> indexTypeList = normalizeUploadIndexTypes(indexAfterUpload, indexTypes);
        return knowledgeWritePort.uploadDocument(uuid, indexAfterUpload, doc, indexTypeList, true);
    }

    /**
* Search my knowledge bases
     * 搜索我的知识库
     *
* @param keyword        搜索关键词 / Search keyword
* @param includeVisible 是否包含可见的团队/企业知识库 / Whether to include visible team and company knowledge bases
* @param currentPage    当前页数 / Current page number
* @param pageSize       每页数量 / Page size
     * @return 我的知识库列表
     */
    @GetMapping("/mine/search")
    public Page<KbInfoResp> searchMine(@RequestParam(defaultValue = "") String keyword,
                                       @RequestParam(defaultValue = "false") Boolean includeVisible,
                                       @NotNull @Min(1) Integer currentPage,
                                       @NotNull @Min(10) Integer pageSize) {
        return retrieval.catalog().search(new Search(Scope.MINE, keyword, includeVisible, null,
                new Pagination(currentPage, pageSize)));
    }

    /**
     * Search the team knowledge bases of my teams
     * 搜索我所在团队的团队知识库
     *
     * @param keyword     搜索关键词 / Search keyword
     * @param currentPage 当前页数 / Current page number
     * @param pageSize    每页数量 / Page size
     * @return 团队知识库列表（含 teamName/myRole/accessLevel）
     */
    @GetMapping("/team/search")
    public Page<KbInfoResp> searchTeam(@RequestParam(defaultValue = "") String keyword,
                                       @NotNull @Min(1) Integer currentPage,
                                       @NotNull @Min(10) Integer pageSize) {
        return retrieval.catalog().search(new Search(Scope.TEAM, keyword, false, null,
                new Pagination(currentPage, pageSize)));
    }

    /**
     * Search company knowledge bases (dedicated read-only section)
     * 搜索企业知识库（独立分区，全员只读）
     *
     * @param keyword     搜索关键词 / Search keyword
     * @param currentPage 当前页数 / Current page number
     * @param pageSize    每页数量 / Page size
     * @return 企业知识库列表
     */
    @GetMapping("/company/search")
    public Page<KbInfoResp> searchCompany(@RequestParam(defaultValue = "") String keyword,
                                          @NotNull @Min(1) Integer currentPage,
                                          @NotNull @Min(10) Integer pageSize) {
        return retrieval.catalog().search(new Search(Scope.COMPANY, keyword, false, null,
                new Pagination(currentPage, pageSize)));
    }

    /**
     * Transfer a knowledge base between personal and team ownership
     * 个人库与团队库之间转移归属（企业库不参与）
     */
    @PostMapping("/transfer")
    public KnowledgeBase transfer(@RequestBody @Validated KbTransferReq transferReq) {
        return knowledgeWritePort.transferKnowledgeBase(transferReq);
    }

    /**
     * Knowledge base details
     * 知识库详情
     *
     * @param uuid 知识库uuid / Knowledge base UUID
     * @return 知识库详情
     */
    @GetMapping("/info/{uuid}")
    public KnowledgeBase info(@PathVariable String uuid) {
        return retrieval.catalog().detail(new Detail(uuid, Access.WORKSPACE));
    }

    /**
     * 删除知识库
     *
* @param uuid 知识库uuid / Knowledge base UUID
     * @return 成功或失败
     */
    @PostMapping("/del/{uuid}")
    public boolean softDelete(@PathVariable String uuid) {
        return knowledgeWritePort.deleteKnowledgeBase(uuid, true);
    }

    /**
* Index entire knowledge base
     * 索引整个知识库
     *
* @param uuid 知识库uuid / Knowledge base UUID
     * @return 成功或失败
     */
    @PostMapping("/indexing/{uuid}")
    public boolean indexing(@PathVariable String uuid, @RequestParam(defaultValue = "") String indexTypes) {
        List<String> indexTypeList = Arrays.stream(indexTypes.split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
        return indexingTaskPort.submitKnowledgeBase(KnowledgeBaseIndexingCommand.builder()
                        .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                        .kbUuid(uuid)
                        .indexTypes(indexTypeList)
                        .userWorkspaceOnly(true)
                        .traceId(TraceContext.current())
                        .build())
                .submitted();
    }

    /**
* Batch index knowledge points
     * 批量索引知识点
     *
* @param req 知识点列表 / Knowledge point list
     * @return 成功或失败
     */
    @PostMapping(value = "/item/indexing-list", consumes = MediaType.APPLICATION_JSON_VALUE, params = "!uuids")
    public boolean indexItemsJson(@RequestBody KbItemIndexBatchReq req) {
        return indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                        .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                        .itemUuids(List.of(req.getUuids()))
                        .indexTypes(List.of(req.getIndexTypes()))
                        .userWorkspaceOnly(true)
                        .traceId(TraceContext.current())
                        .build())
                .submitted();
    }

    /**
     * Backward-compatible form endpoint used by both the historical user client and
     * the admin workbench. Keeping both contracts prevents a stale frontend/backend
     * pair from failing in Spring's media-type negotiation before indexing starts.
     */
    @PostMapping(value = "/item/indexing-list", params = {"uuids", "indexTypes"})
    public boolean indexItemsForm(@RequestParam String[] uuids,
                                  @RequestParam(defaultValue = "embedding") String[] indexTypes) {
        return indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                        .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                        .itemUuids(List.of(uuids))
                        .indexTypes(List.of(indexTypes))
                        .userWorkspaceOnly(true)
                        .traceId(TraceContext.current())
                        .build())
                .submitted();
    }

    /**
* Check if knowledge base indexing is complete
     * 检查知识库是否已经索引完成
     *
     * @return 成功或失败
     */
    @GetMapping("/indexing/check")
    public boolean checkIndex(@RequestParam(required = false) String kbUuid) {
        // The user workbench passes the active knowledge base so a task in a
        // different knowledge base owned by the same user cannot keep this
        // page polling. Keep the no-argument form for older clients.
        KnowledgePrincipal principal = KnowledgePrincipal.from(ThreadContext.getCurrentUser());
        return kbUuid == null || kbUuid.isBlank()
                ? indexingTaskPort.checkUserProgress(principal).finished()
                : indexingTaskPort.checkKnowledgeBaseProgress(principal, kbUuid).finished();
    }

    /**
* Like/Star
     * 点赞
     *
     * @return true:star;false:unstar
     */
    @PostMapping("/star/toggle")
    public boolean star(@RequestParam @NotBlank String kbUuid) {
        return knowledgeWritePort.toggleStar(kbUuid);
    }

    private List<String> normalizeUploadIndexTypes(Boolean indexAfterUpload, String indexTypes) {
        List<String> result = Arrays.stream(indexTypes.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
        if (Boolean.TRUE.equals(indexAfterUpload) && result.isEmpty()) {
            // Preserve the historical "upload and index" expectation: vector indexing
            // is the safe default when a client did not explicitly choose a type.
            result.add(DOC_INDEX_TYPE_EMBEDDING);
        }
        return result;
    }
}
