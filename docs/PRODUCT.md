# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

Knowledge workers, engineering teams, and enterprise members using an internal or self-hosted AI workspace (`user-web`), plus platform administrators governing models, knowledge bases, users, quotas, workflows, and MCP integrations (`admin-web`).

## Product Purpose

ZhiMesh (知脉) brings multi-model chat, character-scoped long-term memory, personal/team/company RAG knowledge bases (vector + BM25 + knowledge graph), visual AI workflows, MCP tool integration, and image generation into one unified platform. Success means users can work across chat, knowledge retrieval, tools, and workflows smoothly with verifiable sources and clear state, while admins can govern models, quotas, and knowledge assets reliably.

## Positioning

Unlike generic single-model chat wrappers, ZhiMesh connects character personas, tiered knowledge bases (personal/team/company), hybrid retrieval evidence (vector chunks, BM25 keywords, knowledge graph, long-term memory), MCP tool traces with human-in-the-loop approval/clarification, and visual workflow orchestration inside one traceable working mesh.

## Operating Context

- Two standalone Vue 3 + TypeScript + Naive UI + Tailwind CSS + Less web applications:
  - `user-web/`: authenticated workspace with Chat, Knowledge Base QA, Knowledge Base Management & Document Detail, Team Management, Workflow Editor & Run History, MCP Tools, Draw, Gallery, Prompt Store, and Account/Quota Settings.
  - `admin-web/`: authenticated operations console with Dashboard Console, AI Model & Platform Management, User Management, Character & Preset Management, Knowledge Base & Document Workbench, Workflow & Component Management, MCP Server Management, and System Config (Quota, Rate Limit, Storage, Audio).
- Bilingual interface (`zh-CN` primary, `en-US` supported) with light and dark modes.
- Runs behind Nginx / ArgusGate against the 2+1 backend (`core`, `knowledge`, `indexing-worker`).

## Capabilities and Constraints

- Existing API contracts, Pinia stores, Vue Router routes, i18n keys, SSE streaming handlers, Vue Flow workflow editor, and Cytoscape graph renderers must preserve full working behavior.
- Never invent fake status telemetry, fake health indicators, or fabricated commercial/usage numbers.
- No external paid services or real OSS calls in verification; builds must pass `vue-tsc` and `vite build`.

## Brand Commitments

- Brand name: 知脉（ZhiMesh）
- Brand mark: `user-web/src/assets/zhimesh-logo.svg` & `admin-web/src/assets/images/zhimesh-logo.svg` (pure architectural obsidian square `#18181B` with crisp white `#FAFAFA` geometric Z path and `#A1A1AA` mesh diagonal).
- Confirmed aesthetic direction: Crisp pure-white canvas (`#FFFFFF`) with whisper neutral mist rail (`#F7F7F8`) and architectural monochrome ink (`#18181B`), paired with pure graphite obsidian dark mode (`#0F0F11` / `#141417` / `#18181B` / `#FAFAFA`), comparable in craft bar to Notion / Linear — chromatic color reserved strictly for real semantic status states. Shared across both apps as one family with distinct density (spacious/focused in `user-web`, compact/data-dense in `admin-web`).
- Phased execution confirmed by user: Phase 1 (`user-web`) completed and user-approved; Phase 2 (`admin-web`) completed, visually verified across 13 captures, and passed independent finish review (`ship`).

## Evidence on Hand

- Live Vue 3 source trees in `user-web/` and `admin-web/`.
- Local brand logo SVG (`user-web/src/assets/zhimesh-logo.svg`) and platform icons under `user-web/src/assets/`.
- No invented marketing metrics, customer testimonials, or unverified status telemetry.

## Product Principles

- Operate-first clarity: familiar navigation, legible hierarchy, and real state always outrank decoration.
- Evidence over opacity: retrieval sources, reasoning steps, tool traces, and approval prompts remain inspectable without cluttering prose.
- Structural consistency across every route: secondary pages, detail views, empty states, and modals share the exact same design grammar as the primary chat view.
- Honest states: empty, loading, error, disabled, and dark-mode states are designed completely rather than patched after the fact.

## Accessibility & Inclusion

- WCAG AA contrast (>= 4.5:1 body/labels/placeholders, >= 3:1 large text/icons) in both light and dark themes.
- Full keyboard focus visibility (`:focus-visible`), `prefers-reduced-motion` support, and responsive mobile layouts down to 360px.
