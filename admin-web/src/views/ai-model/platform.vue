<template>
  <div>
    <header class="zhimesh-page-head">
      <div>
        <h1>{{ t('route.platformConfig') }}</h1>
        <p>{{ t('layout.pageDesc.platformConfig') }}</p>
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
        :row-key="(row: AiPlatformData) => row.id"
        ref="actionRef"
        :actionColumn="actionColumn"
        @update:checked-row-keys="onCheckedRow"
        :scroll-x="1040"
      />

      <!-- Create / Edit Gateway Channel Modal -->
      <n-modal
        v-model:show="showEditModal"
        :show-icon="false"
        preset="dialog"
        :title="editFormParams.label"
        class="ai-config-modal"
        style="width: min(640px, calc(100vw - 32px))"
      >
        <n-form
          :model="editFormParams"
          :rules="newRecordRules"
          ref="formRef"
          label-placement="top"
          class="ai-config-form platform-config-form"
          style="overflow-y: auto; overflow-x: hidden; max-height: min(72vh, 720px); width: 100%"
        >
          <div class="form-intro">
            <strong>{{ t('model.platformCreateIntroTitle') }}</strong>
            <span>{{ t('model.platformCreateIntro') }}</span>
          </div>

          <section class="config-section">
            <header class="config-section-header">
              <h3>{{ t('model.platformIdentitySection') }}</h3>
              <p>{{ t('model.platformIdentityDescription') }}</p>
            </header>
            <div class="form-grid">
              <n-form-item :label="t('model.platformTitle')" path="title">
                <n-input
                  :placeholder="t('model.platformTitlePlaceholder')"
                  v-model:value="editFormParams.title"
                />
                <p class="field-description">{{ t('model.platformTitleFeedback') }}</p>
              </n-form-item>
              <n-form-item :label="t('model.platformName')" path="name">
                <n-input
                  :placeholder="t('model.platformNamePlaceholder')"
                  :disabled="isEditing"
                  v-model:value="editFormParams.name"
                />
                <p class="field-description">{{ t('model.platformNameFeedback') }}</p>
              </n-form-item>
            </div>
          </section>

          <section class="config-section">
            <header class="config-section-header">
              <h3>{{ t('model.platformConnectionSection') }}</h3>
              <p>{{ t('model.platformConnectionDescription') }}</p>
            </header>
            <div class="form-grid">
              <n-form-item class="form-field-wide" :label="t('model.platformBaseUrl')" path="baseUrl">
                <n-input
                  :placeholder="t('model.platformBaseUrlPlaceholder')"
                  v-model:value="editFormParams.baseUrl"
                />
                <p class="field-description">{{ t('model.platformBaseUrlFeedback') }}</p>
              </n-form-item>
              <n-form-item class="form-field-wide" :label="t('model.apiKeyLabel')">
                <n-input
                  :placeholder="
                    isEditing && editFormParams.hasApiKey
                      ? t('model.apiKeyEditPlaceholder')
                      : t('model.apiKeyPlaceholder')
                  "
                  v-model:value="editFormParams.apiKey"
                  type="password"
                  show-password-on="click"
                  :input-props="{ autocomplete: 'new-password' }"
                />
                <p class="field-description">
                  <template v-if="isEditing && editFormParams.hasApiKey">
                    {{ t('model.apiKeyMaskedPrefix') }}
                    <code>{{ editFormParams.apiKeyMasked }}</code>
                    · {{ t('model.apiKeyLeaveBlankKeep') }}
                  </template>
                  <template v-else>
                    {{ t('model.apiKeyFeedback') }}
                  </template>
                </p>
              </n-form-item>
              <n-form-item class="form-field-wide" :label="t('model.gatewayEnableLabel')">
                <n-switch v-model:value="editFormParams.isEnable" />
                <p class="field-description">{{ t('model.gatewayEnableFeedback') }}</p>
              </n-form-item>
            </div>
          </section>

          <n-collapse class="advanced-settings" :default-expanded-names="[]">
            <n-collapse-item name="advanced">
              <template #header>
                <div class="advanced-settings-heading">
                  <strong>{{ t('model.platformAdvancedSection') }}</strong>
                  <span>{{ t('model.platformAdvancedHint') }}</span>
                </div>
              </template>
              <div class="form-grid">
                <n-form-item :label="t('model.gatewayKindLabel')">
                  <n-select
                    v-model:value="editFormParams.gatewayKind"
                    :options="gatewayKindOptions"
                  />
                </n-form-item>
                <n-form-item :label="t('model.enableProxy')">
                  <n-radio-group v-model:value="editFormParams.isProxyEnable" name="platform-proxy">
                    <n-radio v-for="opt in YES_NO" :key="String(opt.value)" :value="opt.value">{{
                      opt.label
                    }}</n-radio>
                  </n-radio-group>
                </n-form-item>
                <n-form-item :label="t('model.timeoutSecondsLabel')">
                  <n-input-number
                    v-model:value="editFormParams.timeoutSeconds"
                    :min="5"
                    :max="600"
                    style="width: 100%"
                  />
                </n-form-item>
                <n-form-item :label="t('model.maxRetriesLabel')">
                  <n-input-number
                    v-model:value="editFormParams.maxRetries"
                    :min="0"
                    :max="5"
                    style="width: 100%"
                  />
                </n-form-item>
                <n-form-item class="form-field-wide" :label="t('model.remark')">
                  <n-input
                    type="textarea"
                    :placeholder="t('model.platformRemarkPlaceholder')"
                    v-model:value="editFormParams.remark"
                  />
                </n-form-item>
              </div>
            </n-collapse-item>
          </n-collapse>
        </n-form>
        <template #action>
          <n-space>
            <n-button @click="showEditModal = false">{{ t('common.cancel') }}</n-button>
            <n-button type="primary" :loading="formBtnLoading" @click="confirmForm">
              {{ t('model.savePlatform') }}
            </n-button>
          </n-space>
        </template>
      </n-modal>

      <!-- Gateway /v1/models Sync Preview Modal -->
      <n-modal
        v-model:show="showSyncModal"
        :show-icon="false"
        preset="dialog"
        :title="`${t('model.gatewaySyncTitle')} · ${syncTargetPlatform?.title || syncTargetPlatform?.name || ''}`"
        style="width: min(720px, calc(100vw - 32px))"
      >
        <div v-if="syncPreview" class="sync-preview-body">
          <div class="sync-summary-grid">
            <div class="sync-stat">
              <small>{{ t('model.gatewaySyncRemote') }}</small>
              <strong>{{ syncPreview.remoteCount }}</strong>
            </div>
            <div class="sync-stat is-added">
              <small>{{ t('model.gatewaySyncAdded') }}</small>
              <strong>{{ syncPreview.added.length }}</strong>
            </div>
            <div class="sync-stat is-updated">
              <small>{{ t('model.gatewaySyncUpdated') }}</small>
              <strong>{{ syncPreview.updated.length }}</strong>
            </div>
            <div class="sync-stat is-missing">
              <small>{{ t('model.gatewaySyncMissing') }}</small>
              <strong>{{ syncPreview.missingInGateway.length }}</strong>
            </div>
          </div>

          <p class="sync-preserve-tip">{{ t('model.gatewaySyncPreserveHint') }}</p>

          <div v-if="syncPreview.added.length" class="sync-section">
            <h4>{{ t('model.gatewaySyncAdded') }} ({{ syncPreview.added.length }})</h4>
            <ul class="sync-list">
              <li v-for="item in syncPreview.added" :key="`add-${item.name}`">
                <strong>{{ item.title || item.name }}</strong>
                <code>{{ item.name }}</code>
                <n-tag size="tiny" :bordered="false" type="success">{{ item.type || 'chat' }}</n-tag>
              </li>
            </ul>
          </div>

          <div v-if="syncPreview.updated.length" class="sync-section">
            <h4>{{ t('model.gatewaySyncUpdated') }} ({{ syncPreview.updated.length }})</h4>
            <ul class="sync-list">
              <li v-for="item in syncPreview.updated" :key="`upd-${item.name}`">
                <strong>{{ item.title || item.name }}</strong>
                <code>{{ item.name }}</code>
                <span v-if="item.detail" class="sync-detail">{{ item.detail }}</span>
              </li>
            </ul>
          </div>

          <div v-if="syncPreview.missingInGateway.length" class="sync-section">
            <h4>{{ t('model.gatewaySyncMissing') }} ({{ syncPreview.missingInGateway.length }})</h4>
            <ul class="sync-list">
              <li v-for="item in syncPreview.missingInGateway" :key="`miss-${item.name}`">
                <strong>{{ item.title || item.name }}</strong>
                <code>{{ item.name }}</code>
                <n-tag size="tiny" :bordered="false" type="warning">{{ t('model.gatewaySyncMissingTag') }}</n-tag>
              </li>
            </ul>
          </div>

          <div
            v-if="
              !syncPreview.added.length &&
              !syncPreview.updated.length &&
              !syncPreview.missingInGateway.length
            "
            class="sync-empty"
          >
            {{ t('model.gatewaySyncNoDiff', { count: syncPreview.unchangedCount }) }}
          </div>
        </div>

        <template #action>
          <n-space>
            <n-button @click="showSyncModal = false">{{ t('common.close') }}</n-button>
            <n-button
              type="primary"
              :loading="syncApplying"
              :disabled="
                !syncPreview ||
                (!syncPreview.added.length &&
                  !syncPreview.updated.length &&
                  !syncPreview.missingInGateway.length)
              "
              @click="applySyncModels"
            >
              {{ t('model.gatewaySyncApply') }}
            </n-button>
          </n-space>
        </template>
      </n-modal>
    </n-card>
  </div>
