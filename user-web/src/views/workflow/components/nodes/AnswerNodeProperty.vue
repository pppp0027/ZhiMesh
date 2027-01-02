<script setup lang="ts">
import { computed } from 'vue'
import { NIcon, NInput, NSelect, NTooltip } from 'naive-ui'
import { QuestionCircle16Regular } from '@vicons/fluent'
import NodePropertyInput from '../NodePropertyInput.vue'
import ReferComment from '../ReferComment.vue'
import WfLLMSelector from '../WfLLMSelector.vue'
import { useAppStore } from '@/store'
import { getModelThinking } from '@/utils/functions'
import { t } from '@/locales'

interface Props {
  workflow: Workflow.WorkflowInfo
  wfNode: Workflow.WorkflowNode
}

const props = defineProps<Props>()
const nodeConfig = props.wfNode.nodeConfig as Workflow.NodeConfigAnswer
const appStore = useAppStore()

const currentLLM = computed(() => appStore.getLLMByPlatformAndName(nodeConfig.model_platform || '', nodeConfig.model_name || ''))
const reasoningEffortOptions = computed(() => {
  const thinking = getModelThinking(currentLLM.value)
  if (thinking.mode === 'NONE')
    return []
  const supported = thinking.supportedEfforts?.length ? thinking.supportedEfforts : (['medium'] as ActiveReasoningEffort[])
  const efforts: ReasoningEffort[] = thinking.mode === 'OPTIONAL' ? ['none', ...supported] : [...supported]
  const labels: Record<ReasoningEffort, string> = {
    none: t('chat.effortOff'),
    low: t('chat.effortLow'),
    medium: t('chat.effortMedium'),
    high: t('chat.effortHigh'),
  }
  return efforts.map(effort => ({ label: labels[effort], value: effort }))
})

function llmSelected(aiModel: AiModelInfo) {
  nodeConfig.model_name = aiModel.modelName
  nodeConfig.model_platform = aiModel.modelPlatform
  if (getModelThinking(aiModel).mode === 'NONE')
    nodeConfig.reasoning_effort = undefined
}
</script>

<template>
  <div class="flex flex-col w-full">
    <NodePropertyInput :workflow="workflow" :wf-node="wfNode" />
    <div class="mt-6">
      <div class="text-xl mb-1">
        {{ t('common.model') }}
      </div>
      <div>
        <WfLLMSelector :model-platform="nodeConfig.model_platform" :model-name="nodeConfig.model_name" @llm-selected="llmSelected" />
      </div>
    </div>
    <div v-if="reasoningEffortOptions.length > 0" class="mt-6">
      <div class="text-xl mb-1">
        {{ t('workflow.reasoningEffort') }}
      </div>
      <div>
        <NSelect
          v-model:value="nodeConfig.reasoning_effort"
          clearable
          :options="reasoningEffortOptions"
          :placeholder="t('workflow.reasoningEffortInherit')"
        />
      </div>
    </div>
    <div class="mt-6">
      <div class="text-xl mb-1">
        {{ t('common.prompt') }}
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
  </div>
</template>
