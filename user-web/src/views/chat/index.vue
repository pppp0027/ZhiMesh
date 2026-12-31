<script setup lang='ts'>
import type { Ref } from 'vue'
import { computed, inject, nextTick, onActivated, onDeactivated, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NCollapse, NCollapseItem, NDrawer, NDrawerContent, NModal, NSpin, NTabPane, NTabs, useDialog, useLoadingBar, useMessage } from 'naive-ui'
import { v4 as uuidv4 } from 'uuid'
import { AudioMessage, Message } from './components'
import { useScroll } from './hooks/useScroll'
import { useChat } from './hooks/useChat'
import { useCopyCode } from './hooks/useCopyCode'
import { appendToolStart, applySuspension, backfillToolCall, createChunkFlusher, parseMetaData } from './hooks/sseChatHandlers'
import HeaderComponent from './components/Header/index.vue'
import PcHeader from './components/Header/pc.vue'
import InputToolbar from './InputToolbar.vue'
import InputEditor from './InputEditor.vue'
import RefGraph from './RefGraph.vue'
import RefMemory from './RefMemory.vue'
import RefKeyword from './RefKeyword.vue'
import AnswerEvidenceActions from './components/AnswerEvidenceActions.vue'
import EvidenceMarkdown from './components/EvidenceMarkdown.vue'
import LoginTip from '@/views/user/LoginTip.vue'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { useAppStore, useAuthStore, useChatStore, useKbStore, useWfStore } from '@/store'
import { getDefaultCharacter } from '@/store/modules/chat/helper'
import { AUDIO_SYNTHESIZER_SIDE, CHAT_MESSAGE_CONTENT_TYPE, parseChatState } from '@/utils/constant'
import { SvgIcon } from '@/components/common'
import api from '@/api'
import { t } from '@/locales'
import { debounce } from '@/utils/functions/debounce'
import { emptyAudioPlayState } from '@/utils/functions'
import { openDeleteDialog } from '@/utils/dialog'
let controller = new AbortController()
let chatRequestGeneration = 0

const pageSize = 10
const appStore = useAppStore()
const route = useRoute()
const router = useRouter()
const ms = useMessage()
const dialog = useDialog()
const chatStore = useChatStore()
const kbStore = useKbStore()
const wfStore = useWfStore()
const authStore = useAuthStore()
const loaddingBar = useLoadingBar()
const { isMobile } = useBasicLayout()
const { unshiftAnswer, updateMessageSomeFields, appendChunk } = useChat()
const { scrollRef, scrollToBottom, scrollToBottomIfAtBottom, scrollTo, scrollToTop } = useScroll()
const { uuid: curCharacterUuid } = route.params as { uuid: string }
const initialConversationUuid = typeof route.query.conversation === 'string'
  ? route.query.conversation
  : ''
const conversationEnabled = computed(() => appStore.sysConfigInfo.conversationEnabled)
const curConversationUuid = computed(() => conversationEnabled.value ? initialConversationUuid : '')
const chatKey = computed(() => curConversationUuid.value || curCharacterUuid)
const regenerateQuestionUuid = ref<string>('')
const inputEditorRef = ref()
const mobileToolsOpen = ref(false)
const tabsActiveTab = ref<string[]>([])
const messages = computed(() => {
  return chatStore.getMsgsByCharacter(chatKey.value)
})
const currCharacter = computed(() => chatStore.getCharacterByUuid(curCharacterUuid) || getDefaultCharacter())
const currentHistory = computed(() => curConversationUuid.value
  ? (chatStore.conversations.find(item => item.uuid === curConversationUuid.value) || null)
  : currCharacter.value)
const hasCharacter = computed(() => !!currCharacter.value.uuid && currCharacter.value.uuid !== 'default')
const needsConversation = computed(() => hasCharacter.value && conversationEnabled.value && !curConversationUuid.value)
const canChat = computed(() => hasCharacter.value && !needsConversation.value)
const openPromptStore = inject<() => void>('openPromptStore', () => {})
const openCharacterCreator = inject<(tab?: 'presetCharacter' | 'newCharacter') => void>('openCharacterCreator', () => {})
const createConversation = inject<(character?: Chat.Character | null) => Promise<void>>('createConversation', async () => {})
const creatingConversation = inject<Ref<boolean>>('creatingConversation', ref(false))
const activeModelLabel = computed(() => appStore.selectedLLM.modelTitle || appStore.selectedLLM.modelName || '')
const imageUuids = ref<string[]>([])
const isChatting = ref<boolean>(false)
const loadingMsgs = ref<boolean>(false)
const loaddingEmbeddingRef = ref<boolean>(false)
const inputRef = ref<Ref | null>(null)
const showMemoryModal = ref<boolean>(false)
const selectedMemoryMsgUuid = ref<string>('')
const showRefEmbeddingModal = ref<boolean>(false)
const showRefEmbeddingMsgUuid = ref<string>('')
const knowledgeEmbeddingRef = ref<KnowledgeBase.QaRecordEmbeddingRef[]>([])
const showRefGraphModal = ref<boolean>(false)
const showRefGraphMsgUuid = ref<string>('')
const showKeywordModal = ref<boolean>(false)
const selectedKeywordMsgUuid = ref<string>('')

let prevScrollTop: number
let restoreBottomOnActivate = true
useCopyCode()

