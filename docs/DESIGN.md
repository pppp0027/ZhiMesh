---
name: ZhiMesh
description: Crisp pure-white canvas, whisper neutral mist rail, and architectural monochrome ink workspace design system for ZhiMesh (知脉).
colors:
  architectural-ink: "#18181b"
  architectural-ink-hover: "#27272a"
  architectural-ink-pressed: "#09090b"
  pure-white-on-ink: "#ffffff"
  neutral-active-soft: "#efeff1"
  neutral-active-soft-hover: "#e4e4e7"
  neutral-chip-surface: "#f4f4f5"
  neutral-chip-hover: "#e8e8ec"
  neutral-chip-text: "#27272a"
  neutral-chip-border: "#e4e4e7"
  ink-primary-text: "#111113"
  graphite-secondary: "#52525b"
  zinc-muted: "#71717a"
  zinc-placeholder: "#76767f"
  pure-white-canvas: "#ffffff"
  workflow-canvas-tint: "#fafafb"
  whisper-mist-rail: "#f7f7f8"
  pure-white-surface: "#ffffff"
  neutral-surface-low: "#f4f4f5"
  neutral-surface-active: "#ebebee"
  neutral-row-hover: "#fafafa"
  neutral-code-well: "#f8f8fa"
  neutral-hairline-border: "#e6e6e9"
  neutral-border-strong: "#d4d4d8"
  emerald-success: "#15803d"
  emerald-success-soft: "#eef7f1"
  amber-warning: "#b45309"
  amber-warning-soft: "#fef6e7"
  crimson-danger: "#dc2626"
  crimson-danger-hover: "#b91c1c"
  crimson-danger-soft: "#fef0f0"
  monochrome-ink-dark: "#fafafa"
  monochrome-ink-dark-hover: "#e4e4e7"
  monochrome-ink-dark-pressed: "#d4d4d8"
  obsidian-on-ink-dark: "#0f0f11"
  obsidian-active-soft-dark: "#26262b"
  obsidian-active-soft-hover-dark: "#303036"
  obsidian-text-dark: "#f4f4f6"
  zinc-secondary-dark: "#a1a1aa"
  zinc-muted-dark: "#8b8b95"
  zinc-placeholder-dark: "#7e7e88"
  obsidian-canvas-dark: "#0f0f11"
  obsidian-workflow-canvas-dark: "#0c0c0e"
  obsidian-rail-dark: "#141417"
  obsidian-surface-dark: "#18181b"
  obsidian-surface-low-dark: "#202024"
  obsidian-surface-active-dark: "#2a2a30"
  obsidian-code-well-dark: "#131316"
  obsidian-border-dark: "#27272c"
  obsidian-border-strong-dark: "#383840"
  emerald-success-dark: "#4ade80"
  emerald-success-soft-dark: "#14291e"
  amber-warning-dark: "#fbbf24"
  amber-warning-soft-dark: "#2b2112"
  crimson-danger-dark: "#f87171"
  crimson-danger-soft-dark: "#2f171a"
typography:
  headline:
    fontFamily: "\"Inter\", \"PingFang SC\", \"Hiragino Sans GB\", \"Noto Sans SC\", \"Microsoft YaHei\", -apple-system, BlinkMacSystemFont, sans-serif"
    fontSize: "24px"
    fontWeight: 600
    lineHeight: 1.25
    letterSpacing: "-0.02em"
    fontFeature: "\"cv02\", \"cv03\", \"cv04\", \"cv11\""
  title:
    fontFamily: "\"Inter\", \"PingFang SC\", \"Hiragino Sans GB\", \"Noto Sans SC\", \"Microsoft YaHei\", -apple-system, BlinkMacSystemFont, sans-serif"
    fontSize: "16px"
    fontWeight: 600
    lineHeight: 1.4
    letterSpacing: "-0.015em"
    fontFeature: "\"cv02\", \"cv03\", \"cv04\", \"cv11\""
  body:
    fontFamily: "\"Inter\", \"PingFang SC\", \"Hiragino Sans GB\", \"Noto Sans SC\", \"Microsoft YaHei\", -apple-system, BlinkMacSystemFont, sans-serif"
    fontSize: "14px"
    fontWeight: 400
    lineHeight: 1.6
    letterSpacing: "0em"
    fontFeature: "\"cv02\", \"cv03\", \"cv04\", \"cv11\""
  label:
    fontFamily: "\"Inter\", \"PingFang SC\", \"Hiragino Sans GB\", \"Noto Sans SC\", \"Microsoft YaHei\", -apple-system, BlinkMacSystemFont, sans-serif"
    fontSize: "12px"
    fontWeight: 500
    lineHeight: 1.4
    letterSpacing: "0em"
    fontFeature: "\"cv02\", \"cv03\", \"cv04\", \"cv11\""
  code:
    fontFamily: "\"JetBrains Mono\", \"SF Mono\", ui-monospace, SFMono-Regular, Menlo, Consolas, monospace"
    fontSize: "13px"
    fontWeight: 400
    lineHeight: 1.65
    letterSpacing: "0em"
