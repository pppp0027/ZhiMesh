<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { NAutoComplete, NButton, NInput, useMessage } from 'naive-ui'
import { storeToRefs } from 'pinia'
import { v4 as uuidv4 } from 'uuid'
import { useChat } from './hooks/useChat'
import { appendToolStart, applySuspension, backfillToolCall, createChunkFlusher, parseMetaData } from './hooks/sseChatHandlers'
import { SvgIcon } from '@/components/common'
import { useAppStore, useAuthStore, useChatStore, usePromptStore } from '@/store'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { emptyAudioPlayState, emptyChatMessage } from '@/utils/functions'
import { CHAT_MESSAGE_CONTENT_TYPE, parseChatState } from '@/utils/constant'
import { t } from '@/locales'
import api from '@/api'
interface Props {
  characterUuid: string
  conversationUuid: string
  chatKey: string
  imageUuids: string[]
}
const props = withDefaults(defineProps<Props>(), {
  characterUuid: '',
  conversationUuid: '',
  chatKey: '',
})
const emit = defineEmits<Emit>()
interface Emit {
  (ev: 'sseStarted', questionUuid: string): void
  (ev: 'messageReceiving', questionUuid: string): void
  (ev: 'messageComplelted', questionUuid: string): void
  (ev: 'isChatting', isChatting: boolean): void
  (ev: 'mobileToolsChange', expanded: boolean): void
}
const prompt = ref<string>('')
const { isMobile } = useBasicLayout()
const { addMessage, updateMessageSomeFields, appendChunk } = useChat()
const appStore = useAppStore()
const chatStore = useChatStore()
const authStore = useAuthStore()
const ms = useMessage()
const promptStore = usePromptStore()
// 使用storeToRefs，保证store修改后，联想部分能够重新渲染
const { promptList: promptTemplateList } = storeToRefs<any>(promptStore)
const isChatting = ref<boolean>(false)
const mobileToolsExpanded = ref(false)
const chattingMsg = ref<Chat.ChatMessage>(emptyChatMessage())
const messages = computed(() => {
  return chatStore.getMsgsByCharacter(props.chatKey || props.characterUuid)
})
let controller = new AbortController()
let arrowKeyIdx = -1
let promptSearchTimer: ReturnType<typeof setTimeout> | undefined
let promptSearchRequestId = 0
let activeRequestId = 0

async function searchRemote(keyword: string, requestId: number) {
  try {
    const resp = await api.searchPrompts<PageResponse>(1, 10, keyword)
    if (requestId !== promptSearchRequestId)
      return
    promptTemplateList.value.splice(0, promptTemplateList.value.length)
    if (resp.success && resp.data.records) {
      resp.data.records.forEach((item: Chat.Prompt) => {
        promptTemplateList.value.push({
          label: item.act,
          value: item.prompt,
        })
      })
    }
  } catch (error) {
    if (requestId === promptSearchRequestId)
      console.warn('prompt search failed', error)
  }
}
function getShow(value: string) {
  if (value.indexOf('/') === 0)
    return true

  return false
}

function handleUp(event: KeyboardEvent) {
  if (event.key === 'ArrowUp' && prompt.value.indexOf('/') !== 0) {
    event.preventDefault()
    const msgLength = messages.value.length
    if (msgLength === 0)
      return

    if (arrowKeyIdx === -1)
      arrowKeyIdx = msgLength - 1
    else
      arrowKeyIdx--

    const nextMessage = messages.value[arrowKeyIdx]
    if (nextMessage)
      prompt.value = nextMessage.remark
    else
      arrowKeyIdx++
  }
}

function handleDown(event: KeyboardEvent) {
  if (event.key === 'ArrowDown' && prompt.value.indexOf('/') !== 0) {
    event.preventDefault()
    const msgLength = messages.value.length
    if (msgLength === 0)
      return

    if (arrowKeyIdx === -1)
      arrowKeyIdx = 0
    else
      arrowKeyIdx++

    const preMessage = messages.value[arrowKeyIdx]
    if (preMessage)
      prompt.value = preMessage.remark
    else
      arrowKeyIdx--
  }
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
  arrowKeyIdx = -1
}

