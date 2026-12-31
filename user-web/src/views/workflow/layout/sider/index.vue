<script setup lang='ts'>
import type { CSSProperties } from 'vue'
import { computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NLayoutSider } from 'naive-ui'
import List from './List.vue'
import CreateWorkflow from './CreateWorkflow.vue'
import { AppSidebar, SvgIcon } from '@/components/common'
import { useAppStore, useChatStore, useWfStore } from '@/store'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { t } from '@/locales'

const appStore = useAppStore()
const chatStore = useChatStore()
const wfStore = useWfStore()
const router = useRouter()

function goNewChat() {
  router.push({
    name: 'ChatDetail',
    params: { uuid: chatStore.active },
    query: chatStore.activeConversationUuid ? { conversation: chatStore.activeConversationUuid } : {},
  })
}

function handleAddWorkflow() {
  wfStore.setShowCreateView(true, '')
}

const { isMobile } = useBasicLayout()

const collapsed = computed(() => appStore.pageSiderCollapsed.workflow)

function handleUpdateCollapsed() {
  appStore.setPageSiderCollapsed('workflow', !collapsed.value)
}

const getMobileClass = computed<CSSProperties>(() => {
  if (isMobile.value) {
    return {
      position: 'fixed',
      top: '0',
      bottom: 'calc(68px + env(safe-area-inset-bottom))',
      height: 'auto',
      zIndex: 50,
    }
  }
  return {}
})

const mobileSafeArea = computed(() => {
  if (isMobile.value) {
    return {
      paddingTop: 'env(safe-area-inset-top)',
    }
  }
  return {}
})

watch(
  isMobile,
  (val) => {
    appStore.setPageSiderCollapsed('workflow', val)
  },
  {
    immediate: true,
    flush: 'post',
  },
)
</script>

<template>
  <NLayoutSider
    :collapsed="collapsed" :collapsed-width="0" :width="256" :show-trigger="false"
    position="absolute" bordered class="user-section-sider workflow-sider" :style="getMobileClass" style="z-index: 50" @update-collapsed="handleUpdateCollapsed"
  >
    <div class="flex flex-col h-full" :style="mobileSafeArea">
      <AppSidebar collapsible @collapse="handleUpdateCollapsed" @new-chat="goNewChat">
        <template #action>
          <button type="button" class="sidebar-new-chat-btn" @click="handleAddWorkflow">
            <SvgIcon icon="ri:add-line" />
            <span>{{ t('workflow.newWorkflow') }}</span>
          </button>
        </template>
        <List class="flex-1 min-h-0" />
      </AppSidebar>
    </div>
  </NLayoutSider>
  <button
    v-if="!isMobile && collapsed"
    class="section-sider-reveal"
    type="button"
    :aria-label="t('common.expandSidebar')"
    :title="t('common.expandSidebar')"
    @click="handleUpdateCollapsed"
  >
    <SvgIcon icon="ri:side-bar-line" />
  </button>
  <template v-if="isMobile">
    <div v-show="!collapsed" class="fixed inset-0 z-40 bg-black/45" @click="handleUpdateCollapsed" />
  </template>
  <CreateWorkflow />
</template>

<style scoped>
.section-sider-reveal {
  position: absolute;
  top: 10px;
  left: 12px;
  z-index: 65;
  display: grid;
  width: 32px;
  height: 32px;
  padding: 0;
  place-items: center;
  color: var(--zhimesh-text-2);
  border: 1px solid var(--zhimesh-border);
  border-radius: 8px;
  background: var(--zhimesh-surface);
  font-size: 16px;
  cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease;
}

.section-sider-reveal:hover,
.section-sider-reveal:focus-visible {
  color: var(--zhimesh-primary);
  border-color: var(--zhimesh-border-strong);
  outline: none;
}
</style>