rounded:
  tag: "6px"
  sm: "8px"
  md: "12px"
  lg: "16px"
  pill: "999px"
spacing:
  xs: "4px"
  sm: "8px"
  md: "12px"
  lg: "16px"
  xl: "20px"
  2xl: "24px"
  3xl: "36px"
components:
  button-primary:
    backgroundColor: "{colors.architectural-ink}"
    textColor: "{colors.pure-white-on-ink}"
    typography: "{typography.body}"
    rounded: "{rounded.sm}"
    height: "36px"
    padding: "0 16px"
  button-primary-hover:
    backgroundColor: "{colors.architectural-ink-hover}"
    textColor: "{colors.pure-white-on-ink}"
  button-secondary:
    backgroundColor: "{colors.pure-white-surface}"
    textColor: "{colors.ink-primary-text}"
    typography: "{typography.body}"
    rounded: "{rounded.sm}"
    height: "36px"
    padding: "0 16px"
  button-secondary-hover:
    backgroundColor: "{colors.neutral-surface-low}"
    textColor: "{colors.ink-primary-text}"
  button-accent-soft:
    backgroundColor: "{colors.neutral-active-soft}"
    textColor: "{colors.architectural-ink}"
    typography: "{typography.body}"
    rounded: "{rounded.sm}"
    height: "32px"
    padding: "0 12px"
  button-accent-soft-hover:
    backgroundColor: "{colors.neutral-active-soft-hover}"
    textColor: "{colors.architectural-ink}"
  input-default:
    backgroundColor: "{colors.pure-white-surface}"
    textColor: "{colors.ink-primary-text}"
    typography: "{typography.body}"
    rounded: "{rounded.sm}"
    height: "36px"
    padding: "0 12px"
  card-default:
    backgroundColor: "{colors.pure-white-surface}"
    textColor: "{colors.ink-primary-text}"
    rounded: "{rounded.md}"
    padding: "20px"
  nav-item-default:
    textColor: "{colors.graphite-secondary}"
    typography: "{typography.body}"
    rounded: "{rounded.sm}"
    height: "34px"
    padding: "0 10px"
  nav-item-active:
    backgroundColor: "{colors.neutral-active-soft}"
    textColor: "{colors.architectural-ink}"
    typography: "{typography.body}"
    rounded: "{rounded.sm}"
    height: "34px"
    padding: "0 10px"
  evidence-pill:
    backgroundColor: "{colors.pure-white-surface}"
    textColor: "{colors.graphite-secondary}"
    typography: "{typography.label}"
    rounded: "{rounded.pill}"
    height: "28px"
    padding: "0 11px"
  evidence-pill-hover:
    backgroundColor: "{colors.neutral-active-soft}"
    textColor: "{colors.architectural-ink}"
  composer-shell:
    backgroundColor: "{colors.pure-white-surface}"
    textColor: "{colors.ink-primary-text}"
    rounded: "{rounded.lg}"
    padding: "14px 16px 10px"
  composer-send:
    backgroundColor: "{colors.architectural-ink}"
    textColor: "{colors.pure-white-on-ink}"
    rounded: "{rounded.pill}"
    width: "34px"
    height: "34px"
---

# Design System: ZhiMesh

## Overview

**Creative North Star: "Crisp Alabaster & Architectural Monochrome Ink"**

ZhiMesh (知脉) is designed as an airy, minimalist precision instrument for knowledge work across multi-model chat, character memory, tiered RAG knowledge bases, MCP tools, and visual workflows. Taking inspiration from Notion and Linear minimalism rather than corporate-blue SaaS templates or tinted dashboards, the interface achieves quiet luxury through crisp pure-white canvases, whisper-light neutral navigation rails, architectural graphite hairlines, and jet-ink monochrome controls.

