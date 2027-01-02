<template>
  <div>
    <header class="zhimesh-page-head">
      <div>
        <h1>{{ t('route.modelList') }}</h1>
        <p>{{ t('layout.pageDesc.modelList') }}</p>
      </div>
      <div class="zhimesh-page-head-actions">
        <n-button size="small" type="primary" @click="addTable">
          <template #icon>
            <n-icon><PlusOutlined /></n-icon>
          </template>
          {{ t('common.create') }}
        </n-button>
      </div>
    </header>
    <n-card :bordered="false" class="proCard">
      <BasicForm @register="register" @submit="handleSubmit" @reset="handleReset" />

      <BasicTable
        :columns="columns"
        :request="loadDataTable"
        :row-key="(row: AiModelData) => row.id"
        ref="actionRef"
        :actionColumn="actionColumn"
        @update:checked-row-keys="onCheckedRow"
        :scroll-x="1140"
      />

      <n-modal
        v-model:show="showEditModal"
        :show-icon="false"
        preset="dialog"
        :title="editFormParams.label"
        class="ai-config-modal"
        style="width: min(820px, calc(100vw - 32px))"
      >
        <n-form
          :model="editFormParams"
          :rules="newRecordRules"
          ref="formRef"
          label-placement="top"
          class="ai-config-form model-config-form"
          style="overflow-y: auto; overflow-x: hidden; max-height: min(74vh, 760px); width: 100%"
        >
          <div class="form-intro">
            <strong>{{ t('model.modelCreateIntroTitle') }}</strong>
            <span>{{ t('model.modelCreateIntro') }}</span>
          </div>

          <section class="config-section">
            <header class="config-section-header">
              <h3>{{ t('model.modelBasicSection') }}</h3>
              <p>{{ t('model.modelBasicDescription') }}</p>
            </header>
            <div class="form-grid">
              <n-form-item :label="t('model.modelDisplayName')" path="title">
                <n-input
                  :placeholder="t('model.modelDisplayNamePlaceholder')"
                  v-model:value="editFormParams.title"
                />
              </n-form-item>
              <n-form-item :label="t('model.modelId')" path="name">
                <n-input
                  :placeholder="t('model.modelIdPlaceholder')"
                  v-model:value="editFormParams.name"
                />
              </n-form-item>
              <n-form-item :label="t('model.platform')" path="platformId">
                <n-select
                  :placeholder="t('model.platformPlaceholder')"
                  :options="platformOptions"
                  v-model:value="editFormParams.platformId"
                />
              </n-form-item>
              <n-form-item :label="t('model.type')" path="type">
                <n-select
                  :placeholder="t('model.typePlaceholder')"
                  :options="MODEL_TYPES"
                  v-model:value="editFormParams.type"
                />
              </n-form-item>
              <n-form-item :label="t('model.sortOrderColumn')" path="sortOrder">
                <n-input-number
                  v-model:value="editFormParams.sortOrder"
                  :min="0"
                  :max="99999"
                  style="width: 100%"
                />
              </n-form-item>
            </div>
          </section>

          <section class="config-section">
            <header class="config-section-header">
              <h3>{{ t('model.modelCapabilitySection') }}</h3>
              <p>{{ t('model.modelCapabilityDescription') }}</p>
            </header>

            <!-- Chat capabilities -->
            <template v-if="editFormParams.type === 'chat'">
              <div class="form-grid">
                <n-form-item :label="t('model.inputModalitiesLabel')">
                  <n-select
                    multiple
                    :options="INPUT_MODALITIES"
                    v-model:value="editFormParams.inputModalities"
                  />
                </n-form-item>
                <n-form-item :label="t('model.structuredOutputLabel')">
                  <n-select
                    multiple
                    clearable
                    :options="STRUCTURED_OUTPUTS"
                    v-model:value="editFormParams.structuredOutput"
                  />
                </n-form-item>
                <n-form-item :label="t('model.contextWindow')">
                  <n-input-number
                    :min="0"
                    v-model:value="editFormParams.contextWindow"
                    style="width: 100%"
                  />
                </n-form-item>
                <n-form-item :label="t('model.maxOutputTokens')">
                  <n-input-number
                    :min="0"
                    v-model:value="editFormParams.maxOutputTokens"
                    style="width: 100%"
                  />
                </n-form-item>
              </div>

              <div class="publish-settings">
                <div class="setting-row">
                  <span class="setting-copy">
                    <strong>{{ t('model.toolCallingCapability') }}</strong>
                    <small>{{ t('model.toolCallingFeedback') }}</small>
                  </span>
                  <n-switch v-model:value="editFormParams.toolCalling" />
                </div>
                <div class="setting-row">
                  <span class="setting-copy">
                    <strong>{{ t('model.webSearchCapability') }}</strong>
                    <small>{{ t('model.webSearchFeedback') }}</small>
                  </span>
                  <n-switch v-model:value="editFormParams.webSearch" />
                </div>
              </div>

              <div class="thinking-card">
                <div class="thinking-card-title">{{ t('model.thinkingSectionTitle') }}</div>
                <div class="form-grid">
                  <n-form-item :label="t('model.thinkingModeLabel')">
                    <n-select
                      :options="THINKING_MODES"
                      v-model:value="editFormParams.thinkingMode"
                    />
                  </n-form-item>
                  <n-form-item
                    v-if="editFormParams.thinkingMode !== 'NONE'"
                    :label="t('model.defaultEffortLabel')"
                  >
                    <n-select
                      :options="defaultEffortOptions"
                      v-model:value="editFormParams.defaultEffort"
                    />
                  </n-form-item>
                  <n-form-item
                    v-if="editFormParams.thinkingMode !== 'NONE'"
                    :label="t('model.supportedEffortsLabel')"
                  >
                    <n-checkbox-group v-model:value="editFormParams.supportedEfforts">
                      <n-space>
                        <n-checkbox
                          v-for="opt in ACTIVE_EFFORTS"
                          :key="opt.value"
                          :value="opt.value"
                          :label="opt.label"
                        />
                      </n-space>
                    </n-checkbox-group>
                  </n-form-item>
                  <n-form-item
                    v-if="editFormParams.thinkingMode !== 'NONE'"
                    :label="t('model.compatibleWithToolsLabel')"
                  >
                    <n-switch v-model:value="editFormParams.compatibleWithTools" />
                  </n-form-item>
                </div>
              </div>
            </template>

            <!-- Embedding spec -->
            <template v-else-if="editFormParams.type === 'embedding'">
              <div class="form-grid">
                <n-form-item :label="t('model.embeddingDimensionLabel')">
                  <n-input-number
                    :min="1"
                    v-model:value="editFormParams.embeddingDimension"
                    style="width: 100%"
                  />
                </n-form-item>
                <n-form-item :label="t('model.contextWindow')">
                  <n-input-number
                    :min="0"
                    v-model:value="editFormParams.contextWindow"
                    style="width: 100%"
                  />
                </n-form-item>
              </div>
            </template>

            <!-- Rerank spec -->
            <template v-else-if="editFormParams.type === 'rerank'">
              <div class="form-grid">
                <n-form-item :label="t('model.rerankMaxDocsLabel')">
                  <n-input-number
                    :min="0"
                    v-model:value="editFormParams.rerankMaxDocs"
                    style="width: 100%"
                  />
                </n-form-item>
                <n-form-item :label="t('model.contextWindow')">
                  <n-input-number
                    :min="0"
                    v-model:value="editFormParams.contextWindow"
                    style="width: 100%"
                  />
                </n-form-item>
              </div>
            </template>

            <!-- Image generation spec -->
            <template v-else-if="editFormParams.type === 'image_gen'">
              <div class="form-grid">
                <n-form-item :label="t('model.imageSizesLabel')">
                  <n-select
                    multiple
                    filterable
                    tag
                    :options="DEFAULT_IMAGE_SIZE_OPTIONS"
                    v-model:value="editFormParams.imageSizes"
                  />
                </n-form-item>
                <n-form-item :label="t('model.imageQualitiesLabel')">
                  <n-select
                    multiple
                    filterable
                    tag
                    :options="DEFAULT_IMAGE_QUALITY_OPTIONS"
                    v-model:value="editFormParams.imageQualities"
                  />
                </n-form-item>
                <n-form-item :label="t('model.imageMaxCountLabel')">
                  <n-input-number
                    :min="1"
                    :max="8"
                    v-model:value="editFormParams.imageMaxCount"
                    style="width: 100%"
                  />
                </n-form-item>
              </div>
            </template>

            <div class="publish-settings">
              <div class="setting-row">
                <span class="setting-copy">
                  <strong>{{ t('model.isEnable') }}</strong>
                  <small>{{ t('model.enableFeedback') }}</small>
                </span>
                <n-switch v-model:value="editFormParams.isEnable" />
              </div>
              <div class="setting-row">
                <span class="setting-copy">
                  <strong>{{ t('model.isFree') }}</strong>
                  <small>{{ t('model.freeFeedback') }}</small>
                </span>
                <n-switch v-model:value="editFormParams.isFree" />
              </div>
            </div>

            <n-form-item :label="t('model.remark')" path="remark">
              <n-input
                type="textarea"
                :placeholder="t('model.remarkPlaceholder')"
                v-model:value="editFormParams.remark"
              />
            </n-form-item>
          </section>
        </n-form>
        <template #action>
          <n-space>
            <n-button @click="showEditModal = false">{{ t('common.cancel') }}</n-button>
            <n-button type="primary" :loading="formBtnLoading" @click="confirmForm">
              {{ t('model.saveModel') }}
            </n-button>
          </n-space>
        </template>
      </n-modal>
    </n-card>
  </div>
