import { format } from 'date-fns'
import type { Edge, Node } from '@vue-flow/core'

export function getCurrentDate() {
  const date = new Date()
  const day = date.getDate()
  const month = date.getMonth() + 1
  const year = date.getFullYear()
  return `${year}-${month}-${day}`
}

export function knowledgeBaseEmptyInfo() {
  return {
    id: '0',
    uuid: '',
    title: '',
    remark: '',
    isStrict: true,
    starCount: 0,
    ownerUuid: '',
    ownerName: '',
    ownerType: 'PERSONAL' as const,
    companyScope: 'STAFF' as const,
    itemCount: 0,
    embeddingCount: 0,
    ingestMaxOverlap: 0,
    ingestSplitStrategy: 'recursive',
    ingestMaxSegmentSize: 1000,
    ingestCustomSeparator: '',
    ingestModelId: '0',
    ingestTokenEstimator: '',
    retrieveMaxResults: 0,
    retrieveMinScore: 0,
    queryLlmTemperature: 0,
    querySystemMessage: '',
    graphHopDepth: 1,
    rerankModelId: '0',
    rerankTopN: 5,

    ingestModelName: '',
  }
}

export function knowledgeBaseEmptyItem() {
  return {
    id: '0',
    uuid: '',
    kbId: '0',
    kbUuid: '',
    title: '',
    brief: '',
    remark: '',
    embeddingStatus: 'NONE',
    graphicalStatus: 'NONE',
    fulltextStatus: 'NONE',
    embeddingStatusChangeTime: '',
    graphicalStatusChangeTime: '',
    fulltextStatusChangeTime: '',
    fulltextStartedAt: '',
    fulltextCompletedAt: '',
    fulltextChunkSetUuid: '',
    sourceFileName: '',
    sourceFileUrl: '',
    sourceFileUuid: '',
  }
}

export function knowledgeBaseEmptyRecord() {
  return {
    id: '0',
    uuid: '',
    kbId: '0',
    kbUuid: '',
    question: '',
    answer: '',
    createTime: format(new Date(), 'yyyy-MM-dd HH:mm:ss'),
    aiModelPlatform: '',
    loading: false,
    error: false,
  }
}

export function defaultModelCapabilities(): ModelCapabilities {
  return {
    inputModalities: ['text'],
    outputModalities: ['text'],
    contextWindow: 0,
    maxOutputTokens: 0,
    toolCalling: false,
    structuredOutput: [],
    webSearch: false,
    thinking: {
      mode: 'NONE',
      supportedEfforts: [],
      defaultEffort: 'none',
      compatibleWithTools: true,
    },
  }
}

export function modelSupportsImage(model?: AiModelInfo | null): boolean {
  return !!model?.capabilities?.inputModalities?.includes('image')
}

export function modelSupportsWebSearch(model?: AiModelInfo | null): boolean {
  return !!model?.capabilities?.webSearch
}

export function getModelThinking(model?: AiModelInfo | null): ThinkingCapability {
  return model?.capabilities?.thinking || defaultModelCapabilities().thinking
}

export function resolveEffectiveReasoningEffort(
  model?: AiModelInfo | null,
  preferred?: ReasoningEffort | string | null,
): ReasoningEffort | undefined {
  const thinking = getModelThinking(model)
  if (!thinking || thinking.mode === 'NONE')
    return undefined
  const supported = thinking.supportedEfforts?.length ? thinking.supportedEfforts : (['medium'] as ActiveReasoningEffort[])
  const allowed: ReasoningEffort[] = thinking.mode === 'OPTIONAL' ? ['none', ...supported] : [...supported]
  if (preferred && allowed.includes(preferred as ReasoningEffort))
    return preferred as ReasoningEffort
  if (thinking.defaultEffort && allowed.includes(thinking.defaultEffort))
    return thinking.defaultEffort
  return allowed[0]
}

export function emptyAiModel(): AiModelInfo {
  return {
    // from api
    modelId: '',
    modelName: '',
    modelTitle: '',
    modelPlatform: '',
    platformTitle: '',
    platformIconUrl: '',
    platformHost: '',
    enable: false,
    isFree: false,
    type: 'chat',
    capabilities: defaultModelCapabilities(),
    spec: {},

    // for NSelector
    value: '',
    key: '',
    label: '',
    disabled: false,
  }
}

export function emptyDraw() {
  return {
    id: 0,
    uuid: '',
    prompt: '',
    createTime: format(new Date(), 'yyyy-MM-dd HH:mm:ss'),
    interactingMethod: 1,
    processStatus: 1,
    processStatusRemark: '',
    originalImageUuid: '',
    originalImageUrl: '',
    maskImageUuid: '',
    maskImageUrl: '',
    imageUuids: [],
    imageUrls: [],
    isPublic: false,
    isStar: false,
    aiModelName: '',
    aiModelPlatform: '',
    starCount: 0,
    userUuid: '',
    userName: '',
    dynamicParams: {} as any,
    duration: 0,
  }
}

export function emptyWorkflowInfo() {
  return {
    id: '',
    uuid: '',
    title: '',
    remark: '',
    createTime: format(new Date(), 'yyyy-MM-dd HH:mm:ss'),
    input: {} as any,
    output: {} as any,
    isPublic: false,
    userId: '',
    userUuid: '',
    userName: '',
    nodes: [] as Workflow.WorkflowNode[],
    edges: [] as Workflow.WorkflowEdge[],
    deleteNodes: [],
    deleteEdges: [],
  }
}

export function emptyUiWorkflow() {
  return {
    nodes: [] as Node[],
    edges: [] as Edge[],
  }
}

