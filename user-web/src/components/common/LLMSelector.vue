<script setup lang="ts">
import { computed, h, ref } from 'vue'
import { NButton, NDropdown, NTooltip } from 'naive-ui'
import type { DropdownOption } from 'naive-ui'
import PlatformAvatar from '@/components/common/PlatformAvatar.vue'
import SvgIcon from '@/components/common/SvgIcon/index.vue'
import { useAppStore } from '@/store'
import { getModelThinking, modelSupportsImage, modelSupportsWebSearch } from '@/utils/functions'
import api from '@/api'
import { t } from '@/locales'

interface Props {
  nameOnly?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  nameOnly: false,
})

const appStore = useAppStore()
const isRefreshing = ref(false)

const currentLLM = computed(() => {
  const id = appStore.selectedLLM.modelId
  return (id ? appStore.getLLMById(id) : undefined) || appStore.selectedLLM
})

function renderLabel(option: DropdownOption) {
  const val = option.value as string
  const llm = appStore.getLLMById(val)
  const isUnhealthy = llm?.healthStatus === 'UNHEALTHY'
  const platformLabel = llm?.platformTitle || llm?.modelPlatform || ''
  const children = [
    h(
      'span',
      {
        'class': `model-health-dot ${isUnhealthy ? 'is-unhealthy' : 'is-healthy'}`,
        'aria-label': isUnhealthy ? t('common.fail') : t('common.enable'),
      },
    ),
    h(
      PlatformAvatar,
      {
        name: llm?.modelPlatform,
        label: platformLabel,
        host: llm?.platformHost,
        iconUrl: llm?.platformIconUrl,
        size: 22,
      },
    ),
    h(
      'span',
      {
        class: `model-option-name${option.disabled ? ' is-disabled' : ''}`,
      },
      option.label as string,
    ),
  ]

  const capabilityIcons = []
  if (modelSupportsImage(llm)) {
    capabilityIcons.push(
      h('span', { class: 'model-cap-icon', title: t('chat.capabilityImage') }, [
        h(SvgIcon, { icon: 'ri:image-line' }),
      ]),
    )
  }
  if (getModelThinking(llm).mode !== 'NONE') {
    capabilityIcons.push(
      h('span', { class: 'model-cap-icon', title: t('chat.capabilityThinking') }, [
        h(SvgIcon, { icon: 'ri:sparkling-line' }),
      ]),
    )
  }
  if (modelSupportsWebSearch(llm)) {
    capabilityIcons.push(
      h('span', { class: 'model-cap-icon', title: t('chat.capabilityWebSearch') }, [
        h(SvgIcon, { icon: 'ri:global-line' }),
      ]),
    )
  }
  if (llm?.isFree) {
    capabilityIcons.push(
      h('span', { class: 'model-cap-free' }, t('chat.capabilityFree')),
    )
  }
  if (capabilityIcons.length > 0) {
    children.push(h('span', { class: 'model-option-caps' }, capabilityIcons))
  }
  if (isUnhealthy) {
    return h(NTooltip, { placement: 'right' }, {
      trigger: () => h('div', { class: 'model-option' }, children),
      default: () => llm?.healthReason || 'Unavailable',
    })
  }
  return h('div', { class: 'model-option' }, children)
}

function handleSelect(key: string | number) {
  appStore.setSelectedLLM(`${key}`)
}

async function handleVisibilityChange(show: boolean) {
  if (!show || isRefreshing.value)
    return
  isRefreshing.value = true
  try {
    const response = await api.loadLLMs<AiModelInfo[]>()
    appStore.setLLMs(response.data)
  } catch (error) {
    console.error('Failed to refresh the available model list', error)
  } finally {
    isRefreshing.value = false
  }
}
</script>

<template>
  <NDropdown
    size="small" placement="top-start" trigger="click" :show-arrow="false" :render-label="renderLabel"
    :options="appStore.llms" @select="handleSelect" @update:show="handleVisibilityChange"
  >
    <NButton :quaternary="props.nameOnly" icon-placement="right" :loading="isRefreshing" class="llm-selector-trigger">
      <PlatformAvatar
        v-if="!props.nameOnly && currentLLM"
        class="mr-1.5"
        :name="currentLLM.modelPlatform"
        :label="currentLLM.platformTitle"
        :host="currentLLM.platformHost"
        :icon-url="currentLLM.platformIconUrl"
        :size="20"
      />
      <span class="model-selector-label">{{ currentLLM?.modelTitle || currentLLM?.modelName || t('draw.noModel') }}</span>
      <SvgIcon class="model-selector-caret" icon="ri:arrow-down-s-line" />
    </NButton>
  </NDropdown>
</template>

<style>
.model-option {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 8px;
  padding: 2px 0;
}

.model-health-dot {
  width: 6px;
  height: 6px;
  flex: 0 0 6px;
  border-radius: 50%;
  background: var(--zhimesh-success);
}

.model-health-dot.is-unhealthy {
  background: var(--zhimesh-danger);
}

.model-option-name {
  min-width: 0;
  overflow: hidden;
  color: inherit;
  font-size: 13.5px;
  font-weight: 500;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.model-selector-label {
  line-height: 1.4;
  white-space: nowrap;
}

.model-selector-caret {
  margin-left: 4px;
  font-size: 14px;
  color: var(--zhimesh-text-3);
  flex: none;
}

.model-option-name.is-disabled {
  opacity: 0.52;
}

.model-option-caps {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  padding-left: 8px;
  flex: none;
}

.model-cap-icon {
  display: inline-flex;
  align-items: center;
  color: var(--zhimesh-text-3);
  font-size: 13px;
}

.model-cap-free {
  padding: 0 5px;
  border-radius: 4px;
  color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft);
  font-size: 10.5px;
  line-height: 17px;
  font-weight: 500;
}
</style>
