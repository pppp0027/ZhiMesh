# ZhiMesh

ZhiMesh 是一个基于 Java 17、Spring Boot、LangChain4j 与 Vue 3 的 AI 应用平台，提供聊天、知识库 RAG、角色长期记忆、工作流、模型平台管理、绘图、语音和 MCP 集成，并包含独立的 RAGAS 评估与接口性能测试工具。

## 项目结构

| 目录 | 内容 |
| --- | --- |
| [`server/`](server/) | Spring Boot 后端，多模块 Maven 工程 |
| [`admin-web/`](admin-web/) | 管理后台 |
| [`user-web/`](user-web/) | 用户端 |
| [`mcp-servers/`](mcp-servers/) | 领域 MCP 演示服务（stdio / Streamable HTTP）与种子数据 |
| [`docker/`](docker/) | 本地 Docker Compose 与 Nginx 网关 |
| [`deploy/`](deploy/) | 生产环境 Compose 编排与发版/回滚说明 |
| [`scripts/`](scripts/) | 流程图生成脚本与角色级 eval 跑分器 |
| `docs/` | 文档目录（预留） |
| [`ragas-evaluation/`](ragas-evaluation/) | RAGAS 实验、结果整理与 API 性能测试 |

## 技术栈

- 后端：Java 17、Spring Boot 3.5.x、LangChain4j 1.14.x、MyBatis-Plus
- 前端：Vue 3、TypeScript、Vite、Pinia
- 数据：PostgreSQL 16、pgvector、Redis；图检索可选 Apache AGE 或 Neo4j
- 部署：Docker Compose、Nginx
- 评估：Python、RAGAS、接口延迟/吞吐量测试

## 快速开始

### 1. 初始化数据库

按照 `server/db_migration/` 下的脚本创建 PostgreSQL 数据库并执行全量初始化脚本。

### 2. 启动后端

```bash
cd server
cp zhimesh-bootstrap/src/main/resources/application-dev.yml.example zhimesh-bootstrap/src/main/resources/application-dev.yml
# 编辑数据库、Redis、向量库和图数据库配置
mvn -pl zhimesh-bootstrap -am package -DskipTests
java -jar zhimesh-bootstrap/target/zhimesh-bootstrap-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev
```

### 3. 启动两个前端

根目录不是 Node workspace，两个前端应分别执行：

```bash
cd admin-web
pnpm install
pnpm dev
```

```bash
cd user-web
pnpm install
pnpm dev
```

### 4. 使用 Docker

```bash
cd docker
cp .env.example .env
# 填写数据库凭据和 AES 密钥
docker compose up -d --build
```

Compose 默认提供用户端 `/`、管理端 `/admin/` 和后端 `/api/`。

## 开发约定

- 不提交真实 `.env`、数据库文件、日志、IDE 配置、`node_modules`、`dist`、`target` 和运行时上传目录。
- 数据库结构变化必须同步更新全量 DDL、编号迁移、实体/Mapper 与 `verify_schema.sql`。
- 所有文档统一放在 `docs/` 对应分类，仓库只保留根目录本 README。
- 管理员初始账号只用于本地初始化，首次部署后必须立即修改默认密码和所有示例密钥。

## 许可证

项目采用 [MIT License](LICENSE)。
