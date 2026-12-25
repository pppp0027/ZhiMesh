package com.pppp.zhimesh.common.chat.vo;

import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.Conversation;
import com.pppp.zhimesh.common.platform.entity.User;

public record ChatContext(
        User user,
        Character character,
        Conversation conversation,
        String requestUuid,
        String shortTermMemoryId) {
}
