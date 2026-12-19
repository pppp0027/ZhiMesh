-- 048: 三个 mock MCP 从 stdio 切到 Streamable HTTP 常驻服务（agent-latency-round2 T4）。
-- 生产容器无法 stdio spawn：adi_mcp.stdio_arg 指向开发机 WSL 绝对路径
-- /home/pppp/dev/personal/ideaProjects/langchain4j-zhimesh/mcp-servers/...，生产机不存在，
-- 三个领域预设（15 智聘人事系统 / 16 智聘IT服务台 / 17 智聘财务系统）在生产两连报
-- 「无法直接查询人事系统」=工具装配缺席。本迁移把三行置为 transport_type='streamable_http'，
-- 指向服务器常驻服务（mcp-servers/http-host.js，经 systemd zhimesh-mcp-http.service 拉起），
-- 单进程三端点 /hr /helpdesk /finance。stdio_command / stdio_arg 字段值保留不动，
-- 回滚只需 UPDATE 回 'stdio'（见文件尾注释），开发机 stdio 通路不受影响。
--
-- ★ 上线顺序硬约束：必须先部署 http-host 服务并用 curl 验证三端点可达（步骤见
--   docs/guides/mcp-servers.zh-CN.md 第 8 节），再执行本迁移。顺序颠倒 = 后端立即按
--   streamable_http 拉新装配而服务未就绪，三个领域预设的工具全部断供，
--   用户侧表现即「无法直接查询人事系统」。
--
-- T4 of agent-latency-round2: switch the three mock MCP servers from stdio to
-- resident Streamable HTTP. Production containers cannot stdio-spawn: stdio_arg
-- points at a dev-machine WSL path that does not exist on the server, so the
-- three domain presets (15 HR / 16 IT helpdesk / 17 finance) report "cannot
-- query the HR system" = tool assembly absent. This migration flips the rows to
-- transport_type='streamable_http' against the resident host (mcp-servers/
-- http-host.js under systemd unit zhimesh-mcp-http.service, one process serving
-- /hr /helpdesk /finance). stdio_command / stdio_arg are kept untouched so
-- rollback is a single UPDATE back to 'stdio' (see comment at the end) and the
-- dev-machine stdio path keeps working.
-- HARD ORDERING: deploy and curl-verify all three endpoints FIRST (steps in
-- docs/guides/mcp-servers.zh-CN.md section 8), THEN run this migration. Reversing the
-- order cuts off tools for all three domain presets immediately.
-- Idempotent: IS DISTINCT FROM guard, re-run is a no-op.

UPDATE adi_mcp
SET transport_type = 'streamable_http',
    streamable_http_url = 'http://100.96.188.67:6310/hr'
WHERE id = 15
  AND (transport_type IS DISTINCT FROM 'streamable_http'
       OR streamable_http_url IS DISTINCT FROM 'http://100.96.188.67:6310/hr');

UPDATE adi_mcp
SET transport_type = 'streamable_http',
    streamable_http_url = 'http://100.96.188.67:6310/helpdesk'
WHERE id = 16
  AND (transport_type IS DISTINCT FROM 'streamable_http'
       OR streamable_http_url IS DISTINCT FROM 'http://100.96.188.67:6310/helpdesk');

UPDATE adi_mcp
SET transport_type = 'streamable_http',
    streamable_http_url = 'http://100.96.188.67:6310/finance'
WHERE id = 17
  AND (transport_type IS DISTINCT FROM 'streamable_http'
       OR streamable_http_url IS DISTINCT FROM 'http://100.96.188.67:6310/finance');

-- 回滚（先执行迁移回滚、再停服务，与服务上线顺序互为镜像）：
-- UPDATE adi_mcp SET transport_type='stdio', streamable_http_url=NULL WHERE id IN (15,16,17);
-- systemctl stop zhimesh-mcp-http && systemctl disable zhimesh-mcp-http
