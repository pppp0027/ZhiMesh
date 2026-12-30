<script setup lang='ts'>
import type { DropdownOption } from 'naive-ui'
import { computed, reactive, ref, watch } from 'vue'
import { NBreadcrumb, NBreadcrumbItem, NButton, NCollapse, NCollapseItem, NDropdown, NEmpty, NPagination, NSpin, NIcon, NInput, NInputNumber, NModal, NRadio, NRadioGroup, NSelect, NTag, NTooltip, useDialog, useMessage } from 'naive-ui'
import { useRoute, useRouter } from 'vue-router'
import { QuestionCircle16Regular } from '@vicons/fluent'
import { ApiKeyModal } from '@/components/common'
import { useAppStore, useAuthStore, useKbStore } from '@/store'
import { knowledgeBaseEmptyInfo } from '@/utils/functions'
import { SPLIT_STRATEGY, TOKEN_ESTIMATOR } from '@/utils/constant'
import { t } from '@/locales'
import api from '@/api'
import { openDeleteDialog } from '@/utils/dialog'

const router = useRouter()
const route = useRoute()
const dialog = useDialog()
const ms = useMessage()
const appStore = useAppStore()
const loading = ref(false)
const submitting = ref(false)
const showModal = ref(false)
const infoList = ref<KnowledgeBase.Info[]>([])
const rerankModelOptions = ref<Array<{
  label: string
  value: string
}>>([])
const paginationReactive = reactive({
  page: 1,
  pageSize: 20,
  itemCount: 0,
})
const searchValue = ref<string>('')
const tmpKb = reactive<KnowledgeBase.Info>(knowledgeBaseEmptyInfo())
// 控制 input 按钮
const inputStatus = computed(() => tmpKb.title.trim().length < 1 || submitting.value)
const authStore = useAuthStore()
const kbStore = useKbStore()
const token = ref<string>(authStore.token)
const itemBoxClass = 'space-y-1'
const showApiKeyModal = ref(false)
const activeKb = ref<KnowledgeBase.Info>(knowledgeBaseEmptyInfo())
let searchGeneration = 0

// 三级归属：本页管理「我的个人库」与「我所在团队的团队库」两个分区；
// 企业库由管理端维护，不在此出现。
const ownerScope = ref<'mine' | 'team'>('mine')
// 详情页返回时通过 ?scope=team 保持原分区
if (route.query.scope === 'team')
  ownerScope.value = 'team'
const myTeams = ref<Team.Info[]>([])
// 新建/编辑弹窗中的归属选择（编辑时只读展示）
const tmpOwnerType = ref<'PERSONAL' | 'TEAM'>('PERSONAL')
const tmpTeamUuid = ref<string>('')
// 转移弹窗状态
const showTransferModal = ref(false)
const transferKb = ref<KnowledgeBase.Info | null>(null)
const transferTeamUuid = ref<string>('')
const transferSubmitting = ref(false)

const teamOptions = computed(() => myTeams.value.map(team => ({
  label: team.name,
  value: team.uuid,
})))

async function loadMyTeams() {
  try {
    const resp = await api.teamMyLite<Team.Info[]>()
    myTeams.value = resp.data || []
  } catch (error) {
    console.error('load my teams failed', error)
    myTeams.value = []
  }
}

const changeShowModal = (selected: KnowledgeBase.Info = knowledgeBaseEmptyInfo()) => {
  Object.assign(tmpKb, selected)
  tmpKb.rerankModelId = String(selected.rerankModelId || '0')
  tmpKb.rerankTopN = selected.rerankTopN || 5
  const isNew = !selected.uuid || selected.uuid === 'default'
  tmpOwnerType.value = isNew && ownerScope.value === 'team' ? 'TEAM' : 'PERSONAL'
  tmpTeamUuid.value = selected.teamUuid || ''
  showModal.value = !showModal.value
  if (!tmpKb.ingestModelName) {
    const firstEnableModel = appStore.llms.find((item: { enable: any }) => item.enable)
    if (firstEnableModel) {
      tmpKb.ingestModelName = firstEnableModel.modelName
      tmpKb.ingestModelId = firstEnableModel.modelId
    }
  } else {
    tmpKb.ingestModelName = appStore.llms.find(item => item.modelName === tmpKb.ingestModelName)?.modelName || ''
  }
  if (!tmpKb.ingestTokenEstimator)
    tmpKb.ingestTokenEstimator = TOKEN_ESTIMATOR[0].value
}
function onKbActionSelect(key: string | number, row: KnowledgeBase.Info) {
  switch (key) {
    case 'api':
      activeKb.value = row
      showApiKeyModal.value = true
      break
    case 'delete':
      deleteKb(row)
      break
    case 'transferTeam':
      transferKb.value = row
      transferTeamUuid.value = ''
      showTransferModal.value = true
      break
    case 'transferPersonal':
      transferToPersonal(row)
      break
  }
}


