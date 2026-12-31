# U1：前端视觉与交互深度重塑（阶段一：用户端 `user-web`）

> 按用户确认采用分阶段交付：**阶段一彻底完成用户端 `user-web` 并通过实拍验收后停止**，经用户确认后再启动阶段二管理端 `admin-web`。

## 1. 背景与当前核心问题

结合代码全量排查，改造前 `user-web` 虽经历三轮样式修补，但仍存在以下造成“粗糙、AI 味重、不美观”的问题：

1. **视觉系统缺乏质感与辨识度**：冷灰底 `#f7f8fa` + 通用企业蓝 `#2f5d8a` + 平铺 1px 细框卡片，层次单一；`index.html` 残留旧 AI 设计注释。
2. **壳层与信息架构冗余**：侧边栏底部存在两处重复的「设置」入口（`AppSidebar` 列表行 + `SiderAccountBar` 齿轮钮）；知识库与工作流侧栏同时堆叠「新建对话」+「新建库/工作流」+ 底部管理按钮。
3. **关键界面空缺与粗糙细节**：
   - 聊天页已登录空会话完全空白（样式中残留三套互相覆写的 `.chat-onboarding` 死代码）；桌面顶栏只有孤立灰色小字；输入框使用全角空格 `U+3000` 硬顶占位符；引用证据按钮（`AnswerEvidenceActions`）被拉成 264px 宽白框而内部只有两个字。
   - 知识库管理弹窗的「取消」按钮错误绑定 `:disabled="inputStatus"`（空标题无法点取消）；卡片图标硬编码亮色色板导致暗色模式刺眼。
   - 知识库详情页 `KnowledgeBaseDetail.vue` 停留在原始 `p-4` + 叠 `NCard` + 弹窗嵌套 `NCard`（`NModal preset="card"` 内再包 `NCard`）。
   - 登录弹窗表单缺标签、验证码高度错位；创建角色弹窗残留 `creator-kicker` 与默认 `NList bordered`；Markdown 沿用 GitHub 冷色底与 `text-black` 冲突；工作流节点色/边线硬编码旧蓝色 `#2f5d8a`；团队管理、绘图、画廊页与主壳层质感不统一。

## 2. 范围与非目标

### 本阶段范围（`user-web/`）
- **视觉体系重塑**（按用户确认的主题色彩方向，采用「纯净纯白 + 极简黑白灰高级感」—— *Crisp Alabaster & Architectural Monochrome Ink*）：
  - **浅色主题**：纯白主画布 `#FFFFFF`、微灰工作流画布 `#FAFAFB`、极淡中性灰侧边栏 `#F7F7F8`、纯白卡片与输入框 `#FFFFFF`、克制中性细描边 `#E6E6E9` / `#D4D4D8`、高对比建筑墨色 `#18181B`（主按钮、激活态、焦点环与纯单色品牌 Logo `zhimesh-logo.svg`）、柔和中性灰激活底 `#EFEFF1`。
  - **深色主题（纯石墨黑曜石）**：`#0F0F11` 主画布、`#0C0C0E` 工作流画布、`#141417` 侧边栏、`#18181B` 卡片与弹层、`#27272C` 细描边、`#FAFAFA` 亮墨主色与 `#26262B` 激活底。
  - **语义色克制原则**：彩色仅保留给真实状态（成功绿 `#15803D`/`#4ADE80`、警示琥珀 `#B45309`/`#FBBF24`、危险红 `#DC2626`/`#F87171` 与代码语法高亮）。
- **核心文件与实施顺序**：
  1. 清理 `user-web/index.html` 残留注释并统一首屏加载器配色；升级 `user-web/src/assets/zhimesh-logo.svg` 为纯黑曜石几何单色徽标；重构 `user-web/src/hooks/useTheme.ts`、`user-web/src/styles/global.less`、`user-web/src/styles/lib/github-markdown.less`、`user-web/src/styles/lib/highlight.less`（建立单源语义令牌、浏览器滚动条/选区/焦点环与排版体系）。
  2. 重构统一壳层与导航：`AppSidebar.vue`、`SiderAccountBar.vue`、聊天/知识库/工作流三个分区侧栏（消除重复设置入口与多按钮堆叠，收口为语境化的清晰侧栏）。
  3. 深度打磨登录与聊天主工作区：`Login.vue`、`LoginTip.vue`、`chat/index.vue`（补齐有真实角色上下文与起手引导的空会话舞台、清除三套死样式）、`chat/components/Header/pc.vue`（增加角色状态与快速配置入口）、`InputEditor.vue`、`InputToolbar.vue`、`LLMSelector.vue`、`Message/index.vue`、`Message/Text.vue`、`Message/style.less`、`AnswerEvidenceActions.vue`、`ToolSteps.vue`、`SuspensionCard.vue`、`EditConv.vue`、`CreateConv.vue`。
  4. 全面统一知识库与团队管理：`knowledge-base/index.vue`、`knowledge-base/Header/pc.vue`、`knowledge-base-manage/index.vue`（修取消按钮 bug、改用单色石墨徽标色板与规范图标）、`knowledge-base-manage/KnowledgeBaseDetail.vue`（彻底重写页面与弹窗布局，消除嵌套卡片）、`team-manage/index.vue`。
  5. 统一工作流、MCP、绘图、画廊及全局弹窗：`workflow/index.vue`、`workflow/Header/pc.vue`、`workflow/WorkflowDefine.vue`（画布采用 `--zhimesh-canvas-bg` 拉开节点层次）、`workflow/WfDefineSiderbar.vue`、`workflow/WfDefineRightPanel.vue`、`workflow-util.ts`、`mcp/index.vue`、`mcp/McpInfoList.vue`、`mcp/UserMcpList.vue`、`draw/`、`gallery/`、`Setting/`、`PromptStore/`、`ApiKeyModal.vue`、`ApiDocPanel.vue`。
  6. 全量构建校验（`pnpm run type-check`、`pnpm run build-only`）+ 本地起服与无头 Chromium 真实多页面（桌面 + 移动、亮色 + 暗色）截图审查 + 独立 Finish Review + 沉淀与新主题同步的 [DESIGN.md](../DESIGN.md) 与 `.impeccable/design.json`。

