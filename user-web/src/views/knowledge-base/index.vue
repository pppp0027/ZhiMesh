<script setup lang='ts'>
import type { Ref } from 'vue'
import { computed, nextTick, onActivated, onDeactivated, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NCollapse, NCollapseItem, NDrawer, NDrawerContent, NInput, NModal, NSpin, useDialog, useLoadingBar, useMessage } from 'naive-ui'
import { Message } from '../chat/components'
import { useScroll } from '../chat/hooks/useScroll'
import HeaderComponent from './Header/index.vue'
import PCHeader from './Header/pc.vue'
import RefGraph from './RefGraph.vue'
import EvidenceMarkdown from '../chat/components/EvidenceMarkdown.vue'
import { useCopyCode } from '../chat/hooks/useCopyCode'
import LoginTip from '@/views/user/LoginTip.vue'
import { LLMSelector, SvgIcon } from '@/components/common'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { useAppStore, useAuthStore, useChatStore, useKbStore, useWfStore } from '@/store'
import api from '@/api'
import { t } from '@/locales'
import { debounce } from '@/utils/functions/debounce'
import { openDeleteDialog } from '@/utils/dialog'

let controller = new AbortController()
let qaRequestGeneration = 0
let activeQaRecord: KnowledgeBase.QaRecordInfo | null = null

const route = useRoute()
const router = useRouter()
const ms = useMessage()
const dialog = useDialog()
const appStore = useAppStore()
const kbStore = useKbStore()
const chatStore = useChatStore()
const wfStore = useWfStore()
const authStore = useAuthStore()
const loaddingBar = useLoadingBar()
const { isMobile } = useBasicLayout()
const { scrollRef, scrollToBottom, scrollToBottomIfAtBottom, scrollTo } = useScroll()
// 证据弹窗里的代码块渲染后绑定复制按钮
useCopyCode()
const { kbUuid: currKbUuid } = route.params as { kbUuid: string }
const showReferenceModal = ref<boolean>(false)
const showReferenceRecordUuid = ref<string>('')
const references = ref<KnowledgeBase.QaRecordEmbeddingRef[]>([])
const showRefGraphModal = ref<boolean>(false)
const showRefGraphRecordUuid = ref<string>('')
const prompt = ref<string>('')
const inputRef = ref<Ref | null>(null)
const mobileToolsOpen = ref(false)

const loadedAll = ref<boolean>(false)
const sseRequesting = ref<boolean>(false)
const pageSize = 20
let currentPage = 1
let prevScrollTop: number