Chromatic color is deliberately withheld from navigation chrome, buttons, and branding — appearing strictly where genuine semantic meaning demands it (indexed/healthy success, approval/owner warning, failure/destructive danger, and syntax highlighting). Both light (Crisp Alabaster) and dark (Pure Graphite Obsidian) themes are authored as peer color architectures that maintain WCAG AA contrast (>= 4.5:1 across body, labels, and placeholders) while keeping long-form bilingual Chinese/English reading effortless. This system ships across both the `user-web/` workspace (Phase 1) and the higher-density `admin-web/` operations console (Phase 2).

**Key Characteristics:**
- Pure white light canvas (`#ffffff`) paired with a whisper-mist sidebar (`#f7f7f8`) and a pure graphite obsidian dark counterpart (`#0f0f11` canvas / `#141417` rail / `#18181b` surface).
- Pure Architectural Monochrome Ink (`#18181b` light / `#fafafa` dark) across primary CTAs, active navigation, focus rings, brand mark (`zhimesh-logo.svg`), and workflow connectors.
- Chromatic discipline: emerald green, amber, and crimson are reserved exclusively for real semantic states (indexing status, risk/role badges, health dots, and destructive actions).
- Self-hosted Inter and JetBrains Mono webfonts paired with native OS CJK sans fallbacks and 116 offline-bundled Iconify SVGs.
- Flat surfaces delineated by crisp `1px` neutral hairline borders (`#e6e6e9` / `#27272c`), reserving shadows for active elevation, the floating composer, and overlays.

## Colors

Crisp neutral planes establish effortless figure-ground separation, Architectural Monochrome Ink anchors every primary action and focus cue, and semantic hues speak only when status changes.

### Primary (Architectural Monochrome Accent)
- **Architectural Ink** (`#18181b` light / `#fafafa` dark; hover `#27272a` / `#e4e4e7`, pressed `#09090b` / `#d4d4d8`; foreground `#ffffff` / `#0f0f11`): Solid primary CTAs (`NButton type="primary"`), circular composer send control, active navigation labels/icons, active tabs, keyboard focus outlines, workflow edge strokes, and inline action links.
- **Neutral Active Soft** (`#efeff1` light / `#26262b` dark; hover `#e4e4e7` / `#303036`): Soft neutral fills behind active navigation items, active resource capability pills, active pagination items, and soft primary actions.
- **Neutral Chip Surface** (`#f4f4f5` light / `#232328` dark; hover `#e8e8ec` / `#2d2d34`, text `#27272a` / `#e4e4e7`, border `#e4e4e7` / `#36363e`): Secondary info buttons, inline tool/knowledge badges, and branch indicators.
- **Brand Mark (`zhimesh-logo.svg`)**: Jet obsidian rounded square (`#18181b` with `#27272c` hairline edge for dark-mode clarity), crisp white geometric `Z` path (`#fafafa`), and silver-graphite mesh cross-diagonal (`#a1a1aa`).

### Neutral Surface & Ink Ladder
- **Ink Primary Text** (`#111113` light / `#f4f4f6` dark): Primary headings, body prose, table cells, and active form values.
- **Graphite Secondary** (`#52525b` light / `#a1a1aa` dark): Secondary descriptions, inactive navigation labels, table headers, form labels, and metadata.
- **Zinc Muted & Placeholder** (`#71717a` muted and `#76767f` placeholder light / `#8b8b95` muted and `#7e7e88` placeholder dark): Timestamps, list group headings, token counters, secondary icons, and input placeholders calibrated for AA legibility.
- **Pure White Canvas** (`#ffffff` light / `#0f0f11` dark): Base application canvas (`--zhimesh-page-bg`), sticky workspace headers, and reading surface.
- **Workflow Canvas Tint** (`#fafafb` light / `#0c0c0e` dark): Subtle off-canvas well (`--zhimesh-canvas-bg`) behind Vue Flow graphs so pure-white floating nodes (`#ffffff` / `#18181b`) and the node library separate crisply.
- **Whisper Mist Rail** (`#f7f7f8` light / `#141417` dark): Left `256px` collapsible workspace sidebar (`--zhimesh-sider-bg`), visually recessed one whisper step from the reading canvas.
- **Pure White Elevated Surface** (`#ffffff` light / `#18181b` dark): Cards, inputs, modals, drawers, popovers, dropdowns, floating composer, active sidebar thread cards, and active segmented tabs.
- **Neutral Surface Low / Active / Hover** (`#f4f4f5` / `#ebebee` / `#f4f4f5` light; `#202024` / `#2a2a30` / `#232328` dark): Segmented control tracks, table headers, user message bubbles (`#f4f4f5` light / `#222226` dark), row hover (`#fafafa` / `#1c1c20`), and markdown code wells (`#f8f8fa` / `#131316`).
- **Neutral Hairline & Strong Borders** (`#e6e6e9` hairline and `#d4d4d8` strong light / `#27272c` hairline and `#383840` strong dark): `1px` structural dividers, card edges, inline code chips, and composer borders.