function handleStop() {
  if (isChatting.value) {
    activeRequestId++
    controller.abort()
    isChatting.value = false
    const requestKey = props.chatKey || props.characterUuid
    if (chattingMsg.value.uuid)
      updateMessageSomeFields(requestKey, chattingMsg.value.uuid, { loading: false, thinking: false })
    const answer = chattingMsg.value.children?.[0]
    if (answer?.uuid)
      updateMessageSomeFields(requestKey, answer.uuid, { loading: false, thinking: false })
  }
}

function handleSubmit() {
  createChatTask()
}

// 供挂起卡片等外部入口按普通用户消息提交文本（恢复 = 正常发消息）
async function submitMessage(text: string) {
  if (!text || !text.trim())
    return
  if (isChatting.value)
    return
  // 后端恢复语义是「下一条消息即消费检查点」：新一轮消息发出时，既有挂起卡片全部翻
  // 只读——用户绕过卡片直接在输入框应答（或挂起轮搁置后再发消息）时旧卡不应再可点
  deactivateSuspensionCards()
  prompt.value = text
  await createChatTask()
}

// 把当前会话所有答案上的挂起交互态清零（新一轮消息已把恢复权消费掉）
function deactivateSuspensionCards() {
  chatStore.getMsgsByCharacter(props.chatKey || props.characterUuid)?.forEach((qa: Chat.ChatMessage) => {
    qa.children?.forEach((child) => {
      if (child.suspensionActive)
        child.suspensionActive = false
    })
  })
}