// 未知原因刷新页面，loading 状态不会重置，手动重置
messages.value.forEach((item: { loading?: boolean; uuid: string }) => {
  if (item.loading)
    updateMessageSomeFields(chatKey.value, item.uuid, { loading: false })
})

function sseStarted() {
  nextTick(() => {
    scrollToBottom()
  })
}

function chatMessageReceiving(questionUuid: string) {
  nextTick(() => {
    scrollToBottomIfAtBottom()
  })
}

function messageComplelted(questionUuid: string) {
  nextTick(() => {
    scrollToBottom()
  })
}

function handleStop() {
  if (isChatting.value) {
    chatRequestGeneration++
    controller.abort()
    isChatting.value = false
  }
  inputEditorRef.value?.handleStop()
}

// 打开记忆
function handleMemoryRefClick(qaRecordUuid: string) {
  showMemoryModal.value = true
  selectedMemoryMsgUuid.value = qaRecordUuid
}

// 打开知识库引用
async function handleEmbeddingRefClick(qaRecordUuid: string) {
  showRefEmbeddingModal.value = true
  showRefEmbeddingMsgUuid.value = qaRecordUuid
  knowledgeEmbeddingRef.value = []
  knowledgeEmbeddingRef.value = chatStore.getReferences(qaRecordUuid)
  if (knowledgeEmbeddingRef.value.length === 0) {
    loaddingEmbeddingRef.value = true
    try {
      const { data } = await api.knowledgeEmbeddingRef(qaRecordUuid)
      chatStore.setKnowledgeEmbeddingRefs(qaRecordUuid, data)

      // 显示最后一次点击的引用，避免较早的请求覆盖当前选择。
      if (showRefEmbeddingMsgUuid.value === qaRecordUuid)
        knowledgeEmbeddingRef.value = chatStore.getReferences(qaRecordUuid)
    } catch (error) {
      if (showRefEmbeddingMsgUuid.value === qaRecordUuid)
        ms.error(t('common.wrong'))
      console.error('load knowledge references failed', error)
    } finally {
      if (showRefEmbeddingMsgUuid.value === qaRecordUuid)
        loaddingEmbeddingRef.value = false
    }
  }
}

async function handleGraphClick(msgUuid: string) {
  showRefGraphModal.value = true
  showRefGraphMsgUuid.value = msgUuid
}

function handleKeywordClick(msgUuid: string) {
  selectedKeywordMsgUuid.value = msgUuid
  showKeywordModal.value = true
}

