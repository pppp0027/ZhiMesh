<template>
  <div>
  <header class="zhimesh-page-head">
    <div>
      <h1>{{ t('route.asrConfig') }}</h1>
      <p>{{ t('layout.pageDesc.asrConfig') }}</p>
    </div>
  </header>
  <div class="zhimesh-form-panel audio-config-panel">
    <n-form
      ref="formRef"
      :model="formValue"
      :rules="rules"
      label-placement="top"
    >
      <n-form-item :label="t('system.model')" path="model_name">
        <n-select
          :placeholder="t('system.selectModel')"
          :options="modelOptions"
          :value="formValue.model_name"
          @update:value="handleModelChange"
        />
      </n-form-item>
      <n-form-item :label="t('system.platform')" path="platform">
        <n-select :options="DEFAULT_MODEL_PLATFORMS" v-model:value="formValue.platform" disabled />
      </n-form-item>
      <n-form-item :label="t('system.maxRecordDuration')" path="max_record_duration">
        <n-input-number v-model:value="formValue.max_record_duration" :min="0" class="w-full" />
      </n-form-item>
      <n-form-item :label="t('system.maxFileSize')" path="max_file_size">
        <n-input-number v-model:value="formValue.max_file_size" :min="0" class="w-full" />
      </n-form-item>
    </n-form>
    <n-button type="primary" :loading="submitting" :disabled="submitting" @click="formSubmit">
      {{ t('common.update') }}
    </n-button>
  </div>
  </div>
</template>

<script lang="ts" setup>
  import { ref, reactive, onMounted } from 'vue'
  import { useMessage } from 'naive-ui'
  import { AiModelData } from '/#/aiModel'
  import { getDefaultModelPlatforms } from '@/utils/constants'
  import api from '@/api/sysConfig.js'
  import modelApi from '@/api/aiModel'
  import { AsrConfig } from '/#/sysConfig'
  import { t } from '@/locales'

  const DEFAULT_MODEL_PLATFORMS = getDefaultModelPlatforms()

  interface ModelOption {
    label: string
    value: string
  }
  const rules = {}
  const modelOptions = reactive<ModelOption[]>([])
  const models = reactive<AiModelData[]>([])
  const formRef: any = ref(null)
  const formValue = ref<AsrConfig>({
    model_name: '',
    platform: '',
    max_record_duration: 0,
    max_file_size: 0,
  })
  const message = useMessage()
  const submitting = ref(false)

  async function reloadConfig() {
    const { data } = await api.search({ names: ['asr_setting'] }, 1, 100)
    ;(data?.records || []).forEach((record) => {
      if (record.value) formValue.value = JSON.parse(record.value) as AsrConfig
    })

    const { data: modelData } = await modelApi.search({ type: 'asr' }, { current: 1, size: 100 })
    modelOptions.length = 0
    models.length = 0
    ;(modelData?.records || []).forEach((element) => {
      modelOptions.push({ label: element.title || element.name, value: element.name })
      models.push({ ...element })
    })
  }

  function handleModelChange(modelName) {
    formValue.value.model_name = modelName
    const md = models.find((model) => model.name === modelName)
    if (!md) {
      message.error(`Model not found: ${modelName}`)
      return
    }
    formValue.value.platform = md.platform
  }

  function formSubmit() {
    if (submitting.value) return
    formRef.value.validate(async (errors) => {
      if (errors) {
        message.error(t('common.fillCompleteInfo'))
        return
      }
      submitting.value = true
      try {
        await api.edit({ name: 'asr_setting', value: JSON.stringify(formValue.value) })
        await reloadConfig()
        message.success(t('common.updateSuccess'))
      } catch (error) {
        console.error('Error updating ASR config:', error)
        message.error(t('system.updateFailedRetry'))
      } finally {
        submitting.value = false
      }
    })
  }

  onMounted(() => {
    void reloadConfig()
  })
</script>

<style lang="less" scoped>
  .audio-config-panel {
    max-width: 560px;
  }
</style>
