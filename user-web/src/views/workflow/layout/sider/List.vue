<script setup lang='ts'>
import { onMounted, ref, watch } from 'vue'
import { storeToRefs } from 'pinia'
import { NButton, NTabPane, NTabs } from 'naive-ui'
import SubList from './SubList.vue'
import { useAuthStore, useWfStore } from '@/store'
import api from '@/api'
import { t } from '@/locales'
import { SvgIcon } from '@/components/common'

const currentPage = ref<number>(1)
const pageSize = 20
const wfStore = useWfStore()
const { activeUuid, myWorkflows, publicWorkflows, selectedType } = storeToRefs<any>(wfStore)
const authStore = useAuthStore()
const authStoreRef = ref<AuthState>(authStore)

async function initAll() {
  await loadWfComponents()
  await initMyList()
  await initPublicList()
}

async function initWhenNotLogin() {
  await loadWfComponents()
  await initPublicList()
}

async function loadWfComponents() {
  if (wfStore.wfComponents.length > 0)
    return

  console.log('load wf components')
  const { data: components } = await api.workflowComponents<Workflow.WorkflowComponent[]>()
  if (components && components.length > 0)
    wfStore.setWorkflowComponents(components)
  else
    console.log('workflow components is null')
}

async function initMyList() {
  if (wfStore.loadingMyWorkflows || wfStore.myWorkflows.length > 0)
    return
  console.log('load my workflows')
  wfStore.setLoadingMyWorkflows(true)
  try {
    const { data } = await api.workflowSearchMine<Workflow.InfoListResp>('', currentPage.value, pageSize)
    console.log('loaded my workflows')
    if (data.records) {
      wfStore.appendWorkflows(data.records, true)
      // 首次打开工作流时，只在列表确实有数据时进入详情。
      if (activeUuid.value === 'default' && myWorkflows.value.length > 0) {
        console.log('首次打开工作流')
        wfStore.setActiveAndGo(myWorkflows.value[0].uuid)
      }
    }
  } catch (e) {
    console.error(e)
  } finally {
    wfStore.setLoadingMyWorkflows(false)
  }
}

async function initPublicList() {
  if (wfStore.loadingPublicWorkflows || wfStore.publicWorkflows.length > 0)
    return
  wfStore.setLoadingPublicWorkflows(true)
  try {
    const { data: publicData } = await api.workflowSearchPublic<Workflow.InfoListResp>('', currentPage.value, pageSize)
    if (publicData.records) {
      wfStore.appendWorkflows(publicData.records, false)
      // 没有私有工作流时，仍然进入第一个可用的公开应用。
      if (activeUuid.value === 'default' && publicWorkflows.value.length > 0) {
        selectedType.value = 'public'
        wfStore.setActiveAndGo(publicWorkflows.value[0].uuid)
      }
    }
  } catch (e) {
    console.error(e)
  } finally {
    wfStore.setLoadingPublicWorkflows(false)
  }
}

function handleAdd(this: any) {
  wfStore.setShowCreateView(true, '')
}

watch(
  () => authStoreRef.value.token,
  (newVal) => {
    if (newVal)
      initMyList()
  },
)

onMounted(() => {
  console.log('workflow list onMounted')
  if (authStoreRef.value.token)
    initAll()
  else
    initWhenNotLogin()
})
</script>

<template>
  <div class="workflow-list flex flex-col h-full">
    <NTabs v-model:value="selectedType" class="workflow-list__tabs" tab-class="h-11" pane-class="h-full" type="line" justify-content="space-evenly">
      <NTabPane name="mine" :tab="t('common.mine')" size="small">
        <div class="workflow-list__pane flex flex-col">
          <div class="px-3 pt-3">
            <NButton class="workflow-list__create" type="primary" strong block @click="handleAdd">
              <template #icon>
                <SvgIcon icon="ri:add-line" />
              </template>
              {{ t('workflow.newWorkflow') }}
            </NButton>
            <div class="workflow-list__count">
              {{ myWorkflows.length }} {{ t('workflow.workflowCount') }}
            </div>
          </div>
          <SubList :list="myWorkflows" :active-wf-uuid="activeUuid" />
        </div>
      </NTabPane>
      <NTabPane name="public" :tab="t('common.public')">
        <div class="workflow-list__pane flex flex-col">
          <div class="workflow-list__count px-3 pt-3">
            {{ publicWorkflows.length }} {{ t('workflow.workflowCount') }}
          </div>
          <SubList :list="publicWorkflows" :active-wf-uuid="activeUuid" />
        </div>
      </NTabPane>
    </NTabs>
  </div>
</template>

<style scoped>
.workflow-list {
  color: var(--zhimesh-text);
  background: transparent;
}

.workflow-list__count {
  color: var(--zhimesh-text-muted);
  font-size: 12px;
}

.workflow-list__tabs {
  min-height: 0;
  flex: 1;
}

.workflow-list__pane {
  height: 100%;
  min-height: 0;
}

.workflow-list__tabs :deep(.n-tabs-pane-wrapper) {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.workflow-list__tabs :deep(.n-tab-pane) {
  height: 100%;
  overflow: hidden;
}

.workflow-list__create {
  height: 36px;
  border-radius: 10px;
  box-shadow: none;
}

.workflow-list__count {
  padding-top: 10px;
  padding-bottom: 10px;
}
</style>