const fetchChatAPIOnce = async (regenerateQuestionUuid: string, childAudioPlayState: AudioPlayState, requestId: number) => {

  const characterUuid = currCharacter.value.uuid
  const requestConversationUuid = curConversationUuid.value
  const requestChatKey = requestConversationUuid || characterUuid
  const requestQuestion = messages.value.find((q: { uuid: string }) => q.uuid === regenerateQuestionUuid)
  if (!requestQuestion) {
    ms.error(t('chat.questionNotFound'))
    return
  }
  const character = chatStore.getCharacterByUuid(characterUuid)
  if (!character) {
    ms.error(t('chat.characterNotFound'))
    return
  }
  const isCurrentRequest = () => requestId === chatRequestGeneration
  const flusher = createChunkFlusher({
    isCurrentRequest,
    getAnswerUuid: () => requestQuestion.children[0]?.uuid,
    appendChunk,
    chatKey: requestChatKey,
    onReceiving: () => chatMessageReceiving(requestQuestion.uuid),
  })
  return api.sseProcess({
    options: {
      prompt: '',
      characterUuid,
      conversationUuid: requestConversationUuid || undefined,
      regenerateQuestionUuid,
      modelPlatform: appStore.selectedLLM.modelPlatform,
      modelName: appStore.selectedLLM.modelName,
      imageUrls: imageUuids.value,
      audioUuid: '',
      audioDuration: 0,
    },
    signal: controller.signal,
    startCallback(_chunk) {
      if (isCurrentRequest())
        sseStarted()
    },
    stateChanged: (state) => {
      if (!isCurrentRequest())
        return
      const parsed = state ? parseChatState(state) : undefined
      if (parsed)
        requestQuestion.state = parsed
    },
    thinkingDataReceived: (chunk) => {
      if (!isCurrentRequest())
        return
      flusher.pushThinking(chunk)
      // 推理阶段无需显示状态
      requestQuestion.state = new Map<string, string>()
    },
    messageReceived: (chunk) => {
      if (!isCurrentRequest())
        return
      flusher.pushText(chunk)
      // 回复阶段无需显示状态
      requestQuestion.state = new Map<string, string>()
      const answerContentType = chatStore.answerContentType(character, requestQuestion.audioUuid)
      const ttsPartText = chunk.replace('\n', '')
      if (ttsPartText && appStore.audioSynthesizerSide === AUDIO_SYNTHESIZER_SIDE.client && answerContentType === CHAT_MESSAGE_CONTENT_TYPE.audio && character.isAutoplayAnswer) {
        // settimeout是防止执行太快导致 AudioMessage 中的 watch 没有触发
        setTimeout(() => {
          childAudioPlayState.msgPart = chunk
        }, 0)
      }
    },
    audioDataReceived(audioFrame) {
      if (!isCurrentRequest())
        return
      // AudioMessage 监听pcmPart的变化并决定要不要自动播放
      if (appStore.audioSynthesizerSide !== AUDIO_SYNTHESIZER_SIDE.client && audioFrame)
        childAudioPlayState.audioFrame = audioFrame
    },
    toolStartedReceived: (data) => {
      if (!isCurrentRequest())
        return
      // 工具开始执行：先点亮一条 running 步骤，完成事件（[TOOL_CALL]）再回填时长/结果
      appendToolStart(requestQuestion.children[0], data)
    },
    toolCallReceived: (data) => {
      if (!isCurrentRequest())
        return
      backfillToolCall(requestQuestion.children[0], data)
    },
    suspensionReceived: (payload) => {
      // 先同步 flush 已缓冲文本，防挂起卡片与文本错位
      flusher.flush()
      if (!isCurrentRequest())
        return
      // 挂起事件：在回答消息上挂卡片载荷（可交互），并在步骤条补挂起节点
      applySuspension(requestQuestion.children[0], payload)
    },
    doneCallback: (chunk) => {
      // 先同步 flush 已缓冲文本，防丢尾字符
      flusher.flush()
      if (!isCurrentRequest())
        return
      const answer = requestQuestion.children[0]
      const metaData = parseMetaData(chunk)
      if (metaData === null) {
        updateMessageSomeFields(requestChatKey, requestQuestion.uuid, { loading: false, state: new Map<string, string>() })
        updateMessageSomeFields(requestChatKey, answer.uuid, { remark: `${t('common.systemTip')}${t('common.wrong')}`, loading: false })
        isChatting.value = false
        return
      }
      if (metaData) {
        if (metaData.conversationUuid && metaData.conversationUuid !== requestConversationUuid)
          console.error('SSE conversation mismatch', { expected: requestConversationUuid, actual: metaData.conversationUuid })
        updateMessageSomeFields(requestChatKey, requestQuestion.uuid, { ...metaData.question, inputTokens: metaData.question.inputTokens, loading: false, state: new Map<string, string>() })
        // inputTokens/outputTokens 由 AnswerMeta 直接提供 | inputTokens/outputTokens provided directly by AnswerMeta
        // 挂起载荷兜底：实时事件未达时 [META] 同样携带（键名 type）；实时载荷（kind+
        // toolName 更全）优先防覆盖，兜底命中才置交互态（原判断在 assign 后恒 false 属死代码）
        const liveSuspension = answer.suspension
        updateMessageSomeFields(requestChatKey, answer.uuid, { ...metaData.answer, suspension: liveSuspension || metaData.answer.suspension, inputTokens: metaData.answer.inputTokens, outputTokens: metaData.answer.outputTokens, duration: metaData.answer.duration, uuid: answer.uuid, loading: false })
        if (answer.suspension && !answer.suspensionActive)
          answer.suspensionActive = true
        if (metaData.audioInfo) {
          answer.audioPlayState.audioUrl = metaData.audioInfo.url
          answer.audioDuration = metaData.audioInfo.duration
          answer.audioUuid = metaData.audioInfo.uuid
        }
      } else {
        updateMessageSomeFields(requestChatKey, regenerateQuestionUuid, { loading: false })
        updateMessageSomeFields(requestChatKey, answer.uuid, { uuid: answer.uuid, loading: false })
      }
      messageComplelted(regenerateQuestionUuid)
      isChatting.value = false
    },
    errorCallback: (error) => {
      // 先同步 flush 已缓冲文本，防错误提示覆盖丢尾字符
      flusher.flush()
      if (!isCurrentRequest())
        return
      ms.warning(error)
      isChatting.value = false
      updateMessageSomeFields(requestChatKey, requestQuestion.children[0].uuid, { remark: `${t('common.systemTip')}${error}`, loading: false })
    },
  })
}

async function onRegenerate(questionUuid: string) {
  if (isChatting.value)
    return

  regenerateQuestionUuid.value = questionUuid
  const message = chatStore.getMsgByCurCharacter(questionUuid)
  if (!message)
    return

  // 重新生成把 ACTIVE 检查点置 SUPERSEDED：旧答案页签上的挂起卡片全部翻只读，点击旧
  // 卡不再发出游离的用户消息
  messages.value.forEach((qa) => {
    qa.children?.forEach((child) => {
      if (child.suspensionActive)
        child.suspensionActive = false
    })
  })

  isChatting.value = true
  const requestId = ++chatRequestGeneration
  controller = new AbortController()

  try {
    const answerContentType = chatStore.answerContentType(currCharacter.value, message.audioUuid)
    const answerUuid = uuidv4().replace(/-/g, '')
    const audioPlayState = emptyAudioPlayState()
    unshiftAnswer(
      chatKey.value,
      questionUuid,
      {
        uuid: answerUuid,
        contentType: answerContentType,
        createTime: new Date().toLocaleString(),
        thinkingContent: '',
        remark: '',
        audioUuid: '',
        audioUrl: '',
        audioDuration: 0,
        children: [],
        inversion: false,
        error: false,
        loading: true,
        attachmentUrls: [],
        isRefMemoryEmbedding: false,
        isRefEmbedding: false,
        isRefGraph: false,
        isRefBm25: false,
        aiModelId: appStore.selectedLLM.modelId,
        aiModelPlatform: appStore.selectedLLM.modelPlatform,
        audioPlayState,
      },
    )
    await fetchChatAPIOnce(questionUuid, audioPlayState, requestId)
    selectedLatestAnswer(questionUuid)
  } catch (error: any) {
    console.error(error)
    ms.error(error ?? 'error')
  } finally {
    isChatting.value = false
  }
}

