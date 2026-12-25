package com.pppp.zhimesh.common.chat.workflow.node.variableaggregator;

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

public class VariableAggregatorNode extends AbstractWfNode {

    public VariableAggregatorNode(WorkflowComponent wfComponent, WorkflowNode node, WfState wfState, WfNodeState nodeState) {
        super(wfComponent, node, wfState, nodeState);
    }

    @Override
    protected NodeProcessResult onProcess() {
        VariableAggregatorNodeConfig config = checkAndGetConfig(VariableAggregatorNodeConfig.class);
        String separator = config.getSeparator() == null ? "\n" : config.getSeparator();
        String output = state.getInputs().stream()
                .map(NodeIOData::valueToString)
                .filter(StringUtils::isNotBlank)
                .collect(java.util.stream.Collectors.joining(separator));

        return NodeProcessResult.builder()
                .content(List.of(NodeIOData.createByText(DEFAULT_OUTPUT_PARAM_NAME, "", output)))
                .build();
    }
}