// 卡片网格辅助
const ICON_PALETTE = [
  ['#eaf1f8', '#2f5d8a'], ['#e8f7f0', '#1e7a52'], ['#fdf3e3', '#9a6212'],
  ['#fdeef0', '#b02a3e'], ['#eef0fb', '#4a55a5'], ['#e6f4f6', '#1f6f7a'],
]
function iconStyle(row: KnowledgeBase.Info) {
  let hash = 0
  for (const ch of row.title || row.uuid) hash = (hash * 31 + ch.charCodeAt(0)) >>> 0
  const [bg, fg] = ICON_PALETTE[hash % ICON_PALETTE.length]
  return { background: bg, color: fg }
}
function iconText(row: KnowledgeBase.Info) { return (row.title || '知').trim().slice(0, 1) }
const pageDocTotal = computed(() => infoList.value.reduce((n, r) => n + (r.itemCount || 0), 0))
const pageEmbeddingTotal = computed(() => infoList.value.reduce((n, r) => n + (r.embeddingCount || 0), 0))
function cardMenuOptions(row: KnowledgeBase.Info): DropdownOption[] {
  const canManage = row.accessLevel === 'MANAGE'
  const opts: DropdownOption[] = [{ label: t('common.view'), key: 'view' }]
  if (canManage) opts.push({ label: t('common.edit'), key: 'edit' }, { label: t('extApi.apiAccess'), key: 'api' })
  if (row.ownerType !== 'TEAM' && row.ownerType !== 'COMPANY' && myTeams.value.length > 0)
    opts.push({ label: t('knowledgeBase.transferToTeam'), key: 'transferTeam' })
  if (row.ownerType === 'TEAM' && row.myRole === 'OWNER')
    opts.push({ label: t('knowledgeBase.transferToPersonal'), key: 'transferPersonal' })
  if (canManage) opts.push({ type: 'divider', key: 'd1' }, { label: t('common.delete'), key: 'delete' })
  return opts
}
function onCardMenu(key: string | number, row: KnowledgeBase.Info) {
  if (key === 'view') router.push({ name: 'KnowledgeBaseManageDetail', params: { kbUuid: row.uuid } })
  else if (key === 'edit') changeShowModal(row)
  else onKbActionSelect(key, row)
}
function openDetail(row: KnowledgeBase.Info) {
  router.push({ name: 'KnowledgeBaseManageDetail', params: { kbUuid: row.uuid } })
}

async function onHandlePageChange(currentPage: number) {
  search(currentPage)
}

async function onKeyUpSearch(event: KeyboardEvent) {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    search(1)
  }
}

async function search(currentPage: number) {
  const requestId = ++searchGeneration
  loading.value = true
  try {
    const resp = ownerScope.value === 'team'
      ? await api.knowledgeBaseSearchTeam<KnowledgeBase.InfoListResp>(searchValue.value, currentPage, paginationReactive.pageSize)
      : await api.knowledgeBaseSearchMine<KnowledgeBase.InfoListResp>(searchValue.value, currentPage, paginationReactive.pageSize)
    if (requestId !== searchGeneration)
      return
    infoList.value = resp.data.records
    paginationReactive.page = currentPage
    paginationReactive.itemCount = resp.data.total
  } catch (error) {
    if (requestId !== searchGeneration)
      return
    console.error('knowledge base search failed', error)
    ms.error(t('common.wrong'))
  } finally {
    if (requestId === searchGeneration)
      loading.value = false
  }
}

