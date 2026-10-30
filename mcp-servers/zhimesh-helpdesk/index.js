// zhimesh-helpdesk —— 智聘科技 IT 服务台 mock MCP server（stdio，CommonJS）
// 工具注册已抽取到共享 lib.js（与 Streamable HTTP 常驻服务 http-host.js 共用同一装配），
// 本文件只负责以 stdio 传输拉起 helpdesk 域实例，对外工具契约与抽取前逐字节一致。
const { StdioServerTransport } = require("@modelcontextprotocol/sdk/server/stdio.js");
const { buildServer } = require("../lib.js");

async function main() {
  await buildServer("helpdesk").connect(new StdioServerTransport());
}

main().catch((err) => {
  console.error("zhimesh-helpdesk server 启动失败:", err);
  process.exit(1);
});
