<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NIcon, NInput, NPopover, NSelect, NSwitch, NTooltip } from 'naive-ui'
import { QuestionCircle16Regular } from '@vicons/fluent'
import NodePropertyInput from '../NodePropertyInput.vue'
import ReferComment from '../ReferComment.vue'
import WfLLMSelector from '../WfLLMSelector.vue'
import api from '@/api'
import { t } from '@/locales'
import { useAppStore } from '@/store'
import { getModelThinking, modelSupportsWebSearch } from '@/utils/functions'

interface Props {
  workflow: Workflow.WorkflowInfo
  wfNode: Workflow.WorkflowNode
}

const props = defineProps<Props>()
const nodeConfig = props.wfNode.nodeConfig as Workflow.NodeConfigAgent
const appStore = useAppStore()

const characterOptions = ref<{ label: string; value: string }[]>([])

// Resolve the currently selected model so we can gate capabilities (web search / thinking)
// by what the model actually supports. Reactive on nodeConfig.model_* changes.
const currentLLM = computed(() => appStore.getLLMByPlatformAndName(nodeConfig.model_platform || '', nodeConfig.model_name || ''))
const supportsWebSearch = computed(() => modelSupportsWebSearch(currentLLM.value))
const currentThinking = computed(() => getModelThinking(currentLLM.value))
const reasoningEffortOptions = computed(() => {
  if (currentThinking.value.mode === 'NONE')
    return []
  const supported = currentThinking.value.supportedEfforts?.length
    ? currentThinking.value.supportedEfforts
    : (['medium'] as ActiveReasoningEffort[])
  const efforts: ReasoningEffort[] = currentThinking.value.mode === 'OPTIONAL' ? ['none', ...supported] : [...supported]
  const labels: Record<ReasoningEffort, string> = {
    none: t('chat.effortOff'),
    low: t('chat.effortLow'),
    medium: t('chat.effortMedium'),
    high: t('chat.effortHigh'),
  }
  return efforts.map(effort => ({ label: labels[effort], value: effort }))
})

onMounted(async () => {
  try {
    const { data } = await api.fetchCharacters<{ data: { uuid: string; title: string }[] }>()
    if (data && Array.isArray(data))
      characterOptions.value = data.map((c: any) => ({ label: c.title, value: c.uuid }))
  } catch (e) {
    console.error('Failed to load characters', e)
  }
})

function llmSelected(aiModel: AiModelInfo) {
  nodeConfig.model_name = aiModel.modelName
  nodeConfig.model_platform = aiModel.modelPlatform
  if (!modelSupportsWebSearch(aiModel) && nodeConfig.enable_web_search)
    nodeConfig.enable_web_search = false
  if (getModelThinking(aiModel).mode === 'NONE')
    nodeConfig.reasoning_effort = undefined
}
</script>

<template>
  <div class="flex flex-col w-full">
    <NodePropertyInput :workflow="workflow" :wf-node="wfNode" />

    <!-- Character 选择器 -->
    <div class="mt-6">
      <div class="text-xl mb-1">
        {{ t('workflow.characterLabel') }}
      </div>
      <NSelect
        v-model:value="nodeConfig.character_uuid"
        :options="characterOptions"
        filterable
        :placeholder="t('workflow.selectCharacter')"
      />
    </div>

    <!-- 可选会话；留空时 AgentNode 严格无状态 -->
    <div class="mt-6">
      <div class="text-xl mb-1">
        {{ t('workflow.conversationUuidLabel') }}
      </div>
      <NInput
        v-model:value="nodeConfig.conversation_uuid"
        clearable
        :placeholder="t('workflow.conversationUuidPlaceholder')"
      />
      <div class="mt-1 text-xs text-gray-500">
        {{ t('workflow.conversationUuidHint') }}
      </div>
    </div>

    <!-- 模型选择器（可选） -->
    <div class="mt-6">
      <div class="text-xl mb-1">
        {{ t('common.model') }}
      </div>
      <WfLLMSelector :model-platform="nodeConfig.model_platform" :model-name="nodeConfig.model_name" @llm-selected="llmSelected" />
    </div>

    <!-- 思考强度（仅推理模型展示） -->
    <div v-if="reasoningEffortOptions.length > 0" class="mt-6">
      <div class="text-xl mb-1">
        {{ t('workflow.reasoningEffort') }}
      </div>
      <NSelect
        v-model:value="nodeConfig.reasoning_effort"
        clearable
        :options="reasoningEffortOptions"
        :placeholder="t('workflow.reasoningEffortInherit')"
      />
    </div>

    <!-- Prompt 模板 -->
    <div class="mt-6">
      <div class="text-xl mb-1">
        {{ t('common.promptLabel') }}
        <NTooltip trigger="hover">
          <template #trigger>
            <NIcon style="padding-top: 0.1rem">
              <QuestionCircle16Regular />
            </NIcon>
          </template>
          <div>{{ t('workflow.promptEmptyUsePrevious') }}</div>
        </NTooltip>
      </div>
      <div class="flex flex-col">
        <ReferComment />
        <NInput v-model:value="nodeConfig.prompt" type="textarea" :autosize="{ minRows: 3, maxRows: 10 }" />
      </div>
    </div>

    <!-- 功能开关 -->
    <div class="mt-6 flex flex-col gap-3">
      <div class="text-xl mb-1">
        {{ t('workflow.capabilities') }}
      </div>
      <div class="flex items-center gap-2">
        <NSwitch v-model:value="nodeConfig.enable_rag" />
        <span>RAG</span>
      </div>
      <div class="flex items-center gap-2">
        <NSwitch v-model:value="nodeConfig.enable_mcp" />
        <span>MCP {{ t('workflow.toolsLabel') }}</span>
      </div>
      <div class="flex items-center gap-2">
        <template v-if="supportsWebSearch">
          <NSwitch v-model:value="nodeConfig.enable_web_search" />
          <span>{{ t('workflow.webSearch') }}</span>
        </template>
        <template v-else>
          <NPopover trigger="hover">
            <template #trigger>
              <div class="flex items-center gap-2 cursor-not-allowed">
                <NSwitch :value="false" disabled />
                <span class="text-gray-400">{{ t('workflow.webSearch') }}</span>
              </div>
            </template>
            <span>{{ t('chat.webSearchNotSupported') }}</span>
          </NPopover>
        </template>
      </div>
    </div>
  </div>
</template>