export function emptyWorkflowNode() {
  return {
    id: '',
    uuid: '',
    workflowId: '',
    workflowComponentId: '',
    title: '',
    remark: '',
    inputConfig: { user_inputs: [], ref_inputs: [] } as any,
    nodeConfig: {} as any,
    outputConfig: {} as any,
    positionX: 0,
    positionY: 0,

    workflowUuid: '',
    wfComponent: {} as any,
    sourceHandleIds: [],
    targetHandleIds: [],
  }
}

export function emptyWfRuntime() {
  return {
    id: '',
    uuid: '',
    workflowId: '',
    createTime: format(new Date(), 'yyyy-MM-dd HH:mm:ss'),
    status: 1,
    statusRemark: '',
    input: {} as any,
    output: {} as any,
    nodes: [] as Workflow.WfRuntimeNode[],

    workflowUuid: '',
    error: false,
    loading: false,
  }
}

export function emptyWfNodeRuntime() {
  return {
    id: '',
    uuid: '',
    workflowRuntimeId: '',
    input: {},
    output: {},
    status: 1,
    statusRemark: '',
    createTime: '',

    wfRuntimeUuid: '',
    error: false,
  }
}

export function emptyCharacter(): Chat.Character {
  return {
    uuid: '',
    title: '',
    remark: '',
    aiSystemMessage: '',
    loadedAll: false,
    loadedFirstPageMsg: false,
    minMsgUuid: '',
    mcpIds: [],
    kbIds: [], // 关联的知识库ID
    characterKnowledgeList: [], // 关联的知识库
    isEnableWebSearch: false, // 是否启用网络搜索
    isAgentic: true, // 是否启用 Agentic 模式（自主工具调用，产品默认开启）
  }
}

export function emptyChatMessage(): Chat.ChatMessage {
  return {
    uuid: '',
    createTime: '',
    thinkingContent: '',
    remark: '',
    messageRole: 0,
    children: [{ // for reply
      uuid: '',
      createTime: '',
      thinkingContent: '',
      remark: '',
      messageRole: 0,
      children: [],
      aiModelPlatform: '',
      attachmentUrls: [],
      isRefEmbedding: false,
      isRefGraph: false,
      isRefMemoryEmbedding: false,
      isRefBm25: false,
    }], // for reply
    aiModelPlatform: '',
    attachmentUrls: [],
    isRefEmbedding: false,
    isRefGraph: false,
    isRefMemoryEmbedding: false,
    isRefBm25: false,
  }
}

export function calcImageUrls(draw: Chat.Draw) {
  // draw.imageUrls = draw.imageUuids.map((item) => {
  //   if (draw.isPublic)
  //     return `/draw/public/image/${draw.uuid}/${item}`
  //   else
  //     return `/image/${item}`
  // })
  for (let i = 0; i < draw.imageUrls.length; i++) {
    const url = draw.imageUrls[i]
    if (!url.includes('http')) {
      if (draw.isPublic)
        draw.imageUrls[i] = `/api/draw/public/image/${draw.uuid}/${changeFileUrlToUuid(url)}`
      else
        draw.imageUrls[i] = `/api${url}`
    }
  }
}

export function getRealFileUrl(fileUrl: string) {
  if (!fileUrl.includes('http') && !fileUrl.includes('/api'))
    return `/api${fileUrl}`
  else
    return fileUrl
}

export function emptyQuota(): User.Config {
  return {
    userQuota: {
      requestTimesByDay: 0,
      requestTimesByMonth: 0,
      tokenByDay: 0,
      tokenByMonth: 0,
      drawByDay: 0,
      drawByMonth: 0,
    },
    quotaCost: {
      paidRequestTimes: {
        todayRequestTimes: 0,
        monthRequestTimes: 0,
      },
      paidTokenCost: {
        todayTokenCost: 0,
        monthTokenCost: 0,
      },
      paidDrawTimes: {
        todayDrawTimes: 0,
        monthDrawTimes: 0,
      },
      freeTokenCost: {
        todayTokenCost: 0,
        monthTokenCost: 0,
      },
      freeRequestTimes: {
        todayRequestTimes: 0,
        monthRequestTimes: 0,
      },
      freeDrawTimes: {
        todayDrawTimes: 0,
        monthDrawTimes: 0,
      },
    },
  }
}

export function emptyMcp(): Mcp.McpInfo {
  return {
    id: '',
    uuid: '',
    title: '',
    transportType: '',
    sseUrl: '',
    streamableHttpUrl: '',
    sseTimeout: 0,
    stdioCommand: '',
    stdioArg: '',
    presetParams: [],
    customizedParamDefinitions: [],
    installType: 'git',
    website: '',
    remark: '',
    isEnable: false,
    configured: false, // 是否已配置
  }
}

export function emptyUserMcp(): Mcp.UserMcp {
  return {
    id: '',
    uuid: '',
    userId: '',
    mcpId: '',
    mcpCustomizedParams: [],
    isEnable: false,
    mcpInfo: emptyMcp(), // mcp信息
  }
}

export function changeFileUrlToUuid(fileUrl: string) {
  if (!fileUrl.includes('/'))
    return fileUrl
  return fileUrl.substring(fileUrl.lastIndexOf('/') + 1)
}

export function fillCompleteUrl(fileUrl: string) {
  if (!fileUrl.includes('/') || fileUrl.indexOf('/api') === 0)
    return fileUrl
  return `/api${fileUrl}`
}

export function emptySysConfigInfo(): SysConfigInfo {
  return {
    defaultLocale: 'zh-CN',
    conversationEnabled: false,
  }
}
