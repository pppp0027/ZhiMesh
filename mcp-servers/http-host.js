// http-host —— 三个领域 mock MCP server 的 Streamable HTTP 常驻服务（CommonJS）
// 单进程暴露三端点：/hr、/helpdesk、/finance，各自装配一个 buildServer 实例，
// 供生产环境（无法 stdio spawn 子进程的容器）通过 transport_type='streamable_http' 接入。
// 会话模式选型：无状态（sessionIdGenerator: undefined）——每个 POST 请求新建一对
// transport + McpServer 实例、请求结束即销毁，不做会话保持与校验。理由：
//   1) mock 三件套只有「请求-应答」型工具，不需要服务端主动推送的 GET SSE 长连接；
//   2) 无会话 = 服务重启/多客户端并发/客户端持有过期会话 ID 都不会 404，最简单可靠；
//   3) 域内可变数据（写计数器、写回的工单/报销单）挂在 lib.js 模块级，无状态模式下
//      跨请求仍然共享，「写后立即可查」语义不受影响。
// 响应模式选型：enableJsonResponse: true——POST 直接回 application/json 而非开 SSE 流，
// 对纯请求-应答场景少一层流生命周期；langchain4j StreamableHttpMcpTransport 的
// Accept: application/json,text/event-stream 两种响应都按 Content-Type 解析，兼容。
// GET/DELETE 按协议对无会话服务返回 405（客户端 StreamableHTTPClientTransport 可容忍）。
const http = require("node:http");
const { StreamableHTTPServerTransport } = require("@modelcontextprotocol/sdk/server/streamableHttp.js");
const { buildServer } = require("./lib.js");

// 监听地址与端口从环境变量读：本地冒烟默认 127.0.0.1，服务器部署用
// systemd Environment=MCP_HTTP_HOST=100.96.188.67（见 zhimesh-mcp-http.service）
const HOST = process.env.MCP_HTTP_HOST || "127.0.0.1";
const PORT = Number(process.env.MCP_HTTP_PORT || 6310);

// 端点路径 → lib.js 域名（key 与 lib.js DOMAINS 一致）
const ENDPOINTS = {
  "/hr": "hr",
  "/helpdesk": "helpdesk",
  "/finance": "finance",
};

const server = http.createServer(async (req, res) => {
  const path = (req.url || "").split("?")[0];
  const domain = ENDPOINTS[path];
  if (!domain) {
    res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
    res.end(`未找到端点 ${path}，可用端点：${Object.keys(ENDPOINTS).join(" ")}`);
    return;
  }
  if (req.method !== "POST") {
    // 无状态模式：不提供 GET SSE 流与 DELETE 会话终结，按 MCP 规范返回 405
    res.writeHead(405, { Allow: "POST", "Content-Type": "text/plain; charset=utf-8" });
    res.end("无状态服务仅接受 POST（JSON-RPC over Streamable HTTP）");
    return;
  }
  // 无状态装配：每请求一对新实例（transport 自行读取请求体，上限默认 4MiB）
  try {
    const mcp = buildServer(domain);
    const transport = new StreamableHTTPServerTransport({
      sessionIdGenerator: undefined, // 无会话：响应不带 Mcp-Session-Id，也不做会话校验
      enableJsonResponse: true, // POST 回 application/json，不开 SSE 流
    });
    res.on("close", () => {
      transport.close();
      mcp.close();
    });
    await mcp.connect(transport);
    await transport.handleRequest(req, res);
  } catch (err) {
    console.error(`${path} 请求处理失败:`, err);
    if (!res.headersSent) {
      res.writeHead(500, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ jsonrpc: "2.0", error: { code: -32603, message: "Internal error" }, id: null }));
    } else {
      res.end();
    }
  }
});

server.listen(PORT, HOST, () => {
  console.log(`zhimesh MCP HTTP 服务已启动: http://${HOST}:${PORT}（端点：${Object.keys(ENDPOINTS).join(" ")}，无状态 JSON 模式）`);
});

// 优雅退出：停收新连接，让 systemd Restart=always 负责拉起
process.on("SIGTERM", () => server.close(() => process.exit(0)));
process.on("SIGINT", () => server.close(() => process.exit(0)));
