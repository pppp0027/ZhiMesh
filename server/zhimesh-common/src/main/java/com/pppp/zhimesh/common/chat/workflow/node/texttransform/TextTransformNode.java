package com.pppp.zhimesh.common.chat.workflow.node.texttransform;

import com.pppp.zhimesh.common.chat.entity.WorkflowComponent;
import com.pppp.zhimesh.common.chat.entity.WorkflowNode;
import com.pppp.zhimesh.common.chat.workflow.NodeProcessResult;
import com.pppp.zhimesh.common.chat.workflow.WfNodeState;
import com.pppp.zhimesh.common.chat.workflow.WfState;
import com.pppp.zhimesh.common.chat.workflow.data.NodeIOData;
import com.pppp.zhimesh.common.chat.workflow.node.AbstractWfNode;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.WorkflowConstant.DEFAULT_OUTPUT_PARAM_NAME;

public class TextTransformNode extends AbstractWfNode {

    public TextTransformNode(WorkflowComponent wfComponent, WorkflowNode node, WfState wfState, WfNodeState nodeState) {
        super(wfComponent, node, wfState, nodeState);
    }

    @Override
    protected NodeProcessResult onProcess() {
        TextTransformNodeConfig config = checkAndGetConfig(TextTransformNodeConfig.class);
        String input = state.getInputs().isEmpty() ? "" : getFirstInputText();
        String operation = StringUtils.defaultIfBlank(config.getOperation(), "trim");

        String output = switch (operation) {
            case "uppercase" -> input.toUpperCase();
            case "lowercase" -> input.toLowerCase();
            case "replace" -> StringUtils.replace(input, StringUtils.defaultString(config.getFindText()), StringUtils.defaultString(config.getReplaceText()));
            default -> input.trim();
        };

        return NodeProcessResult.builder()
                .content(List.of(NodeIOData.createByText(DEFAULT_OUTPUT_PARAM_NAME, "", output)))
                .build();
    }
}