function selectedLatestAnswer(questionUuid: string) {
  nextTick(() => {
    const index = messages.value.findIndex((msg: { uuid: string }) => msg.uuid === questionUuid)
    if (index !== -1 && messages.value[index].children[0]) {
      tabsActiveTab.value[index] = `tab_${messages.value[index].children[0].uuid}`
    }
  })
}

// 挂起卡片应答（选项/审批结论）：走既有消息发送入口当普通用户消息提交；
// 同时把挂起卡片翻只读并在步骤条补恢复节点
function handleSuspensionAnswer(questionUuid: string, answerUuid: string, text: string) {
  if (isChatting.value) {
    ms.warning(t('chat.suspension.chatInProgress'))
    return
  }
  const question = messages.value.find((msg: { uuid: string }) => msg.uuid === questionUuid)
  const answer = question?.children.find(child => child.uuid === answerUuid)
  // 先提交后翻只读：submitMessage 内部守卫（未登录/未选会话）静默退出时卡片保持可交
  // 互可重试，不出现「卡片已杀死但消息没发出」
  inputEditorRef.value?.submitMessage(text)
  if (answer) {
    answer.suspensionActive = false
    if (!answer.toolCalls)
      answer.toolCalls = []
    answer.toolCalls.push({ toolName: '', durationMs: 0, success: true, resumed: true })
  }
}

async function loadMoreMessage(callback?: Function) {
  if (currentHistory.value?.loadedAll || loadingMsgs.value)
    return

  const hadMessages = messages.value.length > 0
  loadingMsgs.value = true
  loaddingBar.start()
  try {
    const minMsgUuid = currentHistory.value?.minMsgUuid || ''
    const { data } = curConversationUuid.value
      ? await api.fetchConversationMessages(curConversationUuid.value, minMsgUuid, pageSize)
      : await api.fetchMessages<Chat.CharacterMsgListResp>(curCharacterUuid, minMsgUuid, pageSize)

    if (data.msgList.length < pageSize) {
      if (curConversationUuid.value)
        chatStore.updateConversation(curConversationUuid.value, { minMsgUuid: data.minMsgUuid, loadedAll: true })
      else
        chatStore.updateCharacter(curCharacterUuid, { minMsgUuid: data.minMsgUuid, loadedAll: true })
      if (hadMessages && minMsgUuid)
        ms.info(t('common.noMore'))
    } else {
      if (curConversationUuid.value)
        chatStore.updateConversation(curConversationUuid.value, { minMsgUuid: data.minMsgUuid })
      else
        chatStore.updateCharacter(curCharacterUuid, { minMsgUuid: data.minMsgUuid })
    }
    chatStore.unshiftMessages(chatKey.value, data.msgList)
  } catch (error) {
    console.error(`loadMoreMessage${error}`)
  } finally {
    loadingMsgs.value = false
    loaddingBar.finish()

    if (callback)
      callback()
  }
}

