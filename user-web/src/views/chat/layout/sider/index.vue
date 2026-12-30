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
    ms.warning(t('chat.characterReachLimit50'), {
      duration: 1000,
    })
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
    :collapsed="collapsed" :collapsed-width="0" :width="264" :show-trigger="false"
    position="absolute" class="conversation-sider" :style="getMobileClass" @update-collapsed="handleUpdateCollapsed"
  >
    <div class="flex flex-col h-full" :style="mobileSafeArea">
      <AppSidebar collapsible @collapse="handleUpdateCollapsed">
        <template #action>
          <template v-if="conversationEnabled">
            <button
              type="button" class="sidebar-new-chat-btn"
              :disabled="!chatStore.getCurCharacter || creatingConversation"
              @click="handleAddConversation"
            >
              <SvgIcon icon="ri:add-line" />
              <span>{{ t('chat.newConversation') }}</span>
            </button>
            <button type="button" class="sider-secondary-action" @click="handleAddCharacter">
              <SvgIcon icon="ri:user-add-line" />
              <span>{{ t('chat.newOtherCharacter') }}</span>
            </button>
          </template>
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
    <span class="section-sider-reveal__chevron" />
  </button>
  <template v-if="isMobile">
    <div v-show="!collapsed" class="fixed inset-0 z-40 bg-black/40" @click="handleUpdateCollapsed" />
  </template>
</template>

<style scoped>
.sider-secondary-action {
  display: flex;
  width: 100%;
  height: 34px;
  margin-top: 6px;
  padding: 0 14px;
  align-items: center;
  gap: 8px;
  border: 0;
  border-radius: 8px;
  color: var(--zhimesh-text-2);
  background: transparent;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.13s ease;
}

.sider-secondary-action:hover,
.sider-secondary-action:focus-visible {
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface-3);
  outline: none;
}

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
</style>
