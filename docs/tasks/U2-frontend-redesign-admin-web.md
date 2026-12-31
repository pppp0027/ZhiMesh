# U2：前端视觉与交互深度重塑（阶段二：管理端 `admin-web`）

> 继阶段一 `user-web` 通过实拍与纯白/极简黑白灰主题验收后，本阶段将同一套设计系统（[DESIGN.md](../DESIGN.md)）落地到管理端 `admin-web/`，并同步修复排查出的真实功能、安全与响应式缺陷。

## 1. 背景与当前核心问题

结合全量源码审计，当前 `admin-web/` 存在以下体验粗糙与功能缺陷：

1. **视觉与 `user-web` 割裂，AI 味与旧模板感重**：
   - `admin-web/index.html` 残留设计合同注释（`THESIS / OWN-WORLD / seed key`）与旧蓝绿加载动画；品牌 Logo（`zhimesh-logo.svg`）仍为旧蓝绿 `#17324D / #16877D`。
   - 仍使用旧冷灰底 `#F5F6F8` + 企业蓝 `#2F5D8A` + 沉重深蓝黑侧边栏 `#16222E` + 蓝渐变头像，与用户端刚定稿的「纯白 `#FFFFFF` + 极淡灰侧栏 `#F7F7F8` + 极简黑白灰 `#18181B`」完全割裂。
   - 缺少自托管 Inter / JetBrains Mono 字体；缺少亮/暗主题切换入口（尽管 `designSettingStore.darkTheme` 已实现）。
   - 全局样式粗糙：所有非 default `NTag` 被强行注入圆点伪元素；固定操作列 hover 时保持白色导致行高亮断层；非交互 `NCard` 全局 hover 变框色。
2. **壳层与控制台缺陷**：
   - `SidebarFoot` 硬编码虚假绿色 `运行中` 状态胶囊（未连接任何健康检查接口）；顶栏与侧栏底部重复显示蓝渐变首字母头像。
   - 移动端抽屉内 `<Logo :collapsed="collapsed" />` 误传 `true`，导致侧边抽屉打开时品牌标题消失。
   - 控制台 `console.vue` 右侧 `配置链路` 卡片为纯静态 AI 概念文案（用户入口/知识上下文/执行能力），无实际可操作价值。
3. **真实业务功能与安全 Bug**：
   - `AliyunOssConfig.vue`：`access_key_secret` 明文输入、`console.log` 直接向控制台打印完整密钥、先发请求再判校验错误、用 2 秒 `setTimeout` 假控制 `loading`。
   - `mcp/index.vue`：编辑弹窗内两个参数表的列头错位（表 1 `presetParams` 有 7 列头却只有 5 列体；表 2 `customizedParamDefinitions` 有 4 列头却有 6 列体，`cliArg`/`cliPrefix` 列头放错了表）。
   - `workflow/wf-component/index.vue`：`confirmEditForm` 提交成功或校验失败时不重置 `formBtnLoading`，按钮永久转圈卡死。
   - `ai-model/index.vue`：`useForm` 缺失 `schemas`，导致筛选栏渲染出空白区块和孤立的搜索/重置按钮（后端 `AiModelSearchReq` 实际支持 `platform`、`type`、`isEnable`）。
   - `user/index.vue`：弹窗密码框明文显示、新建未清空密码、编辑带入原密码字段。
   - `conversation/index.vue`：描述表单项错误绑定 `path="password"`。
   - `system/quota/ImageGenerateSetting.vue`：`watch` 误加 `once: true`，导致异步加载配额后表单永远显示 `0`；各配额/限流/存储子表单均存在先调接口再判校验、缺少 `loading` 防重、`Asr/Tts` 存在 `:disable` 拼写错与重复 `push` 模型选项；三个设置主页面的 `n-grid span="6/18"` 在移动端严重挤压。
   - `KnowledgeWorkbench.vue`：上传图标使用 Unicode 箭头 `↑`；`.step-index`/`.upload-icon` 硬编码白色文字在暗色模式下与 `#FAFAFA` 主色撞色；`GraphDetail.vue` Cytoscape 未按主题配色导致暗色不可读。

## 2. 范围、拟修改文件与实施顺序

