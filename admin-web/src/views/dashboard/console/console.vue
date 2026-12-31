<template>
  <div class="console">
    <header class="zhimesh-page-head">
      <div>
        <h1>控制台概览</h1>
        <p>查看平台实时用户规模、知识资产、角色统计与周期资源消耗。</p>
      </div>
      <div class="zhimesh-page-head-actions">
        <n-button size="small" :loading="loading" @click="loadStatistics">
          <template #icon>
            <n-icon><RefreshOutline /></n-icon>
          </template>
          刷新数据
        </n-button>
        <n-button size="small" type="primary" @click="router.push({ name: 'AiModelList' })">
          接入新模型
        </n-button>
      </div>
    </header>

    <n-alert v-if="loadError" class="console-error" type="error" :title="loadError" />

    <!-- 四项真实核心统计指标（克制平权网格，等宽对齐） -->
    <section class="metric-grid" aria-label="系统概览">
      <article class="metric">
        <div class="metric-head">
          <span class="metric-label">可用用户</span>
          <span class="metric-icon"><n-icon size="15"><PeopleOutline /></n-icon></span>
        </div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="88" height="32" />
          <CountTo v-else :startVal="0" :endVal="userStatistic.totalNormal" />
        </div>
        <div class="metric-delta">
          <span :class="userStatistic.todayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(userStatistic.todayCreated) }}
          </span>
          <span>今日新增</span>
          <template v-if="userStatistic.todayActivated">
            <span class="delta-sep">·</span>
            <span>激活 {{ formatCount(userStatistic.todayActivated) }}</span>
          </template>
        </div>
      </article>

      <article class="metric">
        <div class="metric-head">
          <span class="metric-label">知识库</span>
          <span class="metric-icon"><n-icon size="15"><LibraryOutline /></n-icon></span>
        </div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="88" height="32" />
          <CountTo v-else :startVal="0" :endVal="kbStatistic.kbTotal" />
        </div>
        <div class="metric-delta">
          <span :class="kbStatistic.kbTodayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(kbStatistic.kbTodayCreated) }}
          </span>
          <span>今日新增</span>
        </div>
      </article>

      <article class="metric">
        <div class="metric-head">
          <span class="metric-label">知识点文档</span>
          <span class="metric-icon"><n-icon size="15"><DocumentTextOutline /></n-icon></span>
        </div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="88" height="32" />
          <CountTo v-else :startVal="0" :endVal="kbStatistic.itemTotal" />
        </div>
        <div class="metric-delta">
          <span :class="kbStatistic.itemTodayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(kbStatistic.itemTodayCreated) }}
          </span>
          <span>今日新增</span>
        </div>
      </article>

      <article class="metric">
        <div class="metric-head">
          <span class="metric-label">对话角色</span>
          <span class="metric-icon"><n-icon size="15"><SparklesOutline /></n-icon></span>
        </div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="88" height="32" />
          <CountTo v-else :startVal="0" :endVal="characterStatistic.total" />
        </div>
        <div class="metric-delta">
          <span :class="characterStatistic.todayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(characterStatistic.todayCreated) }}
          </span>
          <span>今日新增</span>
        </div>
      </article>
    </section>

    <section class="dash-cols">
      <!-- 周期资源消耗（真实统计，无趋势序列不造假） -->
      <div class="panel" aria-label="资源消耗">
        <div class="panel-head">
          <div>
            <h2>资源消耗</h2>
            <div class="panel-sub">当前计费周期内的实际 Token 与图像调用量</div>
          </div>
          <div class="chart-legend">
            <span><i class="legend-today"></i>今日</span>
            <span><i class="legend-month"></i>本月</span>
          </div>
        </div>
        <div class="usage-body">
          <div class="usage-group">
            <div class="usage-name">
              <span class="usage-mark"><n-icon size="16"><PulseOutline /></n-icon></span>
              <div>
                <strong>Token 消耗</strong>
                <small>对话、知识问答与工作流模型调用</small>
              </div>
              <span v-if="!loading" class="usage-share">{{ tokenShareText }}</span>
            </div>
            <div class="usage-bars">
              <div class="usage-bar-row">
                <span class="usage-bar-label">今日</span>
                <div class="usage-track">
                  <i
                    class="usage-fill is-today"
                    :style="{ width: loading ? '0%' : tokenTodayWidth }"
                  ></i>
                </div>
                <b v-if="!loading">{{ formatCount(tokenCostStatistic.todayTokenCost) }}</b>
                <n-skeleton v-else text :width="48" />
              </div>
              <div class="usage-bar-row">
                <span class="usage-bar-label">本月</span>
                <div class="usage-track">
                  <i class="usage-fill is-month" :style="{ width: loading ? '0%' : '100%' }"></i>
                </div>
                <b v-if="!loading">{{ formatCount(tokenCostStatistic.monthTokenCost) }}</b>
                <n-skeleton v-else text :width="48" />
              </div>
            </div>
          </div>

          <div class="usage-group">
            <div class="usage-name">
              <span class="usage-mark"><n-icon size="16"><ImageOutline /></n-icon></span>
              <div>
                <strong>图像生成</strong>
                <small>文生图与图像编辑调用次数</small>
              </div>
              <span v-if="!loading" class="usage-share">{{ imageShareText }}</span>
            </div>
            <div class="usage-bars">
              <div class="usage-bar-row">
                <span class="usage-bar-label">今日</span>
                <div class="usage-track">
                  <i
                    class="usage-fill is-today"
                    :style="{ width: loading ? '0%' : imageTodayWidth }"
                  ></i>
                </div>
                <b v-if="!loading">{{ formatCount(imageCostStatistic.todayCost) }}</b>
                <n-skeleton v-else text :width="48" />
              </div>
              <div class="usage-bar-row">
                <span class="usage-bar-label">本月</span>
                <div class="usage-track">
                  <i class="usage-fill is-month" :style="{ width: loading ? '0%' : '100%' }"></i>
                </div>
                <b v-if="!loading">{{ formatCount(imageCostStatistic.monthCost) }}</b>
                <n-skeleton v-else text :width="48" />
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 快捷治理入口（直达真实业务路由，替代静态概念占位块） -->
      <div class="panel" aria-label="快捷管理入口">
        <div class="panel-head">
          <div>
            <h2>快捷管理</h2>
            <div class="panel-sub">直达高频平台治理与系统配置页面</div>
          </div>
        </div>
        <nav class="quick-links" aria-label="常用管理页面">
          <button
            v-for="item in quickEntries"
            :key="item.routeName"
            type="button"
            class="quick-link-row"
            @click="router.push({ name: item.routeName })"
          >
            <span class="quick-link-icon">
              <n-icon size="15"><component :is="item.icon" /></n-icon>
            </span>
            <span class="quick-link-copy">
              <strong>{{ item.title }}</strong>
              <small>{{ item.desc }}</small>
            </span>
            <n-icon size="14" class="quick-link-arrow"><ChevronForwardOutline /></n-icon>
          </button>
        </nav>
      </div>
    </section>
  </div>