</template>

<script lang="ts" setup>
  import { computed, h, onMounted, reactive, ref, watch } from 'vue'
  import { BasicTable, TableAction } from '@/components/Table'
  import { BasicForm, type FormSchema, useForm } from '@/components/Form/index'
  import api from '@/api/aiModel'
  import platformApi from '@/api/modelPlatform'
  import {
    getActiveReasoningEfforts,
    getModelInputModalities,
    getModelStructuredOutputs,
    getModelTypes,
    getThinkingModes,
  } from '@/utils/constants'
  import { getColumns } from './columns'
  import { PlusOutlined } from '@vicons/antd'
  import type {
    ActiveReasoningEffortCode,
    AiModelData,
    ModelCapabilities,
    ReasoningEffortCode,
    ThinkingMode,
  } from '/#/aiModel'
  import { useDialog } from 'naive-ui'
  import type { FormRules } from 'naive-ui'
  import { t } from '@/locales'
  import { openDeleteDialog } from '@/utils/dialog'

  const columns = getColumns()
  const MODEL_TYPES = getModelTypes()
  const INPUT_MODALITIES = getModelInputModalities()
  const STRUCTURED_OUTPUTS = getModelStructuredOutputs()
  const THINKING_MODES = getThinkingModes()
  const ACTIVE_EFFORTS = getActiveReasoningEfforts()

  const DEFAULT_IMAGE_SIZE_OPTIONS = [
    { label: '1024x1024', value: '1024x1024' },
    { label: '1024x1536', value: '1024x1536' },
    { label: '1536x1024', value: '1536x1024' },
    { label: '1024x1792', value: '1024x1792' },
    { label: '1792x1024', value: '1792x1024' },
  ]

  const DEFAULT_IMAGE_QUALITY_OPTIONS = [
    { label: 'auto', value: 'auto' },
    { label: 'low', value: 'low' },
    { label: 'medium', value: 'medium' },
    { label: 'high', value: 'high' },
  ]

  const platformOptions = ref<Array<{ label: string; value: number; name: string }>>([])

  const newRecordRules: FormRules = {
    name: {
      required: true,
      trigger: ['blur', 'input'],
      message: () => t('model.modelNameRequired'),
    },
    title: {
      required: true,
      trigger: ['blur', 'input'],
      message: () => t('model.modelDisplayNameRequired'),
    },
    type: {
      required: true,
      trigger: ['blur', 'change'],
      message: () => t('model.typeRequired'),
    },
    platformId: {
      required: true,
      type: 'number',
      trigger: ['blur', 'change'],
      message: () => t('model.platformRequired'),
    },
  }

  const dialog = useDialog()
  const formRef: any = ref(null)
  const actionRef = ref()
  const showEditModal = ref(false)
  const formBtnLoading = ref(false)

  function createEditModel() {
    return {
      label: t('model.createModel'),
      id: '' as string | number,
      platformId: null as number | null,
      name: '',
      title: '',
      type: 'chat' as string,
      sortOrder: 100,
      isEnable: true,
      isFree: false,
      remark: '',
      // Structured capabilities
      inputModalities: ['text'] as string[],
      structuredOutput: ['json_object'] as string[],
      contextWindow: 128000,
      maxOutputTokens: 8192,
      toolCalling: true,
      webSearch: false,
      thinkingMode: 'NONE' as ThinkingMode,
      supportedEfforts: [] as ActiveReasoningEffortCode[],
      defaultEffort: 'none' as ReasoningEffortCode,
      compatibleWithTools: true,
      // Type-specific spec
      embeddingDimension: 1536,
      rerankMaxDocs: 0,
      imageSizes: ['1024x1024', '1024x1536', '1536x1024'] as string[],
      imageQualities: ['auto', 'low', 'medium', 'high'] as string[],
      imageMaxCount: 1,
    }
  }

  const editFormParams = reactive(createEditModel())

  const defaultEffortOptions = computed(() => {
    const opts: Array<{ label: string; value: ReasoningEffortCode }> = []
    if (editFormParams.thinkingMode === 'OPTIONAL') {
      opts.push({ label: t('model.effortOff'), value: 'none' })
    }
    ACTIVE_EFFORTS.forEach((effort) => {
      if (editFormParams.supportedEfforts.includes(effort.value as ActiveReasoningEffortCode)) {
        opts.push({ label: effort.label, value: effort.value as ReasoningEffortCode })
      }
    })
    return opts
  })

  watch(
    () => editFormParams.thinkingMode,
    (mode) => {
      if (mode === 'NONE') {
        editFormParams.supportedEfforts = []
        editFormParams.defaultEffort = 'none'
      } else {
        if (!editFormParams.supportedEfforts.length) {
          editFormParams.supportedEfforts = ['low', 'medium', 'high']
        }
        if (
          mode === 'ALWAYS_ON' &&
          (editFormParams.defaultEffort === 'none' ||
            !editFormParams.supportedEfforts.includes(
              editFormParams.defaultEffort as ActiveReasoningEffortCode
            ))
        ) {
          editFormParams.defaultEffort = editFormParams.supportedEfforts[0]
        } else if (
          mode === 'OPTIONAL' &&
          editFormParams.defaultEffort !== 'none' &&
          !editFormParams.supportedEfforts.includes(
            editFormParams.defaultEffort as ActiveReasoningEffortCode
          )
        ) {
          editFormParams.defaultEffort = 'none'
        }
      }
    }
  )

  watch(
    () => [...editFormParams.supportedEfforts],
    (efforts) => {
      if (editFormParams.thinkingMode === 'NONE') return
      if (!efforts.length) {
        editFormParams.supportedEfforts = ['medium']
        return
      }
      if (
        editFormParams.defaultEffort !== 'none' &&
        !efforts.includes(editFormParams.defaultEffort as ActiveReasoningEffortCode)
      ) {
        editFormParams.defaultEffort =
          editFormParams.thinkingMode === 'ALWAYS_ON' ? efforts[0] : 'none'
      }
    }
  )

  const actionColumn = reactive({
    width: 236,
    title: t('common.action'),
    key: 'action',
    fixed: 'right',
    render(record: AiModelData) {
      return h(TableAction as any, {
        style: 'button',
        actions: [
          { label: t('common.edit'), onClick: handleEdit.bind(null, record) },
          {
            label: t('common.enable'),
            onClick: handleEnable.bind(null, record),
            ifShow: () => !record.isEnable,
          },
          {
            label: t('common.disable'),
            onClick: handleDisable.bind(null, record),
            ifShow: () => record.isEnable,
          },
          {
            label: t('model.setFree'),
            onClick: handleFree.bind(null, record, true),
            ifShow: () => !record.isFree,
          },
          {
            label: t('model.setPaid'),
            onClick: handleFree.bind(null, record, false),
            ifShow: () => record.isFree,
          },
        ],
        dropDownActions: [{ label: t('common.delete'), key: 'delete' }],
        select: (key) => {
          if (key === 'delete') {
            openDeleteDialog(dialog, {
              title: t('common.deleteConfirmTitle'),
              content: `${t('model.deleteModelConfirmPrefix')} ${record.name} ${t(
                'model.deleteModelConfirmSuffix'
              )}`,
              positiveText: t('common.delete'),
              negativeText: t('common.cancel'),
              onPositiveClick: () => handleDelete(record),
            })
          }
        },
      })
    },
  })

  const createSearchSchemas = (): FormSchema[] => [
    {
      field: 'platformId',
      component: 'NSelect',
      label: t('model.platform'),
      componentProps: {
        placeholder: t('model.platformPlaceholder'),
        options: platformOptions.value.map((p) => ({ label: p.label, value: p.value })),
        clearable: true,
        filterable: true,
      },
    },
    {
      field: 'type',
      component: 'NSelect',
      label: t('model.type'),
      componentProps: {
        placeholder: t('model.typePlaceholder'),
        options: MODEL_TYPES,
        clearable: true,
      },
    },
    {
      field: 'isEnable',
      component: 'NSelect',
      label: t('common.isEnable'),
      componentProps: {
        options: [
          { label: t('common.enable'), value: true },
          { label: t('common.disable'), value: false },
        ],
        clearable: true,
      },
    },
  ]

  const [register, { getFieldsValue, setProps }] = useForm({
    gridProps: { cols: '1 s:1 m:2 l:4 xl:4 2xl:4' },
    labelWidth: 96,
    size: 'small',
    schemas: createSearchSchemas(),
  })

  function requestSucceeded(response: Recordable) {
    return response?.success !== false
  }

  function resetEditForm() {
    Object.assign(editFormParams, createEditModel())
    if (platformOptions.value.length === 1) {
      editFormParams.platformId = platformOptions.value[0].value
    }
    formRef.value?.restoreValidation?.()
  }

  function addTable() {
    resetEditForm()
    showEditModal.value = true
  }

  const loadDataTable = async (res) => {
    const resp = await api.search({ ...getFieldsValue() }, res)
    return resp.data
  }

  const loadPlatforms = async () => {
    const resp = await platformApi.search({}, { current: 1, size: 100 })
    if (!requestSucceeded(resp)) return
    const records = resp.data?.records || []
    platformOptions.value = records.map((item: any) => ({
      label: item.title || item.name,
      value: Number(item.id),
      name: item.name,
    }))
    void setProps({ schemas: createSearchSchemas() })
  }

  function onCheckedRow(_rowKeys) {}

  function reloadTable() {
    actionRef.value?.reload()
  }

  function buildSubmitPayload() {
    const isChat = editFormParams.type === 'chat'
    const isImageGen = editFormParams.type === 'image_gen'
    const capabilities: ModelCapabilities = {
      inputModalities: isChat
        ? editFormParams.inputModalities.length
          ? [...editFormParams.inputModalities]
          : ['text']
        : ['text'],
      outputModalities: isImageGen ? ['image'] : ['text'],
      contextWindow: editFormParams.contextWindow || 0,
      maxOutputTokens: isChat ? editFormParams.maxOutputTokens || 0 : 0,
      toolCalling: isChat ? Boolean(editFormParams.toolCalling) : false,
      structuredOutput: isChat ? [...editFormParams.structuredOutput] : [],
      webSearch: isChat ? Boolean(editFormParams.webSearch) : false,
      thinking:
        isChat && editFormParams.thinkingMode !== 'NONE'
          ? {
              mode: editFormParams.thinkingMode,
              supportedEfforts: editFormParams.supportedEfforts.length
                ? [...editFormParams.supportedEfforts]
                : ['medium'],
              defaultEffort: editFormParams.defaultEffort,
              compatibleWithTools: Boolean(editFormParams.compatibleWithTools),
            }
          : {
              mode: 'NONE',
              supportedEfforts: [],
              defaultEffort: 'none',
              compatibleWithTools: true,
            },
    }

    const spec: Record<string, any> = {}
    if (editFormParams.type === 'embedding' && editFormParams.embeddingDimension > 0) {
      spec.dimension = editFormParams.embeddingDimension
    } else if (editFormParams.type === 'rerank' && editFormParams.rerankMaxDocs > 0) {
      spec.max_documents = editFormParams.rerankMaxDocs
    } else if (isImageGen) {
      spec.sizes = editFormParams.imageSizes.length ? [...editFormParams.imageSizes] : ['1024x1024']
      spec.qualities = editFormParams.imageQualities.length
        ? [...editFormParams.imageQualities]
        : ['auto', 'low', 'medium', 'high']
      spec.max_images = editFormParams.imageMaxCount || 1
    }

    const selectedPlatform = platformOptions.value.find(
      (p) => p.value === editFormParams.platformId
    )
    return {
      id: editFormParams.id || undefined,
      platformId: editFormParams.platformId,
      platform: selectedPlatform?.name,
      type: editFormParams.type,
      name: editFormParams.name.trim(),
      title: editFormParams.title.trim(),
      sortOrder: editFormParams.sortOrder ?? 100,
      isEnable: Boolean(editFormParams.isEnable),
      isFree: Boolean(editFormParams.isFree),
      remark: (editFormParams.remark || '').trim(),
      capabilities,
      spec,
    }
  }

  function confirmForm(event: Event) {
    event.preventDefault()
    formBtnLoading.value = true
    formRef.value.validate(async (errors) => {
      if (errors) {
        window['$message'].error(t('common.fillCompleteInfo'))
        formBtnLoading.value = false
        return
      }
      try {
        const submitData = buildSubmitPayload()
        const response =
          editFormParams.id === '' ? await api.addOne(submitData) : await api.edit(submitData)
        if (!requestSucceeded(response)) return
        window['$message'].success(
          editFormParams.id === '' ? t('common.createSuccess') : t('common.editSuccess')
        )
        showEditModal.value = false
        reloadTable()
      } finally {
        formBtnLoading.value = false
      }
    })
  }

  async function handleEnable(record: Recordable) {
    const response = await api.enable(record.id)
    if (requestSucceeded(response)) {
      window['$message'].success(t('common.operationSuccess'))
      reloadTable()
    }
  }

  async function handleDisable(record: Recordable) {
    const response = await api.disable(record.id)
    if (requestSucceeded(response)) {
      window['$message'].success(t('common.operationSuccess'))
      reloadTable()
    }
  }

  async function handleFree(record: Recordable, isFree: boolean) {
    const response = await api.edit({ id: record.id, isFree })
    if (requestSucceeded(response)) {
      window['$message'].success(t('common.operationSuccess'))
      reloadTable()
    }
  }

  function handleEdit(record: AiModelData) {
    resetEditForm()
    editFormParams.id = record.id
    editFormParams.platformId = record.platformId != null ? Number(record.platformId) : null
    if (editFormParams.platformId == null && record.platform) {
      const matched = platformOptions.value.find((p) => p.name === record.platform)
      if (matched) editFormParams.platformId = matched.value
    }
    editFormParams.name = record.name || ''
    editFormParams.title = record.title || ''
    editFormParams.type = record.type || 'chat'
    editFormParams.sortOrder = record.sortOrder ?? 100
    editFormParams.isEnable = Boolean(record.isEnable)
    editFormParams.isFree = Boolean(record.isFree)
    editFormParams.remark = record.remark || ''

    const caps = record.capabilities
    editFormParams.inputModalities = caps?.inputModalities?.length
      ? [...caps.inputModalities]
      : ['text']
    editFormParams.structuredOutput = caps?.structuredOutput ? [...caps.structuredOutput] : []
    editFormParams.contextWindow = caps?.contextWindow ?? 0
    editFormParams.maxOutputTokens = caps?.maxOutputTokens ?? 0
    editFormParams.toolCalling = Boolean(caps?.toolCalling)
    editFormParams.webSearch = Boolean(caps?.webSearch)
    editFormParams.thinkingMode = (caps?.thinking?.mode || 'NONE') as ThinkingMode
    editFormParams.supportedEfforts = caps?.thinking?.supportedEfforts
      ? ([...caps.thinking.supportedEfforts] as ActiveReasoningEffortCode[])
      : []
    editFormParams.defaultEffort = (caps?.thinking?.defaultEffort || 'none') as ReasoningEffortCode
    editFormParams.compatibleWithTools = caps?.thinking?.compatibleWithTools !== false

    const spec = record.spec || {}
    editFormParams.embeddingDimension = Number(spec.dimension) || 1536
    editFormParams.rerankMaxDocs = Number(spec.max_documents) || 0
    const normalizedSizes = Array.isArray(spec.sizes)
      ? spec.sizes
          .map((item: any) => (typeof item === 'string' ? item : item?.value))
          .filter((item: any): item is string => typeof item === 'string' && item.trim().length > 0)
      : []
    editFormParams.imageSizes = normalizedSizes.length
      ? normalizedSizes
      : ['1024x1024', '1024x1536', '1536x1024']
    editFormParams.imageQualities = Array.isArray(spec.qualities) && spec.qualities.length
      ? [...spec.qualities]
      : ['auto', 'low', 'medium', 'high']
    editFormParams.imageMaxCount = Number(spec.max_images) || 1

    editFormParams.label = t('model.editModel')
    showEditModal.value = true
  }

  async function handleDelete(record: Recordable) {
    try {
      const response = await api.deleteOne(record.id)
      if (!requestSucceeded(response)) return false
      window['$message'].success(t('common.deleteSuccess'))
      reloadTable()
    } catch (error: any) {
      window['$message'].error(error?.message || t('common.operationFailed'))
      return false
    }
  }

  function handleSubmit(_values: Recordable) {
    reloadTable()
  }

  function handleReset(_values: Recordable) {
    reloadTable()
  }

  onMounted(() => {
    void loadPlatforms()
  })
