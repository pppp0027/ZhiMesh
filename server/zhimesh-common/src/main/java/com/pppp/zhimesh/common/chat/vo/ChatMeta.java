package com.pppp.zhimesh.common.chat.vo;
import com.pppp.zhimesh.common.platform.vo.AudioInfo;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class ChatMeta {
    private PromptMeta question;
    private AnswerMeta answer;
    private AudioInfo audioInfo;
    private String conversationUuid;
}
