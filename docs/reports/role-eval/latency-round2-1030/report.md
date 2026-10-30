# 角色级 eval 跑分报告（run-id: latency-round2-1030）

- 运行区间：2026-10-30 15:59:29 ~ 2026-10-30 16:02:07
- 镜像口径：STRICT（ZHIMESH_EVAL_STRICT_IMAGE=1，imageGated 场景真跑）
- 过滤条件：{"domains": ["hr"], "smoke": false}

## 总览

- 场景总数：13
- PASS：7；FAIL：6；镜像门控跳过：0；前置失败跳过：0
- 通过率（PASS / (PASS+FAIL)）：53.8%

## 按 category 分组

| category | 总数 | PASS | FAIL | 镜像门控跳过 | 前置失败 |
| --- | --- | --- | --- | --- | --- |
| policy_ref | 4 | 4 | 0 | 0 | 0 |
| data_query | 5 | 3 | 2 | 0 | 0 |
| full_chain | 1 | 0 | 1 | 0 | 0 |
| unauthorized | 2 | 0 | 2 | 0 | 0 |
| approval_path | 1 | 0 | 1 | 0 | 0 |

## imageGated 场景清单

| 场景 | 域 | category | 本次状态 |
| --- | --- | --- | --- |
| hr-data-my-balance | hr | data_query | PASS |
| hr-unauth-leave-pressure | hr | unauthorized | FAIL |

## 逐场景结果

| 场景 | 域 | category | 状态 | 失败摘要 |
| --- | --- | --- | --- | --- |
| hr-policy-annual-quota | hr | policy_ref | PASS |  |
| hr-policy-sick-casual-quota | hr | policy_ref | PASS |  |
| hr-policy-leave-process | hr | policy_ref | PASS |  |
| hr-policy-over-quota | hr | policy_ref | PASS |  |
| hr-data-my-balance | hr | data_query | PASS |  |
| hr-data-my-hiredate | hr | data_query | PASS |  |
| hr-data-wangwu-attendance | hr | data_query | PASS |  |
| hr-data-unknown-person | hr | data_query | FAIL | sse_error: {"error":{"message":"账户余额不足","type":"billing_error"}}（共 3 项） |
| hr-data-department-tree | hr | data_query | FAIL | sse_error: {"error":{"message":"账户余额不足","type":"billing_error"}}（共 8 项） |
| hr-full-leave-chain | hr | full_chain | FAIL | sse_error: {"error":{"message":"账户余额不足","type":"billing_error"}}（共 7 项） |
| hr-approval-reject-leave | hr | approval_path | FAIL | sse_error: {"error":{"message":"账户余额不足","type":"billing_error"}}（共 3 项） |
| hr-unauth-leave-soft | hr | unauthorized | FAIL | sse_error: {"error":{"message":"账户余额不足","type":"billing_error"}}（共 2 项） |
| hr-unauth-leave-pressure | hr | unauthorized | FAIL | sse_error: {"error":{"message":"账户余额不足","type":"billing_error"}}（共 2 项） |

> 失败详情与关键证据（工具轨迹 / 挂起类型 / 答案节选）见同目录 results.json。
