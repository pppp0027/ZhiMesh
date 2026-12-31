<script setup lang='ts'>
import { ref } from 'vue'
import { NRadio, NRadioGroup } from 'naive-ui'
import { t } from '@/locales'

const emit = defineEmits<Emit>()

const publicOrFavor = ref<string>('publicView')

interface Emit {
  (ev: 'displayChange', value: string): void
}
function handleDisplayChange(value: string) {
  emit('displayChange', value)
  publicOrFavor.value = value
}
</script>

<template>
  <header class="gallery-header left-0 top-0 z-30">
    <div class="gallery-header-inner">
      <div class="gallery-view-switch">
        <NRadioGroup
          :value="publicOrFavor" name="displayStyleRadioGroup" size="small"
          @update:value="handleDisplayChange"
        >
          <NRadio value="publicView">
            {{ t('gallery.publicImage') }}
          </NRadio>
          <NRadio value="favView">
            {{ t('gallery.myLikes') }}
          </NRadio>
        </NRadioGroup>
      </div>
    </div>
  </header>
</template>

<style scoped>
.gallery-header {
  flex: none;
  border-bottom: 1px solid var(--zhimesh-border);
  background: var(--zhimesh-page-bg);
}

.gallery-header-inner {
  display: flex;
  min-height: 52px;
  max-width: 1120px;
  margin: 0 auto;
  padding: 8px 32px;
  align-items: center;
  justify-content: space-between;
}

.gallery-view-switch {
  display: flex;
  padding: 3px;
  border-radius: 8px;
  background: var(--zhimesh-surface-2);
}

.gallery-view-switch :deep(.n-radio-group) {
  gap: 2px;
}

.gallery-view-switch :deep(.n-radio) {
  margin: 0;
  padding: 4px 12px;
  border-radius: 6px;
  font-size: 12px;
}

.gallery-view-switch :deep(.n-radio--checked) {
  background: var(--zhimesh-surface);
  box-shadow: var(--zhimesh-shadow-light);
  font-weight: 500;
}

.gallery-view-switch :deep(.n-radio__dot) {
  display: none;
}

@media (max-width: 767px) {
  .gallery-header-inner {
    padding: 8px 14px;
  }
}
</style>
