<script setup lang="ts">
import { NButton, NConfigProvider, NLayout, NLayoutSider } from 'naive-ui'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import { computed, defineAsyncComponent, onBeforeUnmount, onErrorCaptured, onMounted, provide, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { AppSidebar, NaiveProvider, PromptStore, SvgIcon } from '@/components/common'
import { useTheme } from '@/hooks/useTheme'
import { useLanguage } from '@/hooks/useLanguage'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import { t } from '@/locales'
import { useAppStore, useAuthStore, useChatStore } from '@/store'
import { detectBrowserLocale } from '@/store/modules/app'
import Login from '@/views/user/Login.vue'
import api from '@/api'
import { routeLoadError } from '@/router'

const Setting = defineAsyncComponent(() => import('@/components/common/Setting/index.vue'))
type SettingsSection = 'General' | 'Quota' | 'ModifyPassword'
type SettingsMode = 'all' | 'profile' | 'account'

const appStore = useAppStore()
const chatStore = useChatStore()
const authStore = useAuthStore()
const { theme, themeOverrides } = useTheme()
const { language } = useLanguage()
const { isMobile } = useBasicLayout()
const route = useRoute()
const router = useRouter()
const isChatRoute = computed(() => route.name === 'Chat' || route.name === 'ChatDetail' || route.name === 'QADetail')
const isSectionRoute = computed(() => route.matched.some(record => ['Chat', 'QAIndex', 'WfIndex'].includes(record.name as string)))
const showAppSider = computed(() => (isMobile.value ? !isChatRoute.value : !isSectionRoute.value))

function goNewChat() {
  router.push({
    name: 'ChatDetail',
    params: { uuid: chatStore.active },
    query: chatStore.activeConversationUuid ? { conversation: chatStore.activeConversationUuid } : {},
  })
}
const showPrompt = ref<boolean>(false)
const showSetting = ref<boolean>(false)
const settingInitialTab = ref<SettingsSection>('General')
const settingMode = ref<SettingsMode>('all')
const capturedWorkspaceError = shallowRef<Error | null>(null)
const workspaceFailure = computed(() => capturedWorkspaceError.value || routeLoadError.value)
let modelRefreshTimer: number | undefined
let modelRefreshInFlight = false
let cancelWorkspacePrefetch: (() => void) | undefined
let workspacePrefetchCancelled = false

const workspacePrefetchers: Array<() => Promise<unknown>> = [
  () => import('@/views/knowledge-base/index.vue'),
  () => import('@/views/workflow/index.vue'),
  () => import('@/views/mcp/index.vue'),
]

function shouldPrefetchWorkspaces() {
  const connection = (navigator as Navigator & {
    connection?: { saveData?: boolean; effectiveType?: string }
  }).connection
  return !connection?.saveData && !['slow-2g', '2g'].includes(connection?.effectiveType || '')
}

function scheduleNextWorkspacePrefetch() {
  if (cancelWorkspacePrefetch || workspacePrefetchCancelled || !workspacePrefetchers.length || !shouldPrefetchWorkspaces())
    return

  const idleWindow = window as Window & typeof globalThis & {
    requestIdleCallback?: (callback: () => void, options?: { timeout: number }) => number
    cancelIdleCallback?: (handle: number) => void
  }
  const run = async () => {
    cancelWorkspacePrefetch = undefined
    if (workspacePrefetchCancelled || document.visibilityState !== 'visible')
      return
    const prefetch = workspacePrefetchers.shift()
    if (!prefetch)
      return
    try {
      await prefetch()
    } catch (error) {
      console.warn('Failed to prefetch a workspace route', error)
    }
    scheduleNextWorkspacePrefetch()
  }

  if (idleWindow.requestIdleCallback) {
    const handle = idleWindow.requestIdleCallback(run, { timeout: 2000 })
    cancelWorkspacePrefetch = () => idleWindow.cancelIdleCallback?.(handle)
  } else {
    const handle = window.setTimeout(run, 600)
    cancelWorkspacePrefetch = () => window.clearTimeout(handle)
  }
}

/**
 * The daily OpenRouter synchronizer refreshes the server-side model context,
 * but an already-open browser tab still has the previous model list in Pinia.
 * Keep that list convergent without requiring a full page reload. The request
 * is lightweight (it only reads enabled model metadata), and visibility/focus
 * checks avoid background-tab traffic.
 */
async function refreshAvailableModels() {
  if (modelRefreshInFlight || document.visibilityState !== 'visible')
    return

  modelRefreshInFlight = true
  try {
    const response = await api.loadLLMs<AiModelInfo[]>()
    appStore.setLLMs(response.data)
  } catch (error) {
    // Keep the last known-good selection when a refresh races with a backend
    // restart or a short-lived network failure. The selector can retry on
    // focus/open, and the next interval will retry automatically.
    console.warn('Failed to refresh the available model list automatically', error)
  } finally {
    modelRefreshInFlight = false
  }
}

function refreshModelsWhenVisible() {
  if (document.visibilityState === 'visible') {
    refreshAvailableModels()
    scheduleNextWorkspacePrefetch()
  }
}

function getWorkspaceRouteKey(viewRoute: RouteLocationNormalizedLoaded) {
  const workspaceRoute = viewRoute.matched[0]
  return String(workspaceRoute?.name || workspaceRoute?.path || viewRoute.name || viewRoute.path)
}

function normalizeWorkspaceError(error: unknown) {
  return error instanceof Error ? error : new Error(String(error))
}

function recoverWorkspace() {
  capturedWorkspaceError.value = null
  routeLoadError.value = null
  window.location.reload()
}

onErrorCaptured((error, _instance, info) => {
  const normalizedError = normalizeWorkspaceError(error)
  console.error(`Workspace rendering failed (${info})`, normalizedError)
  capturedWorkspaceError.value = normalizedError
  return false
})

watch(
  () => route.fullPath,
  () => {
    capturedWorkspaceError.value = null
  },
)

provide('openPromptStore', () => {
  showPrompt.value = true
})

function openAppSettings(section: SettingsSection = 'General', mode: SettingsMode = 'all') {
  settingInitialTab.value = section
  settingMode.value = mode
  showSetting.value = true
}

provide('openAppSettings', openAppSettings)

watch(
  () => authStore.token,
  (newToken, oldToken) => {
    if (!newToken && oldToken)
      showSetting.value = false
    if (newToken)
      refreshAvailableModels()
  },
)

onMounted(async () => {
  const [llms, imageModels, engines, sysConfig] = await Promise.allSettled([
    api.loadLLMs<AiModelInfo[]>(),
    api.loadImageModels<AiModelInfo[]>(),
    api.loadSearchEngines<SearchEngineInfo[]>(),
    api.getSysConfig<SysConfigInfo>(),
  ])

  if (llms.status === 'fulfilled')
    appStore.setLLMs(llms.value.data)
  if (imageModels.status === 'fulfilled')
    appStore.setImageModels(imageModels.value.data)
  if (engines.status === 'fulfilled')
    appStore.setSearchEngines(engines.value.data)
  if (sysConfig.status === 'fulfilled')
    appStore.setSysConfig(sysConfig.value.data)

  const defaultLocale = sysConfig.status === 'fulfilled'
    ? sysConfig.value.data.defaultLocale
    : appStore.sysConfigInfo.defaultLocale
  const locale = authStore.token
    ? defaultLocale
    : (detectBrowserLocale() || defaultLocale)
  appStore.initLocale(locale)

  const failedRequests = [llms, imageModels, engines, sysConfig]
    .filter(result => result.status === 'rejected')
  if (failedRequests.length)
    console.error('Some application configuration requests failed', failedRequests)

  modelRefreshTimer = window.setInterval(() => {
    refreshAvailableModels()
  }, 60 * 1000)
  document.addEventListener('visibilitychange', refreshModelsWhenVisible)
  scheduleNextWorkspacePrefetch()
})

onBeforeUnmount(() => {
  workspacePrefetchCancelled = true
  cancelWorkspacePrefetch?.()
  if (modelRefreshTimer !== undefined)
    window.clearInterval(modelRefreshTimer)
  document.removeEventListener('visibilitychange', refreshModelsWhenVisible)
})
</script>

<template>
  <NConfigProvider class="h-full" :theme="theme" :theme-overrides="themeOverrides" :locale="language">
    <NaiveProvider>
      <NLayout class="h-full user-app-shell" :class="{ 'chat-mode': isMobile && isChatRoute }" has-sider>
        <NLayoutSider v-if="showAppSider" class="primary-navigation" aria-label="能力导航" :width="isMobile ? 72 : 256" :collapsed-width="72" collapse-mode="width" :collapsed="false">
          <AppSidebar :compact="isMobile" @new-chat="goNewChat" />
        </NLayoutSider>
        <NLayout class="workspace-shell">
          <RouterView v-slot="{ Component: RouteComponent, route: viewRoute }">
            <Transition name="workspace-swap" appear>
              <div
                v-if="workspaceFailure"
                :key="`workspace-error:${viewRoute.fullPath}`"
                class="workspace-error-state"
                role="alert"
              >
                <div class="workspace-error-state__panel">
                  <div class="workspace-error-state__mark" aria-hidden="true">
                    <SvgIcon icon="ri:error-warning-line" />
                  </div>
                  <h2>{{ t('common.workspaceLoadErrorTitle') }}</h2>
                  <p>{{ t('common.workspaceLoadErrorDescription') }}</p>
                  <NButton type="primary" @click="recoverWorkspace">
                    {{ t('common.retry') }}
                  </NButton>
                </div>
              </div>
              <KeepAlive v-else :max="4">
                <component :is="RouteComponent" :key="getWorkspaceRouteKey(viewRoute)" />
              </KeepAlive>
            </Transition>
          </RouterView>
        </NLayout>
      </NLayout>

      <PromptStore v-model:visible="showPrompt" />
      <Setting v-model:visible="showSetting" :initial-tab="settingInitialTab" :mode="settingMode" />
      <Login />
    </NaiveProvider>
  </NConfigProvider>
</template>
