package com.pppp.zhimesh.common.knowledge.rag;
import com.pppp.zhimesh.common.platform.languagemodel.TokenEstimatorFactory;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.knowledge.entity.KnowledgeBaseGraphSegment;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.service.GraphExtractionQuotaCostHook;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseGraphSegmentService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseGraphElementSourceService;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.common.indexing.vo.GraphIngestParam;
import com.pppp.zhimesh.common.knowledge.vo.GraphSearchCondition;
import com.pppp.zhimesh.common.knowledge.vo.RetrieverCreateParam;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Triple;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 知识图谱RAG，基于图谱存储进行问答增强
 */
@Slf4j
public class GraphRag {

    /**
     * RAG名称，用于区分不同实例
     */
    @Getter
    private final String name;

    private final GraphStore graphStore;

    private KnowledgeBaseGraphSegmentService knowledgeBaseGraphSegmentService;
    private KnowledgeBaseGraphElementSourceService knowledgeBaseGraphElementSourceService;

    public GraphRag(String name, GraphStore kbGraphStore) {
        this.name = name;
        this.graphStore = kbGraphStore;
    }

    /** Test seam: injects collaborators so cleanup paths run without a Spring context. */
    GraphRag(String name, GraphStore kbGraphStore,
             KnowledgeBaseGraphElementSourceService elementSourceService,
             KnowledgeBaseGraphSegmentService segmentService) {
        this(name, kbGraphStore);
        this.knowledgeBaseGraphElementSourceService = elementSourceService;
        this.knowledgeBaseGraphSegmentService = segmentService;
    }

    public KnowledgeBaseGraphSegmentService getKnowledgeBaseGraphSegmentService() {
        if (null == knowledgeBaseGraphSegmentService) {
            knowledgeBaseGraphSegmentService = SpringUtil.getBean(KnowledgeBaseGraphSegmentService.class);
        }
        return knowledgeBaseGraphSegmentService;
    }

    KnowledgeBaseGraphElementSourceService getKnowledgeBaseGraphElementSourceService() {
        if (null == knowledgeBaseGraphElementSourceService) {
            knowledgeBaseGraphElementSourceService =
                    SpringUtil.getBean(KnowledgeBaseGraphElementSourceService.class);
        }
        return knowledgeBaseGraphElementSourceService;
    }

    /**
     * Removes the complete graph contribution of one knowledge base. Vertices carry
     * the KB uuid in their metadata, so one scoped DETACH DELETE removes every
     * vertex and edge; provenance rows and stored segments are dropped afterwards.
     */
    public void cleanupKnowledgeBase(String kbUuid) {
        synchronized (graphStore) {
            graphStore.deleteVertices(GraphSearchCondition.builder()
                    .metadataFilter(new IsEqualTo(ZhiMeshConstant.MetadataKey.KB_UUID, kbUuid))
                    .build(), true);
            getKnowledgeBaseGraphElementSourceService().removeKnowledgeBaseSources(kbUuid);
            getKnowledgeBaseGraphSegmentService().removeKnowledgeBaseSegments(kbUuid);
            log.info("Cleaned knowledge-base graph, kbUuid:{}", kbUuid);
        }
    }

