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

interface AiModelInfo {

  //from api
  modelId: string
  modelName: string
  modelTitle: string
  modelPlatform: string
  platformTitle?: string
  platformIconUrl?: string
  platformHost?: string
  enable: boolean
  isFree: boolean
  /**
   * Model usage type: 'text' | 'image' | 'vision' | 'embedding' | 'rerank'.
   * Mirrors backend ai_model.type; use this (not inputTypes) to filter by purpose —
   * many text models support image input and would be wrongly excluded by inputTypes.
   */
  type: string
  inputTypes: string
  isReasoner: boolean
  isThinkingClosable: boolean
  isSupportWebSearch: boolean
  properties: object
  healthStatus?: string
  healthReason?: string

  //for NSelector
  value: string
  key: string
  label: string
  disabled: boolean
}

interface SearchEngineInfo {

  //from api
  name: string,
  enable: boolean,

  //for NSelector
  key: string,
  label: string,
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
