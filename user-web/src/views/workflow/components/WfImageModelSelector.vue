<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { NSelect } from 'naive-ui'
import type { SelectOption } from 'naive-ui'
import type { VNodeChild } from 'vue'
import { useAppStore } from '@/store'
import AvatarComponent from '@/views/chat/components/Message/Avatar.vue'
import { emptyAiModel } from '@/utils/functions'

interface Props {
  modelName?: string
  excludeModelNames?: string[]
}
interface Emit {
  (e: 'imageModelSelected', modelName: string): void
}
const props = withDefaults(defineProps<Props>(), {
  modelName: () => emptyAiModel().modelName,
})
const emit = defineEmits<Emit>()
const appStore = useAppStore()

const options = computed(() => {
  if (!props.excludeModelNames?.length)
    return appStore.imageModels
  return appStore.imageModels.filter(item => !props.excludeModelNames!.includes(item.modelName))
})

function renderLabel(option: SelectOption): VNodeChild {
  if (option.type === 'group')
    return option.label as string
  const val = option.value as string
  const modelPlatform = appStore.getImageModelByName(val)?.modelPlatform
  return [
    h('div', { class: 'flex items-center' }, {
      default: () => [
        h(
          AvatarComponent,
          {
            name: modelPlatform,
            imageSize: 20,
          },
        ),
        h(
          'div',
          {
            class: 'ml-1.5',
          },
          { default: () => option.label as string },
        ),
      ],
    }),
  ]
}

const selectedModelName = ref<string>(props.modelName)

function handleSelect(modelName: string) {
  emit('imageModelSelected', modelName)
}

onMounted(() => {
  if (!selectedModelName.value && options.value.length > 0) {
    selectedModelName.value = options.value[0].value
    handleSelect(selectedModelName.value)
  }
})
</script>

<template>
  <NSelect
    v-model:value="selectedModelName" placement="top-start" trigger="click" :show-arrow="true" :options="options"
    :render-label="renderLabel" @update:value="handleSelect"
  />
</template>
