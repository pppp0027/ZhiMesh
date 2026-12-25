package com.pppp.zhimesh.common.chat.service;
import com.pppp.zhimesh.common.chat.entity.Workflow;
import com.pppp.zhimesh.common.chat.entity.WorkflowComponent;
import com.pppp.zhimesh.common.chat.entity.WorkflowEdge;
import com.pppp.zhimesh.common.chat.entity.WorkflowNode;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.platform.service.UserService;
import com.pppp.zhimesh.common.platform.util.PrivilegeUtil;
import com.pppp.zhimesh.common.platform.util.RedisTemplateUtil;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.common.platform.util.MPPageUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.kernel.constant.RedisKeyConstant;
import com.pppp.zhimesh.common.chat.dto.TmpNode;
import com.pppp.zhimesh.common.chat.dto.workflow.WfEdgeReq;
import com.pppp.zhimesh.common.chat.dto.workflow.WfNodeDto;
import com.pppp.zhimesh.common.chat.dto.workflow.WorkflowResp;
import com.pppp.zhimesh.common.chat.dto.workflow.WorkflowUpdateReq;

import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.chat.mapper.WorkflowMapper;

import com.pppp.zhimesh.common.chat.workflow.WfComponentNameEnum;
import com.pppp.zhimesh.common.chat.workflow.def.WfNodeParamRef;
import com.pppp.zhimesh.common.chat.workflow.node.classifier.ClassifierNodeConfig;
import com.pppp.zhimesh.common.chat.workflow.node.switcher.SwitcherCase;
import com.pppp.zhimesh.common.chat.workflow.node.switcher.SwitcherNodeConfig;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_OPT_TOO_FREQUENTLY;

@Slf4j
@Service
public class WorkflowService extends ServiceImpl<WorkflowMapper, Workflow> {

    @Lazy
    @Resource
    private WorkflowService self;

    @Resource
    private WorkflowNodeService workflowNodeService;

    @Resource
    private WorkflowEdgeService workflowEdgeService;

    @Resource
    private WorkflowComponentService workflowComponentService;

    @Resource
    private UserService userService;

    @Resource
    private RedisTemplateUtil redisTemplateUtil;

    @Transactional
    public WorkflowResp add(String title, String remark, Boolean isPublic) {
        String uuid = UuidUtil.createShort();
        Workflow one = new Workflow();
        one.setUuid(uuid);
        one.setTitle(title);
        one.setUserId(ThreadContext.getCurrentUserId());
        one.setRemark(remark);
        one.setIsEnable(true);
        one.setIsPublic(isPublic);
        baseMapper.insert(one);

        workflowNodeService.createStartNode(one);
        return changeWorkflowToDTO(one);
    }

    @Transactional
    public WorkflowResp copy(String wfUuid) {
        String redisKey = MessageFormat.format(RedisKeyConstant.WORKFLOW_COPY_DOING, ThreadContext.getCurrentUserId());
        String clientId = UuidUtil.createShort();
        if (!redisTemplateUtil.lock(redisKey, clientId, 10)) {
            throw new BaseException(A_OPT_TOO_FREQUENTLY);
        }
        try {
            return doCopy(wfUuid);
        } finally {
            redisTemplateUtil.unlock(redisKey, clientId);
        }
    }

