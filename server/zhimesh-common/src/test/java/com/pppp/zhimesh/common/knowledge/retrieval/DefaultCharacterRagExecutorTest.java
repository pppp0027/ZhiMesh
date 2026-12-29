package com.pppp.zhimesh.common.knowledge.retrieval;

import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeScopeDecision;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultCharacterRagExecutorTest {

    @Test
    void resolvedKnowledgeScopeFiltersOnlyExplicitlyUnrelatedKnowledgeBases() {
        KbInfoResp first = new KbInfoResp();
        first.setUuid("kb-a");
        KbInfoResp second = new KbInfoResp();
        second.setUuid("kb-b");
        KbInfoResp third = new KbInfoResp();
        third.setUuid("kb-c");
        KnowledgeScopeDecision decision = new KnowledgeScopeDecision(
                KnowledgeScopeDecision.Status.RELATED, 0.9D, "per-kb", List.of(), 1L,
                Set.of("kb-a", "kb-c"), true);

        assertThat(DefaultCharacterRagExecutor.resolveKnowledgeBaseRetrievalScope(
                List.of(first, second, third), decision))
                .containsExactlyInAnyOrder("kb-a", "kb-c");
    }

    @Test
    void unresolvedKnowledgeScopeKeepsAllAttachedKnowledgeBases() {
        KbInfoResp first = new KbInfoResp();
        first.setUuid("kb-a");
        KbInfoResp second = new KbInfoResp();
        second.setUuid("kb-b");
        KnowledgeScopeDecision decision = new KnowledgeScopeDecision(
                KnowledgeScopeDecision.Status.UNCERTAIN, -1D, "fail open", List.of(), 1L);

        assertThat(DefaultCharacterRagExecutor.resolveKnowledgeBaseRetrievalScope(
                List.of(first, second), decision))
                .containsExactlyInAnyOrder("kb-a", "kb-b");
    }
}
