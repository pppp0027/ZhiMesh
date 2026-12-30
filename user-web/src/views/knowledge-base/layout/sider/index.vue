<script setup lang='ts'>
import type { CSSProperties } from 'vue'
import { computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NLayoutSider } from 'naive-ui'
import List from './List.vue'
import { AppSidebar } from '@/components/common'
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
    :collapsed="collapsed" :collapsed-width="0" :width="264" :show-trigger="false"
    position="absolute" bordered class="user-section-sider knowledge-sider" :style="getMobileClass" @update-collapsed="handleUpdateCollapsed"
  >
    <div class="relative flex flex-col h-full" :style="mobileSafeArea">
      <AppSidebar collapsible @collapse="handleUpdateCollapsed" @new-chat="goNewChat">
        <div class="knowledge-sider-create">
          <NButton type="primary" block @click="$router.push({ name: 'KnowledgeBaseManage' })">
            {{ t('knowledgeBase.createKb') }}
          </NButton>
        </div>
        <List class="flex-1 min-h-0" />
        <template #footer>
          <div class="knowledge-sider-footer">
            <div class="knowledge-manage-action">
              <NButton secondary block @click="$router.push({ name: 'KnowledgeBaseManage' })">
                {{ t('chat.knowledgeBaseManage') }}
              </NButton>
            </div>
            <div class="knowledge-manage-action knowledge-manage-action--minor">
              <NButton quaternary block size="small" @click="$router.push({ name: 'TeamManage' })">
                {{ t('team.manage') }}
              </NButton>
            </div>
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
    <span class="section-sider-reveal__chevron" />
  </button>
  <template v-if="isMobile">
    <div v-show="!collapsed" class="fixed inset-0 z-40 bg-black/40" @click="handleUpdateCollapsed" />
  </template>
</template>

<style scoped>
.section-sider-reveal {
  position: absolute;
  top: 50%;
  left: 0;
  z-index: 65;
  display: flex;
  width: 28px;
  height: 64px;
  padding: 0;
  align-items: center;
  justify-content: center;
  color: var(--zhimesh-text-muted);
  border: 1px solid var(--zhimesh-border);
  border-left: 0;
  border-radius: 0 10px 10px 0;
  background: var(--zhimesh-surface);
  cursor: pointer;
  transform: translateY(-50%);
  transition: color 180ms ease, border-color 180ms ease, background 180ms ease, box-shadow 180ms ease;
}

.section-sider-reveal:hover,
.section-sider-reveal:focus-visible {
  color: var(--zhimesh-primary);
  border-color: var(--zhimesh-border);
  background: var(--zhimesh-surface);
  outline: none;
}

.section-sider-reveal__chevron {
  width: 9px;
  height: 9px;
  border-right: 2.5px solid currentColor;
  border-bottom: 2.5px solid currentColor;
  border-radius: 1px;
  transform: translateX(-2px) rotate(-45deg);
}

.knowledge-sider-create {
  padding: 14px 12px 8px;
  flex: none;
}

.knowledge-sider-create :deep(.n-button) {
  height: 36px;
  border-radius: 10px;
}

.knowledge-sider-footer {
  flex: none;
}

.knowledge-manage-action {
  padding: 4px 12px;
}

.knowledge-manage-action :deep(.n-button) {
  height: 34px;
  border-radius: 8px;
}

.knowledge-manage-action--minor {
  padding-bottom: 6px;
}
</style>
