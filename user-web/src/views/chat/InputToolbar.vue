<script setup lang='ts'>
import { computed, ref, watch } from 'vue'
import { NButton, NCheckbox, NCheckboxGroup, NDropdown, NFlex, NList, NListItem, NModal, NPopover, NUpload, useMessage } from 'naive-ui'
import type { DropdownOption, UploadFileInfo } from 'naive-ui'
import ConvKnowledgeSelector from './ConvKnowledgeSelector.vue'
import { LLMSelector, SvgIcon } from '@/components/common'
import { useAppStore, useAuthStore, useChatStore, useMcpStore } from '@/store'
import { getDefaultCharacter } from '@/store/modules/chat/helper'
import { getModelThinking, modelSupportsImage, modelSupportsWebSearch } from '@/utils/functions'
import { router } from '@/router'
import { t } from '@/locales'
import api from '@/api'
const emit = defineEmits<Emit>()
const allowedImageTypes = ['image/png', 'image/jpeg', 'image/webp', 'image/gif']
interface Emit {
  (e: 'imagesChange', imageUuids: string[]): void
}
const appStore = useAppStore()
const authStore = useAuthStore()
const chatStore = useChatStore()
const mcpStore = useMcpStore()
const token = computed(() => authStore.token)
const ms = useMessage()
const uploadedFileInfoList = ref<UploadFileInfo[]>([])
const uploadedUuidList = ref<string[]>([])
const currCharacter = computed(() => chatStore.getCurCharacter || getDefaultCharacter())
const canUploadImage = computed(() => modelSupportsImage(appStore.selectedLLM))
const supportsWebSearch = computed(() => modelSupportsWebSearch(appStore.selectedLLM))
const modelThinking = computed(() => getModelThinking(appStore.selectedLLM))
const showReasoningSelector = computed(() => modelThinking.value.mode !== 'NONE')
const activeReasoningEffort = computed<ReasoningEffort | undefined>(() => appStore.getReasoningEffortForSelectedLLM)
const reasoningEffortLabels: Record<ReasoningEffort, () => string> = {
  none: () => t('chat.effortOff'),
  low: () => t('chat.effortLow'),
  medium: () => t('chat.effortMedium'),
  high: () => t('chat.effortHigh'),
}
const reasoningOptions = computed<DropdownOption[]>(() => {
  const thinking = modelThinking.value
  if (thinking.mode === 'NONE')
    return []
  const supported = thinking.supportedEfforts?.length ? thinking.supportedEfforts : (['medium'] as ActiveReasoningEffort[])
  const efforts: ReasoningEffort[] = thinking.mode === 'OPTIONAL' ? ['none', ...supported] : [...supported]
  return efforts.map(effort => ({
    label: reasoningEffortLabels[effort](),
    key: effort,
  }))
})
const reasoningButtonLabel = computed(() => {
  const effort = activeReasoningEffort.value
  if (!effort)
    return t('chat.reasoningEffort')
  return `${t('chat.reasoningEffort')} · ${reasoningEffortLabels[effort]()}`
})
const isReasoningActive = computed(() => !!activeReasoningEffort.value && activeReasoningEffort.value !== 'none')
const savingMcps = ref(false)
const mcpModalShow = ref<boolean>(false)
const knowledgeModalShow = ref<boolean>(false)
const tmpMcpIds = ref<string[]>([])
const tmpCharacterKbs = ref<Chat.CharacterKnowledge[]>([])
const tmpCharacterKbIds = ref<string[]>([])
const selectedModelLabel = computed(() => appStore.selectedLLM.modelTitle || appStore.selectedLLM.modelName || t('draw.noModel'))
const knowledgeSummary = computed(() => currCharacter.value.characterKnowledgeList.map(item => item.title).join('、') || t('common.none'))
const toolSummary = computed(() => mcpStore.myUserMcpList
  .filter(item => currCharacter.value.mcpIds.includes(item.mcpInfo.id))
  .map(item => item.mcpInfo.title)
  .join('、') || t('common.none'))