const handleLoadMoreMessage = debounce(loadMoreMessage, 300)
async function handleScroll(event: any) {
  if (!messages.value.length)
    return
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

function handleDelete(questionUuid: string, answerUuid: string, isQuestion = false) {
  if (isChatting.value)
    return

  let tip = t('chat.deleteMessageConfirm')
  if (isQuestion)
    tip = t('chat.deleteQuestionAlsoDeleteAnswer')

  openDeleteDialog(dialog, {
    title: t('chat.deleteMessage'),
    content: tip,
    positiveText: t('common.delete'),
    negativeText: t('common.cancel'),
    onPositiveClick: async () => {
      try {
        if (isQuestion) {
          await api.messageDel(questionUuid)
          chatStore.deleteQuestion(chatKey.value, questionUuid)
        } else {
          await api.messageDel(answerUuid)
          chatStore.deleteAnswer(chatKey.value, questionUuid, answerUuid)
          selectedLatestAnswer(questionUuid)
        }
      } catch (error: any) {
        ms.error(error?.message || t('common.wrong'))
        return false
      }
    },
  })
}

const footerClass = computed(() => {
  // 桌面端横向 padding 交给 .chat-input-layout（0 16px），保证消息头像与输入框左缘对齐
  let classes: string[] = []
  if (isMobile.value)
    classes = ['sticky', 'left-0', 'bottom-0', 'right-0', 'p-2', 'pr-3', 'overflow-hidden']
  return classes
})

function handleMobileToolsChange(expanded: boolean) {
  mobileToolsOpen.value = expanded
}

function closeMobileTools() {
  mobileToolsOpen.value = false
  inputEditorRef.value?.setMobileToolsExpanded?.(false)
}

watch(mobileToolsOpen, (expanded) => {
  if (!expanded)
    inputEditorRef.value?.setMobileToolsExpanded?.(false)
})

function openMobileKnowledge() {
  closeMobileTools()
  router.push({ name: 'QADetail', params: { kbUuid: kbStore.activeKbUuid } })
}

function openMobileTools() {
  closeMobileTools()
  router.push({ name: 'Mcp' })
}

function openMobileWorkflow() {
  closeMobileTools()
  router.push({
    name: 'WfDetail',
    params: { uuid: wfStore.activeUuid || 'default' },
  })
}

function openMobilePromptStore() {
  closeMobileTools()
  openPromptStore()
}

const starterSuggestions = computed(() => {
  const isEn = appStore.language === 'en-US'
  const firstKbTitle = currCharacter.value.characterKnowledgeList?.[0]?.title
  if (isEn) {
    return [
      firstKbTitle
        ? `Summarize the key architecture principles in "${firstKbTitle}"`
        : 'Break down the key concepts and tradeoffs of my current topic',
      'List the top failure modes and how to verify each one',
      'Draft a concise technical checklist I can review with my team',
    ]
  }
  return [
    firstKbTitle
      ? `梳理「${firstKbTitle}」中的核心架构要点与边界约束`
      : '帮我梳理当前主题的核心脉络与关键取舍',
    '列出可能遗漏的边界条件与风险排查清单',
    '按要点整理一份可直接用于评审的结构化说明',
  ]
})

function handleStarterSuggestion(promptText: string) {
  inputEditorRef.value?.submitMessage(promptText)
}

function imagesChange(uuids: string[]) {
  imageUuids.value = uuids
}

// The first page is restored asynchronously after refresh. Scroll only when
// that restoration completes (for either a character or a conversation), so
// loading older messages at the top does not unexpectedly jump to the bottom.
watch(
  () => [
    chatKey.value,
    currentHistory.value?.loadedFirstPageMsg,
  ],
  ([, loaded], previous) => {
    const wasLoaded = previous?.[1] === true
    if (loaded === true && !wasLoaded)
      nextTick(() => scrollToBottom())
  },
  { immediate: true },
)

onMounted(() => {
  nextTick(() => {
    scrollToBottom()
  })
  if (inputRef.value && !isMobile.value)
    inputRef.value?.focus()
})

onUnmounted(() => {
  chatRequestGeneration++
  if (isChatting.value)
    controller.abort()
})

onActivated(async () => {
  if (!curCharacterUuid && chatStore.active)
    await chatStore.setActive(chatStore.active)

  if (restoreBottomOnActivate && scrollRef.value)
    scrollRef.value.scrollTop = scrollRef.value.scrollHeight
})

onDeactivated(() => {
  const element = scrollRef.value
  restoreBottomOnActivate = !element
    || element.scrollHeight - element.scrollTop - element.clientHeight <= 100
})
</script>

<template>
  <div class="chat-box flex flex-col w-full h-full">
    <HeaderComponent
      v-if="isMobile"
      @scroll-to-top="scrollToTop"
    />
    <PcHeader v-if="!isMobile" :character="currCharacter" />
    <main class="flex-1 overflow-hidden">
      <div ref="scrollRef" class="h-full overflow-hidden overflow-y-auto" @scroll="handleScroll">
        <div
          class="chat-message-surface m-auto"
          :class="[{ 'chat-empty-stage': authStore.token && !messages.length }]"
        >
          <template v-if="!authStore.token">
            <LoginTip />
          </template>
          <template v-else-if="!messages.length">
            <section class="chat-welcome-stage" aria-live="polite">
              <div class="chat-welcome-card">
                <div class="chat-welcome-emblem" aria-hidden="true">
                  <SvgIcon icon="ri:robot-2-line" />
                </div>
                <template v-if="!hasCharacter">
                  <h1>{{ t('chat.noCharacterTitle') }}</h1>
                  <p class="chat-welcome-desc">{{ t('chat.noCharacterHint') }}</p>
                  <div class="chat-welcome-actions">
                    <NButton type="primary" @click="openCharacterCreator('presetCharacter')">
                      {{ t('chat.choosePresetCharacter') }}
                    </NButton>
                    <NButton @click="openCharacterCreator('newCharacter')">
                      {{ t('chat.customCharacter') }}
                    </NButton>
                  </div>
                </template>
                <template v-else-if="needsConversation">
                  <h1>{{ currCharacter.title }}</h1>
                  <p class="chat-welcome-desc">{{ currCharacter.remark || t('chat.noConversationLead') }}</p>
                  <div class="chat-welcome-actions">
                    <NButton type="primary" :loading="creatingConversation" @click="createConversation(currCharacter)">
                      {{ t('chat.createFirstConversation') }}
                    </NButton>
                  </div>
                </template>
                <template v-else>
                  <h1>{{ currCharacter.title }}</h1>
                  <p class="chat-welcome-desc">{{ currCharacter.remark || t('chat.typeBelowToStart') }}</p>
                  <div v-if="activeModelLabel" class="chat-welcome-context">
                    <span class="chat-welcome-pill">
                      <SvgIcon icon="ri:cpu-line" />
                      {{ activeModelLabel }}
                    </span>
                  </div>
                  <div class="chat-welcome-starters">
                    <button
                      v-for="suggestion in starterSuggestions"
                      :key="suggestion"
                      type="button"
                      class="chat-starter-chip"
                      @click="handleStarterSuggestion(suggestion)"
                    >
                      <SvgIcon icon="ri:sparkling-line" />
                      <span>{{ suggestion }}</span>
                    </button>
                  </div>
                </template>
              </div>
            </section>
          </template>
          <template v-else>
            <TransitionGroup name="message-list" tag="div" class="message-thread">
              <div v-for="(qaMessage, index) of messages" :key="qaMessage.uuid" class="message-pair">
              <!-- 用户消息 start -->

              <!-- 多模态的请求消息，携带有附件 -->
              <template v-if="qaMessage.attachmentUrls.length > 0">
                <!-- 语音聊天 -->
                <AudioMessage
                  v-if="qaMessage.contentType === CHAT_MESSAGE_CONTENT_TYPE.audio" :inversion="true"
                  :character="currCharacter" :message-uuid="qaMessage.uuid" :date-time="qaMessage.createTime"
                  :audio-play-state="qaMessage.audioPlayState" :duration="qaMessage.audioDuration"
                  @delete="handleDelete(qaMessage.uuid, '', true)"
                />
                <!-- 文本聊天 -->
                <Message
                  v-else :date-time="qaMessage.createTime" :text="qaMessage.remark"
                  :image-urls="qaMessage.attachmentUrls" type="text-image" :inversion="true" :error="qaMessage.error"
                  :loading="false" @regenerate="onRegenerate(qaMessage.uuid)"
                  @delete="handleDelete(qaMessage.uuid, '', true)"
                />
              </template>
              <!-- 非多模态的请求消息，没有附件 -->
              <template v-if="qaMessage.attachmentUrls.length === 0">
                <!-- 语音聊天 -->
                <AudioMessage
                  v-if="qaMessage.contentType === CHAT_MESSAGE_CONTENT_TYPE.audio" :inversion="true"
                  :character="currCharacter" :message-uuid="qaMessage.uuid" :date-time="qaMessage.createTime"
                  :audio-play-state="qaMessage.audioPlayState" :duration="qaMessage.audioDuration"
                  @delete="handleDelete(qaMessage.uuid, '', true)"
                />
                <!-- 文本聊天 -->
                <Message
                  v-else :date-time="qaMessage.createTime" :text="qaMessage.remark" type="text" :inversion="true"
                  :error="qaMessage.error" :loading="false" @regenerate="onRegenerate(qaMessage.uuid)"
                  @delete="handleDelete(qaMessage.uuid, '', true)"
                />
              </template>

              <!-- 用户消息 end -->

              <!-- LLM回复 start -->
              <!-- LLM的多条回复消息 -->
              <template v-if="qaMessage.children.length > 1">
                <NTabs
                  v-model:value="tabsActiveTab[index]" type="bar" placement="left" size="small"
                  pane-style="padding: 0 0 0 10px;" animated
                >
                  <NTabPane
                    v-for="(answer, index) of qaMessage.children" :key="`tab_${answer.uuid}`"
                    :name="`tab_${answer.uuid}`" :tab="`${t('chat.answer')} ${index + 1}`"
                  >
                    <AudioMessage
                      v-if="answer.contentType === CHAT_MESSAGE_CONTENT_TYPE.audio" :character="currCharacter"
                      :duration="answer.audioDuration" :inversion="false" :message-uuid="answer.uuid"
                      :date-time="answer.createTime" :audio-play-state="answer.audioPlayState" :loading="answer.loading"
                      :ai-model-id="answer.aiModelId" :ai-model-platform="answer.aiModelPlatform"
                      @delete="handleDelete(qaMessage.uuid, answer.uuid)"
                    >
                      <template #actions>
                        <AnswerEvidenceActions
                          :answer="answer" @memory="handleMemoryRefClick" @reference="handleEmbeddingRefClick"
                          @graph="handleGraphClick" @keyword="handleKeywordClick"
                        />
                      </template>
                    </AudioMessage>
                    <Message
                      v-else :show-avatar="false" :date-time="answer.createTime" :thinking="answer.thinking"
                      :thinking-content="answer.thinkingContent" :text="answer.remark" type="text" :inversion="false"
                      :regenerate="true" :regenerate-disabled="isChatting" :error="answer.error" :loading="answer.loading"
                      :input-tokens="answer.inputTokens" :output-tokens="answer.outputTokens"
                      :duration="answer.duration"
                      :tool-calls="answer.toolCalls"
                      :state="qaMessage.state"
                      :suspension="answer.suspension" :suspension-interactive="answer.suspensionActive"
                      :ai-model-id="answer.aiModelId" :ai-model-platform="answer.aiModelPlatform"
                      @regenerate="onRegenerate(qaMessage.uuid)"
                      @delete="handleDelete(qaMessage.uuid, answer.uuid)"
                      @suspension-answer="text => handleSuspensionAnswer(qaMessage.uuid, answer.uuid, text)"
                    >
                      <template #actions>
                        <AnswerEvidenceActions
                          :answer="answer" @memory="handleMemoryRefClick" @reference="handleEmbeddingRefClick"
                          @graph="handleGraphClick" @keyword="handleKeywordClick"
                        />
                      </template>
                    </Message>
                  </NTabPane>
                </NTabs>
              </template>

              <!-- LLM的单条回复消息 -->
              <template v-if="qaMessage.children.length === 1">
                <AudioMessage
                  v-if="qaMessage.children[0].contentType === CHAT_MESSAGE_CONTENT_TYPE.audio"
                  :character="currCharacter" :duration="qaMessage.children[0].audioDuration" :inversion="false"
                  :message-uuid="qaMessage.children[0].uuid" :date-time="qaMessage.children[0].createTime"
                  :audio-play-state="qaMessage.children[0].audioPlayState" :loading="qaMessage.children[0].loading"
                  :ai-model-id="qaMessage.children[0].aiModelId"
                  :ai-model-platform="qaMessage.children[0].aiModelPlatform"
                  @delete="handleDelete(qaMessage.uuid, qaMessage.children[0].uuid)"
                >
                  <template #actions>
                    <AnswerEvidenceActions
                      :answer="qaMessage.children[0]" @memory="handleMemoryRefClick"
                      @reference="handleEmbeddingRefClick" @graph="handleGraphClick" @keyword="handleKeywordClick"
                    />
                  </template>
                </AudioMessage>
                <Message
                  v-else :date-time="qaMessage.children[0].createTime" :thinking="qaMessage.children[0].thinking"
                  :thinking-content="qaMessage.children[0].thinkingContent" :text="qaMessage.children[0].remark"
                  type="text" :inversion="qaMessage.children[0].inversion" :regenerate="true"
                  :regenerate-disabled="isChatting" :error="qaMessage.children[0].error" :loading="qaMessage.children[0].loading"
                  :input-tokens="qaMessage.children[0].inputTokens" :output-tokens="qaMessage.children[0].outputTokens"
                  :duration="qaMessage.children[0].duration"
                  :tool-calls="qaMessage.children[0].toolCalls"
                  :state="qaMessage.state"
                  :suspension="qaMessage.children[0].suspension" :suspension-interactive="qaMessage.children[0].suspensionActive"
                  :ai-model-id="qaMessage.children[0].aiModelId"
                  :ai-model-platform="qaMessage.children[0].aiModelPlatform" @regenerate="onRegenerate(qaMessage.uuid)"
                  @delete="handleDelete(qaMessage.uuid, qaMessage.children[0].uuid)"
                  @suspension-answer="text => handleSuspensionAnswer(qaMessage.uuid, qaMessage.children[0].uuid, text)"
                >
                  <template #actions>
                    <AnswerEvidenceActions
                      :answer="qaMessage.children[0]" @memory="handleMemoryRefClick"
                      @reference="handleEmbeddingRefClick" @graph="handleGraphClick" @keyword="handleKeywordClick"
                    />
                  </template>
                </Message>
              </template>

              <!-- LLM回复 end -->

              </div>
            </TransitionGroup>
          </template>
        </div>
        <div class="sticky bottom-0 left-0 z-10 flex justify-center py-2">
          <NButton v-if="isChatting" size="small" type="primary" secondary round @click="handleStop">
            <template #icon>
              <SvgIcon icon="ri:stop-circle-line" />
            </template>
            {{ t('common.stopRequest') }}
          </NButton>
        </div>
      </div>
    </main>
    <footer v-if="canChat" class="chat-composer-footer" :class="footerClass">
      <div class="chat-input-layout">
        <InputEditor
          ref="inputEditorRef" :character-uuid="curCharacterUuid" :conversation-uuid="curConversationUuid"
          :chat-key="chatKey" :image-uuids="imageUuids"
          @sse-started="sseStarted" @message-receiving="chatMessageReceiving" @message-complelted="messageComplelted"
          @is-chatting="(chatting) => isChatting = chatting"
          @mobile-tools-change="handleMobileToolsChange"
        >
          <template #toolbar>
            <InputToolbar @images-change="imagesChange" />
          </template>
        </InputEditor>
      </div>
    </footer>

    <NDrawer
      v-model:show="mobileToolsOpen" class="chat-capability-drawer" placement="bottom"
      height="calc(180px + env(safe-area-inset-bottom))" :aria-label="t('chat.resourcesAndTools')"
    >
      <NDrawerContent>
        <div class="chat-capability-grid">
          <button type="button" class="chat-capability-card" @click="openMobileKnowledge">
            <span class="chat-capability-card-icon"><SvgIcon icon="ri:book-2-line" /></span>
            <span>{{ t('chat.knowledgeBase') }}</span>
          </button>
          <button type="button" class="chat-capability-card" @click="openMobileWorkflow">
            <span class="chat-capability-card-icon"><SvgIcon icon="ri:apps-2-line" /></span>
            <span>{{ t('menu.workflow') }}</span>
          </button>
          <button type="button" class="chat-capability-card" @click="openMobileTools">
            <span class="chat-capability-card-icon"><SvgIcon icon="ri:tools-line" /></span>
            <span>{{ t('chat.tools') }}</span>
          </button>
          <button type="button" class="chat-capability-card" @click="openMobilePromptStore">
            <span class="chat-capability-card-icon"><SvgIcon icon="ri:book-marked-line" /></span>
            <span>{{ t('store.siderButton') }}</span>
          </button>
        </div>
      </NDrawerContent>
    </NDrawer>

    <NModal v-model:show="showRefEmbeddingModal" class="evidence-modal" preset="card" :title="t('chat.referenceMaterial')">
      <div v-show="knowledgeEmbeddingRef.length === 0" class="flex items-center justify-center h-64">
        <span v-show="!loaddingEmbeddingRef">{{ t('common.noData') }}</span>
        <NSpin v-show="loaddingEmbeddingRef" size="medium" />
      </div>
      <NCollapse v-show="knowledgeEmbeddingRef.length > 0" :default-expanded-names="['refer_0']">
        <NCollapseItem
          v-for="(reference, idx) of knowledgeEmbeddingRef" :key="reference.embeddingId" :title="`${t('chat.reference')}${idx + 1}`"
          :name="`refer_${idx}`"
        >
          <!-- 证据原文可能来自 Markdown 文档，按 Markdown 渲染；纯文本回落为段落 -->
          <EvidenceMarkdown :text="reference.text" />
        </NCollapseItem>
      </NCollapse>
    </NModal>

    <NModal
      v-model:show="showMemoryModal" class="evidence-modal" display-directive="show"
      preset="card" :title="t('chat.hitMemory')"
    >
      <RefMemory :msg-uuid="selectedMemoryMsgUuid" />
    </NModal>

    <NModal
      v-model:show="showRefGraphModal" class="graph-modal evidence-modal" display-directive="show" preset="card"
      :title="t('chat.referenceGraph')"
    >
      <RefGraph :msg-uuid="showRefGraphMsgUuid" />
    </NModal>

    <NModal
      v-model:show="showKeywordModal" class="evidence-modal" display-directive="show"
      preset="card" :title="t('chat.keywordReference')"
    >
      <RefKeyword :msg-uuid="selectedKeywordMsgUuid" />
    </NModal>
  </div>
</template>

<style scoped lang="less">
.chat-empty-stage {
  display: flex;
  min-height: 100%;
  align-items: center;
  justify-content: center;
}

.chat-welcome-stage {
  width: 100%;
  padding: 24px 0 40px;
}

.chat-welcome-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  max-width: 560px;
  margin: 0 auto;
  text-align: center;
}

