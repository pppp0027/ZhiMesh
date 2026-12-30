<script lang="ts" setup>
import { t } from '@/locales'
import { emptyCharacter } from '@/utils/functions'

interface Props {
  character: Chat.Character
}
const props = withDefaults(defineProps<Props>(), {
  character: () => emptyCharacter(),
})
</script>

<template>
  <header class="chat-title-header">
    <div class="chat-title-header-inner">
      <div class="chat-title-copy">
        <h1>{{ props.character?.title || t('chat.newCharacter') }}</h1>
      </div>
    </div>
  </header>
</template>

<style scoped lang="less">
/* 原型 chat-top：54px、标题左对齐 15/600、浅灰白底 */
.chat-title-header {
  position: sticky;
  z-index: 20;
  top: 0;
  border-bottom: 1px solid var(--zhimesh-border);
  background: var(--zhimesh-page-bg);
}

.chat-title-header-inner {
  display: flex;
  min-height: 48px;
  align-items: center;
  gap: 12px;
  padding: 0 24px;
}

.chat-title-copy {
  display: flex;
  min-width: 0;
  align-items: center;
}

.chat-title-copy h1 {
  margin: 0;
  overflow: hidden;
  color: var(--zhimesh-text-2);
  font-size: 14px;
  font-weight: 500;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