### Semantic (Strictly Reserved for Status)
- **Emerald Success** (`#15803d` text / `#eef7f1` surface light; `#4ade80` text / `#14291e` surface dark; dark active switch rail `#16a34a`): Indexed status pills (`已向量化`/`已图谱化`/`已建立`), configured MCP badges, healthy model status dots, successful tool steps, and strict-mode knowledge base badges.
- **Amber Warning** (`#b45309` text / `#fef6e7` surface light; `#fbbf24` text / `#2b2112` surface dark): Human approval suspension shields, medium-risk badges, team owner role tags, warning alerts, and company-tier knowledge tags.
- **Crimson Danger** (`#dc2626` text / `#fef0f0` surface light, hover `#b91c1c`; `#f87171` text / `#2f171a` surface dark, solid `#dc2626` hover `#ef4444`): Failed indexing/tool badges, destructive actions (`删除`/`退出团队`), high-risk approval badges, and unhealthy model indicators.
- **Monochrome Emblem Tones:** Five quiet architectural zinc/graphite swatches (`is-tone-0` through `is-tone-4`: `#f4f4f5`/`#18181b`, `#ececee`/`#27272a`, `#f1f2f4`/`#1e293b`, `#ededf0`/`#3f3f46`, `#e7e7eb`/`#18181b`, with dark obsidian counterparts) used deterministically on knowledge base monogram tiles and platform avatars without breaking monochrome restraint.

### Named Rules
**The Monochrome Authority Rule.** Navigation, primary CTAs, active chips, focus halos, workflow connectors, and brand marks all stay within the Pure White / Whisper Mist / Architectural Ink monochrome spectrum. Chromatic color enters the viewport solely to communicate real system state (success, warning, error, or code syntax).

**The Hairline Separation Rule.** On a pure `#ffffff` canvas (`#0f0f11` dark), cards, inputs, and panels achieve razor-sharp definition through `1px` neutral borders (`#e6e6e9` / `#27272c`), subtle `#f4f4f5` (`#202024`) secondary wells, and `#fafafb` (`#0c0c0e`) graph canvas tinting — never muddy tinted page washes or heavy drop shadows.

## Typography

**Body Font:** `"Inter"` (self-hosted via `@fontsource/inter` weights 400, 500, 600) with CJK-first native fallbacks `"PingFang SC"`, `"Hiragino Sans GB"`, `"Noto Sans SC"`, `"Microsoft YaHei"`, `-apple-system`, `BlinkMacSystemFont`, `sans-serif`.
**Mono Font:** `"JetBrains Mono"` (self-hosted via `@fontsource/jetbrains-mono` weights 400, 500, 600) with `"SF Mono"`, `ui-monospace`, `SFMono-Regular`, `Menlo`, `Consolas`, `monospace`.

**Character:** Crisp Latin geometry from Inter paired with native OS CJK rendering produces calm, razor-sharp bilingual typography with zero FOUC in offline/intranet deployments. Authority comes from tight negative tracking on `600`-weight headings, crisp ink contrast (`#111113` on `#ffffff`), and generous line height on long-form prose.

### Hierarchy
- **Headline** (`600`, `24px` page titles / `22px` empty-stage welcome heading, `1.25`–`1.3` line-height, `-0.02em` tracking): Workspace management headers (`.zhimesh-page-title`, `.kb-title`) and character welcome stage headings; scales to `20px` on mobile (`<= 640px` / `<= 767px`).
- **Title** (`600`, `16px` card/modal/drawer headers, `15px` card titles, `14.5px` sticky header titles, `1.35`–`1.4` line-height, `-0.015em` tracking): Modal titles, drawer headers, card headers, and sticky workspace headers.
- **Body** (`400`, `14px` base UI at `1.6` line-height; `14.5px` chat prose and composer textarea at `1.72` / `1.65` line-height; `13.5px` sidebar rows, buttons, table cells, and dropdown options): Primary workspace reading and operational copy, constrained to ~780px measure in conversation threads.
- **Label** (`500`, `12px`–`13px`, `1.4`–`1.5` line-height): Form labels (`13px`), table column headers (`12px`–`12.5px`), sidebar section dividers, date groupings, tags, tooltips, and status chips.
- **Code & Metrics** (`400`/`600`, `13px` fenced code blocks at `1.65` line-height, `12.5px` inline code chips, `11.5px`–`12px` token/duration telemetry and document counts): Code fences, tool arguments, token usage, latency durations, and KPI counts.