</template>

<script lang="ts" setup>
  import { computed, h, reactive, ref } from 'vue'
  import { BasicTable, TableAction } from '@/components/Table'
  import { FormSchema, useForm } from '@/components/Form/index'
  import api, { type GatewayModelSyncResp } from '@/api/modelPlatform'
  import { AiPlatformData, getColumns } from './platformColumns'
  import { PlusOutlined } from '@vicons/antd'
  import { getYesNo } from '@/utils/constants'
  import { useDialog } from 'naive-ui'
  import type { FormItemRule, FormRules } from 'naive-ui'
  import { t } from '@/locales'
  import { openDeleteDialog } from '@/utils/dialog'

  const columns = getColumns()
  const YES_NO = getYesNo()
  const showEditModal = ref(false)
  const formBtnLoading = ref(false)
  const actionRef = ref()
  const dialog = useDialog()
  const formRef: any = ref(null)

  const testingId = ref<string | number | null>(null)
  const syncingId = ref<string | number | null>(null)
  const showSyncModal = ref(false)
  const syncApplying = ref(false)
  const syncTargetPlatform = ref<AiPlatformData | null>(null)
  const syncPreview = ref<GatewayModelSyncResp | null>(null)

  const gatewayKindOptions = [
    { label: 'ArgusGate', value: 'argusgate' },
    { label: 'OpenAI Compatible', value: 'openai_compatible' },
  ]

  function createEditPlatform() {
    return {
      label: t('model.createPlatform'),
      id: '' as string | number,
      name: '',
      title: '',
      baseUrl: '',
      apiKey: '',
      hasApiKey: false,
      apiKeyMasked: '',
      isEnable: true,
      isProxyEnable: false,
      gatewayKind: 'argusgate',
      timeoutSeconds: 120,
      maxRetries: 0,
      remark: '',
    }
  }

  const editFormParams = reactive(createEditPlatform())
  const isEditing = computed(() => Boolean(editFormParams.id))
  const newRecordRules: FormRules = {
    name: {
      required: true,
      trigger: ['blur', 'input'],
      message: () => t('model.platformNameRequired'),
    },
    title: {
      required: true,
      trigger: ['blur', 'input'],
      message: () => t('model.platformTitleRequired'),
    },
    baseUrl: {
      required: true,
      trigger: ['blur', 'input'],
      validator(_rule: FormItemRule, value: string) {
        if (!value?.trim()) return new Error(t('model.platformBaseUrlRequired'))
        return /^https?:\/\//i.test(value.trim()) || new Error(t('model.platformBaseUrlInvalid'))
      },
    },
  }

  const actionColumn = reactive({
    width: 270,
    title: t('common.action'),
    key: 'action',
    fixed: 'right',
    render(record: AiPlatformData) {
      return h(TableAction as any, {
        style: 'button',
        actions: [
          { label: t('common.edit'), onClick: handleEdit.bind(null, record) },
          {
            label:
              testingId.value === record.id
                ? t('model.gatewayTesting')
                : t('model.gatewayTestBtn'),
            onClick: handleTestConnection.bind(null, record),
          },
          {
            label:
              syncingId.value === record.id
                ? t('model.gatewaySyncing')
                : t('model.gatewaySyncBtn'),
            onClick: handlePreviewSync.bind(null, record),
          },
        ],
        dropDownActions: [{ label: t('common.delete'), key: 'delete' }],
        select: (key) => {
          if (key === 'delete') {
            openDeleteDialog(dialog, {
              title: t('common.deleteConfirmTitle'),
              content: `${t('model.deletePlatformConfirmPrefix')}${record.name}${t(
                'model.deletePlatformConfirmSuffix'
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

  const schemas: FormSchema[] = [
    {
      field: 'name',
      component: 'NInput',
      label: t('model.platformName'),
      componentProps: { placeholder: t('model.platformNamePlaceholder') },
    },
    {
      field: 'title',
      component: 'NInput',
      label: t('model.platformTitle'),
      componentProps: { placeholder: t('model.platformTitlePlaceholder') },
    },
  ]

  const [register, { getFieldsValue }] = useForm({
    gridProps: { cols: '1 s:1 m:2 l:3 xl:4 2xl:4' },
    labelWidth: 120,
    size: 'small',
    schemas,
  })

  function requestSucceeded(response: Recordable) {
    return response?.success !== false
  }

  function resetEditForm() {
    Object.assign(editFormParams, createEditPlatform())
    formRef.value?.restoreValidation?.()
  }

  const loadDataTable = async () => {
    const resp = await api.search({ ...getFieldsValue() }, { current: 1, size: 100 })
    return resp.data
  }

  function addTable() {
    resetEditForm()
    showEditModal.value = true
  }

  function onCheckedRow(_rowKeys) {}

  function reloadTable() {
    actionRef.value?.reload()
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
        const submitData: Recordable = {
          id: editFormParams.id || undefined,
          name: editFormParams.name.trim(),
          title: editFormParams.title.trim(),
          baseUrl: editFormParams.baseUrl.trim(),
          apiKey: editFormParams.apiKey.trim(),
          isEnable: editFormParams.isEnable,
          isProxyEnable: editFormParams.isProxyEnable,
          config: {
            gatewayKind: editFormParams.gatewayKind || 'argusgate',
            timeoutSeconds: editFormParams.timeoutSeconds ?? 120,
            maxRetries: editFormParams.maxRetries ?? 0,
          },
          remark: (editFormParams.remark || '').trim(),
        }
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

  async function handleTestConnection(record: AiPlatformData) {
    if (testingId.value != null) return
    testingId.value = record.id
    try {
      const response = await api.testConnection(record.id)
      const result = response?.data
      if (result?.success) {
        window['$message'].success(
          t('model.gatewayTestSuccess', {
            count: result.modelCount ?? 0,
            ms: result.latencyMs ?? 0,
          })
        )
      } else {
        window['$message'].error(
          result?.message ||
            t('model.gatewayTestFailed', { status: result?.httpStatus ?? 0 })
        )
      }
    } catch (error: any) {
      window['$message'].error(error?.message || t('common.operationFailed'))
    } finally {
      testingId.value = null
    }
  }

  async function handlePreviewSync(record: AiPlatformData) {
    if (syncingId.value != null) return
    syncingId.value = record.id
    try {
      const response = await api.syncModels(record.id, true)
      if (!requestSucceeded(response)) return
      syncTargetPlatform.value = record
      syncPreview.value = response.data
      showSyncModal.value = true
    } catch (error: any) {
      window['$message'].error(error?.message || t('common.operationFailed'))
    } finally {
      syncingId.value = null
    }
  }

  async function applySyncModels() {
    if (!syncTargetPlatform.value || syncApplying.value) return
    syncApplying.value = true
    try {
      const response = await api.syncModels(syncTargetPlatform.value.id, false)
      if (!requestSucceeded(response)) return
      const res = response.data
      window['$message'].success(
        t('model.gatewaySyncDone', {
          added: res?.added?.length ?? 0,
          updated: res?.updated?.length ?? 0,
        })
      )
      showSyncModal.value = false
    } catch (error: any) {
      window['$message'].error(error?.message || t('common.operationFailed'))
    } finally {
      syncApplying.value = false
    }
  }

  function handleSubmit(_values: Recordable) {
    reloadTable()
  }

  function handleReset(_values: Recordable) {}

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

  function handleEdit(record: AiPlatformData) {
    resetEditForm()
    editFormParams.id = record.id
    editFormParams.name = record.name || ''
    editFormParams.title = record.title || ''
    editFormParams.baseUrl = record.baseUrl || ''
    editFormParams.apiKey = ''
    editFormParams.hasApiKey = Boolean(record.hasApiKey)
    editFormParams.apiKeyMasked = record.apiKeyMasked || ''
    editFormParams.isEnable = record.isEnable !== false
    editFormParams.isProxyEnable = Boolean(record.isProxyEnable)
    editFormParams.gatewayKind = record.config?.gatewayKind || 'argusgate'
    editFormParams.timeoutSeconds = record.config?.timeoutSeconds ?? 120
    editFormParams.maxRetries = record.config?.maxRetries ?? 0
    editFormParams.remark = record.remark || ''
    editFormParams.label = t('model.editPlatform')
    showEditModal.value = true
  }
</script>

<style lang="less" scoped>
  .form-intro {
    display: flex;
    margin-bottom: 24px;
    padding: 14px 16px;
    flex-direction: column;
    gap: 4px;
    border-radius: 8px;
    color: var(--zhimesh-info-text);
    background: var(--zhimesh-info-surface);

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
      color: var(--zhimesh-muted);
      font-size: 12px;
      line-height: 1.6;
    }
  }

  .form-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    column-gap: 16px;
  }

  .form-field-wide {
    grid-column: 1 / -1;
  }

  .field-description {
    margin: 6px 0 0;
    color: var(--zhimesh-muted);
    font-size: 11px;
    line-height: 1.55;
  }

  .advanced-settings {
    margin-top: 8px;
    padding-top: 8px;
    border-top: 1px solid var(--zhimesh-border-subtle);
  }

  .advanced-settings-heading {
    display: flex;
    align-items: baseline;
    gap: 8px;
    span {
      color: var(--zhimesh-muted);
      font-size: 12px;
    }
  }

  .sync-preview-body {
    display: flex;
    flex-direction: column;
    gap: 14px;
    max-height: 62vh;
    overflow-y: auto;
  }

  .sync-summary-grid {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 10px;
  }

  .sync-stat {
    display: flex;
    flex-direction: column;
    gap: 4px;
    padding: 10px 12px;
    border-radius: 8px;
    background: var(--zhimesh-surface-2);

    small {
      color: var(--zhimesh-text-3);
      font-size: 11px;
    }

    strong {
      font-size: 18px;
      font-weight: 600;
      font-variant-numeric: tabular-nums;
    }

    &.is-added strong {
      color: var(--zhimesh-success);
    }

    &.is-updated strong {
      color: var(--zhimesh-primary);
    }

    &.is-missing strong {
      color: var(--zhimesh-warning, #d97706);
    }
  }

  .sync-preserve-tip {
    margin: 0;
    color: var(--zhimesh-text-3);
    font-size: 12px;
    line-height: 1.5;
  }

  .sync-section {
    h4 {
      margin: 0 0 8px;
      font-size: 13px;
      font-weight: 600;
    }
  }

  .sync-list {
    margin: 0;
    padding: 0;
    list-style: none;
    display: flex;
    flex-direction: column;
    gap: 6px;

    li {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 8px;
      padding: 6px 10px;
      border-radius: 6px;
      background: var(--zhimesh-surface-2);
      font-size: 12px;
    }

    code {
      color: var(--zhimesh-text-3);
      font-family: var(--zhimesh-mono);
      font-size: 11px;
    }
  }

  .sync-detail {
    color: var(--zhimesh-text-3);
    font-size: 11px;
  }

  .sync-empty {
    padding: 18px 12px;
    text-align: center;
    color: var(--zhimesh-text-3);
    font-size: 13px;
    border-radius: 8px;
    background: var(--zhimesh-surface-2);
  }

  :deep(.n-form-item-label) {
    font-weight: 650;
  }

  :deep(.n-form-item-blank) {
    width: 100%;
    flex-direction: column;
    align-items: stretch;
  }

  @media (max-width: 620px) {
    .form-grid,
    .sync-summary-grid {
      grid-template-columns: 1fr;
    }

    .form-field-wide {
      grid-column: auto;
    }
  }
</style>
