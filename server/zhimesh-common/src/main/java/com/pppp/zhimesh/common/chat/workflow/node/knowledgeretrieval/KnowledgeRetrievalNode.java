package com.pppp.zhimesh.common.chat.workflow.node.knowledgeretrieval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.chat.entity.WorkflowComponent;
import com.pppp.zhimesh.common.chat.entity.WorkflowNode;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.common.chat.workflow.NodeProcessResult;
import com.pppp.zhimesh.common.chat.workflow.WfNodeState;
import com.pppp.zhimesh.common.chat.workflow.WfState;
import com.pppp.zhimesh.common.chat.workflow.data.NodeIOData;
import com.pppp.zhimesh.common.chat.workflow.metrics.KnowledgeRetrievalMetrics;
import com.pppp.zhimesh.common.chat.workflow.node.AbstractWfNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.WorkflowConstant.DEFAULT_OUTPUT_PARAM_NAME;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.*;

/**
 * 【节点】知识抽取 <br/>
 * 节点内容固定格式：KnowledgeRetrievalNodeConfig
 */
@Slf4j
public class KnowledgeRetrievalNode extends AbstractWfNode {

    public KnowledgeRetrievalNode(WorkflowComponent wfComponent, WorkflowNode nodeDef, WfState wfState, WfNodeState nodeState) {
        super(wfComponent, nodeDef, wfState, nodeState);
        state.setMetrics(new KnowledgeRetrievalMetrics());
    }

    /**
     * nodeConfig格式：<br/>
     * {"knowledge_base_uuid": "","score":0.6,"top_n":3,"is_strict": false, "default_response":"数据不存在~~~"}<br/>
     */
    @Override
    public NodeProcessResult onProcess() {
        ObjectNode objectConfig = node.getNodeConfig();
        if (objectConfig.isEmpty()) {
            throw new BaseException(A_WF_NODE_CONFIG_NOT_FOUND);
        }
        KnowledgeRetrievalNodeConfig nodeConfigObj = JsonUtil.fromJson(objectConfig, KnowledgeRetrievalNodeConfig.class);
        if (null == nodeConfigObj || StringUtils.isBlank(nodeConfigObj.getKnowledgeBaseUuid())) {
            log.warn("Knowledge retrieval node configuration not found");
            throw new BaseException(A_WF_NODE_CONFIG_ERROR);
        }
        String kbUuid = nodeConfigObj.getKnowledgeBaseUuid();
        log.info("KnowledgeRetrievalNode config:{}", nodeConfigObj);
        String textInput = getFirstInputText();
        if (StringUtils.isBlank(textInput)) {
            log.warn("Input content is empty");
            return NodeProcessResult
                    .builder()
                    .content(List.of(NodeIOData.createByText(DEFAULT_OUTPUT_PARAM_NAME, "", "")))
                    .build();
        }

        int topN = nodeConfigObj.getTopN() != null && nodeConfigObj.getTopN() > 0 ? nodeConfigObj.getTopN() : 3;
        double minScore = nodeConfigObj.getScore() != null ? nodeConfigObj.getScore() : 0.6D;
        boolean strict = Boolean.TRUE.equals(nodeConfigObj.getIsStrict());

        KnowledgeRetrievalPort retrievalPort = SpringUtil.getBean(KnowledgeRetrievalPort.class);
        KnowledgeRetrievalResult result = KnowledgeRetrievalPort.call(retrievalPort, KnowledgeRetrievalCaller.WORKFLOW, KnowledgeRetrievalRequest.builder()
                .principal(KnowledgePrincipal.from(wfState.getUser()))
                .candidateKbUuids(Set.of(kbUuid))
                .allowedSystemKbIds(Set.of())
                .rawQuery(textInput)
                .query(textInput)
                .strategy(KnowledgeRetrievalStrategy.builder()
                        .routes(Set.of())
                        .maxResults(topN)
                        .minScore(minScore)
                        .rerankTopN(topN)
                        .rerankEnabled(false)
                        .rerankSingleCandidate(false)
                        .relevanceGateEnabled(false)
                        .strict(strict)
                        .scopePreflightEnabled(false)
                        .intentRoutingEnabled(false)
                        .useAllAvailableRoutes(true)
                        .build())
                .traceId(TraceContext.current())
                .build());

        if (result == null) {
            log.error("KnowledgeRetrievalNode received null result from KnowledgeRetrievalPort");
            throw new IllegalStateException("Knowledge retrieval returned null result");
        }
        if (result.status() == KnowledgeRetrievalStatus.UNAUTHORIZED) {
            log.warn("KnowledgeRetrievalNode unauthorized access blocked for workflow runtime");
            // Match the knowledge-base read API and do not disclose private or
            // system knowledge-base existence through a stored workflow.
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        if (result.status() == KnowledgeRetrievalStatus.FAILED) {
            log.error("KnowledgeRetrievalNode retrieval failed, code:{}, reason:{}",
                    result.failureCode(), result.failureMessage());
            throw new IllegalStateException("Knowledge retrieval failed [" + result.failureCode() + "]: "
                    + StringUtils.defaultString(result.failureMessage()));
        }

        List<KnowledgeFragment> fragments = result.fragments();
        //记录检索指标 | Record retrieval metrics
        ((KnowledgeRetrievalMetrics) state.getMetrics()).setRetrievalCount(fragments.size());
        StringBuilder resp = new StringBuilder();
        for (KnowledgeFragment fragment : fragments) {
            resp.append(StringUtils.defaultString(fragment.text()));
        }
        if (result.status() == KnowledgeRetrievalStatus.NO_HIT && strict) {
            log.warn("Search interrupted: strict knowledge retrieval missed");
        }
        String respText = resp.toString();
        if (StringUtils.isBlank(respText) && StringUtils.isNotBlank(nodeConfigObj.getDefaultResponse())) {
            respText = nodeConfigObj.getDefaultResponse();
        }
        return NodeProcessResult
                .builder()
                .content(List.of(NodeIOData.createByText(DEFAULT_OUTPUT_PARAM_NAME, "", respText)))
                .build();
    }

    /**
     * Delegates to the unified three-tier access rules so workflow retrieval
     * accepts team knowledge bases of the runner's teams and company knowledge
     * bases, alongside personal and public ones. System KBs remain excluded.
     */
    static boolean canRead(KnowledgeBase knowledgeBase, User user,
                           KnowledgeBaseAccessService accessService) {
        if (knowledgeBase == null || Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            return false;
        }
        return accessService.canRead(user, knowledgeBase);
    }

    static Set<RetrievalRoute> availableRoutes(Set<String> authorizedKbUuids,
                                               boolean graphConfigured,
                                               boolean bm25Configured,
                                               KnowledgeCatalog catalog) {
        EnumSet<RetrievalRoute> routes = EnumSet.of(RetrievalRoute.VECTOR);
        if (graphConfigured) {
            routes.add(RetrievalRoute.GRAPH);
        }
        if (bm25Configured && catalog != null
                && authorizedKbUuids != null && !authorizedKbUuids.isEmpty()) {
            try {
                if (catalog.readyKnowledgeBases(authorizedKbUuids)
                        .containsAll(authorizedKbUuids)) {
                    routes.add(RetrievalRoute.BM25);
                }
            } catch (RuntimeException exception) {
                // Normal workflow traffic keeps working through the established
                // routes when the readiness check or the full-text index is down.
                log.warn("Unable to check BM25 readiness for workflow knowledge retrieval; "
                                + "continuing with vector/graph, reason:{}",
                        exception.getMessage());
            }
        }
        return Set.copyOf(routes);
    }
}
