package com.pppp.zhimesh.chat.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Embeddings;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Pagination;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import jakarta.annotation.Resource;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge-base-embedding")
@Validated
public class KnowledgeBaseEmbeddingController {

    @Resource
    private KnowledgeRetrievalPort retrieval;

    @GetMapping("/list/{kbItemUuid}")
    public Page<KbItemEmbeddingDto> list(@PathVariable String kbItemUuid, int currentPage, int pageSize) {
        return retrieval.catalog().embeddings(new Embeddings(kbItemUuid, new Pagination(currentPage, pageSize), false));
    }
}