    /**
     * Removes the previous graph contribution of one document before a retry.
     * Shared graph elements remain when another document still references them.
     * The same method is also used after a failed ingestion to remove partial data.
     */
    public void cleanupDocument(String kbUuid, String kbItemUuid) {
        KnowledgeBaseGraphElementSourceService sourceService =
                getKnowledgeBaseGraphElementSourceService();
        synchronized (graphStore) {
            List<String> edgeIds = sourceService.elementIds(kbItemUuid, KnowledgeBaseGraphElementSourceService.EDGE);
            List<String> vertexIds = sourceService.elementIds(kbItemUuid, KnowledgeBaseGraphElementSourceService.VERTEX);

            Set<String> sharedEdgeIds = sourceService.elementIdsReferencedByOtherDocuments(
                    kbUuid, kbItemUuid, KnowledgeBaseGraphElementSourceService.EDGE, edgeIds);
            Set<String> sharedVertexIds = sourceService.elementIdsReferencedByOtherDocuments(
                    kbUuid, kbItemUuid, KnowledgeBaseGraphElementSourceService.VERTEX, vertexIds);

            List<String> exclusiveEdgeIds = edgeIds.stream().filter(id -> !sharedEdgeIds.contains(id)).toList();
            List<String> exclusiveVertexIds = vertexIds.stream().filter(id -> !sharedVertexIds.contains(id)).toList();

            // Edges must be removed before vertices. Provenance is retained until
            // the physical graph operations succeed, so a failed cleanup is retryable.
            graphStore.deleteEdgesByIds(exclusiveEdgeIds);
            graphStore.deleteVerticesByIds(exclusiveVertexIds);

            // Shared elements cannot be deleted, but the contribution of the
            // document being rebuilt must still be removed from their materialized
            // graph properties. Compute the replacement while provenance is
            // retained so a failed graph update remains retryable.
            for (String edgeId : sharedEdgeIds) {
                KnowledgeBaseGraphElementSourceService.ContributionAggregate aggregate =
                        sourceService.aggregateExcludingDocument(
                                KnowledgeBaseGraphElementSourceService.EDGE, edgeId, kbItemUuid);
                if (!aggregate.isEmpty()) {
                    com.pppp.zhimesh.contract.knowledge.dto.GraphEdge existing = graphStore.getEdges(List.of(edgeId))
                            .stream().findFirst().map(Triple::getMiddle).orElse(null);
                    graphStore.updateEdgeById(edgeId, com.pppp.zhimesh.contract.knowledge.dto.GraphEdge.builder()
                            .textSegmentId(aggregate.textSegmentId())
                            .description(aggregate.description())
                            .weight(aggregate.weight())
                            .relationType(StringUtils.defaultIfBlank(aggregate.relationType(),
                                    existing == null ? "" : existing.getRelationType()))
                            .polarity(aggregate.polarity() == null && existing != null
                                    ? existing.getPolarity() : aggregate.polarity())
                            .status(StringUtils.defaultIfBlank(aggregate.status(),
                                    existing == null ? "" : existing.getStatus()))
                            .properties(aggregate.properties().isEmpty() && existing != null
                                    ? existing.getProperties() : aggregate.properties())
                            .evidenceCount(aggregate.sourceCount())
                            .metadata(new HashMap<>(aggregate.metadata()))
                            .build());
                }
            }
            for (String vertexId : sharedVertexIds) {
                KnowledgeBaseGraphElementSourceService.ContributionAggregate aggregate =
                        sourceService.aggregateExcludingDocument(
                                KnowledgeBaseGraphElementSourceService.VERTEX, vertexId, kbItemUuid);
                if (!aggregate.isEmpty()) {
                    com.pppp.zhimesh.contract.knowledge.dto.GraphVertex existing = graphStore.getVertexById(vertexId);
                    String canonicalName = StringUtils.defaultIfBlank(aggregate.canonicalName(),
                            existing == null ? "" : existing.getName());
                    graphStore.updateVertexById(vertexId,
                            com.pppp.zhimesh.contract.knowledge.dto.GraphVertex.builder()
                                    .name(canonicalName)
                                    .canonicalName(canonicalName)
                                    .aliases(aggregate.aliases().isEmpty() && existing != null
                                            ? existing.getAliases() : aggregate.aliases())
                                    .properties(aggregate.properties().isEmpty() && existing != null
                                            ? existing.getProperties() : aggregate.properties())
                                    .salience(aggregate.salience() == null && existing != null
                                            ? existing.getSalience() : aggregate.salience())
                                    .textSegmentId(aggregate.textSegmentId())
                                    .description(aggregate.description())
                                    .metadata(new HashMap<>(aggregate.metadata()))
                                    .build());
                }
            }
            sourceService.replaceDocumentSources(kbItemUuid);
            getKnowledgeBaseGraphSegmentService().removeDocumentSegments(kbUuid, kbItemUuid);
            log.info("Cleaned graph contribution, kbUuid:{}, kbItemUuid:{}, deletedEdges:{}, deletedVertices:{}, sharedEdges:{}, sharedVertices:{}",
                    kbUuid, kbItemUuid, exclusiveEdgeIds.size(), exclusiveVertexIds.size(),
                    sharedEdgeIds.size(), sharedVertexIds.size());
        }
    }