async function saveOrUpdateKb() {
  if (tmpKb.ingestSplitStrategy === 'custom' && !tmpKb.ingestCustomSeparator?.trim()) {
    ms.warning(t('knowledgeBase.customSeparatorRequired'))
    return
  }
  if (tmpOwnerType.value === 'TEAM' && !tmpTeamUuid.value) {
    ms.warning(t('knowledgeBase.teamSelectRequired'))
    return
  }
  try {
    submitting.value = true
    // Defensive strip: the user workspace must not send administration-only
    // flags (isSystem/isEnabled) even if stale browser state contains them.
    const userWorkspaceKb = { ...tmpKb } as KnowledgeBase.Info & {
      isSystem?: boolean
      isEnabled?: boolean
      ownerType?: string
      teamUuid?: string
    }
    delete userWorkspaceKb.isSystem
    delete userWorkspaceKb.isEnabled
    // Ownership applies on create only; the backend ignores it on edit.
    userWorkspaceKb.ownerType = tmpOwnerType.value
    userWorkspaceKb.teamUuid = tmpOwnerType.value === 'TEAM' ? tmpTeamUuid.value : undefined
    const res = await api.knowledgeBaseSaveOrUpdate<KnowledgeBase.Info>(userWorkspaceKb)
    if (tmpKb.id && tmpKb.id !== '0') {
      const hit = infoList.value.find(item => item.id === tmpKb.id)
      if (hit)
        Object.assign(hit, res.data)
    } else {
      infoList.value.push(res.data)
    }
    kbStore.upsertKbInfo(res.data)
    Object.assign(tmpKb, res.data)

    kbStore.setReloadKbInfosSignal(true)
    // 新建库归属与当前分区不一致时跳到归属分区，保证新库保存后可见
    const resultScope = res.data.ownerType === 'TEAM' ? 'team' : 'mine'
    if (ownerScope.value !== resultScope) {
      ownerScope.value = resultScope
      // ownerScope watcher 已触发 search(1)
    } else {
      await search(1)
    }
    showModal.value = false
  } catch (error: any) {
    console.error('save knowledge base failed', error)
    ms.error(error?.message || t('common.wrong'))
  } finally {
    submitting.value = false
  }
}

async function confirmTransferToTeam() {
  if (!transferKb.value || !transferTeamUuid.value) {
    ms.warning(t('knowledgeBase.teamSelectRequired'))
    return
  }
  try {
    transferSubmitting.value = true
    await api.knowledgeBaseTransfer(transferKb.value.uuid, 'TEAM', transferTeamUuid.value)
    ms.success(t('knowledgeBase.transferToTeam'))
    showTransferModal.value = false
    kbStore.setReloadKbInfosSignal(true)
    await search(1)
  } catch (error: any) {
    console.error('transfer knowledge base failed', error)
    ms.error(error?.message || t('common.wrong'))
  } finally {
    transferSubmitting.value = false
  }
}

function transferToPersonal(row: KnowledgeBase.Info) {
  // 非破坏性操作：普通确认弹窗（主色确认键），不借用红色删除弹窗
  const instance = dialog.create({
    title: t('knowledgeBase.transfer'),
    content: t('knowledgeBase.transferToPersonalTip'),
    positiveText: t('common.confirm'),
    negativeText: t('common.cancel'),
    async onPositiveClick() {
      if (instance.loading)
        return false
      instance.loading = true
      try {
        await api.knowledgeBaseTransfer(row.uuid, 'PERSONAL')
        ms.success(t('knowledgeBase.transferToPersonal'))
        kbStore.setReloadKbInfosSignal(true)
        await search(1)
      } catch (error: any) {
        ms.error(error?.message || t('common.wrong'))
        return false
      } finally {
        instance.loading = false
      }
    },
  })
}