.chat-welcome-emblem {
  display: grid;
  width: 44px;
  height: 44px;
  margin-bottom: 16px;
  place-items: center;
  border: 1px solid var(--zhimesh-border);
  border-radius: 12px;
  color: var(--zhimesh-primary);
  background: var(--zhimesh-surface);
  box-shadow: var(--zhimesh-shadow-light);
  font-size: 20px;
}

.chat-welcome-card h1 {
  margin: 0;
  color: var(--zhimesh-text);
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: 1.3;
}

.chat-welcome-desc {
  max-width: 48ch;
  margin: 10px 0 0;
  color: var(--zhimesh-text-2);
  font-size: 14px;
  line-height: 1.65;
}

.chat-welcome-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  margin-top: 22px;
}

.chat-welcome-context {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  margin-top: 18px;
}

.chat-welcome-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--zhimesh-border);
  border-radius: 999px;
  color: var(--zhimesh-text-2);
  background: var(--zhimesh-surface);
  font-size: 12.5px;
  font-weight: 500;
}

.chat-welcome-pill.is-connected {
  color: var(--zhimesh-primary);
  border-color: transparent;
  background: var(--zhimesh-primary-soft);
}

.chat-welcome-pill :deep(.iconify) {
  font-size: 14px;
}

.chat-welcome-starters {
  display: flex;
  flex-direction: column;
  width: min(500px, 100%);
  gap: 8px;
  margin-top: 22px;
}

