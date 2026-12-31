<script setup lang="ts">
import { NButton } from 'naive-ui'
import { SvgIcon } from '@/components/common'
import { t } from '@/locales'

interface Props {
  answer: Chat.ChatMessage
}

defineProps<Props>()

const emit = defineEmits<{
  (event: 'memory', uuid: string): void
  (event: 'reference', uuid: string): void
  (event: 'graph', uuid: string): void
  (event: 'keyword', uuid: string): void
}>()
</script>

<template>
  <NButton
    v-if="!answer.loading && answer.isRefMemoryEmbedding"
    class="message-action-link" size="tiny" quaternary
    @click="emit('memory', answer.uuid)"
  >
    <template #icon>
      <SvgIcon icon="ri:brain-line" />
    </template>
    {{ t('chat.memory') }}
  </NButton>
  <NButton
    v-if="!answer.loading && answer.isRefEmbedding"
    class="message-action-link" size="tiny" quaternary
    @click="emit('reference', answer.uuid)"
  >
    <template #icon>
      <SvgIcon icon="ri:book-open-line" />
    </template>
    {{ t('chat.reference') }}
  </NButton>
  <NButton
    v-if="!answer.loading && answer.isRefGraph"
    class="message-action-link" size="tiny" quaternary
    @click="emit('graph', answer.uuid)"
  >
    <template #icon>
      <SvgIcon icon="ri:mind-map" />
    </template>
    {{ t('chat.graph') }}
  </NButton>
  <NButton
    v-if="!answer.loading && answer.isRefBm25"
    class="message-action-link" size="tiny" quaternary
    @click="emit('keyword', answer.uuid)"
  >
    <template #icon>
      <SvgIcon icon="ri:search-eye-line" />
    </template>
    {{ t('chat.keyword') }}
  </NButton>
</template>