    /**
     * S3-03: Removes ONLY the temporary graph contribution written by one
     * specific {@code graphIndexVersionUuid}. Elements still referenced by
     * another document OR another version of the same document are preserved
     * and re-aggregated without the removed version.
     */
    public void cleanupDocumentVersion(String kbUuid, String kbItemUuid, String graphIndexVersionUuid) {
        if (StringUtils.isBlank(graphIndexVersionUuid)) {
            return;
        }
        KnowledgeBaseGraphElementSourceService sourceService =
                getKnowledgeBaseGraphElementSourceService();
        synchronized (graphStore) {
            List<String> edgeIds = sourceService.elementIdsByVersion(
                    kbItemUuid, graphIndexVersionUuid, KnowledgeBaseGraphElementSourceService.EDGE);
            List<String> vertexIds = sourceService.elementIdsByVersion(
                    kbItemUuid, graphIndexVersionUuid, KnowledgeBaseGraphElementSourceService.VERTEX);

            Set<String> sharedEdgeIds = sourceService.elementIdsReferencedOutsideVersion(
                    kbUuid, kbItemUuid, graphIndexVersionUuid, KnowledgeBaseGraphElementSourceService.EDGE, edgeIds);
            Set<String> sharedVertexIds = sourceService.elementIdsReferencedOutsideVersion(
                    kbUuid, kbItemUuid, graphIndexVersionUuid, KnowledgeBaseGraphElementSourceService.VERTEX, vertexIds);

            List<String> exclusiveEdgeIds = edgeIds.stream().filter(id -> !sharedEdgeIds.contains(id)).toList();
            List<String> exclusiveVertexIds = vertexIds.stream().filter(id -> !sharedVertexIds.contains(id)).toList();

            graphStore.deleteEdgesByIds(exclusiveEdgeIds);
            graphStore.deleteVerticesByIds(exclusiveVertexIds);

            for (String edgeId : sharedEdgeIds) {
                reapplyEdgeAggregate(edgeId, sourceService.aggregateExcludingVersion(
                        KnowledgeBaseGraphElementSourceService.EDGE, edgeId, kbItemUuid, graphIndexVersionUuid));
            }
            for (String vertexId : sharedVertexIds) {
                reapplyVertexAggregate(vertexId, sourceService.aggregateExcludingVersion(
                        KnowledgeBaseGraphElementSourceService.VERTEX, vertexId, kbItemUuid, graphIndexVersionUuid));
            }
            sourceService.removeDocumentSourcesByVersion(kbItemUuid, graphIndexVersionUuid);
            getKnowledgeBaseGraphSegmentService().removeDocumentSegmentsByVersion(
                    kbUuid, kbItemUuid, graphIndexVersionUuid);
            log.info("Cleaned stale graph version, kbUuid:{}, kbItemUuid:{}, version:{}, deletedEdges:{}, deletedVertices:{}, sharedEdges:{}, sharedVertices:{}",
                    kbUuid, kbItemUuid, graphIndexVersionUuid, exclusiveEdgeIds.size(), exclusiveVertexIds.size(),
                    sharedEdgeIds.size(), sharedVertexIds.size());
        }
    }

    /**
     * S3-03: After a new graph build version is published, removes superseded
     * provenance/segments of {@code kbItemUuid} that do not belong to
     * {@code keepVersionUuid} and reclaims any orphaned graph elements.
     */
    public void cleanupDocumentExceptVersion(String kbUuid, String kbItemUuid, String keepVersionUuid) {
        if (StringUtils.isBlank(keepVersionUuid)) {
            return;
        }
        KnowledgeBaseGraphElementSourceService sourceService =
                getKnowledgeBaseGraphElementSourceService();
        synchronized (graphStore) {
            List<String> edgeIds = sourceService.elementIdsNotInVersion(
                    kbItemUuid, keepVersionUuid, KnowledgeBaseGraphElementSourceService.EDGE);
            List<String> vertexIds = sourceService.elementIdsNotInVersion(
                    kbItemUuid, keepVersionUuid, KnowledgeBaseGraphElementSourceService.VERTEX);

            Set<String> retainedEdgeIds = sourceService.elementIdsRetainedByPublishedVersion(
                    kbUuid, kbItemUuid, keepVersionUuid, KnowledgeBaseGraphElementSourceService.EDGE, edgeIds);
            Set<String> retainedVertexIds = sourceService.elementIdsRetainedByPublishedVersion(
                    kbUuid, kbItemUuid, keepVersionUuid, KnowledgeBaseGraphElementSourceService.VERTEX, vertexIds);

            List<String> exclusiveEdgeIds = edgeIds.stream().filter(id -> !retainedEdgeIds.contains(id)).toList();
            List<String> exclusiveVertexIds = vertexIds.stream().filter(id -> !retainedVertexIds.contains(id)).toList();

            graphStore.deleteEdgesByIds(exclusiveEdgeIds);
            graphStore.deleteVerticesByIds(exclusiveVertexIds);

            for (String edgeId : retainedEdgeIds) {
                reapplyEdgeAggregate(edgeId, sourceService.aggregateRetainingPublishedVersion(
                        KnowledgeBaseGraphElementSourceService.EDGE, edgeId, kbItemUuid, keepVersionUuid));
            }
            for (String vertexId : retainedVertexIds) {
                reapplyVertexAggregate(vertexId, sourceService.aggregateRetainingPublishedVersion(
                        KnowledgeBaseGraphElementSourceService.VERTEX, vertexId, kbItemUuid, keepVersionUuid));
            }
            sourceService.removeDocumentSourcesExceptVersion(kbItemUuid, keepVersionUuid);
            getKnowledgeBaseGraphSegmentService().removeDocumentSegmentsExceptVersion(
                    kbUuid, kbItemUuid, keepVersionUuid);
            log.info("Cleaned superseded graph versions, kbUuid:{}, kbItemUuid:{}, keepVersion:{}, deletedEdges:{}, deletedVertices:{}",
                    kbUuid, kbItemUuid, keepVersionUuid, exclusiveEdgeIds.size(), exclusiveVertexIds.size());
        }
    }