</script>

<style lang="less" scoped>
  .form-intro {
    display: flex;
    margin-bottom: 24px;
    padding: 14px 16px;
    flex-direction: column;
    gap: 4px;
    border-radius: 10px;
    color: var(--zhimesh-primary);
    background: var(--zhimesh-info-bg);

    strong {
      font-size: 14px;
      font-weight: 600;
    }

    span {
      font-size: 12px;
      line-height: 1.6;
    }
  }

  .config-section + .config-section {
    margin-top: 8px;
  }

  .config-section-header {
    margin: 0 0 14px;

    h3 {
      margin: 0 0 4px;
      color: var(--zhimesh-text);
      font-size: 15px;
      font-weight: 600;
    }

    p {
      margin: 0;
      color: var(--zhimesh-text-3);
      font-size: 12px;
      line-height: 1.6;
    }
  }

  .form-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    column-gap: 16px;
  }

  .thinking-card {
    margin: 4px 0 16px;
    padding: 12px 14px 4px;
    border: 1px solid var(--zhimesh-border);
    border-radius: 10px;
    background: var(--zhimesh-surface-2);
  }

  .thinking-card-title {
    margin-bottom: 10px;
    color: var(--zhimesh-text);
    font-size: 13px;
    font-weight: 600;
  }

  .publish-settings {
    display: grid;
    margin: 4px 0 16px;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }

  .setting-row {
    display: flex;
    min-height: 60px;
    padding: 10px 12px;
    align-items: center;
    gap: 12px;
    border-radius: 10px;
    background: var(--zhimesh-surface-2);
  }

  .setting-copy {
    display: flex;
    flex: 1;
    min-width: 0;
    flex-direction: column;
    gap: 2px;

    strong {
      color: var(--zhimesh-text);
      font-size: 13px;
      font-weight: 500;
    }

    small {
      color: var(--zhimesh-text-3);
      font-size: 11px;
      line-height: 1.45;
    }
  }

  :deep(.n-form-item-label) {
    color: var(--zhimesh-text-2);
    font-size: 13px;
    font-weight: 500;
  }

  :deep(.n-form-item-blank) {
    width: 100%;
    flex-direction: column;
    align-items: stretch;
  }

  :deep(.runtime-state) {
    display: flex;
    min-width: 0;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;

    small {
      color: var(--zhimesh-text-3);
      font-size: 11px;
    }
  }

  :deep(.status-tag) {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 0 8px;
    border-radius: 6px;
    font-size: 12px;
    font-weight: 500;
    line-height: 22px;
    white-space: nowrap;
  }
  :deep(.status-tag::before) {
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: currentColor;
    content: '';
  }
  :deep(.status-tag.is-success) {
    color: var(--zhimesh-success);
    background: var(--zhimesh-success-bg);
  }
  :deep(.status-tag.is-info) {
    color: var(--zhimesh-info-text);
    background: var(--zhimesh-info-surface);
  }
  :deep(.status-tag.is-info::before),
  :deep(.status-tag.is-neutral::before) {
    display: none;
  }
  :deep(.status-tag.is-neutral) {
    color: var(--zhimesh-text-2);
    background: var(--zhimesh-surface-2);
  }
  :deep(.capability-tags) {
    display: flex;
    flex-wrap: wrap;
    gap: 5px;
  }
  :deep(.capability-tag) {
    border-radius: 6px;
    padding: 0 8px;
    color: var(--zhimesh-text-2);
    background: var(--zhimesh-surface-2);
    font-size: 12px;
    font-variant-numeric: tabular-nums;
    line-height: 22px;
    white-space: nowrap;
  }

  @media (max-width: 620px) {
    .form-grid,
    .publish-settings {
      grid-template-columns: 1fr;
    }
  }
</style>
