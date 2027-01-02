package com.pppp.zhimesh.common.chat.workflow.node.openaiimage;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.common.chat.entity.Draw;
import com.pppp.zhimesh.common.chat.entity.WorkflowComponent;
import com.pppp.zhimesh.common.chat.entity.WorkflowNode;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.helper.ImageModelContext;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractImageModelService;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.common.chat.workflow.NodeProcessResult;
import com.pppp.zhimesh.common.chat.workflow.WfNodeState;
import com.pppp.zhimesh.common.chat.workflow.WfState;
import com.pppp.zhimesh.common.chat.workflow.WorkflowUtil;
import com.pppp.zhimesh.common.chat.workflow.node.AbstractWfNode;
import com.pppp.zhimesh.common.chat.workflow.node.DrawNodeUtil;
import com.pppp.zhimesh.common.chat.workflow.metrics.ImageMetrics;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.*;

@Slf4j
public class OpenAiImageNode extends AbstractWfNode {

    public OpenAiImageNode(WorkflowComponent wfComponent, WorkflowNode nodeDef, WfState wfState, WfNodeState nodeState) {
        super(wfComponent, nodeDef, wfState, nodeState);
        state.setMetrics(new ImageMetrics());
    }

    @Override
    public NodeProcessResult onProcess() {
        ObjectNode objectConfig = node.getNodeConfig();
        if (objectConfig.isEmpty()) {
            throw new BaseException(A_WF_NODE_CONFIG_NOT_FOUND);
        }
        OpenAiImageNodeConfig nodeConfigObj = JsonUtil.fromJson(objectConfig, OpenAiImageNodeConfig.class);
        if (null == nodeConfigObj || StringUtils.isBlank(nodeConfigObj.getPrompt())) {
            log.warn("OpenAiImage node configuration not found");
            throw new BaseException(A_WF_NODE_CONFIG_ERROR);
        }
        log.info("OpenAiImageNode config:{}", nodeConfigObj);
        String prompt;
        if (StringUtils.isNotBlank(nodeConfigObj.getPrompt())) {
            prompt = WorkflowUtil.renderTemplate(nodeConfigObj.getPrompt(), state.getInputs());
        } else {
            prompt = getFirstInputText();
        }
        log.info("OpenAI image prompt prepared, nodeUuid:{},promptChars:{}", state.getUuid(), prompt.length());
        if (StringUtils.isBlank(prompt)) {
            log.warn("OpenAiImage node prompt not found");
            throw new BaseException(A_WF_NODE_CONFIG_ERROR);
        }
        AbstractImageModelService imageModelService = ImageModelContext.getOrDefault(nodeConfigObj.getModelName());
        if (null == imageModelService) {
            log.error("No enabled image_gen model found");
            throw new BaseException(A_MODEL_NOT_FOUND);
        }
        String modelName = imageModelService.getAiModel().getName();
        //记录图片生成指标 | Record image generation metrics
        ImageMetrics imageMetrics = (ImageMetrics) state.getMetrics();
        imageMetrics.setImageModelName(modelName);
        imageMetrics.setImageSize(nodeConfigObj.getSize());
        Draw draw = new Draw();
        draw.setGenerateNumber(1);
        draw.setPrompt(prompt);
        draw.setGenerateSize(nodeConfigObj.getSize());
        draw.setGenerateQuality(nodeConfigObj.getQuality());
        draw.setAiModelName(modelName);
        return DrawNodeUtil.createResultContent(wfState.getUser(), draw, imageModelService);
    }
}
