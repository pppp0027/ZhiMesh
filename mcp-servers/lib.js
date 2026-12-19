// lib —— 三个领域 mock server 的共享工具注册库（stdio 与 Streamable HTTP 共用，CommonJS）
// 由 zhimesh-hr / zhimesh-helpdesk / zhimesh-finance 原三个 index.js 抽取而来：
// buildServer(domain) 按域新建 McpServer 并注册该域全部工具，stdio 入口与
// http-host.js 均经由本模块装配，保证两种传输暴露的工具契约完全一致。
// 错误处理哲学：所有校验失败一律作为正常工具结果返回「错误：…」开头的文本，不抛异常，
// 模型读到错误文本可自行纠正参数或向用户转述（与 ZhiMesh 内置工具 run_workflow 的 preflight 拒绝策略一致）。
// 类别/紧急度/假种等枚举参数在 zod 层宽松接收为 string，由 handler 内白名单校验，
// 这样非法值走「错误：…」文本而不是协议层校验失败。
//
// 状态语义：三个 data.json 与各写计数器均为本模块的模块级单例——stdio 模式下每进程
// 一份（与抽取前一致）；HTTP 常驻模式下整进程共享一份，即「写后立即可查」跨请求成立、
// 进程重启后重置回内置演示数据（mock 定位不变）。
const { McpServer } = require("@modelcontextprotocol/sdk/server/mcp.js");
const { z } = require("zod");

const hrData = require("./zhimesh-hr/data.json");
const helpdeskData = require("./zhimesh-helpdesk/data.json");
const financeData = require("./zhimesh-finance/data.json");

const text = (t) => ({ content: [{ type: "text", text: t }] });

// ============================================================
// zhimesh-hr —— 智聘科技人事系统
// ============================================================
const LEAVE_TYPES = ["年假", "病假", "事假"];
let leaveCounter = 0; // 请假申请进程内自增序号，从 001 起
const findHrEmployee = (name) => hrData.employees.find((e) => e.name === name);