### 非目标
- 本阶段**不修改 `admin-web/`**（留待阶段一验收确认后开启阶段二 `U2`）。
- 不修改后端接口、数据库结构、Pinia store 契约或路由协议。
- 不引入需要外网下载的付费字体或外链图片资源。

## 3. 停止点（Stopping Point）

**阶段一停止点**：`user-web` 全部改造与纯白/极简黑白灰主题切换完成、`vue-tsc` 与 `vite build` 零错误、无头浏览器实拍所有 12 张关键视图确认无布局错位/对比度/溢出缺陷、完成 `DESIGN.md` 与 `.impeccable/design.json` 同步后，**停止并向用户汇报阶段一最终效果与截图，待用户确认后再启动阶段二 `admin-web`**。

## 4. 可观察验收项

- [x] `user-web/index.html` 无设计合同注释残留；首屏加载器、品牌徽标 `zhimesh-logo.svg`、Naive UI 覆盖表与全部页面统一至纯白/纯黑曜石极简黑白灰主题，零旧暖石/蓝绿色残留。
- [x] `pnpm run type-check` 与 `pnpm run build-only` 均通过，零 TypeScript/构建报错（含自托管 `@fontsource/inter`、`@fontsource/jetbrains-mono` 与 116 个本地打包 Iconify 图标）。
- [x] 聊天页：空会话展示真实角色上下文与可点击引导提示词；对话流排版舒适，代码块与行内代码采用清透中性灰底与 1px 细边框；证据按钮紧凑优雅；`ToolSteps`、`SuspensionCard` 与输入框交互状态完整；修复初始化会话加载竞态及空会话误弹「没有更多了」提示。
- [x] 导航与侧栏：极淡灰侧栏 `#F7F7F8` 与纯白画布 `#FFFFFF` 层次清晰；无重复「设置」按钮；聊天/知识库/工作流侧栏结构统一；移动端 390px 底部导航与输入框工具栏无裁切溢出。
- [x] 知识库管理与详情页：新建弹窗「取消」随时可用；单色石墨徽标亮/暗色对比度良好；详情页与主工作区风格完全一致且无嵌套卡片，1440px 下含「操作」列完整可见，成功/失败状态语义清晰。
- [x] MCP、工作流（画布 `#FAFAFB` + 白色浮动节点 + 单色连线）、团队管理、登录弹窗（纯黑曜石单色 Logo、带关闭按钮、规范占位符）、设置/提示词/API 文档弹窗视觉语言完全统一，修复修改密码失败误显绿色标签、移除 `authStore.token` 控制台日志泄露。
- [x] 无头浏览器实拍桌面（1440×900）与移动（390×844）共 12 张关键视图（`.impeccable/review/*.png`），浅色底 `rgb(255, 255, 255)`、深色底 `rgb(15, 15, 17)`、0 控制台错误、0 未捕获异常、全部 `overflowX: false`；[docs/DESIGN.md](../DESIGN.md) 与 `.impeccable/design.json` 已同步至最新实装令牌。

## 5. 验证记录

- 结构重塑轮（初始主题）：独立终审（`impeccable-finish-reviewer`）首轮 `disposition: fix`（7 项整改）→ 批量修复并复测后 Verdict Pass 7/7 `resolved`、无回归，`disposition: ship`。
- 主题切换轮（纯白 + 极简黑白灰高级感，含纯单色 Logo、工作流画布层次微调与残留暖色清理）：
  - `cd user-web && pnpm run type-check && pnpm run build-only` → exit code `0`（`vue-tsc --noEmit` 0 errors，`vite build` 29.70s 成功构建）。
  - 无头 Chromium（2x DPR）重新实拍 12 张视图（桌面浅/暗对话、空会话、知识库管理与详情、MCP、工作流、团队管理、登录弹窗、移动端对话与知识库管理）：浅色全部 `bodyBg: rgb(255, 255, 255)`、深色 `bodyBg: rgb(15, 15, 17)`、全部 `overflowX: false`、`CAPTURED_ERRORS_COUNT: 0`，逐张高清人工复核通过。
- 阶段一停止点已达成，未修改 `admin-web/` 或 `server/`。