const fetchChatAPIOnce = async (message: string, requestId: number) => {
  const requestCharacterUuid = props.characterUuid
  const requestConversationUuid = props.conversationUuid
  const requestChatKey = props.chatKey || requestCharacterUuid
  const character = chatStore.getCharacterByUuid(requestCharacterUuid)
  if (!character) {
    ms.error(t('chat.characterNotFound'))
    return
  }
  const requestMessage = chattingMsg.value
  const isCurrentRequest = () => requestId === activeRequestId
  const flusher = createChunkFlusher({
    isCurrentRequest,
    getAnswerUuid: () => requestMessage.children[0]?.uuid,
    appendChunk,
    chatKey: requestChatKey,
    onReceiving: () => emit('messageReceiving', requestMessage.uuid),
  })
  return api.sseProcess({
    options: {
      prompt: message,
      characterUuid: requestCharacterUuid,
      conversationUuid: requestConversationUuid || undefined,
      regenerateQuestionUuid: '',
      modelPlatform: appStore.selectedLLM.modelPlatform,
      modelName: appStore.selectedLLM.modelName,
      imageUrls: props.imageUuids,
      audioUuid: '',
      audioDuration: 0,
    },
    signal: controller.signal,
    startCallback(_chunk) {
      if (isCurrentRequest())
        emit('sseStarted', requestMessage.uuid)
    },
    stateChanged: (state) => {
      if (!isCurrentRequest())
        return
      const parsed = state ? parseChatState(state) : undefined
      if (parsed)
        requestMessage.state = parsed
    },
    thinkingDataReceived: (chunk) => {
      if (!isCurrentRequest())
        return
      // 处理思考数据
      if (!requestMessage.children[0])
        return
      flusher.pushThinking(chunk)
      // 推理阶段无需显示状态
      requestMessage.state = new Map<string, string>()
    },
    messageReceived: (chunk) => {
      if (!isCurrentRequest())
        return
      if (!requestMessage.children[0])
        return
      flusher.pushText(chunk)
      // 回复阶段无需显示状态
      requestMessage.state = new Map<string, string>()
    },
    toolStartedReceived: (data) => {
      if (!isCurrentRequest())
        return
      if (!requestMessage.children[0])
        return
      // 工具开始执行：先点亮一条 running 步骤，完成事件（[TOOL_CALL]）再回填时长/结果
      appendToolStart(requestMessage.children[0], data)
    },
    toolCallReceived: (data) => {
      if (!isCurrentRequest())
        return
      if (!requestMessage.children[0])
        return
      backfillToolCall(requestMessage.children[0], data)
    },
    suspensionReceived: (payload) => {
      // 先同步 flush 已缓冲文本，防挂起卡片与文本错位
      flusher.flush()
      if (!isCurrentRequest())
        return
      // 挂起事件：在回答消息上挂卡片载荷（可交互），并在步骤条补挂起节点
      applySuspension(requestMessage.children[0], payload)
      emit('messageReceiving', requestMessage.uuid)
    },
    doneCallback: (chunk) => {
      // 先同步 flush 已缓冲文本，防丢尾字符
      flusher.flush()
      if (!isCurrentRequest())
        return
      const answer = requestMessage.children[0]
      const metaData = parseMetaData(chunk)
      if (metaData === null) {
        updateMessageSomeFields(requestChatKey, requestMessage.uuid, { loading: false, thinking: false })
        updateMessageSomeFields(requestChatKey, answer.uuid, { remark: `${t('common.systemTip')}${t('common.wrong')}`, loading: false, thinking: false })
        isChatting.value = false
        return
      }
      if (metaData) {
        if (metaData.conversationUuid && metaData.conversationUuid !== requestConversationUuid)
          console.error('SSE conversation mismatch', { expected: requestConversationUuid, actual: metaData.conversationUuid })
        updateMessageSomeFields(requestChatKey, requestMessage.uuid, { ...metaData.question, thinking: false, loading: false })
        // 挂起载荷兜底：实时事件未达（断连竞态）时 [META] 同样携带（键名 type）。实时
        // 载荷（kind+toolName 更全）优先，防 meta 贫载荷覆盖丢 toolName；兜底命中才置
        // 交互态（判断须在 assign 生效后按 suspensionActive 互斥，原 "!answer.suspension"
        // 在 assign 之后恒 false 属死代码）
        const liveSuspension = answer.suspension
        updateMessageSomeFields(requestChatKey, answer.uuid, { ...metaData.answer, suspension: liveSuspension || metaData.answer.suspension, thinking: false, loading: false })
        if (answer.suspension && !answer.suspensionActive)
          answer.suspensionActive = true
        if (metaData.audioInfo) {
          answer.audioPlayState.audioUrl = metaData.audioInfo.url
          answer.audioDuration = metaData.audioInfo.duration
          answer.audioUuid = metaData.audioInfo.uuid
        }
      } else {
        updateMessageSomeFields(requestChatKey, requestMessage.uuid, { thinking: false, loading: false })
        updateMessageSomeFields(requestChatKey, answer.uuid, { thinking: false, loading: false })
      }
      if (requestConversationUuid && chatStore.getMsgsByCharacter(requestChatKey).length === 1) {
        chatStore.updateConversation(requestConversationUuid, {
          title: requestMessage.remark.trim().slice(0, 100),
          lastMessageTime: new Date().toISOString(),
        })
      }
      emit('messageComplelted', requestMessage.uuid)
      isChatting.value = false
      requestMessage.state = new Map<string, string>()
    },
    errorCallback: (error) => {
      // 先同步 flush 已缓冲文本，防错误提示覆盖丢尾字符
      flusher.flush()
      if (!isCurrentRequest())
        return
      ms.warning(error)
      isChatting.value = false
      const answer = requestMessage.children?.[0]
      if (answer?.uuid)
        updateMessageSomeFields(requestChatKey, answer.uuid, { remark: `${t('common.systemTip')}${error}`, thinking: false, loading: false })
      requestMessage.state = new Map<string, string>()
    },
  })
}