async function handleSubmit() {
  if (!authStore.checkLoginOrShow())
    return

  const message = prompt.value

  if (!message || message.trim() === '')
    return

  if (sseRequesting.value)
    return

  sseRequesting.value = true
  const requestId = ++qaRequestGeneration
  controller = new AbortController()

  prompt.value = ''

  let qaRecordForError: KnowledgeBase.QaRecordInfo | null = null
  try {
    const { data: qaRecord } = await api.knowledgeBaseQaRecordAdd<KnowledgeBase.QaRecordInfo>(currKbUuid, { question: message, modelName: appStore.selectedLLM.modelName })
    qaRecordForError = qaRecord
    activeQaRecord = qaRecord
    // Keep the answer empty until the first chunk arrives so the shared
    // Message component renders the same analysing spinner as chat.
    qaRecord.answer = ''
    qaRecord.loading = true
    qaRecord.aiModelPlatform = appStore.selectedLLM.modelPlatform

    nextTick(() => {
      scrollToBottom()
    })

    kbStore.appendRecord(currKbUuid, qaRecord)

    await api.knowledgeBaseQaSseAsk({
      options: {
        qaRecordUuid: qaRecord.uuid,
      },
      signal: controller.signal,
      startCallback: () => {
        if (requestId !== qaRequestGeneration)
          return
        qaRecord.answer = ''
        kbStore.updateRecord(currKbUuid, qaRecord.uuid, qaRecord)
      },
      thinkingDataReceived: (chunk) => {
        // 思考数据暂不展示，仅保留回调占位
        void chunk
      },
      messageReceived: (chunk) => {
        if (requestId !== qaRequestGeneration)
          return
        try {
          kbStore.appendChunk(
            currKbUuid,
            qaRecord.uuid,
            chunk,
          )
        } catch (error) {
          console.error(error)
        }
        scrollToBottomIfAtBottom()
      },
      doneCallback: (chunk) => {
        if (requestId !== qaRequestGeneration)
          return
        if (chunk.includes('[META]')) {
          const meta = chunk.replace('[META]', '')
          let metaData: Chat.MetaData
          try {
            metaData = JSON.parse(meta)
          } catch (error) {
            console.error('Invalid knowledge-base SSE metadata', error)
            qaRecord.answer = `${t('common.systemTip')}${t('common.wrong')}`
            qaRecord.loading = false
            qaRecord.error = true
            kbStore.updateRecord(currKbUuid, qaRecord.uuid, qaRecord)
            sseRequesting.value = false
            activeQaRecord = null
            return
          }
          qaRecord.inputTokens = metaData.answer.inputTokens
          qaRecord.outputTokens = metaData.answer.outputTokens
          qaRecord.duration = metaData.answer.duration
          qaRecord.isRefEmbedding = metaData.answer.isRefEmbedding === true
          qaRecord.isRefGraph = metaData.answer.isRefGraph === true
        } else {
          kbStore.appendChunk(
            currKbUuid,
            qaRecord.uuid,
            chunk,
          )
        }
        qaRecord.loading = false
        qaRecord.error = false
        kbStore.updateRecord(currKbUuid, qaRecord.uuid, qaRecord)
        sseRequesting.value = false
        activeQaRecord = null
      },
      errorCallback: (error) => {
        if (requestId !== qaRequestGeneration)
          return
        sseRequesting.value = false
        ms.warning(`${t('common.systemTip')}${error}`)
        qaRecord.answer = `${t('common.systemTip')}${error}`
        qaRecord.loading = false
        qaRecord.error = true
        kbStore.updateRecord(currKbUuid, qaRecord.uuid, qaRecord)
        activeQaRecord = null
      },
    })
  } catch (error: any) {
    if (requestId !== qaRequestGeneration)
      return
    const errorMessage = error?.message ?? t('common.wrong')
    ms.error(errorMessage)
    if (qaRecordForError) {
      qaRecordForError.answer = errorMessage
      qaRecordForError.loading = false
      qaRecordForError.error = true
      kbStore.updateRecord(currKbUuid, qaRecordForError.uuid, qaRecordForError)
    } else {
      prompt.value = message
    }
    sseRequesting.value = false
    activeQaRecord = null
  }
}

async function loadMoreMessage(callback?: Function) {
  if (currKbUuid === 'default' || kbStore.loadingRecords.get(currKbUuid) || loadedAll.value)
    return

  loaddingBar.start()
  try {
    kbStore.setLoadingRecords(currKbUuid, true)

    const { data } = await api.knowledgeBaseQaRecordSearch<KnowledgeBase.QaRecordListResp>(currKbUuid, '', currentPage, pageSize)
    const records = data.records || []
    kbStore.appendRecords(currKbUuid, records)

    if (records.length < pageSize) {
      loadedAll.value = true
      ms.warning(t('common.noMore'), {
        duration: 3000,
      })
    }
    currentPage++
  } catch (error) {
    console.error(`loadMoreMessage${error}`)
  } finally {
    kbStore.setLoadingRecords(currKbUuid, false)
    loaddingBar.finish()

    if (callback)
      callback()
  }
}
const handleLoadMoreMessage = debounce(loadMoreMessage, 300)
async function handleScroll(event: any) {
  const scrollTop = event.target.scrollTop
  const lastScrollClient = event.target.scrollHeight
  if (scrollTop < 50 && (scrollTop < prevScrollTop || prevScrollTop === undefined)) {
    handleLoadMoreMessage(() => {
      nextTick(() => {
        scrollTo(event.target.scrollHeight - lastScrollClient)
      })
    })
  }
  prevScrollTop = scrollTop
}

