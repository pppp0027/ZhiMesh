export type ThinkingMode = 'NONE' | 'OPTIONAL' | 'ALWAYS_ON'
export type ReasoningEffortCode = 'none' | 'low' | 'medium' | 'high'
export type ActiveReasoningEffortCode = 'low' | 'medium' | 'high'

export interface ThinkingCapability {
  mode: ThinkingMode
  supportedEfforts: ActiveReasoningEffortCode[]
  defaultEffort: ReasoningEffortCode
  compatibleWithTools: boolean
}

export interface ModelCapabilities {
  inputModalities: string[]
  outputModalities: string[]
  contextWindow: number
  maxOutputTokens: number
  toolCalling: boolean
  structuredOutput: string[]
  webSearch: boolean
  thinking: ThinkingCapability
}

export interface ModelPlatformConfig {
  gatewayKind?: string
  timeoutSeconds?: number
  maxRetries?: number
  customHeaders?: Record<string, string>
  traceChildPrefix?: string
}

export interface AiModelData {
  id: string | number
  platformId?: number | string
  platform: string
  type: 'chat' | 'embedding' | 'rerank' | 'image_gen' | string
  name: string
  title: string
  capabilities?: ModelCapabilities
  spec?: Record<string, any> | null
  source?: string
  isEnable: boolean
  isFree: boolean
  sortOrder?: number
  remark: string
  createTime: string
  updateTime: string
}
