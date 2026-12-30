<template>
  <div class="console">
    <header class="zhimesh-page-head">
      <div>
        <h1>能力网络</h1>
        <p>查看今日用户、知识、角色和资源使用情况。</p>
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

    <!-- 四指标卡（原型 .metric-grid）：等宽大数字 + 今日新增语义色 -->
    <section class="metric-grid" aria-label="系统概览">
      <article class="metric metric-primary">
        <div class="metric-label">用户总量</div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="92" height="34" />
          <CountTo v-else :startVal="0" :endVal="userStatistic.totalNormal" />
        </div>
        <div class="metric-delta">
          <span :class="userStatistic.todayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(userStatistic.todayCreated) }}
          </span>
          今日新增 · 当前可用用户
        </div>
      </article>
      <article class="metric">
        <div class="metric-label">知识库</div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="92" height="34" />
          <CountTo v-else :startVal="0" :endVal="kbStatistic.kbTotal" />
        </div>
        <div class="metric-delta">
          <span :class="kbStatistic.kbTodayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(kbStatistic.kbTodayCreated) }}
          </span>
          今日新增
        </div>
      </article>
      <article class="metric">
        <div class="metric-label">知识点</div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="92" height="34" />
          <CountTo v-else :startVal="0" :endVal="kbStatistic.itemTotal" />
        </div>
        <div class="metric-delta">
          <span :class="kbStatistic.itemTodayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(kbStatistic.itemTodayCreated) }}
          </span>
          今日新增
        </div>
      </article>
      <article class="metric">
        <div class="metric-label">角色</div>
        <div class="metric-value">
          <n-skeleton v-if="loading" :width="92" height="34" />
          <CountTo v-else :startVal="0" :endVal="characterStatistic.total" />
        </div>
        <div class="metric-delta">
          <span :class="characterStatistic.todayCreated ? 'delta-up' : 'delta-flat'">
            +{{ formatCount(characterStatistic.todayCreated) }}
          </span>
          今日新增
        </div>
      </article>
    </section>

    <section class="dash-cols">
      <!-- 资源消耗：今日主色条 vs 本月灰条（真实统计，无趋势序列不造假） -->
      <div class="panel" aria-label="资源消耗">
        <div class="panel-head">
          <div>
            <h2>资源消耗</h2>
            <div class="panel-sub">当前计费周期内的实际调用量</div>
          </div>
          <div class="chart-legend">
            <span><i class="legend-today"></i>今日</span>
            <span><i class="legend-month"></i>本月</span>
          </div>
        </div>
        <div class="usage-body">
          <div class="usage-group">
            <div class="usage-name">
              <span class="usage-mark is-primary"><n-icon><PulseOutline /></n-icon></span>
              <div><strong>Token</strong><small>模型调用消耗</small></div>
            </div>
            <div class="usage-bars">
              <div class="usage-bar-row">
                <span class="usage-bar-label">今日</span>
                <div class="usage-track">
                  <i class="usage-fill is-today" :style="{ width: loading ? '0%' : tokenTodayWidth }"></i>
                </div>
                <b v-if="!loading">{{ formatCount(tokenCostStatistic.todayTokenCost) }}</b>
                <n-skeleton v-else text :width="44" />
              </div>
              <div class="usage-bar-row">
                <span class="usage-bar-label">本月</span>
                <div class="usage-track">
                  <i class="usage-fill is-month" :style="{ width: loading ? '0%' : '100%' }"></i>
                </div>
                <b v-if="!loading">{{ formatCount(tokenCostStatistic.monthTokenCost) }}</b>
                <n-skeleton v-else text :width="44" />
              </div>
            </div>
          </div>
          <div class="usage-group">
            <div class="usage-name">
              <span class="usage-mark is-warning"><n-icon><ImageOutline /></n-icon></span>
              <div><strong>图像</strong><small>图像生成消耗</small></div>
            </div>
            <div class="usage-bars">
              <div class="usage-bar-row">
                <span class="usage-bar-label">今日</span>
                <div class="usage-track">
                  <i class="usage-fill is-today" :style="{ width: loading ? '0%' : imageTodayWidth }"></i>
                </div>
                <b v-if="!loading">{{ formatCount(imageCostStatistic.todayCost) }}</b>
                <n-skeleton v-else text :width="44" />
              </div>
              <div class="usage-bar-row">
                <span class="usage-bar-label">本月</span>
                <div class="usage-track">
                  <i class="usage-fill is-month" :style="{ width: loading ? '0%' : '100%' }"></i>
                </div>
                <b v-if="!loading">{{ formatCount(imageCostStatistic.monthCost) }}</b>
                <n-skeleton v-else text :width="44" />
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 配置链路：活动列表式排布（原型 .activity） -->
      <div class="panel panel-secondary" aria-label="配置链路">
        <div class="panel-head">
          <div>
            <h2>配置链路</h2>
            <div class="panel-sub">请求如何经过知识上下文并调用执行能力</div>
          </div>
        </div>
        <div class="activity">
          <div class="act">
            <span class="act-avatar is-primary"><n-icon><PeopleOutline /></n-icon></span>
            <div>
              <div class="act-title"><b>用户入口</b></div>
              <div class="act-desc">进入对话与工作流</div>
            </div>
          </div>
          <div class="act">
            <span class="act-avatar is-success"><n-icon><LibraryOutline /></n-icon></span>
            <div>
              <div class="act-title"><b>知识上下文</b></div>
              <div class="act-desc">提供可追溯依据</div>
            </div>
          </div>
          <div class="act">
            <span class="act-avatar is-warning"><n-icon><GitNetworkOutline /></n-icon></span>
            <div>
              <div class="act-title"><b>执行能力</b></div>
              <div class="act-desc">模型与工具协同运行</div>
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>
</template>