function deleteKb(row: KnowledgeBase.Info) {
  openDeleteDialog(dialog, {
    title: t('knowledgeBase.deleteConfirmTitle'),
    content: t('knowledgeBase.deleteKbConfirm', { title: row.title }),
    positiveText: t('common.delete'),
    negativeText: t('common.cancel'),
    onPositiveClick: async () => {
      try {
        await api.knowledgeBaseDelete(row.uuid)
        const index = infoList.value.findIndex(item => item.uuid === row.uuid)
        if (index !== -1)
          infoList.value.splice(index, 1)
        paginationReactive.itemCount = Math.max(0, paginationReactive.itemCount - 1)
        kbStore.deleteKbInfo(row.uuid)
        kbStore.setReloadKbInfosSignal(true)
        ms.success(t('common.deleteSuccess'))
      } catch (error: any) {
        ms.error(error?.message || t('common.wrong'))
        return false
      }
    },
  })
}

function onModelChange(modelName: string) {
  tmpKb.ingestModelName = modelName
  tmpKb.ingestModelId = appStore.llms.find(item => item.modelName === modelName)?.modelId || ''
}

function onTokenEstimatorChange(tokenEstimator: string) {
  tmpKb.ingestTokenEstimator = tokenEstimator
}

async function loadRerankModels() {
  try {
    const resp = await api.loadRerankModels<Array<{
      modelId: string | number
      modelName: string
      modelTitle?: string
      modelPlatform: string
    }>>()
    rerankModelOptions.value = [
      {
        label: t('knowledgeBase.rerankDisabled'),
        value: '0',
      },
      ...resp.data.map(model => ({
        label: `${model.modelTitle || model.modelName} (${model.modelPlatform})`,
        value: String(model.modelId),
      })),
    ]
  } catch (error) {
    console.error('load rerank models failed', error)
    rerankModelOptions.value = [{ label: t('knowledgeBase.rerankDisabled'), value: '0' }]
  }
}

async function initData() {
  await Promise.all([
    search(1),
    loadRerankModels(),
    loadMyTeams(),
  ])
}

watch(ownerScope, () => {
  search(1)
})

watch(
  () => authStore.token,
  (nextToken) => {
    token.value = nextToken
    if (nextToken)
      initData()
  },
  { immediate: true },
)
</script>