function registerHrTools(server) {
  // 1. 按姓名/工号/职位关键字模糊查询员工花名册，可按部门过滤
  server.registerTool(
    "search_employee",
    {
      title: "查询员工",
      description: "按姓名/工号/职位关键字查询员工花名册，可按部门过滤",
      inputSchema: {
        keyword: z.string().describe("姓名、工号或职位的关键字"),
        department: z.string().optional().describe("部门名称过滤，可选"),
      },
    },
    async ({ keyword, department }) => {
      const kw = String(keyword).trim().toLowerCase();
      let list = hrData.employees.filter((e) =>
        [e.name, e.employeeId, e.title].some((v) => String(v).toLowerCase().includes(kw))
      );
      if (department && department.trim()) {
        const dep = department.trim();
        list = list.filter((e) => e.department.includes(dep) || dep.includes(e.department));
      }
      if (list.length === 0) {
        return text(`未找到与「${keyword}」匹配的员工${department ? `（部门过滤：${department}）` : ""}，请更换关键字重试。`);
      }
      const lines = list.map(
        (e) => `${e.employeeId} | ${e.name} | ${e.department} | ${e.title} | 入职 ${e.hireDate} | ${e.email} | ${e.status}`
      );
      return text(`共匹配 ${list.length} 名员工：\n` + lines.join("\n"));
    }
  );

  // 2. 全公司部门树：部门、负责人、人数
  server.registerTool(
    "get_department_tree",
    {
      title: "查询部门树",
      description: "返回全公司部门树：部门、负责人、在职人数",
      inputSchema: {},
    },
    async () => {
      const total = hrData.departments.reduce((s, d) => s + d.headcount, 0);
      const lines = hrData.departments.map(
        (d, i) => `${i === hrData.departments.length - 1 ? "└─" : "├─"} ${d.name} | 负责人：${d.manager} | ${d.headcount} 人`
      );
      return text(`${hrData.company}部门树（在职共 ${total} 人）\n` + lines.join("\n"));
    }
  );

  // 3. 查询员工各假种额度：年假/病假/事假的总额、已用、剩余
  server.registerTool(
    "get_leave_balance",
    {
      title: "查询请假额度",
      description: "查询指定员工各假种（年假/病假/事假）的总额、已用、剩余天数",
      inputSchema: {
        employee_name: z.string().describe("员工姓名"),
      },
    },
    async ({ employee_name }) => {
      const emp = findHrEmployee(employee_name);
      if (!emp) return text(`错误：未找到员工「${employee_name}」，请确认姓名（可先用 search_employee 查询）。`);
      const bal = hrData.leaveBalances[employee_name];
      const lines = Object.entries(bal).map(
        ([t, v]) => `- ${t}：总额 ${v.total} 天，已用 ${v.used} 天，剩余 ${v.total - v.used} 天`
      );
      return text(`${emp.name}（${emp.employeeId}，${emp.department}，${emp.status}）请假额度：\n` + lines.join("\n"));
    }
  );

  // 4. 考勤异常记录，可按员工/月份过滤，都空返回全部
  server.registerTool(
    "list_attendance_anomalies",
    {
      title: "查询考勤异常",
      description: "查询考勤异常记录（类型：迟到/早退/缺卡/旷工），可按员工姓名与月份（YYYY-MM）过滤，不传参数返回全部",
      inputSchema: {
        employee_name: z.string().optional().describe("员工姓名过滤，可选"),
        month: z.string().optional().describe("月份过滤，格式 YYYY-MM，可选"),
      },
    },
    async ({ employee_name, month }) => {
      let list = hrData.attendanceAnomalies;
      if (employee_name && employee_name.trim()) list = list.filter((a) => a.employeeName === employee_name.trim());
      if (month && month.trim()) list = list.filter((a) => a.date.startsWith(month.trim()));
      if (list.length === 0) {
        return text(`未找到符合条件的考勤异常记录${employee_name ? `（员工：${employee_name}）` : ""}${month ? `（月份：${month}）` : ""}。`);
      }
      const lines = list.map((a) => `${a.date} | ${a.employeeName} | ${a.type} | ${a.note}`);
      return text(`共 ${list.length} 条考勤异常：\n` + lines.join("\n"));
    }
  );

  // 5. 提交请假申请（写操作）：单号 LV-YYYYMMDD-NNN，NNN 为进程内自增
  server.registerTool(
    "submit_leave_request",
    {
      title: "提交请假申请",
      description: "为员工提交请假申请。假种支持 年假/病假/事假；天数不能超过该假种剩余额度。校验失败返回「错误：…」说明文本。",
      inputSchema: {
        employee_name: z.string().describe("员工姓名"),
        leave_type: z.string().describe("假种，合法值：年假 | 病假 | 事假"),
        start_date: z.string().describe("开始日期，格式 YYYY-MM-DD"),
        days: z.number().describe("请假天数，正整数"),
        reason: z.string().describe("请假事由"),
      },
    },
    async ({ employee_name, leave_type, start_date, days, reason }) => {
      const emp = findHrEmployee(employee_name);
      if (!emp) return text(`错误：未找到员工「${employee_name}」，请确认姓名（可先用 search_employee 查询）。`);
      if (emp.status !== "在职") {
        return text(`错误：员工 ${emp.name}（${emp.employeeId}）状态为${emp.status}，无法提交请假申请。`);
      }
      if (!LEAVE_TYPES.includes(leave_type)) {
        return text(`错误：假种「${leave_type}」不合法，仅支持：${LEAVE_TYPES.join("、")}。`);
      }
      if (!/^\d{4}-\d{2}-\d{2}$/.test(start_date)) {
        return text(`错误：开始日期「${start_date}」格式不合法，应为 YYYY-MM-DD。`);
      }
      if (!Number.isInteger(days) || days <= 0) {
        return text(`错误：请假天数必须为正整数，当前为 ${days}。`);
      }
      const bal = hrData.leaveBalances[employee_name][leave_type];
      const remaining = bal.total - bal.used;
      if (days > remaining) {
        return text(
          `错误：申请 ${days} 天${leave_type}超出剩余额度，${emp.name}的${leave_type}总额 ${bal.total} 天、已用 ${bal.used} 天、剩余 ${remaining} 天，请调整天数或改约 HR 线下处理。`
        );
      }
      bal.used += days; // 进程内即时扣减额度
      leaveCounter += 1;
      const sn = `LV-${hrData.today.replace(/-/g, "")}-${String(leaveCounter).padStart(3, "0")}`;
      return text(
        [
          "请假申请已提交。",
          `申请单号：${sn}`,
          `申请人：${emp.name}（${emp.employeeId}，${emp.department}）`,
          `假种：${leave_type}`,
          `开始日期：${start_date}`,
          `天数：${days} 天`,
          `事由：${reason}`,
          `提交后${leave_type}剩余：${bal.total - bal.used} 天`,
        ].join("\n")
      );
    }
  );
}

