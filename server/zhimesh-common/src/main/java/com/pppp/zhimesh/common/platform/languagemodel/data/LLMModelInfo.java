package com.pppp.zhimesh.common.platform.languagemodel.data;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import lombok.Data;

@Data
public class LLMModelInfo extends ModelInfo {

    @JsonIgnore
    private AbstractLLMService llmService;
}