async function beforeUpload(data: { file: UploadFileInfo; fileList: UploadFileInfo[] }) {
  const file = data.file.file
  if (!file) {
    ms.error(t('chat.fileNotExist'))
    return false
  }
  if (allowedImageTypes.findIndex(item => item === file.type) === -1) {
    ms.error(t('chat.imageFormatError'))
    return false
  }
  if (file.size > 4 * 1024 * 1024) {
    ms.error(t('chat.fileSizeExceed'))
    return false
  }
  return true
}

function handleFinish({ file, event }: { file: UploadFileInfo; event?: ProgressEvent }) {
  let res: any
  try {
    const responseText = (event?.target as XMLHttpRequest | undefined)?.response
    res = typeof responseText === 'string' ? JSON.parse(responseText) : responseText
  } catch (error) {
    console.error('image upload response parse failed', error)
    ms.error(t('common.uploadFailed'))
    return
  }
  if (!res) {
    ms.error(t('common.uploadFailed'))
    return
  }
  if (res.success) {
    uploadedUuidList.value.push(res.data.uuid)
    uploadedFileInfoList.value.push(file)
  } else {
  }
  emit('imagesChange', [...uploadedUuidList.value])
}

async function handlerRemove({ file }: { file: UploadFileInfo }) {
  const itemIndex = uploadedFileInfoList.value.findIndex(item => item.id === file.id)
  if (itemIndex < 0)
    return
  const removeUuid = uploadedUuidList.value[itemIndex]
  if (removeUuid) {
    try {
      await api.fileDel(removeUuid)
    } catch (error) {
      console.error('delete uploaded image failed', error)
      ms.error(t('common.wrong'))
      return
    }
    uploadedUuidList.value.splice(itemIndex, 1)
    uploadedFileInfoList.value.splice(itemIndex, 1)
  }
  emit('imagesChange', [...uploadedUuidList.value])
}

// DeepSeek 深度思考与工具/联网的互斥 workaround 已移除：深度思考改由后端按模型能力自动判定，
// 前端不再提供开关（保留注释说明历史行为，防止误恢复旧 watch 链）
function handleMcpModalShow() {
  mcpModalShow.value = true
  tmpMcpIds.value = [...currCharacter.value.mcpIds]
}

function handleKnowledgeModalShow() {
  knowledgeModalShow.value = true
  tmpCharacterKbs.value = [...currCharacter.value.characterKnowledgeList]
  tmpCharacterKbIds.value = currCharacter.value.characterKnowledgeList.map(kb => kb.id)
}

function handleKnowledgeSave() {
  knowledgeModalShow.value = false
}

async function handleSaveMcps() {
  if (savingMcps.value)
    return
  const previousMcpIds = [...currCharacter.value.mcpIds]
  const nextMcpIds = [...tmpMcpIds.value]
  savingMcps.value = true
  try {
    await api.characterEdit(currCharacter.value.uuid, { mcpIds: nextMcpIds })
    currCharacter.value.mcpIds = nextMcpIds
    chatStore.updateCharacter(currCharacter.value.uuid, currCharacter.value)
    mcpModalShow.value = false
  } catch (error) {
    console.error('handleSaveMcps error', error)
    currCharacter.value.mcpIds = previousMcpIds
    ms.error(t('chat.operationFailed'))
  } finally {
    savingMcps.value = false
  }
}

function gotoMcp() {
  router.push({ name: 'Mcp' })
  mcpModalShow.value = false
}

