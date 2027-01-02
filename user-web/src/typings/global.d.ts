interface Window {
  $loadingBar?: import('naive-ui').LoadingBarProviderInst;
  $dialog?: import('naive-ui').DialogProviderInst;
  $message?: import('naive-ui').MessageProviderInst;
  $notification?: import('naive-ui').NotificationProviderInst;
}
interface PageResponse {
  total: number
  size: number
  current: number
  pages: number
  records: []
}

interface ImageGenerationParams {
  interactingMethod: number
  modelName: string
  prompt: string
  size: string
  number: number
  seed?: number
  quality?: string
  dynamicParams?: any
}

interface CreateImageResult {
  uuid: string
}

interface AuthState {
  token: string
  showLoginModal: boolean
}

type ThinkingMode = 'NONE' | 'OPTIONAL' | 'ALWAYS_ON'
type ReasoningEffort = 'none' | 'low' | 'medium' | 'high'
type ActiveReasoningEffort = 'low' | 'medium' | 'high'

interface ThinkingCapability {
  mode: ThinkingMode
  supportedEfforts: ActiveReasoningEffort[]
  defaultEffort: ReasoningEffort
  compatibleWithTools: boolean
}

interface ModelCapabilities {
  inputModalities: string[]
  outputModalities: string[]
  contextWindow: number
  maxOutputTokens: number
  toolCalling: boolean
  structuredOutput: string[]
  webSearch: boolean
  thinking: ThinkingCapability
}

interface AiModelInfo {
  // from api
  modelId: string
  platformId?: string | number
  modelName: string
  modelTitle: string
  modelPlatform: string
  platformTitle?: string
  platformIconUrl?: string
  platformHost?: string
  enable: boolean
  isFree: boolean
  sortOrder?: number
  /**
   * Model usage type: 'chat' | 'embedding' | 'rerank' | 'image_gen'.
   */
  type: string
  capabilities?: ModelCapabilities
  spec?: Record<string, any> | null
  healthStatus?: string
  healthReason?: string

  // for NSelector
  value: string
  key: string
  label: string
  disabled: boolean
}

interface SearchEngineInfo {
  // from api
  name: string
  enable: boolean

  // for NSelector
  key: string
  label: string
  disabled: boolean
}

interface FileUploaded {
  url: string
  uuid: string
}

interface SysConfigInfo {
  defaultLocale: string
  conversationEnabled: boolean
}
