package com.pppp.zhimesh.common.chat.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.common.chat.dto.workflow.WfEdgeReq;
import com.pppp.zhimesh.common.chat.entity.WorkflowEdge;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.chat.mapper.WorkflowEdgeMapper;
import com.pppp.zhimesh.common.platform.util.MPPageUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class WorkflowEdgeService extends ServiceImpl<WorkflowEdgeMapper, WorkflowEdge> {

    @Lazy
    @Resource
    private WorkflowEdgeService self;

    public List<WfEdgeReq> listDtoByWfId(long workflowId) {
        List<WorkflowEdge> edges = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(WorkflowEdge::getWorkflowId, workflowId)
                
                .list();
        return MPPageUtil.convertToList(edges, WfEdgeReq.class);
    }

    @Transactional
    public void createOrUpdateEdges(Long workflowId, List<WfEdgeReq> edges) {
        for (WfEdgeReq edge : edges) {
            WorkflowEdge newOne = new WorkflowEdge();
            BeanUtils.copyProperties(edge, newOne);
            newOne.setWorkflowId(workflowId);

            WorkflowEdge old = self.getByUuid(edge.getUuid());
            if (null != old) {
                if (!old.getWorkflowId().equals(edge.getWorkflowId())) {
                    log.error("Edge does not belong to specified workflow, save failed, workflowId:{}, old workflowId:{}, new workflowId:{}", workflowId, old.getWorkflowId(), edge.getWorkflowId());
                    throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
                }
                log.info("Updating edge, id:{}, uuid:{}, source:{}, sourceHandle:{}, target:{}",
                        edge.getId(), edge.getUuid(), edge.getSourceNodeUuid(), edge.getSourceHandle(), edge.getTargetNodeUuid());
            } else {
                newOne.setId(null);
                log.info("Adding edge, uuid:{}, source:{}, sourceHandle:{}, target:{}",
                        edge.getUuid(), edge.getSourceNodeUuid(), edge.getSourceHandle(), edge.getTargetNodeUuid());
            }
            self.saveOrUpdate(newOne);
        }
    }

    public List<WorkflowEdge> listByWorkflowId(Long workflowId) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(WorkflowEdge::getWorkflowId, workflowId)
                
                .list();
    }

    public List<WorkflowEdge> copyByWorkflowId(long workflowId, long targetWorkflow) {
        List<WorkflowEdge> result = new ArrayList<>();
        self.listByWorkflowId(workflowId).forEach(edge -> {
            result.add(self.copyEdge(targetWorkflow, edge));
        });
        return result;
    }

    public WorkflowEdge copyEdge(long targetWorkflow, WorkflowEdge sourceEdge) {
        WorkflowEdge newEdge = new WorkflowEdge();
        BeanUtils.copyProperties(sourceEdge, newEdge, "id", "uuid", "createTime", "updateTime");
        newEdge.setUuid(UuidUtil.createShort());
        newEdge.setWorkflowId(targetWorkflow);
        baseMapper.insert(newEdge);
        return getById(newEdge.getId());
    }

    @Transactional
    public void deleteEdges(Long workflowId, List<String> uuids) {
        if (CollectionUtils.isEmpty(uuids)) {
            return;
        }
        for (String uuid : uuids) {
            WorkflowEdge old = self.getByUuid(uuid);
            if (null != old && !old.getWorkflowId().equals(workflowId)) {
                log.error("Edge does not belong to specified workflow, delete failed, workflowId:{}, node workflowId:{}", workflowId, workflowId);
                throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
            }
            baseMapper.delete(new LambdaQueryWrapper<WorkflowEdge>()
                    .eq(WorkflowEdge::getWorkflowId, workflowId)
                    .eq(WorkflowEdge::getUuid, uuid));
        }
    }

    public WorkflowEdge getByUuid(String uuid) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(WorkflowEdge::getUuid, uuid)
                
                .last("limit 1")
                .one();
    }
}