async function uploadPastedFile(file: File) {
  if (!canUploadImage.value) {
    ms.warning(t('chat.uploadImageNotSupported'))
    return
  }
  if (!allowedImageTypes.includes(file.type)) {
    ms.error(t('chat.imageFormatError'))
    return
  }
  if (file.size > 4 * 1024 * 1024) {
    ms.error(t('chat.fileSizeExceed'))
    return
  }
  const formData = new FormData()
  formData.append('file', file, file.name || `pasted-${Date.now()}.png`)
  try {
    const resp = await fetch(`/api/image/upload?token=${encodeURIComponent(token.value)}`, {
      method: 'POST',
      body: formData,
    })
    const res = await resp.json()
    if (res?.success && res?.data?.uuid) {
      const uploadItem: UploadFileInfo = {
        id: `paste-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
        name: file.name || 'screenshot.png',
        status: 'finished',
      }
      uploadedUuidList.value.push(res.data.uuid)
      uploadedFileInfoList.value.push(uploadItem)
      emit('imagesChange', [...uploadedUuidList.value])
    } else {
      ms.error(res?.message || t('common.uploadFailed'))
    }
  } catch (error) {
    console.error('paste image upload failed', error)
    ms.error(t('common.uploadFailed'))
  }
}

function clearUploadedImages() {
  if (!uploadedUuidList.value.length && !uploadedFileInfoList.value.length)
    return
  uploadedUuidList.value = []
  uploadedFileInfoList.value = []
  emit('imagesChange', [])
}

function handleReasoningEffortSelect(key: string | number) {
  const modelId = appStore.selectedLLM.modelId
  if (!modelId)
    return
  appStore.setReasoningEffort(modelId, String(key) as ReasoningEffort)
}

async function toogleWebSearch() {
  if (!supportsWebSearch.value) {
    return
  }
  const previousValue = currCharacter.value.isEnableWebSearch
  const nextValue = !previousValue
  try {
    await api.characterEdit(currCharacter.value.uuid, { isEnableWebSearch: nextValue })
    currCharacter.value.isEnableWebSearch = nextValue
  } catch (err) {
    console.error('toogleWebSearch error', err)
    ms.error(`${t('chat.operationFailed')}${err}`, { duration: 2000 })
    return
  }
  if (nextValue)
    ms.success(t('chat.webSearchEnabled'))
  else
    ms.warning(t('chat.webSearchDisabled'))
}

watch(
  () => appStore.selectedLLM,
  async (newVal) => {
    if (!modelSupportsImage(newVal) && uploadedUuidList.value.length > 0) {
      clearUploadedImages()
      ms.warning(t('chat.imagesClearedUnsupportedModel'))
    }
    if (!modelSupportsWebSearch(newVal) && currCharacter.value.isEnableWebSearch) {
      currCharacter.value.isEnableWebSearch = false
      try {
        await api.characterEdit(currCharacter.value.uuid, { isEnableWebSearch: false })
        ms.warning(t('chat.webSearchAutoDisabledUnsupported'))
      } catch (error) {
        currCharacter.value.isEnableWebSearch = true
        console.error('auto disable unsupported web search error', error)
        ms.error(t('chat.operationFailed'))
      }
    }
  },
  {
    immediate: true,
  },
)

defineExpose({
  uploadPastedFile,
  clearUploadedImages,
})
</script>

<template>
  <div class="input-tool-bar">
    <div class="toolbar-row">
      <NUpload
        v-if="canUploadImage"
        class="image-upload-control" :action="`/api/image/upload?token=${token}`" response-type="text"
        accept="image/png,image/jpeg,image/webp,image/gif"
        @before-upload="beforeUpload" @finish="handleFinish"
      >
        <NPopover trigger="hover">
          <template #trigger>
            <button type="button" class="capability-pill" :aria-label="t('chat.uploadImage')">
              <SvgIcon icon="ri:image-add-line" />
              <span>{{ t('chat.uploadImage') }}</span>
            </button>
          </template>
          <span>{{ t('chat.uploadImageTip') }}</span>
        </NPopover>
      </NUpload>

      <button
        type="button"
        class="menu-pill resource-pill"
        :class="{ active: currCharacter.characterKnowledgeList.length > 0 }"
        :aria-label="`${t('chat.knowledgeBase')}：${knowledgeSummary}`"
        :title="knowledgeSummary"
        @click="handleKnowledgeModalShow"
      >
        <SvgIcon icon="ri:book-2-line" />
        <span>{{ t('chat.knowledgeBase') }}</span>
        <span class="resource-pill-count">{{ currCharacter.characterKnowledgeList.length }}</span>
      </button>

      <button
        type="button"
        class="menu-pill resource-pill"
        :class="{ active: currCharacter.mcpIds.length > 0 }"
        :aria-label="`${t('chat.tools')}：${toolSummary}`"
        :title="toolSummary"
        @click="handleMcpModalShow"
      >
        <SvgIcon icon="ri:tools-line" />
        <span>{{ t('chat.tools') }}</span>
        <span class="resource-pill-count">{{ currCharacter.mcpIds.length }}</span>
      </button>

      <NDropdown
        v-if="showReasoningSelector"
        size="small"
        placement="top-start"
        trigger="click"
        :show-arrow="false"
        :options="reasoningOptions"
        @select="handleReasoningEffortSelect"
      >
        <button
          type="button"
          class="capability-pill reasoning-pill"
          :class="{ active: isReasoningActive }"
          :aria-label="reasoningButtonLabel"
          :title="reasoningButtonLabel"
        >
          <SvgIcon icon="ri:sparkling-line" />
          <span>{{ reasoningButtonLabel }}</span>
          <SvgIcon class="reasoning-caret" icon="ri:arrow-down-s-line" />
        </button>
      </NDropdown>

      <NPopover v-if="supportsWebSearch" trigger="hover">
        <template #trigger>
          <button
            type="button" class="capability-pill"
            :class="{ active: currCharacter.isEnableWebSearch }"
            :aria-pressed="currCharacter.isEnableWebSearch"
            :aria-label="t('chat.webSearch')"
            @click="toogleWebSearch"
          >
            <SvgIcon icon="ri:global-line" />
            <span>{{ t('chat.webSearch') }}</span>
            <span class="capability-state">{{ currCharacter.isEnableWebSearch ? t('common.enable') : t('common.disable') }}</span>
          </button>
        </template>
        <span>{{ t('chat.webSearch') }}</span>
      </NPopover>
      <span class="toolbar-spacer" />
      <div class="model-control" :title="selectedModelLabel">
        <LLMSelector name-only />
      </div>
    </div>
    <NList v-if="uploadedFileInfoList.length" class="uploaded-file-list" hoverable show-divider>
      <NListItem v-for="fileInfo in uploadedFileInfoList" :key="fileInfo.id">
        <div class="flex">
          <span class="flex-1 text-xs">{{ fileInfo.name }}</span>
          <SvgIcon
            class="flex-none cursor-pointer text-sm" icon="clarity:remove-line"
            @click="handlerRemove({ file: fileInfo })"
          />
        </div>
      </NListItem>
    </NList>
    <NModal
      v-model:show="knowledgeModalShow" class="evidence-modal" display-directive="show"
      preset="card" :title="t('chat.configCharacterKnowledge')"
    >
      <ConvKnowledgeSelector :tmp-save="false" :character="currCharacter" @submitted="handleKnowledgeSave" />
    </NModal>
    <NModal v-model:show="mcpModalShow" style="width: min(560px, calc(100vw - 32px));" preset="card" :title="t('chat.configMcp')">
      <NCheckboxGroup v-if="mcpStore.myUserMcpList.length > 0" v-model:value="tmpMcpIds" class="mcp-modal-grid">
        <NCheckbox
          v-for="userMcp in mcpStore.myUserMcpList" :key="userMcp.uuid" :value="userMcp.mcpInfo.id"
          :label="userMcp.mcpInfo.title"
        />
      </NCheckboxGroup>
      <div v-else class="mcp-modal-empty">
        {{ t('mcp.emptyMineHint') }}
      </div>
      <template #footer>
        <div class="mcp-modal-footer">
          <NButton type="primary" text tag="a" @click="gotoMcp">
            {{ t('chat.goEnableMoreTools') }}
          </NButton>
          <NFlex :wrap="false" :size="8">
            <NButton @click="mcpModalShow = false">
              {{ t('common.cancel') }}
            </NButton>
            <NButton type="primary" :loading="savingMcps" :disabled="savingMcps" @click="handleSaveMcps()">
              {{ t('common.save') }}
            </NButton>
          </NFlex>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped lang="less">
/* 原型 composer-bar：无边框 tool-btn 一行，上传/知识库/工具在左，模型在右 */
.input-tool-bar {
  position: relative;
  flex: 1;
  min-width: 0;
}

.toolbar-row {
  display: flex;
  width: 100%;
  min-width: 0;
  flex-wrap: nowrap;
  align-items: center;
  gap: 4px;
  overflow-x: auto;
  scrollbar-width: none;
  -webkit-overflow-scrolling: touch;
}

.toolbar-row::-webkit-scrollbar {
  display: none;
}

.toolbar-spacer {
  flex: 1;
  min-width: 8px;
}

.model-control {
  display: flex;
  min-width: max-content;
  flex: none;
  align-items: center;
  border-radius: 8px;
  transition: background-color 0.15s ease;
}

.model-control :deep(.n-button) {
  width: auto;
  min-width: max-content;
  height: 30px;
  min-height: 30px !important;
  padding: 0 9px;
  border: 0 !important;
  border-radius: 8px !important;
  box-shadow: none !important;
  color: var(--zhimesh-text-2);
  font-size: 13px;
  font-weight: 500;
}

.model-control :deep(.n-button:hover) {
  color: var(--zhimesh-text);
  background: var(--zhimesh-hover);
}

.model-control :deep(.n-button__border),
.model-control :deep(.n-button__state-border) {
  display: none;
}

.model-control :deep(.n-button__content) {
  min-width: 0;
  overflow: hidden;
}

.model-control :deep(.model-selector-label) {
  display: block;
  min-width: 0;
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.capability-pill,
.menu-pill {
  display: inline-flex;
  height: 30px;
  flex: none;
  padding: 0 9px;
  align-items: center;
  gap: 5px;
  border: 0;
  border-radius: 8px;
  color: var(--zhimesh-text-2);
  background: transparent;
  font: inherit;
  font-size: 13px;
  white-space: nowrap;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.capability-pill:hover,
.menu-pill:hover {
  color: var(--zhimesh-text);
  background: var(--zhimesh-hover);
}

.capability-pill.active,
.resource-pill.active {
  color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft);
  font-weight: 500;
}

.capability-state {
  display: none;
}

.reasoning-caret {
  font-size: 13px;
  opacity: 0.7;
}

.resource-pill-count {
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 5px;
  color: var(--zhimesh-text-2);
  background: var(--zhimesh-surface-2);
  font-family: var(--zhimesh-font-mono);
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  line-height: 16px;
  text-align: center;
}

.resource-pill.active .resource-pill-count {
  color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft-hover);
}

.image-upload-control {
  width: auto;
  flex: none;
}

.image-upload-control :deep(.n-upload-trigger) {
  display: inline-flex;
}

.uploaded-file-list {
  position: absolute;
  bottom: calc(100% + 10px);
  left: 0;
  z-index: 30;
  width: min(320px, 80vw);
  border: 1px solid var(--zhimesh-border);
  border-radius: 10px;
  background: var(--zhimesh-surface);
  box-shadow: var(--zhimesh-shadow-float);
}

.input-tool-bar .n-upload-file-list {
  display: none;
}

.mcp-modal-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(170px, 1fr));
  gap: 8px;
}

.mcp-modal-grid :deep(.n-checkbox) {
  margin: 0;
  padding: 10px 12px;
  border: 1px solid var(--zhimesh-border);
  border-radius: var(--zhimesh-radius-sm);
  background: var(--zhimesh-surface-2);
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.mcp-modal-grid :deep(.n-checkbox--checked) {
  border-color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft);
}

.mcp-modal-empty {
  padding: 20px 16px;
  border: 1px dashed var(--zhimesh-border-strong);
  border-radius: var(--zhimesh-radius-md);
  color: var(--zhimesh-text-3);
  font-size: 13px;
  text-align: center;
}

.mcp-modal-footer {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

@media (max-width: 767px) {
  .toolbar-row {
    gap: 3px;
    overflow: hidden;
  }

  .toolbar-spacer {
    min-width: 2px;
  }

  .capability-pill,
  .menu-pill {
    flex: none;
    height: 34px;
    padding-inline: 6px;
    gap: 3px;
    font-size: 12px;
  }

  .capability-pill > span,
  .menu-pill > span:not(.resource-pill-count) {
    display: none;
  }

  .model-control {
    flex: 0 1 auto;
    min-width: 0;
    max-width: 100%;
    overflow: hidden;
  }

  .model-control :deep(.n-button) {
    min-width: 0;
    max-width: 100%;
    height: 34px;
    min-height: 34px !important;
    padding: 0 7px;
    font-size: 12px;
  }

  .model-control :deep(.model-selector-label) {
    max-width: 74px;
  }
}
</style>
