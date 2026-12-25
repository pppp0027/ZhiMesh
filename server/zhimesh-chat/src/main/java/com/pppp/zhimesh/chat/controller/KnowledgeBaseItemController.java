package com.pppp.zhimesh.chat.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunk;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunkSet;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Chunks;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Item;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.ItemSearch;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Pagination;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/knowledge-base-item")
@Validated
public class KnowledgeBaseItemController {

    @Resource
    private KnowledgeRetrievalPort retrieval;

    @Resource
    private KnowledgeWritePort knowledgeWritePort;

    @PostMapping("/saveOrUpdate")
    public KnowledgeBaseItem saveOrUpdate(@RequestBody KbItemEditReq itemEditReq) {
        return knowledgeWritePort.saveOrUpdateItem(itemEditReq, true);
    }

    @GetMapping("/search")
    public Page<KbItemDto> search(String kbUuid, String keyword, @NotNull @Min(1) Integer currentPage, @NotNull @Min(10) Integer pageSize) {
        return retrieval.catalog().items(new ItemSearch(kbUuid, keyword, new Pagination(currentPage, pageSize), false));
    }

    @GetMapping("/info/{uuid}")
    public KnowledgeBaseItem info(@PathVariable String uuid) {
        return retrieval.catalog().item(new Item(uuid));
    }

    @GetMapping("/{itemUuid}/chunk-sets")
    public List<KnowledgeBaseChunkSet> chunkSets(@PathVariable String itemUuid) {
        return retrieval.catalog().chunkSets(new Item(itemUuid));
    }

    @GetMapping("/{itemUuid}/chunk-sets/{chunkSetUuid}/chunks")
    public List<KnowledgeBaseChunk> chunks(@PathVariable String itemUuid, @PathVariable String chunkSetUuid) {
        return retrieval.catalog().chunks(new Chunks(itemUuid, chunkSetUuid));
    }

    @PostMapping("/del/{uuid}")
    public boolean softDelete(@PathVariable String uuid) {
        return knowledgeWritePort.deleteItem(uuid, true);
    }
}