    private void reapplyEdgeAggregate(String edgeId,
                                      KnowledgeBaseGraphElementSourceService.ContributionAggregate aggregate) {
        if (aggregate.isEmpty()) {
            return;
        }
        com.pppp.zhimesh.contract.knowledge.dto.GraphEdge existing = graphStore.getEdges(List.of(edgeId))
                .stream().findFirst().map(Triple::getMiddle).orElse(null);
        graphStore.updateEdgeById(edgeId, com.pppp.zhimesh.contract.knowledge.dto.GraphEdge.builder()
                .textSegmentId(aggregate.textSegmentId())
                .description(aggregate.description())
                .weight(aggregate.weight())
                .relationType(StringUtils.defaultIfBlank(aggregate.relationType(),
                        existing == null ? "" : existing.getRelationType()))
                .polarity(aggregate.polarity() == null && existing != null
                        ? existing.getPolarity() : aggregate.polarity())
                .status(StringUtils.defaultIfBlank(aggregate.status(),
                        existing == null ? "" : existing.getStatus()))
                .properties(aggregate.properties().isEmpty() && existing != null
                        ? existing.getProperties() : aggregate.properties())
                .evidenceCount(aggregate.sourceCount())
                .metadata(new HashMap<>(aggregate.metadata()))
                .build());
    }

    private void reapplyVertexAggregate(String vertexId,
                                        KnowledgeBaseGraphElementSourceService.ContributionAggregate aggregate) {
        if (aggregate.isEmpty()) {
            return;
        }
        com.pppp.zhimesh.contract.knowledge.dto.GraphVertex existing = graphStore.getVertexById(vertexId);
        String canonicalName = StringUtils.defaultIfBlank(aggregate.canonicalName(),
                existing == null ? "" : existing.getName());
        graphStore.updateVertexById(vertexId,
                com.pppp.zhimesh.contract.knowledge.dto.GraphVertex.builder()
                        .name(canonicalName)
                        .canonicalName(canonicalName)
                        .aliases(aggregate.aliases().isEmpty() && existing != null
                                ? existing.getAliases() : aggregate.aliases())
                        .properties(aggregate.properties().isEmpty() && existing != null
                                ? existing.getProperties() : aggregate.properties())
                        .salience(aggregate.salience() == null && existing != null
                                ? existing.getSalience() : aggregate.salience())
                        .textSegmentId(aggregate.textSegmentId())
                        .description(aggregate.description())
                        .metadata(new HashMap<>(aggregate.metadata()))
                        .build());
    }

    public void ingest(GraphIngestParam graphIngestParam) {
        log.info("GraphRag ingest");
        buildIngestor(graphIngestParam).ingest(graphIngestParam.getDocument());
    }

    /**
     * Ingests the canonical chunks shared with the vector and BM25 branches so
     * graph segment text and chunk provenance stay identical to those routes.
     * A null or empty segment list falls back to the legacy re-splitting path.
     */
    public void ingest(GraphIngestParam graphIngestParam, List<TextSegment> canonicalSegments) {
        if (canonicalSegments == null || canonicalSegments.isEmpty()) {
            ingest(graphIngestParam);
            return;
        }
        log.info("GraphRag ingest with {} canonical segments", canonicalSegments.size());
        buildIngestor(graphIngestParam).ingestSegments(canonicalSegments);
    }

