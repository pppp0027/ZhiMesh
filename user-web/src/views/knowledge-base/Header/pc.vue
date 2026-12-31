<script lang="ts" setup>
import { h, ref } from 'vue'
import { NButton, NDropdown } from 'naive-ui'
import { ApiKeyModal, SvgIcon } from '@/components/common'
import { useAuthStore } from '@/store'
import { t } from '@/locales'
import { knowledgeBaseEmptyInfo } from '@/utils/functions'
import KbInfo from '@/views/knowledge-base/Header/KbInfo.vue'

interface Props {
  knowledgeBase: KnowledgeBase.Info
}
withDefaults(defineProps<Props>(), {
  knowledgeBase: () => knowledgeBaseEmptyInfo(),
})
const showEditModal = ref(false)
const showApiKeyModal = ref(false)
const authStore = useAuthStore()

const options = [
  {
    label: t('common.detail'),
    key: 'detail',
    icon: () => h(SvgIcon, { icon: 'carbon:information', class: 'text-base cursor-pointer' }),
  },
  {
    label: t('extApi.apiAccess'),
    key: 'api',
    icon: () => h(SvgIcon, { icon: 'carbon:api', class: 'text-base cursor-pointer' }),
  },
]

function handleSelect(key: string) {
  if (!authStore.checkLoginOrShow())
    return
  if (key === 'detail')
    showEditModal.value = true
  else if (key === 'api')
    showApiKeyModal.value = true
}

function showOrCloseModal(show: boolean) {
  showEditModal.value = show
}
</script>

<template>
  <header class="knowledge-title-header">
    <div class="knowledge-title-header-inner">
      <div class="knowledge-title-group">
        <span class="knowledge-title-badge" aria-hidden="true">
          <SvgIcon icon="ri:book-2-line" />
        </span>
        <h1>{{ knowledgeBase?.title || t('menu.knowledgeBase') }}</h1>
      </div>
      <NDropdown v-if="knowledgeBase?.uuid && knowledgeBase.uuid !== 'default'" :options="options" @select="handleSelect">
        <NButton class="knowledge-header-actions" quaternary circle size="small" :aria-label="t('common.more')">
          <template #icon>
            <SvgIcon icon="ri:more-fill" />
          </template>
        </NButton>
      </NDropdown>
    </div>
    <KbInfo v-if="knowledgeBase && knowledgeBase.uuid" :show-modal="showEditModal" :knowledge-base="knowledgeBase" @showModal="showOrCloseModal" />
    <ApiKeyModal v-model:show="showApiKeyModal" type="knowledge" :uuid="knowledgeBase?.uuid ?? ''" :title="knowledgeBase?.title ?? t('knowledgeBase.knowledgeBase')" />
  </header>
</template>

<style scoped lang="less">
.knowledge-title-header {
  position: sticky;
  z-index: 20;
  top: 0;
  border-bottom: 1px solid var(--zhimesh-border);
  background: var(--zhimesh-page-bg);
}

.knowledge-title-header-inner {
  display: flex;
  min-height: 52px;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 24px;
}

.knowledge-title-group {
  display: flex;
  flex: 1;
  min-width: 0;
  align-items: center;
  gap: 9px;
}

.knowledge-title-badge {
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

.knowledge-title-group h1 {
  max-width: min(60vw, 640px);
  margin: 0;
  overflow: hidden;
  color: var(--zhimesh-text);
  font-size: 14.5px;
  font-weight: 600;
  letter-spacing: -0.015em;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.knowledge-header-actions {
  flex: none;
  color: var(--zhimesh-text-3);
}
</style>
