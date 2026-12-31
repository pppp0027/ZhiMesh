<script setup lang='ts'>
import type { CSSProperties, Ref } from 'vue'
import { computed, inject, ref, watch } from 'vue'
import { NLayoutSider, useMessage } from 'naive-ui'
import List from './List.vue'
import { AppSidebar, SvgIcon } from '@/components/common'
import { useAppStore, useChatStore } from '@/store'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { t } from '@/locales'

const appStore = useAppStore()
const chatStore = useChatStore()
const ms = useMessage()
const { isMobile } = useBasicLayout()
const openCharacterCreator = inject<(tab?: 'presetCharacter' | 'newCharacter') => void>('openCharacterCreator', () => {})
const createConversation = inject<(character?: Chat.Character | null) => Promise<void>>('createConversation', async () => {})
const creatingConversation = inject<Ref<boolean>>('creatingConversation', ref(false))

const collapsed = computed(() => appStore.pageSiderCollapsed.chat)
const conversationEnabled = computed(() => appStore.sysConfigInfo.conversationEnabled)

function handleAddCharacter() {
  if (chatStore.allCharactersCount >= 50) {
    ms.warning(t('chat.characterReachLimit50'), { duration: 1000 })
    return
  }
  openCharacterCreator('presetCharacter')
}

async function handleAddConversation() {
  await createConversation(chatStore.getCurCharacter)
}

function handleUpdateCollapsed() {
  appStore.setPageSiderCollapsed('chat', !collapsed.value)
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
    appStore.setPageSiderCollapsed('chat', val)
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
    position="absolute" class="conversation-sider" :style="getMobileClass" @update-collapsed="handleUpdateCollapsed"
  >
    <div class="flex flex-col h-full" :style="mobileSafeArea">
      <AppSidebar collapsible @collapse="handleUpdateCollapsed">
        <template #action>
          <button
            v-if="conversationEnabled"
            type="button"
            class="sidebar-new-chat-btn"
            :disabled="!chatStore.getCurCharacter || creatingConversation"
            @click="handleAddConversation"
          >
            <SvgIcon icon="ri:edit-box-line" />
            <span>{{ t('chat.newConversation') }}</span>
          </button>
          <button v-else type="button" class="sidebar-new-chat-btn" @click="handleAddCharacter">
            <SvgIcon icon="ri:add-line" />
            <span>{{ t('chat.newChatButton') }}</span>
          </button>
        </template>
        <div class="flex-1 min-h-0 overflow-hidden">
          <List />
        </div>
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
  transition: color 0.15s ease, border-color 0.15s ease, background-color 0.15s ease;
}

.section-sider-reveal:hover,
.section-sider-reveal:focus-visible {
  color: var(--zhimesh-primary);
  border-color: var(--zhimesh-border-strong);
  background: var(--zhimesh-surface);
  outline: none;
}
</style>