### 本阶段范围（仅 `admin-web/` 及配套文档）
- **视觉体系对齐**：100% 沿用 [DESIGN.md](../DESIGN.md) 的「纯净纯白 `#FFFFFF` + 极淡灰侧栏 `#F7F7F8` + 建筑墨黑 `#18181B`」与「纯石墨黑曜石暗色 `#0F0F11` / `#141417` / `#18181B` / `#FAFAFA`」，同时针对管理端采用更高信息密度的表格、筛选行与双栏设置布局。
- **拟修改文件与实施顺序**：
  1. **基础令牌、字体与品牌资产**：安装离线自托管 `@fontsource/inter` & `@fontsource/jetbrains-mono`（`admin-web/package.json`、`main.ts`）；更新 `admin-web/index.html`（去设计注释、同步黑白极简加载器）与 `admin-web/src/assets/images/zhimesh-logo.svg`（同步单色黑曜石 Logo）；重写 `admin-web/src/theme/zhimeshPalette.ts`、`admin-web/src/settings/designSetting.ts`、`admin-web/src/settings/projectSetting.ts`、`admin-web/src/App.vue`、`admin-web/src/plugins/naiveDiscreteApi.ts`、`admin-web/src/styles/index.less`（修复固定列 hover、去全局标签强加圆点、去非交互卡片 hover、全量切换极简纯白/黑曜石令牌）。
  2. **壳层与导航**：`admin-web/src/layout/index.vue`（修移动端抽屉 Logo 隐藏 bug、细描边与内容宽度整理）、`layout/components/Logo/index.vue`、`layout/components/Menu/index.vue`（浅灰侧栏选中态与指示条适配）、`layout/components/SidebarFoot/index.vue`（移除虚假「运行中」胶囊、改为干净账号条）、`layout/components/Header/index.vue`（新增亮/暗主题切换钮、移除冗余蓝渐变头像、精炼面包屑与搜索栏）。
  3. **登录页与控制台首页**：`admin-web/src/views/login/index.vue`（双栏极简高质感登录页，支持亮/暗自适应）、`admin-web/src/views/dashboard/console/console.vue`（移除静态 AI 概念占位「配置链路」，替换为可直达核心管理页的「快捷管理入口」，打磨真实指标卡与 Token/图像用量对比面板）、`FluxTrend.vue` / `VisitAmount.vue`（同步单色图表示例色）。
  4. **核心业务列表页与 Bug 修复**：
     - `views/ai-model/index.vue`（补齐 `platform` / `type` / `isEnable` 真实筛选 `schemas`，统一状态标签与同步状态栏样式）、`views/ai-model/platform.vue`。
     - `views/mcp/index.vue`（修复两个参数表错位列头与 `colspan`，打磨表格内边距与弹窗排版）。
     - `views/workflow/wf-component/index.vue`（修复 `formBtnLoading` 永久卡死，清理斜体 `text-gray-400` 提示）、`views/workflow/index.vue`。
     - `views/user/index.vue`（密码框密文显示、新建/编辑重置密码状态）、`views/conversation/index.vue`（修正 `path` 与清理调试日志）、`views/conversation/preset-conv/PresetConv.vue`。
     - `views/knowledge-base/index.vue`、`KnowledgeWorkbench.vue`（替换 Unicode `↑` 为标准图标、修复暗色白字撞色）、`GraphDetail.vue`（Cytoscape 亮/暗主题适配）、`EmbeddingDetail.vue`。
     - `views/system/storage/`（`AliyunOssConfig.vue` 密文输入 + 删密钥 `console.log` + 修校验与 loading、`LocalConfig.vue`、`index.vue`）、`views/system/quota/`（修复 `ImageGenerateSetting` `once: true` 与全套表单校验/loading/响应式）、`views/system/ratelimit/`、`views/system/audio/`（`Asr.vue` / `Tts.vue` 修 `:disabled`、校验中断、模型选项去重）、`views/exception/403.vue` / `404.vue` / `500.vue`、`components/Table/src/Table.vue`。
  5. **构建、实拍与终审**：执行 `cd admin-web && pnpm run build` 验证零构建错误；编写无头 Chromium 截屏脚本覆盖桌面浅色/深色与移动端关键管理路由（登录、控制台、模型列表、模型平台、知识库管理、MCP 服务、工作流组件、用户管理、系统存储/配额等）；人工高清逐张核验 + 独立 `impeccable-finish-reviewer` 终审 + 同步更新 `DESIGN.md` 与本验收文档。

### 非目标
- 不修改 `server/` 后端代码、接口路径或数据库结构。
- 不改动已验收的 `user-web/` 功能逻辑。
- 不引入任何虚假的运行状态指示灯、虚假图表曲线或外链 CDN 字体/资源。

## 3. 停止点（Stopping Point）