.chat-starter-chip {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 11px 14px;
  border: 1px solid var(--zhimesh-border);
  border-radius: var(--zhimesh-radius-md);
  background: var(--zhimesh-surface);
  color: var(--zhimesh-text-2);
  font: inherit;
  font-size: 13.5px;
  line-height: 1.45;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background-color 0.15s ease;
}

.chat-starter-chip:hover,
.chat-starter-chip:focus-visible {
  border-color: var(--zhimesh-border-strong);
  color: var(--zhimesh-text);
  background: var(--zhimesh-hover);
  outline: none;
}

.chat-starter-chip :deep(.iconify) {
  flex: none;
  color: var(--zhimesh-primary);
  font-size: 15px;
}

/* Reading measure ~780px centered inside 828px container with 24px gutters */
.chat-message-surface {
  width: min(828px, 100%);
  padding: 32px 24px 24px;
}

.chat-input-layout {
  width: min(828px, 100%);
  margin: 0 auto;
  padding: 0 24px;
}

.chat-composer-footer {
  flex: none;
  padding: 8px 0 20px;
}

.chat-capability-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.chat-capability-card {
  display: flex;
  min-width: 0;
  min-height: 64px;
  padding: 12px 10px;
  align-items: center;
  justify-content: center;
  gap: 9px;
  border: 1px solid var(--zhimesh-border);
  border-radius: var(--zhimesh-radius-md);
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface);
  font: inherit;
  font-size: 13px;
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

.message-thread {
  display: block;
}

.message-list-enter-active {
  transition: opacity 220ms cubic-bezier(0.16, 1, 0.3, 1), transform 220ms cubic-bezier(0.16, 1, 0.3, 1);
}

.message-list-leave-active {
  transition: opacity 120ms ease;
}

.message-list-enter-from {
  opacity: 0;
  transform: translate3d(0, 8px, 0);
}

.message-list-leave-to {
  opacity: 0;
}

@media (max-width: 767px) {
  .chat-message-surface {
    padding: 16px 14px 12px;
  }

  .chat-welcome-stage {
    padding: 20px 8px;
  }

  .chat-welcome-card h1 {
    font-size: 20px;
  }

  .chat-composer-footer {
    position: sticky !important;
    z-index: 20;
    bottom: 0;
    margin-top: auto;
    padding: 8px 10px 10px !important;
    border-top: 1px solid var(--zhimesh-border);
    background: var(--zhimesh-page-bg);
  }

  .chat-input-layout {
    width: 100%;
    padding: 0;
  }
}
</style>