<template>
  <div class="kb-page">
    <NBreadcrumb separator=">">
      <NBreadcrumbItem href="/">
        {{ t('common.home') }}
      </NBreadcrumbItem>
      <NBreadcrumbItem :href="`#/qa/${kbStore.activeKbUuid}`">
        {{ t('menu.knowledgeBase') }}
      </NBreadcrumbItem>
      <NBreadcrumbItem :clickable="false">
        {{ ownerScope === 'team' ? t('team.myTeams') : t('knowledgeBase.myKnowledgeBase') }}
      </NBreadcrumbItem>
    </NBreadcrumb>

    <div class="kb-head">
      <h1 class="kb-title">{{ ownerScope === 'team' ? t('team.myTeams') : t('knowledgeBase.myKnowledgeBase') }}</h1>
      <div class="kb-search">
        <NInput v-model:value="searchValue" :placeholder="t('common.search')" clearable @keyup="onKeyUpSearch" />
        <NButton type="primary" @click="search(1)">{{ t('common.search') }}</NButton>
      </div>
    </div>

    <div class="kb-stats">
      <div class="kb-stat"><span class="kb-stat-num">{{ paginationReactive.itemCount }}</span><span class="kb-stat-label">{{ t('menu.knowledgeBase') }}</span></div>
      <div class="kb-stat"><span class="kb-stat-num">{{ pageDocTotal }}</span><span class="kb-stat-label">文档</span></div>
      <div class="kb-stat"><span class="kb-stat-num">{{ pageEmbeddingTotal }}</span><span class="kb-stat-label">向量切片</span></div>
    </div>

    <div class="kb-chips">
      <button class="kb-chip" :class="{ active: ownerScope === 'mine' }" @click="ownerScope = 'mine'">{{ t('knowledgeBase.ownerTypePersonal') }}</button>
      <button class="kb-chip" :class="{ active: ownerScope === 'team' }" @click="ownerScope = 'team'">{{ t('knowledgeBase.ownerTypeTeam') }}</button>
    </div>

    <NSpin :show="loading">
      <div v-if="infoList.length" class="kb-grid">
        <article v-for="row in infoList" :key="row.uuid" class="kb-card" @click="openDetail(row)">
          <div class="kb-card-top">
            <div class="kb-icon" :style="iconStyle(row)">{{ iconText(row) }}</div>
            <NDropdown trigger="click" :options="cardMenuOptions(row)" @select="(k: string | number) => onCardMenu(k, row)">
              <button class="kb-menu-btn" @click.stop>···</button>
            </NDropdown>
          </div>
          <h3 class="kb-card-title">{{ row.title }}</h3>
          <p class="kb-card-desc">{{ row.remark || '—' }}</p>
          <div class="kb-tags">
            <NTag v-if="row.ownerType === 'TEAM'" size="small" type="info" :bordered="false">{{ row.teamName || t('knowledgeBase.ownerTypeTeam') }}</NTag>
            <NTag v-else-if="row.ownerType === 'COMPANY'" size="small" type="warning" :bordered="false">{{ t('knowledgeBase.ownerTypeCompany') }}</NTag>
            <NTag v-else size="small" :bordered="false">{{ t('knowledgeBase.ownerTypePersonal') }}</NTag>
            <NTag v-if="row.isStrict" size="small" type="success" :bordered="false">{{ t('knowledgeBase.isStrict') }}</NTag>
          </div>
          <div class="kb-meta">
            <span><b>{{ row.itemCount ?? 0 }}</b> 文档</span>
            <span><b>{{ row.embeddingCount ?? 0 }}</b> 切片</span>
            <span v-if="row.ownerName" class="kb-owner">{{ row.ownerName }}</span>
          </div>
        </article>
        <button class="kb-card kb-card-new" @click="changeShowModal()">
          <span class="kb-new-plus">+</span>
          <span>{{ t('common.add') }}{{ t('menu.knowledgeBase') }}</span>
        </button>
      </div>
      <div v-else-if="!loading" class="kb-empty">
        <NEmpty :description="searchValue ? '无搜索结果' : '暂无知识库'">
          <template #extra>
            <NButton type="primary" size="small" @click="changeShowModal()">{{ t('common.add') }}{{ t('menu.knowledgeBase') }}</NButton>
          </template>
        </NEmpty>
      </div>
    </NSpin>

    <div v-if="paginationReactive.itemCount > paginationReactive.pageSize" class="kb-pagination">
      <NPagination :page="paginationReactive.page" :page-size="paginationReactive.pageSize" :item-count="paginationReactive.itemCount" @update:page="onHandlePageChange" />
    </div>
  </div>

  <NModal
    v-model:show="showModal" :title="tmpKb.id === '0' ? t('common.newCreate') : t('common.edit')" style="width: 90%; max-width: 700px; "
    preset="card"
  >
    <div class="max-h-[600px] overflow-y-auto pr-2">
      <div class="flex flex-col space-y-2">
        <div :class="itemBoxClass">
          <div>{{ t('common.title') }}<span class="text-red-400"> *</span></div>
          <NInput v-model:value="tmpKb.title" maxlength="100" :placeholder="t('store.title')" show-count />
        </div>
        <div :class="itemBoxClass">
          <div>{{ t('common.description') }}</div>
          <NInput
            v-model:value="tmpKb.remark" type="textarea" :placeholder="t('store.description')" maxlength="500"
            show-count :autosize="{ minRows: 3, maxRows: 10 }"
          />
        </div>
        <div :class="itemBoxClass">
          <div>{{ t('knowledgeBase.ownership') }}</div>
          <!-- 归属仅创建时可选；编辑时只读展示，变更归属走“转移”操作 -->
          <template v-if="String(tmpKb.id) !== '0'">
            <NTag v-if="tmpKb.ownerType === 'TEAM'" size="small" type="info" :bordered="false">
              {{ tmpKb.teamName || t('knowledgeBase.ownerTypeTeam') }}
            </NTag>
            <NTag v-else-if="tmpKb.ownerType === 'COMPANY'" size="small" type="warning" :bordered="false">
              {{ t('knowledgeBase.ownerTypeCompany') }}
            </NTag>
            <NTag v-else size="small" type="default" :bordered="false">
              {{ t('knowledgeBase.ownerTypePersonal') }}
            </NTag>
          </template>
          <template v-else>
            <NRadioGroup v-model:value="tmpOwnerType" name="kb-owner-type" size="small">
              <NRadio value="PERSONAL">
                {{ t('knowledgeBase.ownerTypePersonal') }}
              </NRadio>
              <NRadio value="TEAM">
                {{ t('knowledgeBase.ownerTypeTeam') }}
              </NRadio>
            </NRadioGroup>
            <div v-if="tmpOwnerType === 'TEAM'" class="space-y-1">
              <NSelect
                v-model:value="tmpTeamUuid" :options="teamOptions"
                :placeholder="t('knowledgeBase.transferSelectTeam')"
              />
              <div v-if="myTeams.length === 0" class="text-xs text-red-400">
                {{ t('knowledgeBase.noTeamHint') }}
              </div>
            </div>
          </template>
        </div>
        <div :class="itemBoxClass">
          <div>
            {{ t('knowledgeBase.strictMode') }}
            <NTooltip trigger="hover">
              <template #trigger>
                <NIcon style="padding-top: 0.1rem">
                  <QuestionCircle16Regular />
                </NIcon>
              </template>
              <div>{{ t('knowledgeBase.strictModeDescShort') }}</div>
              <div>{{ t('knowledgeBase.looseModeDescShort') }}</div>
            </NTooltip>
          </div>
          <NRadioGroup v-model:value="tmpKb.isStrict" name="radiogroup">
            <NRadio key="strict_yes" :value="true">
              {{ t('common.yes') }}
            </NRadio>
            <NRadio key="strict_no" :value="false">
              {{ t('common.no') }}
            </NRadio>
          </NRadioGroup>
        </div>
        <NCollapse>
          <NCollapseItem :title="t('knowledgeBase.docIndexSettingVector')">
            <div class="flex flex-col space-y-2" :class="itemBoxClass">
              <div>
                <div>{{ t('knowledgeBase.docOverlapCount') }}</div>
                <NInputNumber v-model:value="tmpKb.ingestMaxOverlap" />
              </div>
              <div>
                <div>{{ t('knowledgeBase.splitStrategy') }}</div>
                <NSelect v-model:value="tmpKb.ingestSplitStrategy" :options="SPLIT_STRATEGY" />
              </div>
              <div v-if="tmpKb.ingestSplitStrategy === 'custom'">
                <div>{{ t('knowledgeBase.customSeparator') }}</div>
                <NInput v-model:value="tmpKb.ingestCustomSeparator" :placeholder="t('knowledgeBase.customSeparatorPlaceholder')" />
              </div>
              <div>
                <div>{{ t('knowledgeBase.maxSegmentSize') }}</div>
                <NInputNumber v-model:value="tmpKb.ingestMaxSegmentSize" :min="100" />
              </div>
              <div>
                <div>
                  {{ t('knowledgeBase.tokenCounter') }}
                </div>
                <NSelect
                  :value="tmpKb.ingestTokenEstimator" :options="TOKEN_ESTIMATOR"
                  :on-update:value="onTokenEstimatorChange"
                />
              </div>
            </div>
          </NCollapseItem>
          <NCollapseItem :title="t('knowledgeBase.docIndexSettingGraph')">
            <div class="flex flex-col space-y-2">
              <div :class="itemBoxClass">
                <div>
                  {{ t('knowledgeBase.graphExtractionModel') }}
                  <NTooltip trigger="hover">
                    <template #trigger>
                      <NIcon style="padding-top: 0.1rem">
                        <QuestionCircle16Regular />
                      </NIcon>
                    </template>
                    <div>{{ t('knowledgeBase.modelExtractTip') }}</div>
                  </NTooltip>
                </div>
                <NSelect :value="tmpKb.ingestModelName" :options="appStore.llms" :on-update:value="onModelChange" />
              </div>
            </div>
          </NCollapseItem>
          <NCollapseItem :title="t('knowledgeBase.docRecallSetting')">
            <div class="flex flex-col space-y-2">
              <div :class="itemBoxClass">
                <div>{{ t('knowledgeBase.docRecallMaxCount') }}</div>
                <NInputNumber v-model:value="tmpKb.retrieveMaxResults" />
              </div>
              <div :class="itemBoxClass">
                <div>{{ t('knowledgeBase.docRecallMinScore') }}</div>
                <NInputNumber v-model:value="tmpKb.retrieveMinScore" :precision="1" :min="0" :max="1" />
              </div>
              <div :class="itemBoxClass">
                <div>{{ t('knowledgeBase.rerankModel') }}</div>
                <NSelect
                  v-model:value="tmpKb.rerankModelId"
                  :options="rerankModelOptions"
                  :placeholder="t('knowledgeBase.rerankModelPlaceholder')"
                />
              </div>
              <div v-if="Number(tmpKb.rerankModelId) > 0" :class="itemBoxClass">
                <div>{{ t('knowledgeBase.rerankTopN') }}</div>
                <NInputNumber v-model:value="tmpKb.rerankTopN" :min="1" :max="10" />
              </div>
              <div class="text-xs opacity-60">
                {{ t('knowledgeBase.rerankTip') }}
              </div>
              <div :class="itemBoxClass">
                <div>{{ t('knowledgeBase.graphHopDepth') }}</div>
                <NInputNumber v-model:value="tmpKb.graphHopDepth" :min="1" :max="2" :precision="0" />
              </div>
            </div>
          </NCollapseItem>
          <NCollapseItem :title="t('knowledgeBase.llmParamSetting')">
            <div class="flex flex-col space-y-2">
              <div :class="itemBoxClass">
                <div>{{ t('knowledgeBase.systemPromptRole') }}</div>
                <NInput
                  v-model:value="tmpKb.querySystemMessage" type="textarea"
                  :autosize="{ minRows: 2, maxRows: 5 }"
                />
              </div>
              <div :class="itemBoxClass">
                <div>{{ t('knowledgeBase.responseCreativity') }}</div>
                <NInputNumber v-model:value="tmpKb.queryLlmTemperature" :precision="1" :min="0" :max="1" />
              </div>
            </div>
          </NCollapseItem>
        </NCollapse>
      </div>
    </div>
    <template #footer>
      <div class="flex space-x-2 justify-end">
        <NButton type="primary" size="small" :disabled="inputStatus" @click="() => { saveOrUpdateKb() }">
          {{ t('common.confirm') }}
        </NButton>
        <NButton size="small" :disabled="inputStatus" @click="() => { showModal = false }">
          {{ t('common.cancel') }}
        </NButton>
      </div>
    </template>
  </NModal>

  <ApiKeyModal v-model:show="showApiKeyModal" type="knowledge" :uuid="activeKb.uuid" :title="activeKb.title" />

  <NModal
    v-model:show="showTransferModal" :title="t('knowledgeBase.transferToTeam')"
    style="width: 90%; max-width: 440px;" preset="card"
  >
    <div class="flex flex-col space-y-2">
      <div class="text-sm">
        {{ transferKb?.title }}
      </div>
      <div>{{ t('knowledgeBase.transferSelectTeam') }}</div>
      <NSelect
        v-model:value="transferTeamUuid" :options="teamOptions"
        :placeholder="t('knowledgeBase.transferSelectTeam')"
      />
      <div class="text-xs opacity-60">
        {{ t('knowledgeBase.transferToTeamTip') }}
      </div>
    </div>
    <template #footer>
      <div class="flex space-x-2 justify-end">
        <NButton type="primary" size="small" :disabled="transferSubmitting" @click="confirmTransferToTeam">
          {{ t('common.confirm') }}
        </NButton>
        <NButton size="small" :disabled="transferSubmitting" @click="showTransferModal = false">
          {{ t('common.cancel') }}
        </NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.kb-page { width: 100%; max-width: 1120px; height: 100%; margin: 0 auto; padding: 40px 40px 56px; overflow-y: auto; }