### Named Rules
**The Zero-CDN Offline Craft Rule.** Bundle Inter and JetBrains Mono weights `400`, `500`, and `600` locally via `@fontsource/*` alongside 116 offline-bundled Iconify SVG icons (`src/plugins/icons.ts`); never depend on Google Fonts or external icon CDNs.

**The Tabular Precision Rule.** Keep `font-variant-numeric: tabular-nums` and Inter alternates (`"cv02", "cv03", "cv04", "cv11"`) active on `body`, and render token counts, latencies, tool names, and document/chunk metrics in JetBrains Mono so numbers align cleanly without visual jitter.

## Layout

ZhiMesh uses a persistent dual-plane desktop shell: a collapsible `256px` whisper-mist sidebar on the left (`#f7f7f8` light / `#141417` dark) separated by a `1px` hairline border (`#e6e6e9` / `#27272c`) from the pure `#ffffff` (`#0f0f11` dark) primary workspace canvas. Sticky workspace headers (`52px` desktop height, `54px` mobile height) sit flush on the canvas with a clean bottom hairline.

Two content widths govern desktop rhythm:
- **Conversation & QA Reading Surface:** Centered `min(828px, 100%)` wrapper with `24px` horizontal gutters (`~780px` effective reading measure) shared by both message threads and the floating composer so avatars, prose, and composer edges align vertically.
- **Management & Catalog Workspaces:** Centered `1120px` max-width page shell (`.zhimesh-page`, `.kb-page`, `.mcp-page-main`) with `36px 40px 56px` desktop padding (`20px 16px 40px` on mobile) and responsive 3 -> 2 -> 1 card grids (`16px` gap, collapsing at `1024px` and `640px`).

At the mobile breakpoint (`<= 767px`, driven by VueUse `breakpointsTailwind.smaller('md')`), the sidebar converts into a slide-over drawer in Chat/QA/Workflow routes and a fixed bottom 4-tab bar (`64px + env(safe-area-inset-bottom)`) on management routes. Mobile inputs enforce `16px` font-size to prevent iOS Safari auto-zoom, interactive targets expand to `40px`–`44px`, and safe-area insets protect headers and composers.

Route transitions use subtle GPU-composited swaps (`180ms` opacity + `200ms` `4px` upward settle with `cubic-bezier(0.22, 1, 0.36, 1)`), message entries settle in `220ms` (`cubic-bezier(0.16, 1, 0.3, 1)`), and `@media (prefers-reduced-motion: reduce)` disables all route, list, spinner, and loader animations.

*Phase 2 (`admin-web/`):* The shipped operations console uses the identical Crisp Alabaster & Pure Graphite Obsidian token set with a collapsible `228px` whisper-mist rail, `52px` flush top bar (deduplicated breadcrumbs, `/` & `⌘K` page-jump search, theme toggle), `1320px` fluid data workspace, compact `11px 12px` dense table cells, and single-card unified filter/table panels.

### Named Rules
**The Reading Measure Rule.** Keep conversational threads and composers locked to the same centered `min(828px, 100%)` container (`780px` inner measure) so prose stays scannable and user input aligns cleanly with message margins.

## Elevation & Depth

Surfaces are flat by default and establish hierarchy through pure-white vs whisper-mist planes plus `1px` neutral hairlines rather than drop shadows. Pure neutral shadows (`rgba(9, 9, 11, ...)` in light mode, deep black anchors in dark mode) appear strictly in three tiers: subtle selection/hover whispers, the anchored floating composer, and floating overlays.

