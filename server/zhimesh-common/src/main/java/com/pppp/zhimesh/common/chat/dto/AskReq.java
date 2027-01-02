package com.pppp.zhimesh.common.chat.dto;

import com.pppp.zhimesh.common.chat.validation.AskReqCheck;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import org.hibernate.validator.constraints.Length;

import java.util.List;

@Schema(description = "对话的请求对象 | Character Request Object")
@Data
@AskReqCheck
public class AskReq {

    @Length(min = 32, max = 32)
    private String characterUuid;

    @Length(min = 32, max = 32)
    private String conversationUuid;

    private String parentMessageId;

    private String prompt;

    /**
     * 图片地址，多模态LLM使用，目前只支持本地图片uuid
     */
    private List<String> imageUrls = List.of();

    /**
     * If not empty, it means will request AI with the exist prompt, param {@code prompt} is ignored
     */
    private String regenerateQuestionUuid;

    private String modelPlatform;
    private String modelName;

    @Schema(title = "思考强度（none / low / medium / high，可空则按模型默认策略） | Reasoning Effort")
    private String reasoningEffort;

//Backend temporary variable
    //后端用的临时变量
    private String processedPrompt;
}
