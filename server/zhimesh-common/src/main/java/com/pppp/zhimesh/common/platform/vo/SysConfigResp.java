package com.pppp.zhimesh.common.platform.vo;

import lombok.Data;

@Data
public class SysConfigResp {
    /**
     * Global default locale from system config
     */
    private String defaultLocale;

    /** Whether the user frontend may use Conversation APIs and conversation-scoped chat. */
    private boolean conversationEnabled;
}
