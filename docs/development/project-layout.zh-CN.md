# 项目目录与包职责

本文说明根目录各文件夹的边界。`ragas-evaluation` 的本地实验结构不入库，不在此重复展开。

| 目录 | 职责 | 主要入口/说明 |
| --- | --- | --- |
| `server/` | Java 后端，多模块 Maven 工程 | `zhimesh-bootstrap` 启动；详见[后端目录结构](backend-structure.zh-CN.md) |
| `admin-web/` | Vue 3 管理后台 | `pnpm dev` / `pnpm build` |
| `user-web/` | Vue 3 用户端 | `pnpm dev` / `pnpm build` |
| `mcp-servers/` | 领域 MCP mock 服务、HTTP 常驻入口与演示种子数据 | [使用说明](../guides/mcp-servers.zh-CN.md) |
| `docker/` | 本地/单机自建 Docker Compose 与统一网关配置 | [Docker 部署说明](../guides/docker-deployment.zh-CN.md) |
| `deploy/` | 生产环境 Compose 编排与服务器发版/回滚说明 | [生产部署说明](../guides/production-deployment.zh-CN.md) |
| `scripts/` | 流程图生成脚本与角色级 eval 跑分器 | 见下文「脚本目录」 |
| `docs/` | 架构、数据库、开发说明与使用指南 | 见根目录 [README](../../README.md) |
| `ragas-evaluation/` | RAGAS 实验、结果与接口性能测试 | [包目录](../../ragas-evaluation/) |

## 后端模块

| 模块 | 作用 |
| --- | --- |
| `zhimesh-common` | 实体、Mapper、公共配置、模型/向量/图存储适配及通用能力 |
| `zhimesh-chat` | 用户侧聊天、知识库、工作流、角色记忆等业务接口 |
| `zhimesh-admin` | 管理侧用户、模型、配置、知识库等管理接口 |
| `zhimesh-bootstrap` | Spring Boot 启动模块及环境配置 |
| `db_migration` | 全量初始化、增量迁移和结构校验 SQL |
| `.mvn/local-repo` | 构建所需的项目内本地 Maven 制品，不属于普通缓存，不应删除 |

运行时上传文件和聊天记忆数据库由 `server/data/` 产生，该目录不作为源码提交。构建产物 `target/`、`dist/`、`node_modules/`，IDE 配置和本地缓存也不属于项目源码。

## 脚本目录

| 目录 | 作用 | 说明 |
| --- | --- | --- |
| `scripts/flow-diagrams/` | 生成 `outputs/flow-diagrams/` 流程图的 Node 脚本 | `outputs/` 为本地生成产物，不入库 |
| `scripts/role-eval/` | 角色级 eval 剧本与跑分器 | 见[使用说明](../guides/role-eval.zh-CN.md)；报告输出到 `docs/reports/role-eval/` |

## 前端边界

两个前端均独立安装依赖和执行脚本，根目录没有统一的 Node workspace：

```bash
cd admin-web && pnpm install && pnpm dev
cd user-web && pnpm install && pnpm dev
```

前端各自的 Dockerfile 仅负责生成静态镜像；自建 Compose 的路由与后端反向代理统一由 `docker/nginx/nginx.conf` 管理，生产环境编排与外部 nginx 见 [生产部署与发版](../guides/production-deployment.zh-CN.md)。