    private GraphStoreIngestor buildIngestor(GraphIngestParam graphIngestParam) {
        User user = graphIngestParam.getUser();
        DocumentSplitter documentSplitter = DocumentSplitterFactory.create(
                graphIngestParam.getStrategy(),
                graphIngestParam.getMaxSegmentSize(),
                graphIngestParam.getOverlap(),
                graphIngestParam.getCustomSeparator(),
                TokenEstimatorFactory.create(graphIngestParam.getTokenEstimator()));
        GraphStoreIngestor ingestor = GraphStoreIngestor.builder()
                .documentSplitter(documentSplitter)
                .segmentsFunction(segments -> {
                    List<SegmentExtractionTask> extractionTasks = new ArrayList<>(segments.size());
                    for (TextSegment segment : segments) {
                        String segmentId = UuidUtil.createShort();
                        log.info("Save segment to graph_segment,segmentId:{}", segmentId);
                        KnowledgeBaseGraphSegment graphSegment = new KnowledgeBaseGraphSegment();
                        graphSegment.setUuid(segmentId);
                        graphSegment.setRemark(segment.text());
                        graphSegment.setKbUuid(segment.metadata().getString(ZhiMeshConstant.MetadataKey.KB_UUID));
                        graphSegment.setKbItemUuid(segment.metadata().getString(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID));
                        graphSegment.setChunkSetUuid(StringUtils.defaultString(graphIngestParam.getChunkSetUuid()));
                        Object segmentChunkUuid = segment.metadata().toMap().get(
                                ZhiMeshConstant.MetadataKey.CHUNK_UUID);
                        graphSegment.setChunkUuid(segmentChunkUuid == null
                                ? "" : String.valueOf(segmentChunkUuid));
                        graphSegment.setGraphModelId(graphIngestParam.getGraphModelId() == null
                                ? 0L : graphIngestParam.getGraphModelId());
                        graphSegment.setGraphIndexVersionUuid(StringUtils.defaultString(
                                graphIngestParam.getGraphIndexVersionUuid()));
                        graphSegment.setUserId(user.getId());
                        getKnowledgeBaseGraphSegmentService().save(graphSegment);
                        extractionTasks.add(new SegmentExtractionTask(segment, segmentId));
                    }
                    int segmentConcurrency = Math.max(1, SpringUtil.getBean(ZhiMeshProperties.class)
                            .getIndexing().getGraphSegmentConcurrency());
                    log.info("Starting bounded graph extraction, segments:{}, concurrency:{}",
                            extractionTasks.size(), segmentConcurrency);
                    return GraphExtractionTaskRunner.mapOrdered(extractionTasks,
                            segmentConcurrency,
                            task -> extractSegment(graphIngestParam, user, task));
                })
                .identifyColumns(graphIngestParam.getIdentifyColumns())
                .appendColumns(graphIngestParam.getAppendColumns())
                .chunkSetUuid(graphIngestParam.getChunkSetUuid())
                .graphModelId(graphIngestParam.getGraphModelId())
                .graphIndexVersionUuid(graphIngestParam.getGraphIndexVersionUuid())
                .graphStore(graphStore)
                .build();
        return ingestor;
    }

