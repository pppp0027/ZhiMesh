<script lang="ts" setup>
import { computed, ref } from 'vue'
import EditConv from './EditConv.vue'
import { SvgIcon } from '@/components/common'
import { useAuthStore, useChatStore } from '@/store'
import { t } from '@/locales'
import { emptyCharacter } from '@/utils/functions'

interface Props {
  character: Chat.Character
}
const props = withDefaults(defineProps<Props>(), {
  character: () => emptyCharacter(),
})

const authStore = useAuthStore()
const chatStore = useChatStore()
const showEditModal = ref(false)

const hasRealCharacter = computed(() => Boolean(props.character?.uuid && props.character.uuid !== 'default'))
const kbCount = computed(() => props.character?.characterKnowledgeList?.length || 0)
const toolCount = computed(() => props.character?.mcpIds?.length || 0)
const activeConversationTitle = computed(() => {
  if (!chatStore.activeConversationUuid)
    return ''
  return chatStore.conversations.find(item => item.uuid === chatStore.activeConversationUuid)?.title || ''
})

function openCharacterConfig() {
  if (!authStore.checkLoginOrShow() || !hasRealCharacter.value)
    return
  showEditModal.value = true
}
</script>

<template>
  <header class="chat-title-header">
    <div class="chat-title-header-inner">
      <div class="chat-title-copy">
        <span class="chat-title-badge" aria-hidden="true">
          <SvgIcon icon="ri:robot-2-line" />
        </span>
        <h1 class="chat-title-name">{{ props.character?.title || t('chat.newCharacter') }}</h1>
        <span v-if="activeConversationTitle" class="chat-title-sep" aria-hidden="true">/</span>
        <span v-if="activeConversationTitle" class="chat-title-conv" :title="activeConversationTitle">
          {{ activeConversationTitle }}
        </span>
      </div>

      <div v-if="hasRealCharacter" class="chat-title-meta">
        <button
          v-if="kbCount > 0"
          type="button"
          class="chat-header-chip"
          :title="t('chat.configCharacterKnowledge')"
          @click="openCharacterConfig"
        >
          <SvgIcon icon="ri:book-2-line" />
          <span>{{ t('chat.knowledgeBase') }} {{ kbCount }}</span>
        </button>
        <button
          v-if="toolCount > 0"
          type="button"
          class="chat-header-chip"
          :title="t('chat.configMcp')"
          @click="openCharacterConfig"
        >
          <SvgIcon icon="ri:tools-line" />
          <span>{{ t('chat.tools') }} {{ toolCount }}</span>
        </button>
        <button
          type="button"
          class="chat-header-config-btn"
          :aria-label="t('chat.configureCharacter')"
          :title="t('chat.configureCharacter')"
          @click="openCharacterConfig"
        >
          <SvgIcon icon="ri:equalizer-line" />
          <span>{{ t('chat.configureCharacter') }}</span>
        </button>
      </div>
    </div>
    <EditConv
      v-if="hasRealCharacter"
      v-model:show-modal="showEditModal"
      :character="props.character"
      @show-modal="show => showEditModal = show"
    />
  </header>
</template>

<style scoped lang="less">
.chat-title-header {
  position: sticky;
  z-index: 20;
  top: 0;
  border-bottom: 1px solid var(--zhimesh-border);
  background: var(--zhimesh-page-bg);
}

.chat-title-header-inner {
  display: flex;
  min-height: 52px;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 24px;
}

.chat-title-copy {
  display: flex;
  min-width: 0;
  flex: 1;
  align-items: center;
  gap: 9px;
}

.chat-title-badge {
  display: grid;
  width: 26px;
  height: 26px;
  flex: none;
  place-items: center;
  border-radius: 7px;
  color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft);
  font-size: 14px;
}

.chat-title-name {
  margin: 0;
  flex: none;
  max-width: 260px;
  overflow: hidden;
  color: var(--zhimesh-text);
  font-size: 14.5px;
  font-weight: 600;
  letter-spacing: -0.015em;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-title-sep {
  flex: none;
  color: var(--zhimesh-border-strong);
  font-size: 13px;
}

.chat-title-conv {
  min-width: 0;
  overflow: hidden;
  color: var(--zhimesh-text-3);
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-title-meta {
  display: flex;
  flex: none;
  align-items: center;
  gap: 6px;
}

.chat-header-chip,
.chat-header-config-btn {
  display: inline-flex;
  height: 30px;
  padding: 0 10px;
  align-items: center;
  gap: 5px;
  border: 1px solid var(--zhimesh-border);
  border-radius: 8px;
  color: var(--zhimesh-text-2);
  background: var(--zhimesh-surface);
  font: inherit;
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease, background-color 0.15s ease;
}

.chat-header-chip {
  color: var(--zhimesh-primary);
  border-color: transparent;
  background: var(--zhimesh-primary-soft);
}

.chat-header-chip:hover,
.chat-header-chip:focus-visible {
  background: var(--zhimesh-primary-soft-hover);
  outline: none;
}

.chat-header-config-btn:hover,
.chat-header-config-btn:focus-visible {
  color: var(--zhimesh-text);
  border-color: var(--zhimesh-border-strong);
  background: var(--zhimesh-hover);
  outline: none;
}

.chat-header-chip :deep(.iconify),
.chat-header-config-btn :deep(.iconify) {
  font-size: 14px;
}
</style>