</template>

<script lang="ts" setup>
  import { computed, onMounted, ref } from 'vue'
  import { useRouter } from 'vue-router'
  import {
    ChevronForwardOutline,
    CloudOutline,
    DocumentTextOutline,
    ExtensionPuzzleOutline,
    HardwareChipOutline,
    ImageOutline,
    LibraryOutline,
    PeopleOutline,
    PulseOutline,
    RefreshOutline,
    SettingsOutline,
    SparklesOutline,
  } from '@vicons/ionicons5'
  import { getStatistic } from '@/api/dashboard/console'
  import { CountTo } from '@/components/CountTo/index'

  interface UserStatistic {
    todayCreated: number
    todayActivated: number
    totalNormal: number
  }

  interface KbStatistic {
    kbTodayCreated: number
    itemTodayCreated: number
    kbTotal: number
    itemTotal: number
  }

  interface TokenCostStatistic {
    todayTokenCost: number
    monthTokenCost: number
  }

  interface ImageCostStatistic {
    todayCost: number
    monthCost: number
  }

  interface CharacterStatistic {
    todayCreated: number
    total: number
  }

  const quickEntries = [
    {
      routeName: 'AiModelList',
      title: '模型列表',
      desc: '接入模型、启停控制与 OpenRouter 同步',
      icon: HardwareChipOutline,
    },
    {
      routeName: 'AiModelPlatform',
      title: '模型平台',
      desc: '渠道地址、API Key 与协议兼容配置',
      icon: CloudOutline,
    },
    {
      routeName: 'KnowledgeBaseList',
      title: '知识库与工作台',
      desc: '管理归属权限、文档向量与图谱索引',
      icon: LibraryOutline,
    },
    {
      routeName: 'McpServers',
      title: 'MCP 工具服务',
      desc: '配置 SSE / Streamable HTTP 外部工具',
      icon: ExtensionPuzzleOutline,
    },
    {
      routeName: 'UserList',
      title: '用户与配额',
      desc: '账号冻结/激活及个人用量额度调整',
      icon: PeopleOutline,
    },
    {
      routeName: 'TokenQuota',
      title: '全局配额与限流',
      desc: '调整日/月 Token、请求与图像默认上限',
      icon: SettingsOutline,
    },
  ]

  const loading = ref(true)
  const loadError = ref('')
  const userStatistic = ref<UserStatistic>({ todayCreated: 0, todayActivated: 0, totalNormal: 0 })
  const kbStatistic = ref<KbStatistic>({
    kbTodayCreated: 0,
    itemTodayCreated: 0,
    kbTotal: 0,
    itemTotal: 0,
  })
  const tokenCostStatistic = ref<TokenCostStatistic>({ todayTokenCost: 0, monthTokenCost: 0 })
  const imageCostStatistic = ref<ImageCostStatistic>({ todayCost: 0, monthCost: 0 })
  const characterStatistic = ref<CharacterStatistic>({ todayCreated: 0, total: 0 })

  async function loadStatistics() {
    loading.value = true
    loadError.value = ''
    try {
      const { data: resp } = await getStatistic()
      userStatistic.value = resp.userStatistic
      kbStatistic.value = resp.kbStatistic
      tokenCostStatistic.value = resp.tokenCostStatistic
      imageCostStatistic.value = resp.imageCostStatistic
      characterStatistic.value = resp.characterStatistic
    } catch (error) {
      console.error('load dashboard statistics failed', error)
      loadError.value = '统计数据暂时不可用，请稍后重试。'
    } finally {
      loading.value = false
    }
  }

  const router = useRouter()

  function barWidth(today: number, month: number) {
    if (!month) return today ? '100%' : '0%'
    return `${Math.min(100, Math.max(today ? 2 : 0, (today / month) * 100))}%`
  }

  function formatShare(today: number, month: number) {
    if (!month) return today ? '今日占比 100%' : '本月暂无消耗'
    const pct = Math.min(100, Math.round((today / month) * 100))
    return `今日占本月 ${pct}%`
  }

  const tokenTodayWidth = computed(() =>
    barWidth(tokenCostStatistic.value.todayTokenCost, tokenCostStatistic.value.monthTokenCost)
  )
  const imageTodayWidth = computed(() =>
    barWidth(imageCostStatistic.value.todayCost, imageCostStatistic.value.monthCost)
  )
  const tokenShareText = computed(() =>
    formatShare(tokenCostStatistic.value.todayTokenCost, tokenCostStatistic.value.monthTokenCost)
  )
  const imageShareText = computed(() =>
    formatShare(imageCostStatistic.value.todayCost, imageCostStatistic.value.monthCost)
  )

  function formatCount(value: number) {
    return Number(value || 0).toLocaleString('en-US')
  }

  onMounted(loadStatistics)
