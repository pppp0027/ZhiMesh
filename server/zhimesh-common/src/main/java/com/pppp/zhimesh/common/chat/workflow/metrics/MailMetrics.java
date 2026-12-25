package com.pppp.zhimesh.common.chat.workflow.metrics;

import com.pppp.zhimesh.common.chat.workflow.NodeExecutionMetrics;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.io.Serial;

/**
 * 邮件发送节点可观测指标 | Mail send node observability metrics
 */
@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
@AllArgsConstructor
public class MailMetrics extends NodeExecutionMetrics {

    @Serial
    private static final long serialVersionUID = 1L;

    private Integer recipientCount;
    private Boolean sendSuccess;
}
