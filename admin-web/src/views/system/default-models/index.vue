<template>
  <div>
    <header class="zhimesh-page-head">
      <div>
        <h1>{{ t('route.defaultModelsConfig') }}</h1>
        <p>{{ t('layout.pageDesc.defaultModelsConfig') }}</p>
      </div>
    </header>
    <n-alert class="system-tip" :title="t('common.tip')" type="info" :bordered="true" closable>
      {{ t('system.defaultModelsTip') }}
    </n-alert>
    <n-card :bordered="false" class="proCard">
      <div class="default-models-form">
        <n-form :model="formValue" label-placement="top">
          <n-form-item :label="t('system.defaultChatModel')">
            <n-select
              v-model:value="formValue.chat_model_id"
              :options="chatModelOptions"
              :placeholder="t('system.defaultModelPlaceholder')"
              clearable
              filterable
            />
          </n-form-item>
          <n-form-item :label="t('system.defaultKbIngestModel')">
            <n-select
              v-model:value="formValue.kb_ingest_model_id"
              :options="chatModelOptions"
              :placeholder="t('system.defaultModelPlaceholder')"
              clearable
              filterable
            />
          </n-form-item>
          <n-form-item :label="t('system.defaultIntentRouterModel')">
            <n-select
              v-model:value="formValue.intent_router_model_id"
              :options="chatModelOptions"
              :placeholder="t('system.defaultModelPlaceholder')"
              clearable
              filterable
            />
          </n-form-item>
          <n-form-item :label="t('system.defaultRerankModel')">
            <n-select
              v-model:value="formValue.rerank_model_id"
              :options="rerankModelOptions"
              :placeholder="t('system.defaultModelPlaceholder')"
              clearable
              filterable
            />
          </n-form-item>
          <n-form-item :label="t('system.defaultImageGenModel')">
            <n-select
              v-model:value="formValue.image_gen_model_id"
              :options="imageModelOptions"
              :placeholder="t('system.defaultModelPlaceholder')"
              clearable
              filterable
            />
          </n-form-item>
          <n-button type="primary" :loading="saving" @click="saveConfig">
            {{ t('common.save') }}
          </n-button>
        </n-form>
      </div>
    </n-card>
  </div>
</template>

<script lang="ts" setup>
  import { computed, onMounted, reactive, ref } from 'vue'
  import { useMessage } from 'naive-ui'
  import sysConfigApi from '@/api/sysConfig'
  import aiModelApi from '@/api/aiModel'
  import type { AiModelData } from '/#/aiModel'
  import { t } from '@/locales'

  const message = useMessage()
  const saving = ref(false)
  const models = ref<AiModelData[]>([])

  const formValue = reactive({
    chat_model_id: null as number | null,
    kb_ingest_model_id: null as number | null,
    intent_router_model_id: null as number | null,
    rerank_model_id: null as number | null,
    image_gen_model_id: null as number | null,
  })

  function toOptions(type: string) {
    return models.value
      .filter((m) => m.type === type && m.isEnable)
      .map((m) => ({
        label: `${m.title || m.name} (${m.platform || '-'} / ${m.name})`,
        value: Number(m.id),
      }))
  }

  const chatModelOptions = computed(() => toOptions('chat'))
  const rerankModelOptions = computed(() => toOptions('rerank'))
  const imageModelOptions = computed(() => toOptions('image_gen'))

  function parseOptionalId(val: unknown): number | null {
    if (val === null || val === undefined || val === '') return null
    const num = Number(val)
    return Number.isFinite(num) && num > 0 ? num : null
  }

  async function loadAll() {
    const [modelResp, configResp] = await Promise.all([
      aiModelApi.search({ isEnable: true }, { current: 1, size: 200 }),
      sysConfigApi.search({ names: ['default_models'] }, 1, 10),
    ])
    models.value = modelResp?.data?.records || []
    const records = configResp?.data?.records || configResp?.records || []
    const item = records.find((r: any) => r.name === 'default_models')
    if (item?.value) {
      try {
        const parsed = JSON.parse(item.value)
        formValue.chat_model_id = parseOptionalId(parsed.chat_model_id ?? parsed.chatModelId)
        formValue.kb_ingest_model_id = parseOptionalId(
          parsed.kb_ingest_model_id ?? parsed.kbIngestModelId
        )
        formValue.intent_router_model_id = parseOptionalId(
          parsed.intent_router_model_id ?? parsed.intentRouterModelId
        )
        formValue.rerank_model_id = parseOptionalId(parsed.rerank_model_id ?? parsed.rerankModelId)
        formValue.image_gen_model_id = parseOptionalId(
          parsed.image_gen_model_id ?? parsed.imageGenModelId
        )
      } catch {
        // Ignore malformed legacy config and keep empty defaults.
      }
    }
  }

  async function saveConfig() {
    if (saving.value) return
    saving.value = true
    try {
      const payload: Record<string, number> = {}
      if (formValue.chat_model_id) payload.chat_model_id = formValue.chat_model_id
      if (formValue.kb_ingest_model_id) payload.kb_ingest_model_id = formValue.kb_ingest_model_id
      if (formValue.intent_router_model_id) {
        payload.intent_router_model_id = formValue.intent_router_model_id
      }
      if (formValue.rerank_model_id) payload.rerank_model_id = formValue.rerank_model_id
      if (formValue.image_gen_model_id) payload.image_gen_model_id = formValue.image_gen_model_id
      await sysConfigApi.edit({
        name: 'default_models',
        value: JSON.stringify(payload),
      })
      message.success(t('common.updateSuccess'))
    } catch {
      message.error(t('common.updateFailed'))
    } finally {
      saving.value = false
    }
  }

  onMounted(() => {
    void loadAll()
  })
</script>

<style lang="less" scoped>
  .default-models-form {
    max-width: 520px;
  }
</style>
