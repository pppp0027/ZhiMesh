<script setup lang='ts'>
import { computed, ref } from 'vue'
import { NButton, NCol, NInput, NRow } from 'naive-ui'
import { useAuthStore, useDrawStore } from '@/store'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { t } from '@/locales'
interface Emit {
  (e: 'submit', prompt: string): void
}
const emit = defineEmits<Emit>()
const drawStore = useDrawStore()
const authStore = useAuthStore()
const prompt = ref<string>('')
const { isMobile } = useBasicLayout()

// inteacting method: Generate image
function handleEnter(event: KeyboardEvent) {
  if (!isMobile.value) {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault()
      handleSubmit()
    }
  } else {
    if (event.key === 'Enter' && event.ctrlKey) {
      event.preventDefault()
      handleSubmit()
    }
  }
}

function handleSubmit() {
  if (!authStore.token) {
    authStore.setLoginView(true)
    return
  }
  drawStore.setLoading(true)
  setTimeout(() => {
    drawStore.setLoading(false)
  }, 10000)
  emit('submit', prompt.value)
  prompt.value = ''
}

const placeholder = computed(() => {
  if (isMobile.value)
    return t('draw.placeholderMobile')
  return t('draw.placeholder')
})

const buttonDisabled = computed(() => {
  return !prompt.value || prompt.value.trim() === '' || drawStore.loading
})
</script>

<template>
  <NRow class="pb-3">
    <NCol :span="24">
      <div class="flex items-center justify-between space-x-2">
        <NInput
          v-model:value="prompt" type="textarea" :placeholder="placeholder"
          :autosize="{ minRows: 3, maxRows: isMobile ? 4 : 8 }" @keypress="handleEnter"
        />
      </div>
    </NCol>
  </NRow>
  <NRow>
    <NCol>
      <NButton type="primary" :disabled="buttonDisabled" @click="handleSubmit">
        {{ t('common.submit') }}
      </NButton>
    </NCol>
  </NRow>
</template>