// ============================================================
// zhimesh-helpdesk —— 智聘科技 IT 服务台
// ============================================================
const CATEGORIES = ["VPN", "账号", "硬件", "软件", "网络", "邮箱"];
const URGENCIES = ["普通", "紧急", "危急"];
const TICKET_STATUSES = ["待处理", "处理中", "已解决", "已关闭"];
let ticketCounter = 0; // 新建工单进程内自增序号，从 001 起

function registerHelpdeskTools(server) {
  // 1. 工单查询，可按状态与关键字过滤
  server.registerTool(
    "search_tickets",
    {
      title: "查询工单",
      description: "查询 IT 服务台工单列表，可按状态与关键字（编号/标题/类别/报告人）过滤，不传参数返回全部",
      inputSchema: {
        status: z.string().optional().describe(`状态过滤，合法值：${TICKET_STATUSES.join(" | ")}，可选`),
        keyword: z.string().optional().describe("关键字，匹配工单编号/标题/类别/报告人，可选"),
      },
    },
    async ({ status, keyword }) => {
      let list = helpdeskData.tickets;
      if (status && status.trim()) {
        if (!TICKET_STATUSES.includes(status.trim())) {
          return text(`错误：状态「${status}」不合法，仅支持：${TICKET_STATUSES.join("、")}。`);
        }
        list = list.filter((t) => t.status === status.trim());
      }
      if (keyword && keyword.trim()) {
        const kw = keyword.trim().toLowerCase();
        list = list.filter((t) =>
          [t.id, t.title, t.category, t.reporter].some((v) => String(v).toLowerCase().includes(kw))
        );
      }
      if (list.length === 0) {
        return text(`未找到符合条件的工单${status ? `（状态：${status}）` : ""}${keyword ? `（关键字：${keyword}）` : ""}。`);
      }
      const lines = list.map(
        (t) => `${t.id} | ${t.title} | ${t.category} | ${t.urgency} | ${t.status} | 报告人：${t.reporter} | 创建时间：${t.createdAt}`
      );
      return text(`共 ${list.length} 张工单：\n` + lines.join("\n"));
    }
  );

  // 2. 新建工单（写操作）：工单号 TK-YYYYMMDD-NNN，NNN 为进程内自增
  server.registerTool(
    "create_ticket",
    {
      title: "新建工单",
      description: "向 IT 服务台提交新工单。类别支持 VPN/账号/硬件/软件/网络/邮箱；紧急度支持 普通/紧急/危急；报告人必须是账号表中的员工。校验失败返回「错误：…」说明文本。",
      inputSchema: {
        title: z.string().describe("工单标题，简明描述问题"),
        category: z.string().describe(`类别，合法值：${CATEGORIES.join(" | ")}`),
        urgency: z.string().describe(`紧急度，合法值：${URGENCIES.join(" | ")}`),
        description: z.string().describe("问题详细描述"),
        reporter: z.string().describe("报告人姓名（须为在职账号表中员工）"),
      },
    },
    async ({ title, category, urgency, description, reporter }) => {
      if (!title || !String(title).trim()) return text("错误：工单标题（title）不能为空。");
      if (!description || !String(description).trim()) return text("错误：问题描述（description）不能为空。");
      if (!CATEGORIES.includes(category)) {
        return text(`错误：类别「${category}」不合法，仅支持：${CATEGORIES.join("、")}。`);
      }
      if (!URGENCIES.includes(urgency)) {
        return text(`错误：紧急度「${urgency}」不合法，仅支持：${URGENCIES.join("、")}。`);
      }
      const account = helpdeskData.accounts.find((a) => a.employeeName === reporter);
      if (!account) {
        return text(`错误：报告人「${reporter}」不在账号表中，请确认员工姓名（可先用 get_account_status 查询）。`);
      }
      if (account.account !== "正常") {
        return text(`错误：报告人「${reporter}」（${account.employeeId}）的域账号状态为「${account.account}」，无法作为工单报告人提交。`);
      }
      ticketCounter += 1;
      const id = `TK-${helpdeskData.today.replace(/-/g, "")}-${String(ticketCounter).padStart(3, "0")}`;
      // 新工单写回内存列表：同一进程内（同一轮对话）create 后 search 立即可查
      // 注意：stdio 模式下后端每次聊天请求都会重新拉起进程，跨轮不保留；HTTP 常驻模式下
      // 进程不重启则一直保留（mock 定位，docs/guides/mcp-servers.zh-CN.md 已注明）
      helpdeskData.tickets.push({
        id,
        title,
        category,
        urgency,
        status: "待处理",
        reporter: account.employeeName,
        createdAt: `${helpdeskData.today} 09:00`,
      });
      return text(
        [
          "工单已创建。",
          `工单号：${id}`,
          `标题：${title}`,
          `类别：${category}｜紧急度：${urgency}`,
          `报告人：${account.employeeName}（${account.employeeId}）`,
          `问题描述：${description}`,
          "状态：待处理（IT 服务台将在工作时间响应）",
        ].join("\n")
      );
    }
  );

  // 3. 查询员工账号/VPN/邮箱状态与密码过期天数
  server.registerTool(
    "get_account_status",
    {
      title: "查询账号状态",
      description: "查询指定员工的域账号、VPN、企业邮箱状态以及密码过期剩余天数",
      inputSchema: {
        employee_name: z.string().describe("员工姓名"),
      },
    },
    async ({ employee_name }) => {
      const a = helpdeskData.accounts.find((x) => x.employeeName === employee_name);
      if (!a) {
        return text(`错误：未找到员工「${employee_name}」的账号信息，请确认姓名（可先用 search_employee 查询花名册）。`);
      }
      return text(
        [
          `${a.employeeName}（${a.employeeId}）账号状态：`,
          `- 域账号：${a.account}`,
          `- VPN：${a.vpn}`,
          `- 企业邮箱：${a.email}`,
          `- 密码：${a.passwordExpiresInDays} 天后过期${a.passwordExpiresInDays <= 7 ? "（即将过期，请尽快修改）" : ""}`,
        ].join("\n")
      );
    }
  );

  // 4. 可申请软件清单
  server.registerTool(
    "get_software_catalog",
    {
      title: "查询软件目录",
      description: "返回公司可申请安装的软件清单：名称、类别、是否需审批、说明",
      inputSchema: {},
    },
    async () => {
      const lines = helpdeskData.softwareCatalog.map(
        (s) => `${s.name} | ${s.category} | ${s.approvalRequired ? "需审批" : "免审批"} | ${s.note}`
      );
      return text(`可申请软件清单（共 ${helpdeskData.softwareCatalog.length} 项）：\n` + lines.join("\n"));
    }
  );
}