    private WorkflowResp doCopy(String wfUuid) {
        Workflow sourceWorkflow = getOrThrow(wfUuid);
        Workflow newWorkflow = new Workflow();
        newWorkflow.setUuid(UuidUtil.createShort());
        newWorkflow.setTitle(sourceWorkflow.getTitle() + "-copy");
        newWorkflow.setUserId(ThreadContext.getCurrentUserId());
        newWorkflow.setRemark(sourceWorkflow.getRemark());
        newWorkflow.setIsEnable(true);
        baseMapper.insert(newWorkflow);

        List<WorkflowNode> newNodes = workflowNodeService.copyByWorkflowId(sourceWorkflow.getId(), newWorkflow.getId());
        List<WorkflowEdge> newEdges = workflowEdgeService.copyByWorkflowId(sourceWorkflow.getId(), newWorkflow.getId());

        //节点及边所包含的uuid替换成新的uuid
        List<TmpNode> tmpNodes = newNodes.stream().map(node -> {
            TmpNode tmpNode = new TmpNode();
            tmpNode.setId(node.getId());
            tmpNode.setComponentId(node.getWorkflowComponentId());
            tmpNode.setNewUuid(UuidUtil.createShort());
            tmpNode.setOldUuid(node.getUuid());
            tmpNode.setInputConfig(node.getInputConfig());
            tmpNode.setNodeConfig(node.getNodeConfig());
            return tmpNode;
        }).toList();
        List<WorkflowEdge> updateEdges = newEdges.stream().map(edge -> {
            tmpNodes.forEach(tmp -> {
                String oldNodeUuid = tmp.getOldUuid();
                String newNodeUuid = tmp.getNewUuid();
                if (oldNodeUuid.equals(edge.getSourceNodeUuid())) {
                    edge.setSourceNodeUuid(newNodeUuid);
                } else if (oldNodeUuid.equals(edge.getSourceHandle())) {
                    edge.setSourceHandle(newNodeUuid);
                } else if (oldNodeUuid.equals(edge.getTargetNodeUuid())) {
                    edge.setTargetNodeUuid(newNodeUuid);
                }
            });

            WorkflowEdge forUpdateEdge = new WorkflowEdge();
            forUpdateEdge.setId(edge.getId());
            forUpdateEdge.setUuid(edge.getUuid());
            forUpdateEdge.setSourceNodeUuid(edge.getSourceNodeUuid());
            forUpdateEdge.setTargetNodeUuid(edge.getTargetNodeUuid());
            forUpdateEdge.setSourceHandle(edge.getSourceHandle());
            return forUpdateEdge;
        }).toList();
        List<WorkflowNode> updateNodes = tmpNodes.stream().map(item -> {
            String newNodeUuid = item.getNewUuid();
            List<WfNodeParamRef> refInputs = item.getInputConfig().getRefInputs();
            //更新引用输入的节点uuid
            refInputs.forEach(refInput -> {
                tmpNodes.stream()
                        .filter(tmpNode -> tmpNode.getOldUuid().equals(refInput.getNodeUuid()))
                        .findFirst()
                        .ifPresent(item1 -> refInput.setNodeUuid(item1.getNewUuid()));
            });
            updateNodeConfigToNewNode(item, tmpNodes);
            WorkflowNode forUpdateNode = new WorkflowNode();
            forUpdateNode.setId(item.getId());
            forUpdateNode.setUuid(newNodeUuid);
            forUpdateNode.setInputConfig(item.getInputConfig());
            forUpdateNode.setNodeConfig(item.getNodeConfig());
            return forUpdateNode;
        }).toList();
        workflowNodeService.updateBatchById(updateNodes);
        workflowEdgeService.updateBatchById(updateEdges);

        return changeWorkflowToDTO(newWorkflow);
    }

    public void setPublic(String wfUuid, Boolean isPublic) {
        Workflow workflow = PrivilegeUtil.checkAndGetByUuid(wfUuid, this.query(), ErrorEnum.A_WF_NOT_FOUND);
        ChainWrappers.lambdaUpdateChain(baseMapper)
                .eq(Workflow::getId, workflow.getId())
                .set(Workflow::getIsPublic, isPublic)
                .update();
    }

    public WorkflowResp updateBaseInfo(String wfUuid, String title, String remark, Boolean isPublic) {
        if (StringUtils.isAnyBlank(wfUuid, title)) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        ChainWrappers.lambdaUpdateChain(baseMapper)
                .eq(Workflow::getUuid, wfUuid)
                .eq(!ThreadContext.getCurrentUser().getIsAdmin(), Workflow::getUserId, ThreadContext.getCurrentUserId())
                .set(Workflow::getTitle, title)
                .set(Workflow::getRemark, remark)
                .set(null != isPublic, Workflow::getIsPublic, isPublic)
                .update();
        Workflow workflow = getOrThrow(wfUuid);
        return changeWorkflowToDTO(workflow);
    }

    @Transactional
    public WorkflowResp update(WorkflowUpdateReq req) {
        Workflow workflow = PrivilegeUtil.checkAndGetByUuid(req.getUuid(), this.query(), ErrorEnum.A_WF_NOT_FOUND);
        long workflowId = workflow.getId();
        workflowNodeService.createOrUpdateNodes(workflowId, req.getNodes());
        workflowEdgeService.createOrUpdateEdges(workflowId, req.getEdges());
        workflowNodeService.deleteNodes(workflowId, req.getDeleteNodes());
        workflowEdgeService.deleteEdges(workflowId, req.getDeleteEdges());

        Workflow workflow2 = getOrThrow(req.getUuid());
        return changeWorkflowToDTO(workflow2);
    }

    public Workflow getByUuid(String uuid) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(Workflow::getUuid, uuid)
                
