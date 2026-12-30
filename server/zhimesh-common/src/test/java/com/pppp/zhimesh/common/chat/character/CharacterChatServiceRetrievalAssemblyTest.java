package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.chat.helper.CharacterChatHelper;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

/**
 * 零库跳过（S2 检索空转收紧 v1）的装配契约：生效知识库集合为空（无绑定库+无系统
 * 库授权，即 filteredKb 为空）的角色与恢复轮完全不进入 CharacterChatHelper.retrieve
 * ——连查询向量化与记忆通道装配都不发生；有库角色的装配参数与顺序逐字节不变
 * （same 实例断言）。被锁契约是静态调用本身（是否发生、参数逐个相同），Spring 桩
 * 只能间接证明，故用 MockedStatic 直接拦截（本仓库首次使用，仅限此类契约锁）。
 * <p>
 * Assembly contract of the zero-KB skip (S2 retrieval idle-burn tightening
 * v1): a role whose effective KB set is empty (no bound KB and no system-KB
 * grant, i.e. empty filteredKb) and a resumed round never enter
 * CharacterChatHelper.retrieve — not even the query embedding or the
 * memory-channel assembly; a role with KBs keeps a byte-for-byte unchanged
 * assembly (same-instance assertions). The locked contract is the static
 * call itself (whether it happens, with identical arguments), which a Spring
 * stub can only prove indirectly, so MockedStatic intercepts it directly
 * (a first in this repository, reserved for this kind of contract lock).
 */
class CharacterChatServiceRetrievalAssemblyTest {

    private static final Long CHARACTER_ID = 55L;
    private static final String PROMPT = "帮我看看还有几天年假？";
    private static final String MEMORY_ID = "mem-uuid";
    private static final String SSE_UUID = "sse-uuid";

    @Test
    void zeroKbRoleSkipsRetrievalAssemblyEntirely() {
        try (MockedStatic<CharacterChatHelper> helper = mockStatic(CharacterChatHelper.class)) {
            // 零库角色（filterEnableKb 为空集）：不得装配任何检索器
            // Zero-KB role (filterEnableKb yields an empty set): no retriever may be assembled
            List<RetrieverWrapper> wrappers = CharacterChatRetrievalService.assembleRetrieverWrappers(
                    false, CHARACTER_ID, List.of(), mock(AbstractLLMService.class),
                    mock(EmbeddingModel.class), PROMPT, MEMORY_ID, SSE_UUID);

            assertThat(wrappers).isEmpty();
            helper.verify(() -> CharacterChatHelper.retrieve(
                    any(), any(), any(), any(), any(), any(), anyBoolean(), any()), never());
        }
    }

    @Test
    void kbRoleKeepsRetrievalAssemblyUnchanged() {
        KbInfoResp attachedKb = new KbInfoResp();
        attachedKb.setUuid("kb-uuid-1");
        List<KbInfoResp> filteredKb = List.of(attachedKb);
        AbstractLLMService llmService = mock(AbstractLLMService.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        List<RetrieverWrapper> assembled = new ArrayList<>();

        try (MockedStatic<CharacterChatHelper> helper = mockStatic(CharacterChatHelper.class)) {
            helper.when(() -> CharacterChatHelper.retrieve(
                            any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                    .thenReturn(assembled);

            List<RetrieverWrapper> wrappers = CharacterChatRetrievalService.assembleRetrieverWrappers(
                    false, CHARACTER_ID, filteredKb, llmService, embeddingModel,
                    PROMPT, MEMORY_ID, SSE_UUID);

            // 委托结果原样透传（同一次装配，无复制/无重排）
            // The delegated result passes through as-is (same assembly, no copy/reorder)
            assertThat(wrappers).isSameAs(assembled);
            // 有库角色：8 参逐字节同现状——同实例 + modelAuthoredQuery 恒 false
            // Role with KBs: the 8 arguments stay byte-for-byte as today — same
            // instances plus modelAuthoredQuery still false
            helper.verify(() -> CharacterChatHelper.retrieve(
                    eq(CHARACTER_ID), same(filteredKb), same(llmService), same(embeddingModel),
                    eq(PROMPT), eq(MEMORY_ID), eq(false), eq(SSE_UUID)), times(1));
        }
    }

    @Test
    void resumedRoundStillSkipsDespiteAttachedKb() {
        KbInfoResp attachedKb = new KbInfoResp();
        attachedKb.setUuid("kb-uuid-1");

        try (MockedStatic<CharacterChatHelper> helper = mockStatic(CharacterChatHelper.class)) {
            // 恢复轮跳过是既有行为：与零库跳过同门复合，不得因本次改动回归
            // The resumed-round skip is pre-existing behavior: it composes with
            // the zero-KB skip in the same gate and must not regress
            List<RetrieverWrapper> wrappers = CharacterChatRetrievalService.assembleRetrieverWrappers(
                    true, CHARACTER_ID, List.of(attachedKb), mock(AbstractLLMService.class),
                    mock(EmbeddingModel.class), PROMPT, MEMORY_ID, SSE_UUID);

            assertThat(wrappers).isEmpty();
            helper.verify(() -> CharacterChatHelper.retrieve(
                    any(), any(), any(), any(), any(), any(), anyBoolean(), any()), never());
        }
    }
}