function handleDelete(qaRecordUuid: string) {
  if (kbStore.loadingRecords.get(currKbUuid))
    return
  openDeleteDialog(dialog, {
    title: t('chat.deleteMessage'),
    content: t('knowledgeBase.questionAndAnswer'),
    positiveText: t('common.delete'),
    negativeText: t('common.cancel'),
    onPositiveClick: async () => {
      try {
        await api.knowledgeBaseQaRecordDel(qaRecordUuid)
        kbStore.deleteRecord(currKbUuid, qaRecordUuid)
      } catch (error: any) {
        ms.error(error?.message || t('common.wrong'))
        return false
      }
    },
  })
}

function handleEnter(event: KeyboardEvent) {
  if (!isMobile.value) {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault()
      handleSubmit()
    }
  } else {
    if (event.key === 'Enter' && event.ctrlKey) {
      event.preventDefault()
      handleSubmit()
    }
  }
}

function handleStop() {
  if (sseRequesting.value) {
    qaRequestGeneration++
    controller.abort()
  }

  if (activeQaRecord?.loading) {
    if (!activeQaRecord.answer || activeQaRecord.answer === t('common.generating'))
      activeQaRecord.answer = `${t('common.systemTip')}${t('common.cancel')}`
    activeQaRecord.loading = false
    activeQaRecord.error = false
    kbStore.updateRecord(currKbUuid, activeQaRecord.uuid, activeQaRecord)
  }
  activeQaRecord = null
  sseRequesting.value = false
}

// 打开引用
async function handleReferenceClick(qaRecordUuid: string) {
  showReferenceModal.value = true
  showReferenceRecordUuid.value = qaRecordUuid
  references.value = []
  references.value = kbStore.getReferences(qaRecordUuid)
  if (references.value.length === 0) {
    try {
      const { data } = await api.knowledgeBaseEmbeddingRef(qaRecordUuid)
      kbStore.setQaRecordReferences(qaRecordUuid, data)

      // 显示最后一次点击的引用
      if (showReferenceRecordUuid.value === qaRecordUuid)
        references.value = kbStore.getReferences(qaRecordUuid)
    } catch (error) {
      console.error('load knowledge references failed', error)
      if (showReferenceRecordUuid.value === qaRecordUuid)
        ms.error(t('common.wrong'))
    }
  }
}

async function handleGraphClick(qaRecordUuid: string) {
  showRefGraphModal.value = true
  showRefGraphRecordUuid.value = qaRecordUuid
}

const qaRecords = computed(() => {
  return kbStore.getRecords(currKbUuid)
})

const buttonDisabled = computed(() => {
  return sseRequesting.value || !prompt.value || prompt.value.trim() === ''
})

const hasPrompt = computed(() => prompt.value.trim().length > 0)
const loadingCurrRecords = computed(() => !!kbStore.loadingRecords.get(currKbUuid))
// 登录但三组分区均无库：路由停留在 'default' 占位，给出新建引导并禁用输入
const noKbAvailable = computed(() => !!authStore.token && currKbUuid === 'default' && kbStore.kbListLoaded && !kbStore.loaddingKbList)
const composerActionDisabled = computed(() => noKbAvailable.value || (isMobile.value ? sseRequesting.value : buttonDisabled.value))
const composerActionIcon = computed(() => {
  if (!isMobile.value || hasPrompt.value)
    return 'ri:send-plane-fill'
  return mobileToolsOpen.value ? 'ri:close-line' : 'ri:apps-2-line'
})

function setMobileToolsExpanded(expanded: boolean) {
  mobileToolsOpen.value = expanded
}

function handleComposerAction() {
  if (isMobile.value && !hasPrompt.value && !sseRequesting.value) {
    setMobileToolsExpanded(!mobileToolsOpen.value)
    return
  }
  handleSubmit()
}

const footerClass = computed(() => {
  // 桌面端横向 padding 交给 .knowledge-input-layout（0 16px），保证消息头像与输入框左缘对齐
  let classes: string[] = []
  if (isMobile.value)
    classes = ['sticky', 'left-0', 'bottom-0', 'right-0', 'p-2', 'pr-3', 'overflow-hidden']
  return classes
})

