package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.kernel.exception.BaseException;
import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.PromptTemplate;
import org.apache.commons.lang3.StringUtils;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.*;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_QUESTION_NOT_FOUND;

public class PromptUtil {

    /**
     * 可能的 extraInfo 如适用转音频的要求： 3. 回答的内容要尽量口语化，以方便将内容转成语音
     */
    public static final PromptTemplate PROMPT_INFO_EXTRA_TEMPLATE = PromptTemplate.from("""
            ## 任务
            根据已知信息及用户的记忆，尽可能准确地回答用户的问题
                        
            ## 要求
            1. 根据对用户的记忆，回答时可以适当调整语气和风格，以更符合用户的偏好
            2. 回答的内容不能让用户感知到已知信息的存在
            {{extraInfo}}
                        
            ## 用户的问题
            {{question}}
                        
            ## 已知信息
            {{information}}
                        
            ## 关于用户的记忆
            {{memory}}
                        
            ## 输出语言
            使用用户提问的语言进行内容输出
            """);

    public static final PromptTemplate PROMPT_INFO_EXTRA_TEMPLATE_EN = PromptTemplate.from("""
            ## Task
            Answer the user's question as accurately as possible based on the known information and the user's memory

            ## Requirements
            1. Based on the user's memory, adjust the tone and style appropriately to better match the user's preferences
            2. The answer should not reveal the existence of the known information to the user
            {{extraInfo}}

            ## User's Question
            {{question}}

            ## Known Information
            {{information}}

            ## About the User's Memory
            {{memory}}

            ## Output Language
            Respond in the language of the user's question
            """);

    public static String createPrompt(String question, String memory, String information, String extraInfo) {
        return createPrompt(question, memory, information, extraInfo, "zh-CN");
    }

    public static String createPrompt(String question, String memory, String information, String extraInfo, String locale) {
        if (StringUtils.isBlank(question)) {
            throw new BaseException(A_USER_QUESTION_NOT_FOUND);
        }
        if (StringUtils.isAllBlank(memory, information, extraInfo)) {
            return question;
        }
        var template = isZhLocale(locale) ? PROMPT_INFO_EXTRA_TEMPLATE : PROMPT_INFO_EXTRA_TEMPLATE_EN;
        return template.apply(Map.of("question", question, "memory", memory, "information", Matcher.quoteReplacement(information), "extraInfo", extraInfo)).text();
    }

    private static boolean isZhLocale(String locale) {
        return locale != null && locale.startsWith("zh");
    }

    public static List<Content> findImagesContentInParameters(Method method, Object[] args) {
        return Arrays.stream(method.getParameters())
                .filter(PromptUtil::isImageParameter)
                .flatMap(parameter -> {
                    List<ImageContent> imageContents = new ArrayList<>();
                    Object arg = args[Arrays.asList(method.getParameters()).indexOf(parameter)];
                    if (arg instanceof List imageList) {
                        for (Object ic : imageList) {
                            if (ic instanceof ImageContent imageContent) imageContents.add(imageContent);
                        }
                    }
                    return imageContents.stream();
                })
                .collect(Collectors.toList());
    }

    public static boolean isImageParameter(Parameter parameter) {
        return parameter.isAnnotationPresent(dev.langchain4j.service.UserMessage.class) &&
               (
                       parameter.getType().equals(Image.class)
                       || parameter.getType().equals(ImageContent.class)
                       || parameter.getType().equals(List.class)
               );
    }

    public static List<Content> promptAndImages(Prompt prompt, List<Content> imageContent) {
        return Stream.concat(Stream.of(TextContent.from(prompt.text())), imageContent.stream()).toList();
    }
}
