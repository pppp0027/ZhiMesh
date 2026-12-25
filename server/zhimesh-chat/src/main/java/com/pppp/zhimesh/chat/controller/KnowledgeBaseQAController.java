package com.pppp.zhimesh.chat.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.common.chat.dto.KbQaDto;
import com.pppp.zhimesh.common.chat.dto.QARecordReq;
import com.pppp.zhimesh.common.chat.dto.RefEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Access;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Detail;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaAskService;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaRecordReferenceService;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaRefGraphService;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaService;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@Tag(name = "知识库问答controller | Knowledge Base QA Controller")
@RequestMapping("/knowledge-base/qa/")
@RestController
public class KnowledgeBaseQAController {

    @Resource
    private KnowledgeBaseQaAskService knowledgeBaseQaAskService;

    @Resource
    private KnowledgeRetrievalPort retrieval;

    @Resource
    private KnowledgeBaseQaService knowledgeBaseQaService;

    @Resource
    private KnowledgeBaseQaRecordReferenceService knowledgeBaseQaRecordReferenceService;

    @Resource
    private KnowledgeBaseQaRefGraphService knowledgeBaseQaRefGraphService;

    @PostMapping("/add/{kbUuid}")
    public KbQaDto add(@PathVariable String kbUuid, @RequestBody @Validated QARecordReq req) {
        KnowledgeBase knowledgeBase = retrieval.catalog().detail(new Detail(kbUuid, Access.WORKSPACE));
        return knowledgeBaseQaService.add(knowledgeBase, req);
    }

    @Operation(summary = "流式响应 | SSE Response")
    @PostMapping(value = "/process/{qaRecordUuid}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter sseAsk(@PathVariable String qaRecordUuid) {
        return knowledgeBaseQaAskService.sseAsk(qaRecordUuid);
    }

    @GetMapping("/search")
    public Page<KbQaDto> list(String kbUuid, String keyword, @NotNull @Min(1) Integer currentPage, @NotNull @Min(10) Integer pageSize) {
        retrieval.catalog().detail(new Detail(kbUuid, Access.WORKSPACE));
        return knowledgeBaseQaService.search(kbUuid, keyword, currentPage, pageSize);
    }

    @PostMapping("/del/{uuid}")
    public boolean recordDel(@PathVariable String uuid) {
        return knowledgeBaseQaService.softDelete(uuid);
    }

    @GetMapping("/embedding-ref/{uuid}")
    public List<RefEmbeddingDto> embeddingRef(@PathVariable String uuid) {
        knowledgeBaseQaService.getOwnedOrThrow(uuid);
        return knowledgeBaseQaRecordReferenceService.listRefEmbeddings(uuid);
    }

    @GetMapping("/graph-ref/{uuid}")
    public RefGraphDto graphRef(@PathVariable String uuid) {
        knowledgeBaseQaService.getOwnedOrThrow(uuid);
        return knowledgeBaseQaRefGraphService.getByQaUuid(uuid);
    }

    @PostMapping("/clear/{kbUuid}")
    public void recordClear(@PathVariable String kbUuid) {
        KnowledgeBase knowledgeBase = retrieval.catalog().detail(new Detail(kbUuid, Access.WORKSPACE));
        knowledgeBaseQaService.clearByCurrentUser(knowledgeBase);
    }
}