### Shadow Vocabulary
- **Whisper Light** (`--zhimesh-shadow-light` / `--zhimesh-shadow-soft`): `0 1px 2px rgba(9, 9, 11, 0.04), 0 1px 3px rgba(9, 9, 11, 0.03)` light; `0 1px 3px rgba(0, 0, 0, 0.36)` dark. Used on active sidebar thread cards, active segmented tabs, interactive suspension cards, workflow nodes, and hover elevation on catalog cards (`.kb-card`, `.mcp-card`).
- **Composer Anchor** (`--zhimesh-shadow-input`): `0 2px 10px rgba(9, 9, 11, 0.04), 0 1px 2px rgba(9, 9, 11, 0.03)` light; `0 4px 16px rgba(0, 0, 0, 0.40)` dark. Reserved for the floating chat and knowledge QA composer shell.
- **Floating Overlay** (`--zhimesh-shadow-float` / `--zhimesh-shadow`): `0 12px 32px rgba(9, 9, 11, 0.09), 0 2px 6px rgba(9, 9, 11, 0.04)` light; `0 16px 40px rgba(0, 0, 0, 0.58), 0 2px 8px rgba(0, 0, 0, 0.32)` dark. Used on modals, dialogs, drawers, popovers, dropdown/select menus, tooltips, messages, and notifications.
- **Focus Ring** (`--zhimesh-focus-ring`): `0 0 0 3px rgba(24, 24, 27, 0.14)` light; `0 0 0 3px rgba(250, 250, 250, 0.20)` dark for focused inputs and the composer (`:focus-within`); keyboard `:focus-visible` uses a `2px solid var(--zhimesh-primary)` outline with `2px` offset.
- **Backdrop Scrim** (`--zhimesh-mask`): `rgba(9, 9, 11, 0.40)` light; `rgba(0, 0, 0, 0.64)` dark behind modals and drawers.

### Named Rules
**The Flat-By-Default Rule.** Standard cards, tables, alerts, and workspace panels carry `box-shadow: none` at rest; structure comes from `1px solid var(--zhimesh-border)` hairlines and crisp tonal wells (`#f4f4f5` / `#202024`).

## Shapes

Form language is organized around three canonical radius steps (`--zhimesh-radius-sm: 8px`, `--zhimesh-radius-md: 12px`, `--zhimesh-radius-lg: 16px`) supplemented by compact `6px` tags/inline badges and `999px` capsule pills for evidence citations, footnote chips, scrollbars, and the circular send control.

- **Small Controls (`8px`):** Buttons (`tiny`–`medium`; `10px` on `large`), inputs, selects, pagination items, navigation rows, tooltips, and close icon buttons.
- **Cards & Menus (`12px`):** Cards, data-table containers, dropdown/select menus, popovers, alerts, notifications, code blocks, reasoning collapses, and tool/suspension cards.
- **Overlays & Composer (`16px`):** Floating chat/QA composer (`14px` on mobile), modals, dialogs, and drawer inner corners (`16px` on the open edge, `0` flush against viewport edges).
- **Tags & Capsules (`6px` / `999px`):** Status tags, inline code chips, and count chips use `6px`; inline evidence pills, source-host chips, footnote badges, and circular send buttons use `999px`.
- **Conversational Asymmetry:** User messages sit inside a crisp neutral bubble (`#f4f4f5` light / `#222226` dark) with an asymmetric tail corner (`14px 14px 4px 14px`) and `1px` hairline border, while assistant replies render borderless directly on the pure white (`#0f0f11` dark) reading canvas.

### Named Rules
**The Three-Tier Radius Rule.** Keep controls at `8px`, cards and popovers at `12px`, and modals or composers at `16px`; reserve full capsules (`999px`) strictly for inline citation/source pills, circular send buttons, and scrollbars.

## Components

Every component is tactile, restrained, and border-defined, using `150ms ease` state transitions and shared `--zhimesh-*` custom properties synced with Naive UI `GlobalThemeOverrides` (`useTheme.ts`).

### Buttons
Quiet, precise controls where monochrome contrast separates primary intent from secondary utility.
- **Shape:** Gently rounded rectangle (`8px` radius for `tiny` `28px`, `small` `32px`, `medium` `36px`; `10px` for `large` `40px`; `font-weight: 500`, `13.5px` medium).
- **Primary (Solid CTA):** Architectural Ink background (`#18181b` light / `#fafafa` dark) with high-contrast foreground (`#ffffff` / `#0f0f11`), `0 16px` horizontal padding; hovers to `#27272a` / `#e4e4e7`.
- **Secondary / Default:** Pure surface (`#ffffff` / `#18181b`) with `1px solid var(--zhimesh-border)` and primary text; hovers to `--zhimesh-hover` with `--zhimesh-border-strong`.
- **Soft Neutral (`secondary` primary/info):** Soft active neutral fill (`#efeff1` or `#f4f4f5` light / `#26262b` or `#232328` dark) with crisp dark-ink text (`#18181b` / `#fafafa`), borderless; hovers to `#e4e4e7` / `#303036`.
- **Text / Ghost & Destructive:** Text and ghost primary buttons use Architectural Ink (`#18181b` / `#fafafa`); solid destructive buttons use Crimson Danger (`#dc2626`) with `#ffffff` text; soft destructive buttons use `#fef0f0` / `#dc2626` (`#2f171a` / `#f87171` dark).