watch(() => prompt.value, (value) => {
  if (value.trim() && mobileToolsOpen.value)
    setMobileToolsExpanded(false)
})

function closeMobileTools() {
  setMobileToolsExpanded(false)
}

function openMobileChat() {
  closeMobileTools()
  router.push({ name: 'ChatDetail', params: { uuid: chatStore.active } })
}

function openMobileWorkflow() {
  closeMobileTools()
  router.push({
    name: 'WfDetail',
    params: { uuid: wfStore.activeUuid || 'default' },
  })
}

function openMobileTools() {
  closeMobileTools()
  router.push({ name: 'Mcp' })
}

function goCreateKb() {
  router.push({ name: 'KnowledgeBaseManage' })
}

async function firstLoad() {
  if (!!qaRecords.value && !kbStore.loadingRecords.get(currKbUuid) && !kbStore.kbUuidToQaRecords.get(currKbUuid)) {
    try {
      kbStore.setLoadingRecords(currKbUuid, true)
      const resp = await api.knowledgeBaseQaRecordSearch<KnowledgeBase.QaRecordListResp>(currKbUuid, '', currentPage, pageSize)
      const records = resp.data.records || []
      kbStore.appendRecords(currKbUuid, records)
      if (records.length < pageSize)
        loadedAll.value = true
      currentPage++
    } catch (error) {
      console.error('load knowledge-base records failed', error)
      ms.error(t('common.wrong'))
    } finally {
      kbStore.setLoadingRecords(currKbUuid, false)
    }
    nextTick(() => {
      scrollToBottom()
    })
    if (inputRef.value && !isMobile.value)
      inputRef.value?.focus()
  }
}

watch(
  () => authStore.token,
  () => {
    // 'default' is only a route placeholder. The sider list resolves the real
    // kb uuid and router.replace re-creates this component, so fetching here
    // would only send a doomed qa/search?kbUuid=default request that pops an
    // error toast on first entry.
    if (authStore.token && currKbUuid !== 'default')
      firstLoad()
  },
  { immediate: true },
)

onUnmounted(() => {
  handleStop()
})

onDeactivated(() => {
  handleStop()
  mobileToolsOpen.value = false
})

onActivated(async () => {
  scrollToBottom()
})
</script>

