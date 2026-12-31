<template>
  <div class="local-storage-panel">
    <p class="local-storage-desc">{{ t('system.localStorageContent') }}</p>
    <n-button type="primary" :loading="loading" @click="activeSetting">
      {{ t('system.useThisStorage') }}
    </n-button>
  </div>
</template>

<script lang="ts" setup>
  import { ref } from 'vue'
  import { useMessage } from 'naive-ui'
  import api from '@/api/sysConfig.js'
  import { t } from '@/locales'

  interface Emit {
    (e: 'reload'): void
  }
  const emit = defineEmits<Emit>()
  const loading = ref(false)
  const message = useMessage()

  async function activeSetting() {
    if (loading.value) return
    loading.value = true
    try {
      await api.edit({ name: 'storage_location', value: '1' })
      message.success(t('system.localStorageSuccess'))
      emit('reload')
    } catch {
      message.error(t('system.settingFailed'))
    } finally {
      loading.value = false
    }
  }
</script>

<style lang="less" scoped>
  .local-storage-panel {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 16px;
  }

  .local-storage-desc {
    margin: 0;
    color: var(--zhimesh-text-2);
    font-size: 13.5px;
    line-height: 1.65;
  }
</style>