### Chips & Evidence Pills
Low-noise interactive chips that attach tools, context, and verifiable retrieval sources without dominating prose.
- **Evidence Citation Pills (`AnswerEvidenceActions`):** Capsule pills (`999px` radius, `28px` height, `0 11px` padding) with `--zhimesh-surface` background, `1px solid var(--zhimesh-border)`, monochrome ink icon, and graphite label; hover shifts to `--zhimesh-primary-soft` fill and `--zhimesh-primary` border/text.
- **Composer Resource Pills (`InputToolbar`):** Borderless `32px`-tall `6px`-radius inline triggers (`0 11px` padding) with transparent rest state and `--zhimesh-hover` hover; active state adopts `--zhimesh-primary-soft` (`#efeff1` / `#26262b`) background, `--zhimesh-primary` label, and a compact tabular count badge (`16px` height, `6px` radius).
- **Segmented Filter Chips:** Grouped inside a `--zhimesh-surface-2` (`#f4f4f5` / `#202024`) pill rail (`3px` padding, `1px solid var(--zhimesh-border)`) where the selected segment elevates onto `--zhimesh-surface` with `--zhimesh-shadow-light`.

### Cards / Containers
Crisp architectural cards defined by clean hairlines on pure white or pure obsidian canvases.
- **Corner Style:** `12px` radius (`--zhimesh-radius-md`).
- **Background:** `--zhimesh-surface` (`#ffffff` light / `#18181b` dark) with `1px solid var(--zhimesh-border)`.
- **Shadow Strategy:** `box-shadow: none` at rest; interactive catalog cards (`.kb-card`, `.mcp-card`) shift border to `--zhimesh-border-strong` with `--zhimesh-shadow-light` on hover. Creation cards use `1.5px dashed var(--zhimesh-border-strong)` on transparent fill, shifting to `--zhimesh-primary` and `--zhimesh-primary-soft` on hover.
- **Internal Padding:** `20px` desktop (`16px` mobile), with footer metadata divided by a `1px solid var(--zhimesh-border)` rule.

### Inputs / Fields
Crisp single-stroke fields tuned for calm scanning and unmistakable monochrome keyboard focus.
- **Style:** `8px` radius, `36px` medium height (`32px` small, `40px` large; `16px` font-size on mobile to block zoom), `--zhimesh-surface` fill, `1px solid var(--zhimesh-border)`, and `--zhimesh-primary` text caret.
- **Focus:** Border shifts to `1px solid var(--zhimesh-primary)` accompanied by a subtle `3px` neutral focus halo (`--zhimesh-focus-ring`).
- **Disabled:** Surface drops to `--zhimesh-surface-2` with muted border and `not-allowed` cursor.

### Navigation
One calm whisper-mist rail that eliminates duplicate settings chrome.
- **Desktop Rail (`256px` collapsible):** `--zhimesh-sider-bg` (`#f7f7f8` / `#141417`) background with `1px` right hairline border; structured vertically into a `52px` brand bar (`26px` monochrome `zhimesh-logo.svg` + wordmark + collapse button), one full-width `36px` context-aware action button (`.sidebar-new-chat-btn`), 4-item primary workspace nav (`34px` rows, `8px` radius, active item in `--zhimesh-primary-soft` / `--zhimesh-primary`), active workspace scroll list (active row in `--zhimesh-surface` + `--zhimesh-shadow-light`), prompt store utility row, and a single unified `SiderAccountBar` footer (account/settings trigger + light/dark toggle).
- **Mobile (`<= 767px`):** Management views dock the 4 primary items into a fixed bottom bar (`64px + safe-area-inset-bottom`, `4` equal columns, `52px` vertical icon+label items); conversation views collapse the rail into a slide-over drawer.