<template>
  <div class="chat-box flex flex-col w-full h-full">
    <HeaderComponent v-if="isMobile" :using-context="false" />
    <PCHeader v-else :knowledge-base="kbStore.getSelectedKb as KnowledgeBase.Info" />
    <main class="flex-1 overflow-hidden">
      <div id="scrollRef" ref="scrollRef" class="h-full overflow-hidden overflow-y-auto" @scroll="handleScroll">
        <div
          id="image-wrapper" class="m-auto knowledge-message-surface"
        >
          <LoginTip v-if="!authStore.token" />
          <div v-else-if="noKbAvailable" class="kb-qa-empty">
            <span class="kb-qa-empty-icon"><SvgIcon icon="ri:book-2-line" /></span>
            <h2>{{ t('knowledgeBase.emptyNoKbTitle') }}</h2>
            <p>{{ t('knowledgeBase.emptyNoKbDesc') }}</p>
            <NButton type="primary" @click="goCreateKb">
              {{ t('knowledgeBase.goCreateKb') }}
            </NButton>
          </div>
          <div v-else-if="loadingCurrRecords && !qaRecords.length" class="flex justify-center py-12">
            <NSpin size="small" />
          </div>
          <div v-else-if="!qaRecords.length" class="kb-qa-empty">
            <span class="kb-qa-empty-icon"><SvgIcon icon="ri:book-open-line" /></span>
            <h2>{{ kbStore.getSelectedKb?.title || t('menu.knowledgeBase') }}</h2>
            <p>{{ t('knowledgeBase.emptyRecords') }}</p>
          </div>

          <template v-else>
            <div v-for="qaRecord of qaRecords" :key="qaRecord.uuid">
              <Message
                :date-time="qaRecord.createTime" :text="qaRecord.question" :regenerate="false" type="text"
                :inversion="true" :error="qaRecord.error" :loading="false" @delete="handleDelete(qaRecord.uuid)"
              />
              <Message
                :date-time="qaRecord.createTime"
                :text="qaRecord.loading ? qaRecord.answer : (qaRecord.answer || t('common.noAnswer'))"
                :regenerate="false" type="text" :inversion="false" :error="qaRecord.error" :loading="qaRecord.loading"
                :input-tokens="qaRecord.inputTokens" :output-tokens="qaRecord.outputTokens"
                :duration="qaRecord.duration"
                :ai-model-platform="qaRecord.aiModelPlatform" @delete="handleDelete(qaRecord.uuid)"
              >
                <template #actions>
                  <NButton
                    v-if="!!qaRecord.answer && !qaRecord.loading && qaRecord.isRefEmbedding" class="message-action-link" size="tiny" quaternary
                    @click="handleReferenceClick(qaRecord.uuid)"
                  >
                    <template #icon>
                      <SvgIcon icon="ri:book-open-line" />
                    </template>
                    {{ t('chat.reference') }}
                  </NButton>

                  <NButton
                    v-if="!!qaRecord.answer && !qaRecord.loading && qaRecord.isRefGraph" class="message-action-link" size="tiny" quaternary
                    @click="handleGraphClick(qaRecord.uuid)"
                  >
                    <template #icon>
                      <SvgIcon icon="ri:mind-map" />
                    </template>
                    {{ t('chat.graph') }}
                  </NButton>
                </template>
              </Message>
            </div>
          </template>
        </div>
      </div>
      <div class="sticky bottom-0 left-0 flex justify-center py-2">
        <NButton v-if="sseRequesting" size="small" type="primary" secondary round @click="handleStop">
          <template #icon>
            <SvgIcon icon="ri:stop-circle-line" />
          </template>
          {{ t('common.stopRequest') }}
        </NButton>
      </div>
    </main>
    <footer class="knowledge-composer-footer" :class="footerClass">
      <div class="knowledge-input-layout">
        <div class="knowledge-composer">
          <NInput
            ref="inputRef" v-model:value="prompt" class="knowledge-composer-input" type="textarea" :placeholder="isMobile ? t('chat.placeholderMobile') : t('chat.placeholder')"
            :autosize="{ minRows: 1, maxRows: isMobile ? 4 : 8 }" :disabled="noKbAvailable" @keypress="handleEnter"
          />
          <div class="knowledge-composer-bar">
            <span class="knowledge-composer-spacer" />
            <div class="knowledge-model-control">
              <LLMSelector name-only />
            </div>
            <NButton
              class="knowledge-composer-send" type="primary" circle :title="t('chat.sendMessage')"
              :class="{ 'knowledge-composer-send--expand': isMobile && !hasPrompt }"
              :disabled="composerActionDisabled" @click="handleComposerAction"
            >
              <template #icon>
                <Transition name="knowledge-composer-action-icon" mode="out-in">
                  <span :key="composerActionIcon">
                    <SvgIcon :icon="composerActionIcon" />
                  </span>
                </Transition>
              </template>
            </NButton>
          </div>
        </div>
      </div>
    </footer>

    <NDrawer
      v-model:show="mobileToolsOpen" class="chat-capability-drawer" placement="bottom"
      height="calc(132px + env(safe-area-inset-bottom))" :aria-label="t('chat.resourcesAndTools')"
    >
      <NDrawerContent>
        <div class="chat-capability-grid">
          <button type="button" class="chat-capability-card" @click="openMobileChat">
            <span class="chat-capability-card-icon"><SvgIcon icon="ri:chat-3-line" /></span>
            <span>{{ t('menu.chat') }}</span>
          </button>
          <button type="button" class="chat-capability-card" @click="openMobileWorkflow">
            <span class="chat-capability-card-icon"><SvgIcon icon="ri:apps-2-line" /></span>
            <span>{{ t('menu.workflow') }}</span>
          </button>
          <button type="button" class="chat-capability-card" @click="openMobileTools">
            <span class="chat-capability-card-icon"><SvgIcon icon="ri:tools-line" /></span>
            <span>{{ t('chat.tools') }}</span>
          </button>
        </div>
      </NDrawerContent>
    </NDrawer>

    <NModal v-model:show="showReferenceModal" class="evidence-modal" preset="card" :title="t('chat.referenceMaterial')">
      <div v-show="references.length === 0">
        {{ t('common.none') }}
      </div>
      <NCollapse v-show="references.length > 0" :default-expanded-names="['refer_0']">
        <NCollapseItem
          v-for="(reference, idx) of references" :key="reference.embeddingId" :title="`${t('chat.reference')}${idx + 1}`"
          :name="`refer_${idx}`"
        >
          <!-- 证据原文可能来自 Markdown 文档，按 Markdown 渲染；纯文本回落为段落 -->
          <EvidenceMarkdown :text="reference.text" />
        </NCollapseItem>
      </NCollapse>
    </NModal>

    <NModal v-model:show="showRefGraphModal" class="graph-modal evidence-modal" display-directive="show" preset="card" :title="t('chat.referenceGraph')">
      <RefGraph :qa-record-uuid="showRefGraphRecordUuid" />
    </NModal>
  </div>