    /**
     * Quality self-healing loop: each round is one LLM request (extraction
     * prompt first, repair prompt carrying the accumulated issues afterwards)
     * followed by parsing and the deterministic quality gate. HTTP-level
     * transient retries stay inside {@link GraphExtractionRequestExecutor},
     * so the two retry layers never multiply.
     */
    Triple<TextSegment, String, String> extractSegment(
            GraphIngestParam graphIngestParam, User user, SegmentExtractionTask task) {
        TextSegment segment = task.segment();
        String segmentId = task.segmentId();
        String response = "";
        if (StringUtils.isBlank(segment.text())) {
            return Triple.of(segment, segmentId, response);
        }

        if (!graphIngestParam.isFreeToken()) {
            GraphExtractionQuotaCostHook quotaHook = resolveQuotaCostHook();
            ErrorEnum errorMsg = quotaHook == null ? null : quotaHook.checkTextQuota(user);
            if (null != errorMsg) {
                log.warn("Quota exceeded during knowledge graph extraction, user:{}, errorInfo:{}",
                        user.getName(), SpringUtil.getMessage(errorMsg.getInfo()));
                // A skipped segment must fail the document. Treating it as
                // success produces a misleading "graphed" status with no
                // nodes or edges.
                throw new BaseException(errorMsg);
            }
        }

        int qualityMaxAttempts = Math.max(1, SpringUtil.getBean(ZhiMeshProperties.class)
                .getIndexing().getGraphExtractionQualityMaxAttempts());
        GraphExtractionRequestExecutor requestExecutor =
                SpringUtil.getBean(GraphExtractionRequestExecutor.class);
        String rawResponse = "";
        Set<String> unresolvedIssues = new LinkedHashSet<>();
        boolean resolved = false;
        for (int attempt = 1; attempt <= qualityMaxAttempts; attempt++) {
            String stage = attempt == 1 ? "extract" : "repair";
            String prompt = attempt == 1
                    ? GraphExtractPrompt.buildJsonExtractionPrompt(segment.text())
                    : GraphExtractPrompt.buildJsonRepairPrompt(segment.text(), rawResponse,
                            String.join("; ", unresolvedIssues));
            log.info("Requesting LLM to extract entities and relations from text, "
                            + "segmentId:{}, stage:{}, attempt:{}/{}",
                    segmentId, stage, attempt, qualityMaxAttempts);
            ChatResponse chatResponse = requestExecutor.execute(segmentId, stage, () ->
                    graphIngestParam.getChatModel().chat(UserMessage.from(prompt)));
            rawResponse = chatResponse.aiMessage().text();
            recordCost(segmentId, user, chatResponse, graphIngestParam.isFreeToken());

            List<String> issues = collectQualityIssues(rawResponse, segment.text());
            if (issues.isEmpty()) {
                resolved = true;
                break;
            }
            log.warn("Graph extraction requires controlled repair, segmentId:{}, "
                            + "attempt:{}/{}, issues:{}", segmentId, attempt, qualityMaxAttempts, issues);
            unresolvedIssues.addAll(issues);
        }
        if (!resolved) {
            // Fail closed: a response that never converges within the attempt
            // budget must fail the document instead of persisting an unsafe
            // graph contribution.
            throw new IllegalArgumentException("Graph extraction quality validation failed after "
                    + qualityMaxAttempts + " attempts: " + String.join("; ", unresolvedIssues));
        }
        response = GraphExtractionResponse.parseToLegacyFormat(rawResponse);
        return Triple.of(segment, segmentId, response);
    }

    /**
     * Quality gate wrapper: an unparseable response is reported as just
     * another issue so the next round can repair it with the parse error
     * spelled out for the model.
     */
    private List<String> collectQualityIssues(String rawResponse, String inputText) {
        try {
            return GraphExtractionResponse.qualityIssues(rawResponse, inputText);
        } catch (IllegalArgumentException exception) {
            return List.of("response is not valid JSON: " + exception.getMessage());
        }
    }

    /**
     * Charges one extraction/repair round. A provider that omits usage must
     * not fail the document, so a missing token usage records zero cost.
     */
    private void recordCost(String segmentId, User user, ChatResponse chatResponse,
                            boolean freeToken) {
        GraphExtractionQuotaCostHook hook = resolveQuotaCostHook();
        if (hook == null) {
            log.debug("GraphExtractionQuotaCostHook unavailable in current process; skipping local cost write, segmentId:{}",
                    segmentId);
            return;
        }
        TokenUsage tokenUsage = chatResponse.tokenUsage();
        if (tokenUsage == null || tokenUsage.totalTokenCount() == null) {
            log.warn("Graph extraction response carries no token usage, recording zero cost, "
                    + "segmentId:{}", segmentId);
            hook.recordExtractionCost(user, 0, freeToken);
            return;
        }
        hook.recordExtractionCost(user, tokenUsage.totalTokenCount(), freeToken);
    }

    private static GraphExtractionQuotaCostHook resolveQuotaCostHook() {
        try {
            return SpringUtil.getBean(GraphExtractionQuotaCostHook.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    record SegmentExtractionTask(TextSegment segment, String segmentId) {
    }

    public GraphStoreContentRetriever createRetriever(RetrieverCreateParam param) {
        return GraphStoreContentRetriever.builder()
                .graphStore(graphStore)
                .chatModel(param.getChatModel())
                .maxResults(param.getMaxResults())
                .filter(param.getFilter())
                .breakIfSearchMissed(param.isBreakIfSearchMissed())
                .hopDepth(param.getGraphHopDepth())
                .build();
    }
}