async function createChatTask() {
  if (!authStore.token) {
    authStore.setLoginView(true)
    return
  }
  if (appStore.sysConfigInfo.conversationEnabled && !props.conversationUuid) {
    ms.warning(t('chat.selectConversationFirst'))
    return
  }

  const message = prompt.value

  if (isChatting.value)
    return

  if (!message || message.trim() === '')
    return

  isChatting.value = true
  prompt.value = ''
  const requestId = ++activeRequestId
  try {
    const questionUuid = uuidv4().replace(/-/g, '')
    const answerUuid = uuidv4().replace(/-/g, '')
    controller = new AbortController()

    const character = chatStore.getCharacterByUuid(props.characterUuid)
    if (!character) {
      ms.error(t('chat.characterNotFound'))
      return
    }
    const audioPlayState = emptyAudioPlayState()
    chattingMsg.value = {
      uuid: questionUuid,
      contentType: CHAT_MESSAGE_CONTENT_TYPE.text,
      createTime: new Date().toLocaleString(),
      thinkingContent: '',
      remark: message,
      audioUuid: '',
      audioUrl: '',
      audioDuration: 0,
      children: [{
        uuid: answerUuid,
        contentType: CHAT_MESSAGE_CONTENT_TYPE.text,
        createTime: new Date().toLocaleString(),
        thinkingContent: '', // 思考过程
        remark: '',
        audioUuid: '',
        audioUrl: '',
        audioDuration: 0,
        children: [],
        loading: true,
        inversion: false,
        error: false,
        aiModelPlatform: appStore.selectedLLM.modelPlatform,
        attachmentUrls: [],
        isRefEmbedding: false,
        isRefGraph: false,
        isRefMemoryEmbedding: false,
        isRefBm25: false,
        audioPlayState: emptyAudioPlayState(),
      }],
      inversion: true,
      error: false,
      attachmentUrls: [],
      isRefEmbedding: false,
      isRefGraph: false,
      isRefMemoryEmbedding: false,
      isRefBm25: false,
      audioPlayState,
    }
    // add my question
    addMessage(
      props.chatKey || props.characterUuid,
      chattingMsg.value,
      true,
    )
    await fetchChatAPIOnce(message, requestId)
  } catch (error: any) {
    console.error(`fetchChatAPIOnce error:${error}`)
    const errorMessage = error?.message ?? t('common.wrong')
    ms.error(errorMessage)
  } finally {
    isChatting.value = false
  }
}

const buttonDisabled = computed(() => {
  return isChatting.value
    || (appStore.sysConfigInfo.conversationEnabled && !props.conversationUuid)
    || !prompt.value
    || prompt.value.trim() === ''
})

const hasPrompt = computed(() => prompt.value.trim().length > 0)
const composerActionDisabled = computed(() => isMobile.value ? isChatting.value : buttonDisabled.value)
const composerActionIcon = computed(() => {
  if (!isMobile.value || hasPrompt.value)
    return 'ri:send-plane-fill'
  return mobileToolsExpanded.value ? 'ri:close-line' : 'ri:apps-2-line'
})

function handleComposerAction() {
  if (isMobile.value && !hasPrompt.value && !isChatting.value) {
    setMobileToolsExpanded(!mobileToolsExpanded.value)
    return
  }
  handleSubmit()
}

function setMobileToolsExpanded(expanded: boolean) {
  mobileToolsExpanded.value = expanded
  emit('mobileToolsChange', expanded)
}

watch(() => isChatting.value, () => {
  emit('isChatting', isChatting.value)
})

const searchOptions = computed(() => {
  return promptTemplateList.value
})

watch(() => prompt.value, (value) => {
  arrowKeyIdx = -1
  if (value.trim() && mobileToolsExpanded.value)
    setMobileToolsExpanded(false)
  if (promptSearchTimer)
    clearTimeout(promptSearchTimer)
  const requestId = ++promptSearchRequestId
  if (!value.startsWith('/')) {
    promptTemplateList.value.splice(0, promptTemplateList.value.length)
    return
  }
  promptSearchTimer = setTimeout(() => {
    promptSearchTimer = undefined
    searchRemote(value.substring(1), requestId)
  }, 180)
})

onUnmounted(() => {
  activeRequestId++
  controller.abort()
  if (promptSearchTimer)
    clearTimeout(promptSearchTimer)
  promptSearchTimer = undefined
})

defineExpose({
  handleStop,
  setMobileToolsExpanded,
  submitMessage,
})
</script>