</template>

<style scoped lang="less">
.knowledge-message-surface {
  width: min(828px, 100%);
  padding: 32px 24px 24px;
}

.kb-qa-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  max-width: 460px;
  margin: 64px auto 24px;
  text-align: center;
}

.kb-qa-empty-icon {
  display: grid;
  width: 44px;
  height: 44px;
  margin-bottom: 14px;
  place-items: center;
  border: 1px solid var(--zhimesh-border);
  border-radius: 12px;
  color: var(--zhimesh-primary);
  background: var(--zhimesh-surface);
  box-shadow: var(--zhimesh-shadow-light);
  font-size: 20px;
}

.kb-qa-empty h2 {
  margin: 0;
  color: var(--zhimesh-text);
  font-size: 19px;
  font-weight: 600;
  letter-spacing: -0.02em;
}

.kb-qa-empty p {
  margin: 8px 0 18px;
  color: var(--zhimesh-text-2);
  font-size: 13.5px;
  line-height: 1.6;
}

.knowledge-input-layout {
  width: min(828px, 100%);
  margin: 0 auto;
  padding: 0 24px;
}

.knowledge-composer-footer {
  flex: none;
  padding: 8px 0 20px;
}

.knowledge-composer {
  display: flex;
  flex-direction: column;
  padding: 12px 14px 10px;
  border: 1px solid var(--zhimesh-border-strong);
  border-radius: var(--zhimesh-radius-lg);
  background: var(--zhimesh-surface);
  box-shadow: var(--zhimesh-shadow-input);
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.knowledge-composer:focus-within {
  border-color: var(--zhimesh-primary);
  box-shadow: 0 0 0 3px var(--zhimesh-focus-ring), var(--zhimesh-shadow-input);
}

.knowledge-composer-input.n-input,
.knowledge-composer-input.n-input.n-input--focus {
  width: 100%;
  min-width: 0;
  --n-font-size: 14.5px;
  --n-line-height-textarea: 1.65;
  --n-padding-left: 4px;
  --n-padding-right: 4px;
  --n-padding-vertical: 4px;
  --n-border: none;
  --n-border-hover: none;
  --n-border-focus: none;
  --n-box-shadow-focus: none;
  --n-color: transparent;
  --n-color-focus: transparent;
  --n-color-disabled: transparent;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}

.knowledge-composer-input :deep(.n-input__border),
.knowledge-composer-input :deep(.n-input__state-border) {
  display: none;
}

.knowledge-composer-input :deep(.n-input-wrapper) {
  padding-left: 4px !important;
  padding-right: 4px !important;
}

.knowledge-composer-input :deep(.n-input__textarea) {
  min-height: 44px;
}

.knowledge-composer-input :deep(.n-input__textarea-el),
.knowledge-composer-input :deep(.n-input__textarea-mirror),
.knowledge-composer-input :deep(.n-input__placeholder) {
  display: block;
  box-sizing: border-box;
  padding: 4px 0 !important;
  margin: 0 !important;
  border: 0 !important;
  font-family: inherit;
  font-size: 14.5px;
  line-height: 1.65;
  letter-spacing: normal;
  text-indent: 0;
}

.knowledge-composer-input :deep(.n-input__placeholder > span) {
  display: block;
  line-height: inherit;
}

.knowledge-composer-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}