### Tactile Composer
The focal interactive surface at the bottom of Chat and Knowledge Base QA threads.
- **Shell:** Elevated `--zhimesh-surface` container (`16px` radius desktop, `14px` mobile), `1px solid var(--zhimesh-border-strong)`, `--zhimesh-shadow-input`, `14px 16px 10px` padding; `:focus-within` shifts border to `--zhimesh-primary` and adds the `3px` `--zhimesh-focus-ring`.
- **Internal Structure:** Borderless auto-sizing textarea (`min-height: 44px`, `14.5px` / `1.65` line-height) above a `1px solid var(--zhimesh-border)` divider holding left-aligned resource/search pills, right-aligned `LLMSelector` (with `6px` semantic health dot), and a `34px` (`38px` mobile) circular Architectural Ink send button (`opacity: 0.35` when disabled).

### Tool Traces, Reasoning & Human-in-the-Loop Suspension Cards
Structured operational disclosure cards embedded directly above assistant prose.
- **Tool Steps (`ToolSteps`):** Compact `26px`-tall `8px`-radius toggle summary pill (`--zhimesh-surface`, `1px` border) with animated chevron, live running status in `--zhimesh-primary`, and always-visible `999px` source-host pills when fetch tools run. Expanding reveals a `12px`-radius panel of monospace tool invocations separated by hairline dividers with semantic status icons (`is-ok`, `is-wait`, `is-fail`).
- **Suspension Card (`SuspensionCard`):** `12px`-radius card (`14px 16px` padding, max-width `760px`) for `ASK_USER` clarifications (monochrome ink emblem, rounded option buttons) and `APPROVAL` / `MCP_APPROVAL` gates (amber shield emblem, monospace tool badge, risk pill, Architectural Ink Approve + soft Crimson Reject actions). Active interactive cards highlight with a `1px solid var(--zhimesh-primary)` border and `--zhimesh-shadow-light`; historical/resolved cards drop to a neutral resting border.
- **Code Blocks & Boot Loader:** Markdown code blocks wrap a `--zhimesh-surface-2` header bar (language label + copy button) and a `--zhimesh-code-bg` (`#f8f8fa` / `#131316`) monospace body inside a `12px`-radius `1px`-bordered frame; inline code renders in `#f4f4f5` (`#202024` dark) with a `1px` hairline border. Initial page boot (`index.html`) displays a `56x20px` three-node pure-white & architectural-ink connected mesh loader matching both light and dark OS preferences.

## Do's and Don'ts

### Do:
- **Do** drive every color, surface, border, and shadow from the `--zhimesh-*` CSS custom properties and `useTheme.ts` theme overrides so light and dark themes stay synchronized automatically.
- **Do** keep navigation chrome, primary CTAs, active chips, focus rings, and brand emblems in pure monochrome ink (`#18181b` light / `#fafafa` dark), reserving emerald/amber/crimson strictly for genuine semantic status cues.
- **Do** keep conversation threads and composers aligned inside the centered `min(828px, 100%)` container (`780px` reading measure) and management pages inside the `1120px` shell.
- **Do** pair Inter and JetBrains Mono from local `@fontsource/*` packages with bundled local Iconify SVGs (`ri:*` primary, `carbon:*` domain/workflow) and native CJK fallbacks so the workspace renders cleanly offline.
- **Do** preserve `16px` minimum input font size, `40px`–`44px` touch targets, safe-area insets on `<= 767px` viewports, and full `prefers-reduced-motion: reduce` fallbacks.
- **Do** render retrieval evidence, reasoning collapses, tool traces, and human-in-the-loop suspension cards with real backend state and quiet hairline framing alongside prose.

### Don't:
- **Don't** introduce colored brand gradients, teal/blue primary CTA fills, tinted beige/blue page washes, or frosted glassmorphism blur layers.
- **Don't** place resting drop shadows on cards, tables, or standard panels; reserve `--zhimesh-shadow-float` for true overlays and `--zhimesh-shadow-input` for the floating composer.
- **Don't** add marketing hero kickers, decorative eyebrow tags, fake telemetry badges, or duplicate sidebar account/settings buttons to operational surfaces.
- **Don't** use raw Tailwind palette utilities (`bg-white`, `text-gray-500`, `border-gray-200`, `text-red-400`), legacy `--zhimesh-glass*` aliases, or un-scoped `outline: none` on `:focus-visible` in new components or Phase 2 (`admin-web/`) work.
- **Don't** hardcode external CDN URLs for fonts or icons, or mix raw Unicode glyph icons into buttons and navigation items.