**阶段二停止点**：`admin-web` 全部改造与 Bug 修复完成、生产构建通过、无头浏览器实拍全套桌面（浅/暗）+ 移动端关键路由零报错且通过独立 Finish Review 后，停止并向用户汇报阶段二结果与截图；待用户确认后整理分逻辑提交。

## 4. 可观察验收项

- [x] `admin-web/index.html` 无设计合同注释残留；首屏加载器与 `zhimesh-logo.svg` 与 `user-web` 保持一致的纯白/黑曜石极简单色风格；Inter 与 JetBrains Mono 本地自托管生效。
- [x] 管理端浅色模式采用纯白画布 `#FFFFFF` + 极淡灰侧栏 `#F7F7F8` + 墨黑主色 `#18181B`；顶栏提供可工作的亮/暗主题切换钮，深色模式完整切换至 `#0F0F11` / `#141417` / `#18181B` / `#FAFAFA`，无白字撞白底或不可读区域。
- [x] `SidebarFoot` 移除虚假「运行中」状态胶囊且在桌面侧栏与移动端抽屉稳定吸底；移动端抽屉打开时 `<Logo>` 标题完整显示；表格固定操作列 hover 与整行高亮完全对齐；面包屑去重且 `route.dashboard` 统一为「主控台」。
- [x] 控制台首页 `console.vue` 展示真实统计指标与资源消耗，右侧为可跳转真实管理路由的快捷入口（无静态 AI 概念占位块）。
- [x] 修复全部真实缺陷：`AliyunOssConfig` 密文输入且零密钥日志泄露；`mcp/index.vue` 两张参数表列头与单元格 1:1 对齐；`wf-component/index.vue` 提交后 loading 正常结束；`ai-model/index.vue` 筛选表单支持平台/类型/启用状态真实查询且单行筛选隐藏无效收起钮；`user/index.vue` 密码密文且新建/编辑重置；`ImageGenerateSetting` 移除 `once: true`、`Asr/Tts` 修复选项重复与校验阻断；`KnowledgeWorkbench` 无 Unicode 箭头图标且暗色可读；登录页「打开用户端」替换为 `ArrowForwardOutline` 矢量图标；系统配置页移动端不挤压。
- [x] `cd admin-web && pnpm run build` 退出码 `0`；无头 Chromium（2x DPR）实拍桌面浅/暗与移动端关键视图 0 控制台错误、0 未捕获异常、`overflowX: false`；独立 Finish Review 判定 `ship`。

## 5. 验证记录

- **生产构建**：`cd admin-web && pnpm run build` → 退出码 `0`（耗时 23s，本地自托管打包 `@fontsource/inter@6.0.1` 与 `@fontsource/jetbrains-mono@6.0.1`，生成 `dist/app.config.js`）。
- **无头 Chromium（2x DPR）实拍验证**：使用 Mock `/api/admin/**` 服务承载 `admin-web/dist/`，共实拍 13 个关键视图并保存在 `.impeccable/review/admin-*.png`：
  - 桌面浅色（1440×900）：`admin-login.png`、`admin-console.png`、`admin-models.png`、`admin-kb.png`、`admin-mcp.png`、`admin-mcp-modal.png`、`admin-users.png`、`admin-storage.png`（全部 `overflowX: false`，`bodyBg: rgb(255, 255, 255)`）。
  - 桌面深色（1440×900）：`admin-console-dark.png`、`admin-models-dark.png`（全部 `overflowX: false`，`bodyBg: rgb(15, 15, 17)`）。
  - 移动端（390×844）：`admin-mobile.png`、`admin-mobile-drawer.png`、`admin-mobile-storage.png`（全部 `overflowX: false`，`scrollWidth: 390`）。
  - 控制台错误与未捕获异常：`CAPTURED_ERRORS_COUNT: 0`。
- **次级路由说明**：`workflow/list`、`workflow/component`、`character/list`、`system/quota`、`system/ratelimit`、`system/audio` 与 `exception/{403,404,500}` 已完成源码改造、Bug 修复并通过 `pnpm run build` 打包验证，上述 13 张实拍图覆盖核心代表路由。
- **独立终审（`impeccable-finish-reviewer`）**：首轮审出 6 项材料级修正（表面合同 `seed` 声明、1440px 四张数据表列宽裁切、侧栏与移动抽屉底栏吸底、单行筛选无效 `收起 ^` 按钮、表头/搜索框 AA 对比度校准、登录页 Unicode 箭头/面包屑重复/`Dashboard` 中英混排）；全部修正并重编重拍后复核通过，最终判定 `disposition: ship`（零回归）。
