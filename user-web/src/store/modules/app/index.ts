import { defineStore } from 'pinia'
import type { AppState, Language, SiderPage, Theme } from './helper'
import { getLocalSetting, setLocalSetting } from './helper'
import { emptyAiModel, resolveEffectiveReasoningEffort } from '@/utils/functions'
import { store } from '@/store'

export function detectBrowserLocale(): Language | null {
  const browserLangs = navigator.languages || [navigator.language]
  for (const lang of browserLangs) {
    const lower = lang.toLowerCase()
    if (lower.startsWith('zh'))
      return 'zh-CN'
    if (lower.startsWith('en'))
      return 'en-US'
  }
  return null
}

export const useAppStore = defineStore('app-store', {

  state: (): AppState => getLocalSetting(),

  getters: {
    imageModelByPrefix(state: AppState) {
      return (prefix: string) => {
        return state.imageModels.find(item => item.modelName.indexOf(prefix) === 0)
      }
    },
    getLLM(state: AppState) {
      return (modelId: string) => {
        return state.llms.find(item => item.modelId === modelId)
      }
    },
    getLLMById(state: AppState) {
      return (id: string) => {
        return state.llms.find(item => item.modelId === id)
      }
    },
    getLLMByName(state: AppState) {
      return (name: string) => {
        return state.llms.find(item => item.modelName === name)
      }
    },
    getLLMByPlatformAndName(state: AppState) {
      return (platform: string, name: string) => {
        // 兼容只有 name 的情况
        return state.llms.find(item => (!platform || item.modelPlatform === platform) && item.modelName === name)
      }
    },
    getFirstLLM(state: AppState) {
      // Optional `type` arg restricts to a model type ('chat' | 'embedding' | …).
      // Legacy callers passing 'text' are mapped to 'chat'.
      return (type?: string) => {
        const normalizedType = type === 'text' ? 'chat' : type
        const enableList = state.llms.filter(item =>
          item.enable
          && item.healthStatus !== 'UNHEALTHY'
          && (!normalizedType || item.type === normalizedType),
        )
        const freeLLM = enableList.find(item => item.isFree)
        if (freeLLM)
          return freeLLM
        else
          return enableList[0]
      }
    },
    getReasoningEffortForSelectedLLM(state: AppState): ReasoningEffort | undefined {
      const model = state.selectedLLM
      const preferred = model?.modelId ? state.reasoningEffortByModel?.[model.modelId] : undefined
      return resolveEffectiveReasoningEffort(model, preferred)
    },
    getImageModelByName(state: AppState) {
      return (name: string) => {
        return state.imageModels.find(item => item.modelName === name)
      }
    },
  },

  actions: {
    setSysConfig(sysConfig: SysConfigInfo) {
      this.sysConfigInfo = sysConfig
      this.recordState()
    },
    setSiderCollapsed(collapsed: boolean) {
      this.siderCollapsed = collapsed
      this.recordState()
    },
    setPageSiderCollapsed(page: SiderPage, collapsed: boolean) {
      this.pageSiderCollapsed[page] = collapsed
      this.recordState()
    },

    setTheme(theme: Theme) {
      this.theme = theme
      this.recordState()
    },

    setLanguage(language: Language) {
      if (this.language !== language) {
        this.language = language
        this.recordState()
      }
    },
    initLocale(defaultLocale: string) {
      if (!this.language) {
        this.language = (defaultLocale || 'zh-CN') as Language
        this.recordState()
      }
    },
    applyUserLocale(userLocale: string) {
      const effective = (userLocale || this.language || 'zh-CN') as Language
      if (this.language !== effective) {
        this.language = effective
        this.recordState()
      }
    },
    recordState() {
      setLocalSetting(this.$state)
    },
    setSelectedSearchEngine(selected: string) {
      this.selectedSearchEngine = selected
    },
    setSelectedLLM(selected: string) {
      const selectedModel = this.llms.find(item => item.modelId === selected)
      if (selectedModel)
        this.selectedLLM = selectedModel

      this.recordState()
    },
    setReasoningEffort(modelId: string, effort: ReasoningEffort) {
      if (!modelId)
        return
      this.reasoningEffortByModel = {
        ...this.reasoningEffortByModel,
        [modelId]: effort,
      }
      this.recordState()
    },
    setSelectedImageModel(selected: string) {
      const selectedModel = this.imageModels.find(item => item.modelName === selected)
      if (selectedModel)
        this.selectedImageModel = selectedModel
      this.recordState()
    },
    setSearchEngines(engines: SearchEngineInfo[]) {
      engines.forEach((item) => {
        item.disabled = !item.enable
        item.label = item.name
        item.key = item.name
      })
      this.searchEngines = engines
      if (!this.selectedSearchEngine) {
        const name = this.searchEngines.find(item => item.enable)?.name
        if (name)
          this.selectedSearchEngine = name
      }
      this.recordState()
    },
    setLLMs(llms: AiModelInfo[]) {
      const selectableLLMs = llms.filter((item, index, models) =>
        item.type === 'chat'
        && item.enable
        && models.findIndex(candidate => candidate.modelId === item.modelId) === index,
      )
      selectableLLMs.forEach((item) => {
        item.disabled = !item.enable || item.healthStatus === 'UNHEALTHY'
        item.label = item.modelTitle || item.modelName
        item.key = item.modelId
        item.value = item.modelId
      })
      this.llms = selectableLLMs
      const selectedModel = this.llms.find(item => item.modelId === this.selectedLLM.modelId)
      this.selectedLLM = selectedModel || this.llms[0] || emptyAiModel()
      this.recordState()
    },
    setImageModels(imageModels: AiModelInfo[]) {
      const selectableModels = imageModels.filter(item => item.enable)
      selectableModels.forEach((item) => {
        item.disabled = !item.enable
        item.label = item.modelTitle || item.modelName
        item.key = item.modelName
        item.value = item.modelName
      })
      this.imageModels = selectableModels
      const matched = this.imageModels.find(item => item.modelName === this.selectedImageModel?.modelName)
      this.selectedImageModel = matched || this.imageModels[0] || emptyAiModel()
      this.recordState()
    },
  },
})

export function useAppStoreWithOut() {
  return useAppStore(store)
}
