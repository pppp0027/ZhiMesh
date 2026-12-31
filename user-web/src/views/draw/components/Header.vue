<script setup lang='ts'>
import { computed, h, ref } from 'vue'
import { NButton, NDropdown, NRadio, NRadioGroup } from 'naive-ui'
import { ApiKeyModal, ImageModelSelector, SvgIcon } from '@/components/common'
import { t } from '@/locales'

const emit = defineEmits<Emit>()
const selectedDisplayStyle = ref<string>('chatStyle')
const showApiKeyModal = ref(false)

interface Emit {
  (ev: 'displayStyleChange', style: string): void
}

function renderIcon(icon: string) {
  return () => h(SvgIcon, { icon, class: 'text-base cursor-pointer' })
}

const menuOptions = computed(() => [
  { label: t('extApi.apiAccess'), key: 'api', icon: renderIcon('carbon:api') },
])

function handleMenuSelect(key: string) {
  if (key === 'api')
    showApiKeyModal.value = true
}

function handleDisplayChange(value: string) {
  selectedDisplayStyle.value = value
  emit('displayStyleChange', value)
}
</script>

<template>
  <header class="draw-header left-0 top-0 z-30">
    <div class="draw-header-inner">
      <div class="flex items-center">
        <ImageModelSelector />
      </div>
      <div class="flex items-center gap-3">
        <div class="draw-view-switch">
          <NRadioGroup
            :value="selectedDisplayStyle" name="displayStyleRadioGroup" size="small"
            @update:value="handleDisplayChange"
          >
            <NRadio value="chatStyle">
              {{ t('draw.chatStyle') }}
            </NRadio>
            <NRadio value="galleryStyle">
              {{ t('draw.galleryStyle') }}
            </NRadio>
          </NRadioGroup>
        </div>
        <span class="draw-header-divider" />
        <NDropdown :options="menuOptions" trigger="click" @select="handleMenuSelect">
          <NButton quaternary circle size="small">
            <template #icon>
              <SvgIcon icon="ri:more-fill" />
            </template>
          </NButton>
        </NDropdown>
      </div>
    </div>
  </header>

  <ApiKeyModal v-model:show="showApiKeyModal" type="draw" uuid="" :title="t('draw.title')" />
</template>

<style scoped>
.draw-header {
  flex: none;
  border-bottom: 1px solid var(--zhimesh-border);
  background: var(--zhimesh-page-bg);
}

.draw-header-inner {
  display: flex;
  min-height: 52px;
  max-width: 1120px;
  margin: 0 auto;
  padding: 8px 32px;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.draw-view-switch {
  display: flex;
  padding: 3px;
  border-radius: 8px;
  background: var(--zhimesh-surface-2);
}

.draw-view-switch :deep(.n-radio-group) {
  gap: 2px;
}

.draw-view-switch :deep(.n-radio) {
  margin: 0;
  padding: 4px 12px;
  border-radius: 6px;
  font-size: 12px;
}

.draw-view-switch :deep(.n-radio--checked) {
  background: var(--zhimesh-surface);
  box-shadow: var(--zhimesh-shadow-light);
  font-weight: 500;
}

.draw-view-switch :deep(.n-radio__dot) {
  display: none;
}

.draw-header-divider {
  width: 1px;
  height: 16px;
  background: var(--zhimesh-border);
}

@media (max-width: 767px) {
  .draw-header-inner {
    padding: 8px 14px;
  }
}
</style>
