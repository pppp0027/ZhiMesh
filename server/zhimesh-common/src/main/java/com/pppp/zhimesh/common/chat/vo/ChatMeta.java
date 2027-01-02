package com.pppp.zhimesh.common.chat.vo;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class ChatMeta {
    private PromptMeta question;
    private AnswerMeta answer;
    private String conversationUuid;
}