                .last("limit 1")
                .one();
    }

    public WorkflowResp getDtoByUuid(String uuid) {
        Workflow wf = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(Workflow::getUuid, uuid)
                
                .last("limit 1")
                .one();
        return changeWorkflowToDTO(wf);
    }

    public Workflow getOrThrow(String uuid) {
        Workflow workflow = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(Workflow::getUuid, uuid)
                
                .last("limit 1")
                .one();
        if (null == workflow) {
            throw new BaseException(ErrorEnum.A_WF_NOT_FOUND);
        }
        return workflow;
    }

    public Page<WorkflowResp> search(String keyword, Boolean isPublic, Boolean isEnable, Integer currentPage, Integer pageSize) {
        User user = ThreadContext.getCurrentUser();
        Page<Workflow> page = ChainWrappers.lambdaQueryChain(baseMapper)
                
                .eq(null != isPublic, Workflow::getIsPublic, isPublic)
                .eq(null != isEnable, Workflow::getIsEnable, isEnable)
                .like(StringUtils.isNotBlank(keyword), Workflow::getTitle, keyword)
                .eq(!user.getIsAdmin(), Workflow::getUserId, user.getId())
                .orderByDesc(Workflow::getUpdateTime)
                .page(new Page<>(currentPage, pageSize));
        Page<WorkflowResp> result = new Page<>();
        List<Long> userIds = new ArrayList<>();
        MPPageUtil.convertToPage(page, result, WorkflowResp.class, (source, target) -> {
            fillNodesAndEdges(target);
            userIds.add(source.getUserId());
            return target;
        });
        fillUserInfos(userIds, result.getRecords());
        return result;
    }

    public Page<WorkflowResp> searchPublic(String keyword, Integer currentPage, Integer pageSize) {
        Page<Workflow> page = ChainWrappers.lambdaQueryChain(baseMapper)
                
                .eq(Workflow::getIsPublic, true)
                .eq(Workflow::getIsEnable, true)
                .like(StringUtils.isNotBlank(keyword), Workflow::getTitle, keyword)
                .orderByDesc(Workflow::getUpdateTime)
                .page(new Page<>(currentPage, pageSize));
        Page<WorkflowResp> result = new Page<>();
        List<Long> userIds = new ArrayList<>();
        MPPageUtil.convertToPage(page, result, WorkflowResp.class, (source, target) -> {
            fillNodesAndEdges(target);
            userIds.add(source.getUserId());
            return target;
        });
        fillUserInfos(userIds, result.getRecords());
        return result;
    }

    /**
     * 查询用户可调用（可运行）的工作流：可见性口径与 user-web 工作流选择器一致——
     * mine（user_id=当前用户）∪ public（is_public=true），且额外要求 is_enable=true
     * （public 页本就要求启用；mine 侧再收窄到可直接运行的子集，绝不提权、绝不全库）。
     * 按更新时间倒序、最多 limit 条，供 run_workflow 内置工具按请求构造可见清单。
     * <p>
     * Query the workflows the user may run: the visibility scope matches the
     * user-web workflow selector — mine (user_id = current user) ∪ public
     * (is_public = true) — additionally requiring is_enable = true (the public
     * tab already requires it; the mine side is narrowed to the runnable
     * subset). Never full-library, never privilege escalation. Ordered by
     * update time desc with a limit, used to build the per-request visible
     * catalog for the run_workflow builtin tool.
     */
    public List<Workflow> listRunnableForUser(User user, int limit) {
        if (null == user || null == user.getId()) {
            return new ArrayList<>();
        }
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(Workflow::getIsEnable, true)
                .and(query -> query.eq(Workflow::getUserId, user.getId())
                        .or()
                        .eq(Workflow::getIsPublic, true))
                .orderByDesc(Workflow::getUpdateTime)
                .last("limit " + Math.max(1, limit))
                .list();
    }

    public void softDelete(String uuid) {
        Workflow workflow = PrivilegeUtil.checkAndGetByUuid(uuid, this.query(), ErrorEnum.A_WF_NOT_FOUND);
        baseMapper.deleteById(workflow.getId());
    }

    public void enable(String uuid, Boolean enable) {
        if (null == enable) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        Workflow workflow = PrivilegeUtil.checkAndGetByUuid(uuid, this.query(), ErrorEnum.A_WF_NOT_FOUND);
        ChainWrappers.lambdaUpdateChain(baseMapper)
                .eq(Workflow::getId, workflow.getId())
                .eq(!ThreadContext.getCurrentUser().getIsAdmin(), Workflow::getUserId, ThreadContext.getCurrentUserId())
                .set(Workflow::getIsEnable, enable)
                .update();
    }

    private WorkflowResp changeWorkflowToDTO(Workflow workflow) {
        WorkflowResp workflowResp = new WorkflowResp();
        BeanUtils.copyProperties(workflow, workflowResp);

        fillNodesAndEdges(workflowResp);
        User user = userService.getById(workflow.getUserId());
        if (null != user) {
            workflowResp.setUserUuid(user.getUuid());
            workflowResp.setUserName(user.getName());
        }
        return workflowResp;
    }

    private void fillNodesAndEdges(WorkflowResp workflowResp) {
        List<WfNodeDto> nodes = workflowNodeService.listDtoByWfId(workflowResp.getId());
        workflowResp.setNodes(nodes);
        List<WfEdgeReq> edges = workflowEdgeService.listDtoByWfId(workflowResp.getId());
        workflowResp.setEdges(edges);
    }

    private void fillUserInfos(List<Long> userIds, List<WorkflowResp> resps) {
        if (CollectionUtils.isEmpty(userIds)) {
            return;
        }
        Map<Long, User> users = userService.listByIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity(), (s, a) -> s));
        for (WorkflowResp workflowResp : resps) {
            User user = users.get(workflowResp.getUserId());
            if (null != user) {
                workflowResp.setUserUuid(user.getUuid());
                workflowResp.setUserName(user.getName());
            }
        }
    }

    /**
     * 更新节点配置中涉及到其他节点的uuid
     *
     * @param tmpNode  要更新的节点
     * @param tmpNodes 工作流复制时的临时节点
     */
    private void updateNodeConfigToNewNode(TmpNode tmpNode, List<TmpNode> tmpNodes) {
        WorkflowComponent wfComponent = workflowComponentService.getComponent(tmpNode.getComponentId());
        if (wfComponent.getName().equals(WfComponentNameEnum.CLASSIFIER.getName())) {
            ClassifierNodeConfig classifierNodeConfig = JsonUtil.fromJson(tmpNode.getNodeConfig(), ClassifierNodeConfig.class);
            if (null == classifierNodeConfig || CollectionUtils.isEmpty(classifierNodeConfig.getCategories())) {
                log.warn("Classifier node configuration not found, new uuid:{}, old uuid:{}", tmpNode.getNewUuid(), tmpNode.getOldUuid());
                return;
            }
            classifierNodeConfig.getCategories().forEach(category -> {
                tmpNodes.stream()
                        .filter(innerItem -> innerItem.getOldUuid().equals(category.getTargetNodeUuid()))
                        .findFirst()
                        .ifPresent(innerItem -> category.setTargetNodeUuid(innerItem.getNewUuid()));
            });
            tmpNode.setNodeConfig((ObjectNode) JsonUtil.classToJsonNode(classifierNodeConfig));
        } else if (wfComponent.getName().equals(WfComponentNameEnum.SWITCHER.getName())) {
            SwitcherNodeConfig nodeConfig = JsonUtil.fromJson(tmpNode.getNodeConfig(), SwitcherNodeConfig.class);
            if (null == nodeConfig || CollectionUtils.isEmpty(nodeConfig.getCases())) {
                log.warn("Switcher node configuration not found, new uuid:{}, old uuid:{}", tmpNode.getNewUuid(), tmpNode.getOldUuid());
                return;
            }
            nodeConfig.getCases().forEach(switcherCase -> {
                tmpNodes.forEach(innerItem -> {
                    String oldNodeUuid = innerItem.getOldUuid();
                    String newNodeUuid = innerItem.getNewUuid();
                    if (switcherCase.getTargetNodeUuid().equals(oldNodeUuid)) {
                        switcherCase.setTargetNodeUuid(newNodeUuid);
                    }
                    for (SwitcherCase.Condition condition : switcherCase.getConditions()) {
                        if (condition.getNodeUuid().equals(oldNodeUuid)) {
                            condition.setNodeUuid(newNodeUuid);
                        }
                    }
                });
            });
            tmpNodes.forEach(innerItem -> {
                String oldNodeUuid = innerItem.getOldUuid();
                String newNodeUuid = innerItem.getNewUuid();
                if (nodeConfig.getDefaultTargetNodeUuid().equals(oldNodeUuid)) {
                    nodeConfig.setDefaultTargetNodeUuid(newNodeUuid);
                }
            });
            tmpNode.setNodeConfig((ObjectNode) JsonUtil.classToJsonNode(nodeConfig));
        }
    }
}
