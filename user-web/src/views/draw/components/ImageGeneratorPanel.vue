<script setup lang='ts'>
import { computed, ref, watch } from 'vue'
import { NCol, NRadio, NRadioGroup, NRow, NSpace, useMessage } from 'naive-ui'
import SearchInput from '@/views/draw/components/SearchInput.vue'
import { checkProcess } from '@/views/draw/helper'
import { useAppStore, useDrawStore } from '@/store'
import api from '@/api'
import { t } from '@/locales'
import { emptyDraw } from '@/utils/functions'

interface Emit {
  (e: 'submitted'): void
}

const DEFAULT_SIZES = ['1024x1024', '1024x1536', '1536x1024']
const DEFAULT_QUALITIES = ['auto', 'low', 'medium', 'high']

const emit = defineEmits<Emit>()
const appStore = useAppStore()
const drawStore = useDrawStore()
const ms = useMessage()

const imageSizes = computed<string[]>(() => {
  const sizes = appStore.selectedImageModel?.spec?.sizes
  if (!Array.isArray(sizes) || sizes.length === 0)
    return DEFAULT_SIZES
  const normalized = sizes
    .map((item: any) => (typeof item === 'string' ? item : item?.value))
    .filter((item: any): item is string => typeof item === 'string' && item.trim().length > 0)
  return normalized.length > 0 ? normalized : DEFAULT_SIZES
})

const imageQualities = computed<string[]>(() => {
  const qualities = appStore.selectedImageModel?.spec?.qualities
  return Array.isArray(qualities) && qualities.length > 0 ? qualities : DEFAULT_QUALITIES
})

const maxImages = computed<number>(() => {
  const raw = Number(appStore.selectedImageModel?.spec?.max_images)
  return Number.isFinite(raw) && raw >= 1 ? Math.min(8, Math.floor(raw)) : 1
})

const imageCountOptions = computed<number[]>(() =>
  Array.from({ length: maxImages.value }, (_, index) => index + 1),
)

const selectedImageSize = ref<string>(imageSizes.value[0])
const selectedImageQuality = ref<string>(
  imageQualities.value.includes('medium') ? 'medium' : imageQualities.value[0],
)
const selectedImageNumber = ref<number>(1)

watch(
  [imageSizes, imageQualities, maxImages],
  ([sizes, qualities, maxCount]) => {
    if (!sizes.includes(selectedImageSize.value))
      selectedImageSize.value = sizes[0]
    if (!qualities.includes(selectedImageQuality.value))
      selectedImageQuality.value = qualities.includes('medium') ? 'medium' : qualities[0]
    if (selectedImageNumber.value > maxCount)
      selectedImageNumber.value = maxCount
  },
  { immediate: true },
)

async function handleSubmit(prompt: string) {
  const modelName = appStore.selectedImageModel?.modelName
  if (!modelName) {
    ms.warning(t('draw.noModel'))
    return
  }
  try {
    const resp = await api.imageGenerate<CreateImageResult>({
      interactingMethod: 1,
      modelName,
      prompt,
      size: selectedImageSize.value,
      number: selectedImageNumber.value,
      quality: selectedImageQuality.value,
    })
    const uuid = resp.data.uuid
    drawStore.setLoadingUuid(uuid)

    const draw = emptyDraw()
    draw.uuid = uuid
    draw.prompt = prompt
    draw.aiModelName = modelName
    drawStore.pushOne(draw)

    emit('submitted')

    setTimeout(() => {
      checkProcess(uuid)
    }, 5000)
  } catch (error: any) {
    const e = error as { message: string }
    ms.error(e.message)
  }
}
</script>

<template>
  <div>
    <NRow class="pt-4 pb-3">
      <NCol :span="2" class="min-w-fit pr-4">
        {{ t('common.imageSize') }}
      </NCol>
      <NCol :span="20">
        <NRadioGroup v-model:value="selectedImageSize" name="imageSizeGroup">
          <NSpace>
            <NRadio v-for="imageSize in imageSizes" :key="imageSize" :value="imageSize">
              {{ imageSize }}
            </NRadio>
          </NSpace>
        </NRadioGroup>
      </NCol>
    </NRow>
    <NRow v-if="imageQualities.length > 0" class="pb-3">
      <NCol :span="2" class="min-w-fit pr-4">
        {{ t('common.imageQuality') }}
      </NCol>
      <NCol :span="20">
        <NRadioGroup v-model:value="selectedImageQuality" name="imageQualityGroup">
          <NSpace>
            <NRadio v-for="quality in imageQualities" :key="quality" :value="quality">
              {{ quality }}
            </NRadio>
          </NSpace>
        </NRadioGroup>
      </NCol>
    </NRow>
    <NRow v-if="maxImages > 1" class="pb-3">
      <NCol :span="2" class="min-w-fit pr-4">
        {{ t('common.imageCount') }}
      </NCol>
      <NCol :span="20">
        <NRadioGroup v-model:value="selectedImageNumber" name="imageCountGroup">
          <NSpace>
            <NRadio v-for="count in imageCountOptions" :key="count" :value="count">
              {{ count }}
            </NRadio>
          </NSpace>
        </NRadioGroup>
      </NCol>
    </NRow>
    <SearchInput @submit="handleSubmit" />
  </div>
</template>