.knowledge-composer-spacer {
  flex: 1;
}

.knowledge-model-control {
  display: flex;
  align-items: center;
  border-radius: 8px;
  transition: background-color 0.15s ease;
}

.knowledge-model-control :deep(.n-button) {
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

.knowledge-model-control :deep(.n-button:hover) {
  color: var(--zhimesh-text);
  background: var(--zhimesh-hover);
}

.knowledge-model-control :deep(.n-button__border),
.knowledge-model-control :deep(.n-button__state-border) {
  display: none;
}

.knowledge-composer-send {
  width: 32px;
  height: 32px;
  flex: none;
  border-radius: 9999px !important;
  color: var(--zhimesh-on-ink) !important;
  background: var(--zhimesh-ink) !important;
  border-color: var(--zhimesh-ink) !important;
  box-shadow: none;
  transition: transform 0.15s ease, background-color 0.15s ease, opacity 0.15s ease;
}

.knowledge-composer-send:hover:not(:disabled) {
  background: var(--zhimesh-ink-hover) !important;
  border-color: var(--zhimesh-ink-hover) !important;
  transform: translateY(-0.5px);
}

.knowledge-composer-send:disabled {
  opacity: 0.32;
}

.knowledge-composer-send--expand {
  color: var(--zhimesh-primary) !important;
  background: var(--zhimesh-primary-soft) !important;
  border: 1px solid transparent !important;
}

.knowledge-composer-action-icon-enter-active,
.knowledge-composer-action-icon-leave-active {
  display: inline-flex;
  transition: opacity 160ms ease, transform 180ms cubic-bezier(0.16, 1, 0.3, 1);
}

.knowledge-composer-action-icon-enter-from,
.knowledge-composer-action-icon-leave-to {
  opacity: 0;
  transform: scale(0.75);
}

.chat-capability-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.chat-capability-card {
  display: flex;
  min-width: 0;
  min-height: 76px;
  padding: 12px 8px;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  border: 1px solid var(--zhimesh-border);
  border-radius: var(--zhimesh-radius-md);
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface);
  font: inherit;
  font-size: 12.5px;
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease, background-color 0.15s ease;
}

.chat-capability-card:hover,
.chat-capability-card:focus-visible {
  border-color: var(--zhimesh-border-strong);
  background: var(--zhimesh-hover);
  outline: none;
}

.chat-capability-card-icon {
  display: grid;
  width: 30px;
  height: 30px;
  flex: none;
  place-items: center;
  border-radius: 8px;
  color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft);
  font-size: 17px;
}

@media (max-width: 767px) {
  .knowledge-composer-footer {
    position: sticky !important;
    z-index: 20;
    bottom: 0;
    margin-top: auto;
    padding: 8px 10px 10px !important;
    border-top: 1px solid var(--zhimesh-border);
    background: var(--zhimesh-page-bg);
  }

  .knowledge-message-surface {
    padding: 16px 14px 12px;
  }

  .knowledge-input-layout {
    padding: 0;
  }

  .knowledge-composer {
    padding: 10px 12px 8px;
    border-radius: 14px;
  }

  .knowledge-composer-input.n-input {
    --n-font-size: 16px;
  }

  .knowledge-composer-input :deep(.n-input__textarea) {
    min-height: 38px;
  }

  .knowledge-composer-input :deep(.n-input__textarea-el),
  .knowledge-composer-input :deep(.n-input__textarea-mirror),
  .knowledge-composer-input :deep(.n-input__placeholder) {
    font-size: 16px;
  }

  .knowledge-composer-send {
    width: 36px;
    height: 36px;
  }
}
</style>
