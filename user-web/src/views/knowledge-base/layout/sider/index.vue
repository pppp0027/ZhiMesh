<script setup lang='ts'>
import type { CSSProperties } from 'vue'
import { computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NLayoutSider } from 'naive-ui'
import List from './List.vue'
import { AppSidebar, SvgIcon } from '@/components/common'
import { useAppStore, useChatStore } from '@/store'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { t } from '@/locales'

const appStore = useAppStore()
const chatStore = useChatStore()
const router = useRouter()

function goNewChat() {
  router.push({
    name: 'ChatDetail',
    params: { uuid: chatStore.active },
    query: chatStore.activeConversationUuid ? { conversation: chatStore.activeConversationUuid } : {},
  })
}

const { isMobile } = useBasicLayout()
const collapsed = computed(() => appStore.pageSiderCollapsed.knowledgeBase)

function handleUpdateCollapsed() {
  appStore.setPageSiderCollapsed('knowledgeBase', !collapsed.value)
}

const getMobileClass = computed<CSSProperties>(() => {
  if (isMobile.value) {
    return {
      position: 'fixed',
      top: '0',
      bottom: '0',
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
      paddingBottom: '0',
      boxSizing: 'border-box',
    }
  }
  return {}
})

watch(
  isMobile,
  (val) => {
    appStore.setPageSiderCollapsed('knowledgeBase', val)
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
    position="absolute" bordered class="user-section-sider knowledge-sider" :style="getMobileClass" @update-collapsed="handleUpdateCollapsed"
  >
    <div class="relative flex flex-col h-full" :style="mobileSafeArea">
      <AppSidebar collapsible @collapse="handleUpdateCollapsed" @new-chat="goNewChat">
        <template #action>
          <button
            type="button"
            class="sidebar-new-chat-btn"
            @click="$router.push({ name: 'KnowledgeBaseManage' })"
          >
            <SvgIcon icon="ri:folder-settings-line" />
            <span>{{ t('chat.knowledgeBaseManage') }}</span>
          </button>
        </template>
        <List class="flex-1 min-h-0" />
        <template #footer>
          <div class="kb-sider-team-wrap">
            <button
              type="button"
              class="kb-sider-team-row"
              @click="$router.push({ name: 'TeamManage' })"
            >
              <SvgIcon icon="ri:team-line" />
              <span>{{ t('team.manage') }}</span>
            </button>
          </div>
        </template>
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
</template>

<style scoped>
.kb-sider-team-wrap {
  padding: 4px 10px 0;
}

.kb-sider-team-row {
  display: flex;
  width: 100%;
  height: 34px;
  align-items: center;
  gap: 9px;
  padding: 0 10px;
  border: 0;
  border-radius: 8px;
  color: var(--zhimesh-text-2);
  background: transparent;
  font: inherit;
  font-size: 13.5px;
  text-align: left;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.kb-sider-team-row:hover,
.kb-sider-team-row:focus-visible {
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface-3);
  outline: none;
}

.kb-sider-team-row :deep(.iconify) {
  font-size: 16px;
  color: var(--zhimesh-text-3);
}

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