.kb-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 20px; margin: 14px 0 8px; flex-wrap: wrap; }
.kb-title { font-size: 24px; font-weight: 600; line-height: 1.3; color: var(--zhimesh-text); margin: 0; }
.kb-search { display: flex; gap: 8px; width: min(420px, 100%); }
.kb-search :deep(.n-input) { height: 38px; border-radius: 10px; }
.kb-search :deep(.n-button) { height: 38px; border-radius: 10px; }
.kb-stats { display: flex; gap: 28px; margin: 26px 0 22px; padding: 16px 20px; background: var(--zhimesh-surface); border: 1px solid var(--zhimesh-border); border-radius: 12px; flex-wrap: wrap; }
.kb-stat { display: flex; flex-direction: column; gap: 0; }
.kb-stat-num { font-size: 20px; font-weight: 600; font-family: var(--zhimesh-font-mono); letter-spacing: -0.5px; line-height: 1.35; color: var(--zhimesh-text); }
.kb-stat-label { font-size: 12.5px; color: var(--zhimesh-text-3); }
.kb-chips { display: flex; gap: 8px; margin-bottom: 18px; }
.kb-chip { height: 32px; padding: 0 15px; border-radius: 999px; border: 1px solid var(--zhimesh-border); background: var(--zhimesh-surface); color: var(--zhimesh-text-2); font-size: 13.5px; cursor: pointer; transition: all .13s; }
.kb-chip:hover { border-color: var(--zhimesh-border-strong); color: var(--zhimesh-text); }
.kb-chip.active { background: var(--zhimesh-text); border-color: var(--zhimesh-text); color: var(--zhimesh-surface); font-weight: 500; }
.kb-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 16px; }
@media (max-width: 1024px) { .kb-grid { grid-template-columns: repeat(2, 1fr); } }
@media (max-width: 640px) { .kb-grid { grid-template-columns: 1fr; } .kb-page { padding: 20px 16px 40px; } }
.kb-card { background: var(--zhimesh-surface); border: 1px solid var(--zhimesh-border); border-radius: 14px; padding: 20px; cursor: pointer; transition: transform .16s, border-color .16s, box-shadow .16s; display: flex; flex-direction: column; gap: 8px; min-height: 196px; text-align: left; }
.kb-card:hover { transform: translateY(-2px); border-color: var(--zhimesh-border-strong); box-shadow: 0 8px 24px rgba(20,35,55,.08); }
.kb-card-top { display: flex; justify-content: space-between; align-items: flex-start; }
.kb-icon { width: 40px; height: 40px; border-radius: 11px; display: flex; align-items: center; justify-content: center; font-size: 17px; font-weight: 600; }
.kb-menu-btn { border: none; background: transparent; color: var(--zhimesh-text-3); font-size: 18px; line-height: 1; padding: 4px 8px; border-radius: 6px; cursor: pointer; opacity: 0; transition: opacity .15s; }
.kb-card:hover .kb-menu-btn { opacity: 1; }
.kb-menu-btn:hover { background: var(--zhimesh-hover); color: var(--zhimesh-text); }
.kb-card-title { font-size: 15.5px; line-height: 1.45; font-weight: 600; color: var(--zhimesh-text); margin: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.kb-card-desc { font-size: 13.5px; line-height: 1.65; color: var(--zhimesh-text-2); margin: 0; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; flex: 1; }
.kb-tags { display: flex; gap: 6px; flex-wrap: wrap; }
.kb-meta { display: flex; align-items: center; gap: 14px; margin-top: auto; font-size: 12.5px; color: var(--zhimesh-text-3); border-top: 1px solid var(--zhimesh-border); padding-top: 14px; }
.kb-meta b { font-variant-numeric: tabular-nums; color: var(--zhimesh-text-2); font-weight: 600; }
.kb-owner { margin-left: auto; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.kb-card-new { border: 1.5px dashed var(--zhimesh-border-strong); align-items: center; justify-content: center; gap: 10px; color: var(--zhimesh-text-3); font-size: 14.5px; font-weight: 500; background: transparent; }
.kb-card-new:hover { color: var(--zhimesh-primary); border-color: var(--zhimesh-primary); background: var(--zhimesh-primary-soft); box-shadow: none; transform: none; }
.kb-new-plus { display: grid; width: 42px; height: 42px; place-items: center; border: 1.5px dashed currentColor; border-radius: 50%; font-size: 22px; font-weight: 300; line-height: 1; }
.kb-empty { padding: 64px 0; background: var(--zhimesh-surface); border: 1px solid var(--zhimesh-border); border-radius: 14px; }
.kb-pagination { display: flex; justify-content: flex-end; margin-top: 20px; }
</style>