</script>

<style lang="less" scoped>
  .console {
    padding-bottom: 12px;
  }

  .console-error {
    margin: -6px 0 18px;
    border-radius: 12px;
  }

  /* 四指标网格：克制平权、清晰留白、等宽数字 */
  .metric-grid {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
    margin-bottom: 24px;
  }

  .metric {
    padding: 18px 20px;
    border: 1px solid var(--zhimesh-border);
    border-radius: 12px;
    background: var(--zhimesh-surface);
  }

  .metric-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 10px;
  }

  .metric-label {
    color: var(--zhimesh-text-2);
    font-size: 13px;
    font-weight: 500;
  }

  .metric-icon {
    display: grid;
    width: 28px;
    height: 28px;
    place-items: center;
    border-radius: 7px;
    color: var(--zhimesh-text-3);
    background: var(--zhimesh-surface-2);
  }

  .metric-value {
    min-height: 36px;
    color: var(--zhimesh-text);
    font-family: var(--zhimesh-mono);
    font-size: 28px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    letter-spacing: -0.025em;
    line-height: 1.2;
  }

  .metric-delta {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
    margin-top: 8px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  .delta-sep {
    color: var(--zhimesh-border-strong);
  }

  .delta-up {
    color: var(--zhimesh-success);
    font-family: var(--zhimesh-mono);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .delta-flat {
    color: var(--zhimesh-text-3);
    font-family: var(--zhimesh-mono);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
  }

  /* 双栏主区 */
  .dash-cols {
    display: grid;
    grid-template-columns: 1.45fr 1fr;
    gap: 16px;
    align-items: start;
  }

  .panel {
    border: 1px solid var(--zhimesh-border);
    border-radius: 12px;
    background: var(--zhimesh-surface);
  }

  .panel-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 18px 22px 15px;
    border-bottom: 1px solid var(--zhimesh-border);
  }

  .panel-head h2 {
    margin: 0;
    color: var(--zhimesh-text);
    font-size: 15px;
    font-weight: 600;
    letter-spacing: -0.015em;
    line-height: 1.4;
  }

  .panel-sub {
    margin-top: 3px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
    line-height: 1.5;
  }

  .chart-legend {
    display: flex;
    flex: none;
    gap: 16px;
    color: var(--zhimesh-text-2);
    font-size: 12px;
  }

  .chart-legend i {
    display: inline-block;
    width: 8px;
    height: 8px;
    margin-right: 6px;
    border-radius: 2px;
  }

  .legend-today {
    background: var(--zhimesh-primary);
  }

  .legend-month {
    background: var(--zhimesh-border-strong);
  }

  /* 资源消耗对比条 */
  .usage-body {
    padding: 8px 22px 14px;
  }

  .usage-group {
    padding: 16px 0;
    border-bottom: 1px solid var(--zhimesh-border);
  }

  .usage-group:last-child {
    border-bottom: 0;
  }

  .usage-name {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-bottom: 14px;
  }

  .usage-name strong,
  .usage-name small {
    display: block;
  }

  .usage-name strong {
    color: var(--zhimesh-text);
    font-size: 14px;
    font-weight: 600;
    line-height: 1.35;
  }

  .usage-name small {
    margin-top: 2px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  .usage-share {
    margin-left: auto;
    padding: 2px 8px;
    border-radius: 6px;
    color: var(--zhimesh-text-2);
    background: var(--zhimesh-surface-2);
    font-family: var(--zhimesh-mono);
    font-size: 11.5px;
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
  }

  .usage-mark {
    display: grid;
    width: 34px;
    height: 34px;
    flex: none;
    place-items: center;
    border: 1px solid var(--zhimesh-border);
    border-radius: 8px;
    color: var(--zhimesh-text);
    background: var(--zhimesh-surface-2);
  }

  .usage-bars {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .usage-bar-row {
    display: grid;
    align-items: center;
    grid-template-columns: 36px minmax(0, 1fr) minmax(72px, auto);
    gap: 12px;
  }

  .usage-bar-label {
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  .usage-track {
    height: 8px;
    overflow: hidden;
    border-radius: 999px;
    background: var(--zhimesh-surface-2);
  }

  .usage-fill {
    display: block;
    height: 100%;
    border-radius: 999px;
    transition: width 0.45s cubic-bezier(0.16, 1, 0.3, 1);
  }

  .usage-fill.is-today {
    background: var(--zhimesh-primary);
  }

  .usage-fill.is-month {
    background: var(--zhimesh-border-strong);
  }

  .usage-bar-row b {
    color: var(--zhimesh-text);
    font-family: var(--zhimesh-mono);
    font-size: 13px;
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    text-align: right;
  }

  /* 快捷治理入口列表 */
  .quick-links {
    display: flex;
    flex-direction: column;
    padding: 8px;
  }

  .quick-link-row {
    display: flex;
    width: 100%;
    align-items: center;
    gap: 12px;
    padding: 10px 12px;
    border: 0;
    border-radius: 8px;
    background: transparent;
    text-align: left;
    font: inherit;
    cursor: pointer;
    transition: background-color 0.15s ease;

    &:hover {
      background: var(--zhimesh-hover);

      .quick-link-arrow {
        color: var(--zhimesh-text);
        transform: translateX(2px);
      }
    }
  }

  .quick-link-icon {
    display: grid;
    width: 32px;
    height: 32px;
    flex: none;
    place-items: center;
    border: 1px solid var(--zhimesh-border);
    border-radius: 8px;
    color: var(--zhimesh-text);
    background: var(--zhimesh-surface-2);
  }

  .quick-link-copy {
    display: flex;
    min-width: 0;
    flex: 1;
    flex-direction: column;
    gap: 2px;

    strong {
      color: var(--zhimesh-text);
      font-size: 13.5px;
      font-weight: 500;
      line-height: 1.35;
    }

    small {
      overflow: hidden;
      color: var(--zhimesh-text-3);
      font-size: 12px;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
  }

  .quick-link-arrow {
    flex: none;
    color: var(--zhimesh-text-3);
    transition: color 0.15s ease, transform 0.15s ease;
  }

  @media (max-width: 1100px) {
    .metric-grid {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }

    .dash-cols {
      grid-template-columns: 1fr;
    }
  }

  @media (max-width: 640px) {
    .metric-grid {
      grid-template-columns: 1fr;
    }

    .usage-name {
      flex-wrap: wrap;
    }

    .usage-share {
      margin-left: 0;
    }

    .usage-bar-row {
      grid-template-columns: 32px minmax(0, 1fr) minmax(56px, auto);
      gap: 8px;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .usage-fill,
    .quick-link-arrow {
      transition: none;
    }
  }
</style>
