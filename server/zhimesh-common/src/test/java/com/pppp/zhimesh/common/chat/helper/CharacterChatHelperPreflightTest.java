package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class CharacterChatHelperPreflightTest {

    private final MemoryRetrievalPolicy memoryPolicy = new MemoryRetrievalPolicy();

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "你好", "您好！", "谢谢", "好的。", "再见"})
    void onlyBlankOrProvablyTrivialTurnsSkipAllExternalSources(String query) {
        assertThat(CharacterChatHelper.shouldSkipAllExternalSources(query, memoryPolicy)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"这个呢？", "为什么？", "继续", "然后呢", "上面那个呢？"})
    void contextDependentFollowUpsMustReachFailOpenRouting(String query) {
        assertThat(CharacterChatHelper.shouldSkipAllExternalSources(query, memoryPolicy)).isFalse();
    }
}