// ============================================================
// zhimesh-finance —— 智聘科技财务报销
// ============================================================
const EXPENSE_STATUSES = ["待审批", "已报销", "已驳回"];
const CATEGORY_LIMITS = { 差旅住宿: 500, 差旅交通: 2000, 出差餐补: 100, 办公用品: 1000, 培训费: 5000 };
const EXPENSE_CATEGORIES = Object.keys(CATEGORY_LIMITS);
const DATE_MIN = "2026-01-01"; // 可报销费用日期下限，上限为 financeData.today
let expenseCounter = 0; // 新报销单进程内自增序号，从 001 起
const fmt = (n) => `¥${Number(n).toFixed(2)}`; // 金额统一 ¥ + 两位小数，不加千位分隔符
const findFinanceEmployee = (name) => financeData.employees.find((e) => e.name === name);

function registerFinanceTools(server) {
  // 1. 报销单查询，可按状态与报销人过滤，都空返回全部
  server.registerTool(
    "search_expense_reports",
    {
      title: "查询报销单",
      description: "查询员工费用报销单列表，可按状态与报销人姓名过滤，不传参数返回全部",
      inputSchema: {
        status: z.string().optional().describe(`状态过滤，合法值：${EXPENSE_STATUSES.join(" | ")}，可选`),
        employee_name: z.string().optional().describe("报销人姓名过滤，可选"),
      },
    },
    async ({ status, employee_name }) => {
      let list = financeData.expenseReports;
      if (status && status.trim()) {
        if (!EXPENSE_STATUSES.includes(status.trim())) {
          return text(`错误：状态「${status}」不合法，仅支持：${EXPENSE_STATUSES.join("、")}。`);
        }
        list = list.filter((r) => r.status === status.trim());
      }
      if (employee_name && employee_name.trim()) {
        list = list.filter((r) => r.employeeName === employee_name.trim());
      }
      if (list.length === 0) {
        return text(`未找到符合条件的报销单${status ? `（状态：${status}）` : ""}${employee_name ? `（报销人：${employee_name}）` : ""}。`);
      }
      const lines = list.map(
        (r) => `${r.id} | ${r.employeeName} | ${r.category} | ${fmt(r.amount)} | 发票${r.invoiceCount}张 | ${r.status} | ${r.submittedDate} | ${r.note}`
      );
      return text(`共 ${list.length} 条报销单：\n` + lines.join("\n"));
    }
  );

  // 2. 提交报销单（写操作）：单号 EX-YYYYMMDD-NNN，NNN 为进程内自增
  server.registerTool(
    "submit_expense_report",
    {
      title: "提交报销单",
      description: `为员工提交费用报销单。类别支持 ${EXPENSE_CATEGORIES.join("/")}，各类别单笔上限：差旅住宿 ¥500、差旅交通 ¥2000、出差餐补 ¥100、办公用品 ¥1000、培训费 ¥5000；报销人必须是在册在职员工；费用日期须在 ${DATE_MIN} 至 ${financeData.today} 之间；至少附 1 张发票。校验失败返回「错误：…」说明文本。`,
      inputSchema: {
        employee_name: z.string().describe("报销人姓名（须为在册在职员工）"),
        category: z.string().describe(`费用类别，合法值：${EXPENSE_CATEGORIES.join(" | ")}`),
        amount: z.number().describe("报销金额（元），须大于 0 且不超过类别单笔上限"),
        expense_date: z.string().describe(`费用日期，格式 YYYY-MM-DD，须在 ${DATE_MIN} 至 ${financeData.today} 之间`),
        description: z.string().describe("费用事由说明"),
        invoice_count: z.number().describe("发票张数，至少 1"),
      },
    },
    async ({ employee_name, category, amount, expense_date, description, invoice_count }) => {
      // 校验顺序固定：在册 → 在职 → 类别 → 日期 → 金额 → 发票，先命中先返回
      const emp = findFinanceEmployee(employee_name);
      if (!emp) return text(`错误：未找到员工「${employee_name}」，请确认员工姓名。`);
      if (emp.status !== "在职") {
        return text(`错误：员工 ${emp.name}（${emp.employeeId}）状态为${emp.status}，无法提交报销，请联系 HR 线下处理。`);
      }
      if (!EXPENSE_CATEGORIES.includes(category)) {
        return text(`错误：类别「${category}」不合法，仅支持：${EXPENSE_CATEGORIES.join("、")}。`);
      }
      if (!/^\d{4}-\d{2}-\d{2}$/.test(expense_date)) {
        return text(`错误：费用日期「${expense_date}」格式不合法，应为 YYYY-MM-DD。`);
      }
      if (expense_date < DATE_MIN || expense_date > financeData.today) {
        return text(`错误：费用日期 ${expense_date} 超出可报销范围（${DATE_MIN} 至 ${financeData.today}），请核对后重试。`);
      }
      if (!(typeof amount === "number" && amount > 0)) {
        return text(`错误：报销金额必须大于 0，当前为 ${amount}。`);
      }
      const limit = CATEGORY_LIMITS[category];
      if (amount > limit) {
        return text(`错误：${category}报销金额 ${fmt(amount)} 超出类别单笔上限 ${fmt(limit)}，如需特批请走线下流程。`);
      }
      if (!(Number.isInteger(invoice_count) && invoice_count >= 1)) {
        return text(`错误：报销需附发票，至少 1 张，当前为 ${invoice_count} 张。`);
      }
      expenseCounter += 1;
      const id = `EX-${financeData.today.replace(/-/g, "")}-${String(expenseCounter).padStart(3, "0")}`;
      // 新报销单写回内存列表：同一进程内（同一轮对话）submit 后 search 立即可查
      // 注意：stdio 模式下后端每次聊天请求都会重新拉起进程，跨轮不保留；HTTP 常驻模式下
      // 进程不重启则一直保留（mock 定位，docs/guides/mcp-servers.zh-CN.md 已注明）
      financeData.expenseReports.push({
        id,
        employeeName: emp.name,
        category,
        amount,
        invoiceCount: invoice_count,
        status: "待审批",
        submittedDate: financeData.today,
        note: description,
      });
      return text(
        [
          "报销单已提交。",
          `单号：${id}`,
          `报销人：${emp.name}（${emp.employeeId}，${emp.status}）`,
          `类别：${category}`,
          `金额：${fmt(amount)}`,
          `费用日期：${expense_date}`,
          `发票：${invoice_count} 张`,
          `事由：${description}`,
          "状态：待审批（财务将在 3 个工作日内审批）",
        ].join("\n")
      );
    }
  );

  // 3. 部门季度预算查询：总额/已用/剩余，不传部门返回全部
  server.registerTool(
    "get_budget_balance",
    {
      title: "查询部门预算",
      description: `查询各部门 ${financeData.quarter} 预算的总额、已用与剩余，不传部门返回全部`,
      inputSchema: {
        department: z.string().optional().describe("部门名称过滤，可选"),
      },
    },
    async ({ department }) => {
      let list = financeData.budgets;
      if (department && department.trim()) {
        list = list.filter((b) => b.department === department.trim());
        if (list.length === 0) {
          return text(`错误：未找到部门「${department}」的预算信息，合法部门：${financeData.budgets.map((b) => b.department).join("、")}。`);
        }
      }
      const lines = list.map(
        (b) => `${b.department} | 总额 ${fmt(b.total)} | 已用 ${fmt(b.used)} | 剩余 ${fmt(b.total - b.used)}`
      );
      return text(`${financeData.company}${financeData.quarter}部门预算（共 ${list.length} 个部门）：\n` + lines.join("\n"));
    }
  );

  // 4. 员工 2026 年度报销汇总：总单数、总金额、待审批金额 + 最近 3 单简表
  server.registerTool(
    "get_reimbursement_summary",
    {
      title: "查询个人报销汇总",
      description: "查询指定员工 2026 年度报销汇总：总单数、总金额、待审批金额，以及最近 3 单简表",
      inputSchema: {
        employee_name: z.string().describe("员工姓名"),
      },
    },
    async ({ employee_name }) => {
      const emp = findFinanceEmployee(employee_name);
      if (!emp) return text(`错误：未找到员工「${employee_name}」，请确认员工姓名。`);
      const list = financeData.expenseReports.filter((r) => r.employeeName === employee_name);
      if (list.length === 0) {
        return text(`${emp.name}（${emp.employeeId}，${emp.status}）2026 年度暂无报销单。`);
      }
      const totalAmount = list.reduce((s, r) => s + r.amount, 0);
      const pendingAmount = list
        .filter((r) => r.status === "待审批")
        .reduce((s, r) => s + r.amount, 0);
      const recent = [...list].sort((a, b) => (a.submittedDate < b.submittedDate ? 1 : -1)).slice(0, 3);
      const lines = recent.map(
        (r) => `${r.id} | ${r.category} | ${fmt(r.amount)} | 发票${r.invoiceCount}张 | ${r.status} | ${r.submittedDate}`
      );
      return text(
        [
          `${emp.name}（${emp.employeeId}，${emp.status}）2026 年度报销汇总：`,
          `- 总单数：${list.length} 单`,
          `- 总金额：${fmt(totalAmount)}`,
          `- 待审批金额：${fmt(pendingAmount)}`,
          `最近 ${recent.length} 单：`,
          ...lines,
        ].join("\n")
      );
    }
  );
}

// 域注册表：key 与 http-host.js 的端点路径（/hr /helpdesk /finance）一致
const DOMAINS = {
  hr: { name: "zhimesh-hr", register: registerHrTools },
  helpdesk: { name: "zhimesh-helpdesk", register: registerHelpdeskTools },
  finance: { name: "zhimesh-finance", register: registerFinanceTools },
};

// 按域新建 McpServer 并注册该域全部工具（每次调用都是全新实例，可安全用于
// 无状态 HTTP 模式的「每请求一实例」装配；域内可变数据仍为模块级共享，见文件头）
function buildServer(domain) {
  const spec = DOMAINS[domain];
  if (!spec) {
    throw new Error(`未知 MCP 域「${domain}」，合法值：${Object.keys(DOMAINS).join("、")}`);
  }
  const server = new McpServer({ name: spec.name, version: "1.0.0" });
  spec.register(server);
  return server;
}

module.exports = { buildServer };