<template>
  <div class="chat-composer">
    <NAutoComplete v-model:value="prompt" class="composer-input" :options="searchOptions" :get-show="getShow">
      <template #default="{ handleInput, handleBlur, handleFocus }">
        <NInput
          ref="inputRef" v-model:value="prompt" type="textarea"
          :placeholder="isMobile ? t('chat.placeholderMobile') : t('chat.placeholder')"
          :autosize="{ minRows: 1, maxRows: isMobile ? 4 : 8 }" @input="handleInput" @focus="handleFocus"
          @blur="handleBlur" @keyup.up="handleUp" @keyup.down="handleDown" @keypress="handleEnter"
        />
      </template>
    </NAutoComplete>
    <div class="composer-bar">
      <slot name="toolbar" />
      <NButton
        class="composer-send"
        :class="{ 'composer-send--expand': isMobile && !hasPrompt }"
        type="primary"
        circle
        :title="isMobile && !hasPrompt ? t('chat.resourcesAndTools') : t('chat.sendMessage')"
        :aria-label="isMobile && !hasPrompt ? t('chat.resourcesAndTools') : t('chat.sendMessage')"
        :disabled="composerActionDisabled"
        @click="handleComposerAction"
      >
        <template #icon>
          <Transition name="composer-action-icon" mode="out-in">
            <span :key="composerActionIcon">
              <SvgIcon :icon="composerActionIcon" />
            </span>
          </Transition>
        </template>
      </NButton>
    </div>
  </div>
</template>

<style scoped lang="less">
.chat-composer {
  display: flex;
  flex-direction: column;
  padding: 14px 16px 10px;
  border: 1px solid var(--zhimesh-border-strong);
  border-radius: var(--zhimesh-radius-lg);
  background: var(--zhimesh-surface);
  box-shadow: var(--zhimesh-shadow-input);
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.chat-composer:focus-within {
  border-color: var(--zhimesh-primary);
  box-shadow: 0 0 0 3px var(--zhimesh-focus-ring), var(--zhimesh-shadow-input);
}

.composer-input {
  width: 100%;
  min-width: 0;
}

.composer-input :deep(.n-input) {
  border-radius: 0 !important;
  background: transparent;
  box-shadow: none !important;
}

.composer-input :deep(.n-input__border),
.composer-input :deep(.n-input__state-border) {
  display: none;
}

.composer-input :deep(.n-input-wrapper) {
  padding: 0 !important;
}

.composer-input :deep(.n-input__textarea-el) {
  display: block;
  box-sizing: border-box;
  min-height: 44px;
  padding: 2px 2px 4px !important;
  font-size: 14.5px;
  line-height: 1.65;
  text-indent: 0;
}

.composer-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px solid var(--zhimesh-border);
}

.composer-send {
  flex: none;
  width: 34px;
  height: 34px;
  margin-left: auto;
  border-radius: 9999px !important;
  color: var(--zhimesh-on-ink) !important;
  background: var(--zhimesh-ink) !important;
  border-color: var(--zhimesh-ink) !important;
  box-shadow: none;
  transition: transform 0.15s ease, background-color 0.15s ease, opacity 0.15s ease;
}

.composer-send:hover:not(:disabled) {
  background: var(--zhimesh-ink-hover) !important;
  border-color: var(--zhimesh-ink-hover) !important;
}

.composer-send:disabled {
  opacity: 0.35;
}

.composer-action-icon-enter-active,
.composer-action-icon-leave-active {
  display: inline-flex;
  transition: opacity 160ms ease, transform 180ms cubic-bezier(0.16, 1, 0.3, 1);
}

.composer-action-icon-enter-from {
  opacity: 0;
  transform: scale(0.75);
}

.composer-action-icon-leave-to {
  opacity: 0;
  transform: scale(0.75);
}

:global(.dark) .composer-input :deep(.n-input) {
  background: transparent;
}

@media (max-width: 767px) {
  .chat-composer {
    padding: 10px 12px 8px;
    border-radius: 14px;
  }

  .composer-input :deep(.n-input__textarea-el) {
    min-height: 38px;
    font-size: 16px;
  }

  .composer-send {
    width: 38px;
    height: 38px;
  }

  .composer-send--expand {
    --n-border: 1px solid transparent !important;
    --n-border-hover: 1px solid transparent !important;
    --n-border-pressed: 1px solid transparent !important;
    --n-border-focus: 1px solid transparent !important;
    --n-border-disabled: 1px solid transparent !important;
    color: var(--zhimesh-primary) !important;
    background: var(--zhimesh-primary-soft) !important;
    border-color: transparent !important;
  }
}
</style>