<script lang="ts" setup>
  import { computed, onMounted, ref } from 'vue'
  import { useRouter } from 'vue-router'
  import {
    GitNetworkOutline,
    ImageOutline,
    LibraryOutline,
    PeopleOutline,
    PulseOutline,
    RefreshOutline,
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

  const loading = ref(true)
  const loadError = ref('')
  const userStatistic = ref<UserStatistic>({ todayCreated: 0, todayActivated: 0, totalNormal: 0 })
  const kbStatistic = ref<KbStatistic>({ kbTodayCreated: 0, itemTodayCreated: 0, kbTotal: 0, itemTotal: 0 })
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

  // 资源消耗对比条：同一指标内今日（主色）对本月（灰），按本月量归一
  function barWidth(today: number, month: number) {
    if (!month) return today ? '100%' : '0%'
    return `${Math.min(100, Math.max(today ? 2 : 0, (today / month) * 100))}%`
  }
  const tokenTodayWidth = computed(() =>
    barWidth(tokenCostStatistic.value.todayTokenCost, tokenCostStatistic.value.monthTokenCost)
  )
  const imageTodayWidth = computed(() =>
    barWidth(imageCostStatistic.value.todayCost, imageCostStatistic.value.monthCost)
  )
  function formatCount(value: number) {
    return Number(value || 0).toLocaleString('en-US')
  }

  onMounted(loadStatistics)
</script>

<style lang="less" scoped>
  .console {
    padding-bottom: 8px;
  }

  .console-error {
    margin: -8px 0 16px;
    border-radius: 10px;
  }

  /* 四指标卡 */
  /* 视觉焦点：首指标更宽更大，其余三项降一档，禁止四等分平均排布 */
  .metric-grid {
    display: grid;
    grid-template-columns: 1.45fr 1fr 1fr 1fr;
    gap: 12px;
    margin-bottom: 32px;
  }

  .metric {
    padding: 18px 20px;
    border: 1px solid var(--zhimesh-border);
    border-radius: 10px;
    background: var(--zhimesh-surface);
    transition: border-color 0.15s ease;
  }

  .metric:hover {
    border-color: var(--zhimesh-border-strong);
  }

  .metric-primary {
    padding: 22px 24px;
    border-color: var(--zhimesh-border-strong);
  }

  .metric-label {
    margin-bottom: 8px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
    font-weight: 500;
    line-height: 1.6;
  }

  .metric-primary .metric-label {
    color: var(--zhimesh-text-2);
  }

  .metric-value {
    min-height: 32px;
    color: var(--zhimesh-text);
    font-family: var(--zhimesh-mono);
    font-size: 24px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    letter-spacing: -0.01em;
    line-height: 1.25;
  }

  .metric-primary .metric-value {
    min-height: 44px;
    font-size: 36px;
  }

  .metric-delta {
    display: flex;
    align-items: center;
    gap: 6px;
    margin-top: 8px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  .delta-up {
    color: var(--zhimesh-success);
    font-family: var(--zhimesh-mono);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
  }

  .delta-flat {
    color: var(--zhimesh-text-3);
    font-family: var(--zhimesh-mono);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
  }

  /* 双栏面板 */
  .dash-cols {
    display: grid;
    grid-template-columns: 1.9fr 1fr;
    gap: 12px;
    align-items: start;
  }

  .panel {
    border: 1px solid var(--zhimesh-border);
    border-radius: 10px;
    background: var(--zhimesh-surface);
  }

  .panel-head {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 20px 24px 16px;
    border-bottom: 1px solid var(--zhimesh-border);
  }

  .panel-head h2 {
    margin: 0;
    color: var(--zhimesh-text);
    font-size: 16px;
    font-weight: 600;
    letter-spacing: -0.01em;
    line-height: 1.4;
  }

  .panel-sub {
    margin-top: 4px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
    line-height: 1.6;
  }

  /* 次要模块降对比：标题与图标退到弱色，不与核心指标抢焦点 */
  .panel-secondary .panel-head h2 {
    color: var(--zhimesh-text-2);
    font-size: 15px;
  }

  .chart-legend {
    display: flex;
    gap: 18px;
    margin-left: auto;
    color: var(--zhimesh-text-2);
    font-size: 12px;
  }

  .chart-legend i {
    display: inline-block;
    width: 8px;
    height: 8px;
    margin-right: 6px;
    border-radius: 2.5px;
  }

  .legend-today {
    background: var(--zhimesh-primary);
  }

  .legend-month {
    background: var(--zhimesh-border-strong);
  }

  /* 资源消耗对比条 */
  .usage-body {
    padding: 8px 24px 16px;
  }

  .usage-group {
    padding: 14px 0;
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
    font-weight: 500;
  }

  .usage-name small {
    margin-top: 2px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  .usage-mark {
    display: grid;
    width: 34px;
    height: 34px;
    flex: none;
    place-items: center;
    border-radius: 8px;
  }

  .usage-mark.is-primary {
    color: var(--zhimesh-primary);
    background: var(--zhimesh-primary-soft);
  }

  .usage-mark.is-warning {
    color: var(--zhimesh-text-3);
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
    grid-template-columns: 36px minmax(0, 1fr) minmax(64px, auto);
    gap: 12px;
  }

  .usage-bar-label {
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  .usage-track {
    height: 8px;
    overflow: hidden;
    border-radius: 4px;
    background: var(--zhimesh-surface-2);
  }

  .usage-fill {
    display: block;
    height: 100%;
    border-radius: 4px;
    transition: width 0.5s cubic-bezier(0.16, 1, 0.3, 1);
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
    font-size: 13.5px;
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    text-align: right;
  }

  /* 配置链路活动列表 */
  .activity {
    padding: 8px 24px 14px;
  }

  .act {
    display: flex;
    gap: 12px;
    padding: 11px 0;
    border-bottom: 1px solid var(--zhimesh-border);
  }

  .act:last-child {
    border-bottom: 0;
  }

  .act-avatar {
    display: grid;
    width: 30px;
    height: 30px;
    flex: none;
    place-items: center;
    border-radius: 8px;
    color: var(--zhimesh-text-3);
    background: var(--zhimesh-surface-2);
    font-size: 15px;
  }

  .act-title {
    color: var(--zhimesh-text-2);
    font-size: 14px;
    line-height: 1.6;
  }

  .act-title b {
    font-weight: 500;
  }

  .act-desc {
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  @media (max-width: 1100px) {
    .metric-grid {
      grid-template-columns: repeat(2, 1fr);
    }

    .metric-primary {
      grid-column: 1 / -1;
    }

    .dash-cols {
      grid-template-columns: 1fr;
    }
  }

  @media (max-width: 640px) {
    .metric-grid {
      grid-template-columns: 1fr;
    }

    .usage-bar-row {
      grid-template-columns: 32px minmax(0, 1fr) minmax(52px, auto);
      gap: 8px;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .usage-fill {
      transition: none;
    }
  }
</style>
