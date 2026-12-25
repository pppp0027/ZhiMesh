package com.pppp.zhimesh.chat.controller;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Graph;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import jakarta.annotation.Resource;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/knowledge-base-graph")
@Validated
public class KnowledgeBaseGraphController {
    @Resource
    private KnowledgeRetrievalPort retrieval;

    @GetMapping("/list/{kbItemUuid}")
    public Map<String, Object> list(@PathVariable String kbItemUuid, @RequestParam(defaultValue = Long.MAX_VALUE + "") Long maxVertexId, @RequestParam(defaultValue = Long.MAX_VALUE + "") Long maxEdgeId, @RequestParam(defaultValue = "-1") int limit) {
        return retrieval.catalog().graph(new Graph(kbItemUuid, maxVertexId, maxEdgeId, limit, false));
    }
}
