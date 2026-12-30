<script setup lang="ts">
import type { MenuOption } from 'naive-ui'
import { NIcon, NMenu } from 'naive-ui'
import type { Component } from 'vue'
import { computed, h, inject, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { AppsOutline, ChatboxEllipsesOutline, LibraryOutline } from '@vicons/ionicons5'
import { ToolKit } from '@vicons/carbon'
import SiderAccountBar from './SiderAccountBar.vue'
import SvgIcon from './SvgIcon/index.vue'
import brandLogo from '@/assets/zhimesh-logo.svg'
import { t } from '@/locales'
import { useAuthStore, useChatStore, useKbStore, useWfStore } from '@/store'

interface Props {
  /** 移动端底部导航形态：只渲染菜单 */
  compact?: boolean
  /** 是否显示收起侧边栏按钮（分区侧栏） */
  collapsible?: boolean
}

withDefaults(defineProps<Props>(), {
  compact: false,
  collapsible: false,
})

const emit = defineEmits<{
  (e: 'collapse'): void
  (e: 'newChat'): void
}>()

type SettingsSection = 'General' | 'Quota' | 'ModifyPassword'
type SettingsMode = 'all' | 'profile' | 'account'

const route = useRoute()
const authStore = useAuthStore()
const chatStore = useChatStore()
const kbStore = useKbStore()
const wfStore = useWfStore()

const openPromptStore = inject<() => void>('openPromptStore', () => {})
const openAppSettings = inject<(section?: SettingsSection, mode?: SettingsMode) => void>('openAppSettings', () => {})

const menuKeyToRouteNames = new Map<string, string[]>([
  ['chat', ['Chat', 'ChatDetail']],
  ['knowledge-base', ['QAIndex', 'QADetail', 'KnowledgeBaseManage', 'KnowledgeBaseManageDetail', 'TeamManage']],
  ['workflow', ['WfIndex', 'WfDetail']],
  ['mcp', ['Mcp']],
])

function keyForRoute(name: unknown): string {
  for (const [key, names] of menuKeyToRouteNames) {
    if (names.includes(name as string))
      return `menu-${key}`
  }
  return 'menu-chat'
}

const activeKey = ref<string>(keyForRoute(route.name))

watch(
  () => route.name,
  (newName) => {
    activeKey.value = keyForRoute(newName)
  },
)

function renderIcon(icon: Component) {
  return () => h(NIcon, null, { default: () => h(icon) })
}

const menuOptions = computed<MenuOption[]>(() => [
  {
    key: 'menu-chat',
    icon: renderIcon(ChatboxEllipsesOutline),
    label: () =>
      h(
        RouterLink,
        {
          to: {
            name: 'ChatDetail',
            params: { uuid: chatStore.active },
            query: chatStore.activeConversationUuid
              ? { conversation: chatStore.activeConversationUuid }
              : {},
          },
        },
        { default: () => t('menu.chat') },
      ),
  },
  {
    key: 'menu-knowledge-base',
    icon: renderIcon(LibraryOutline),
    label: () =>
      h(
        RouterLink,
        {
          to: {
            name: 'QADetail',
            params: { kbUuid: kbStore.activeKbUuid },
          },
        },
        { default: () => t('menu.knowledgeBase') },
      ),
  },
  {
    key: 'menu-workflow',
    icon: renderIcon(AppsOutline),
    label: () =>
      h(
        RouterLink,
        {
          to: {
            name: 'WfDetail',
            params: { uuid: wfStore.activeUuid },
          },
        },
        { default: () => t('menu.workflow') },
      ),
  },
  {
    key: 'menu-mcp',
    icon: renderIcon(ToolKit),
    label: () =>
      h(
        RouterLink,
        { to: { name: 'Mcp' } },
        { default: () => t('menu.mcp') },
      ),
  },
])
</script>

<template>
  <div class="app-sidebar" :class="{ 'app-sidebar--compact': compact }">
    <template v-if="!compact">
      <div class="app-sidebar-brand">
        <span class="app-sidebar-brand-mark">
          <img :src="brandLogo" alt="知脉（ZhiMesh）logo">
        </span>
        <span class="app-sidebar-brand-name">知脉 ZhiMesh</span>
        <button
          v-if="collapsible"
          class="app-sidebar-collapse"
          type="button"
          :aria-label="t('common.collapseSidebar')"
          :title="t('common.collapseSidebar')"
          @click="emit('collapse')"
        >
          <span class="app-sidebar-collapse-icon" />
        </button>
      </div>
      <div class="app-sidebar-action">
        <slot name="action">
          <button type="button" class="sidebar-new-chat-btn" @click="emit('newChat')">
            <SvgIcon icon="ri:add-line" />
            <span>{{ t('chat.newConversation') }}</span>
          </button>
        </slot>
      </div>
    </template>
    <NMenu v-model:value="activeKey" class="primary-menu app-sidebar-menu" :options="menuOptions" />
    <template v-if="!compact">
      <div class="app-sidebar-body">
        <slot />
      </div>
      <div class="app-sidebar-actions">
        <button type="button" class="app-sidebar-action-row" @click="openPromptStore">
          <SvgIcon icon="ri:book-marked-line" />
          <span>{{ t('store.siderButton') }}</span>
        </button>
        <button v-if="authStore.token" type="button" class="app-sidebar-action-row" @click="openAppSettings()">
          <SvgIcon icon="ri:settings-3-line" />
          <span>{{ t('setting.setting') }}</span>
        </button>
      </div>
      <slot name="footer" />
      <SiderAccountBar />
    </template>
  </div>
</template>

<style scoped lang="less">
.app-sidebar {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.app-sidebar-brand {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 16px 16px 10px;
}

.app-sidebar-brand-mark {
  display: grid;
  width: 28px;
  height: 28px;
  flex: none;
  place-items: center;
  overflow: hidden;
  border-radius: 8px;
}

.app-sidebar-brand-mark img {
  width: 28px;
  height: 28px;
  display: block;
}

.app-sidebar-brand-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  color: var(--zhimesh-text);
  font-size: 14px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-sidebar-collapse {
  display: grid;
  width: 30px;
  height: 30px;
  flex: none;
  padding: 0;
  place-items: center;
  border: 0;
  border-radius: 8px;
  color: var(--zhimesh-text-3);
  background: transparent;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.app-sidebar-collapse:hover,
.app-sidebar-collapse:focus-visible {
  color: var(--zhimesh-text-2);
  background: var(--zhimesh-surface-3);
  outline: none;
}

.app-sidebar-collapse-icon {
  position: relative;
  display: block;
  width: 16px;
  height: 16px;
  border: 1.8px solid currentColor;
  border-radius: 4px;
}

.app-sidebar-collapse-icon::before {
  position: absolute;
  top: 2px;
  bottom: 2px;
  left: 4px;
  width: 1.8px;
  border-radius: 999px;
  background: currentColor;
  content: '';
}

.app-sidebar-action {
  padding: 4px 12px 14px;
}

.app-sidebar-menu {
  flex: none;
  padding: 0 12px;
}

.app-sidebar-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}

.app-sidebar-actions {
  flex: none;
  padding: 6px 12px 8px;
}

.app-sidebar-action-row {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 10px;
  padding: 7px 10px;
  border: 0;
  border-radius: 6px;
  color: var(--zhimesh-text-2);
  background: transparent;
  font: inherit;
  font-size: 14px;
  text-align: left;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.app-sidebar-action-row:hover,
.app-sidebar-action-row:focus-visible {
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface-3);
  outline: none;
}

.app-sidebar-action-row :deep(.iconify) {
  font-size: 17px;
}

/* 导航菜单：原型 side-nav —— 36px 行、8px 圆角、选中浅蓝底 + 主色字 */
.app-sidebar-menu :deep(.n-menu-item) {
  margin-bottom: 2px;
}

.app-sidebar-menu :deep(.n-menu-item-content) {
  height: 36px;
  padding: 0 10px !important;
  border-radius: 6px;
  color: var(--zhimesh-text-2);
  font-size: 14px;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.app-sidebar-menu :deep(.n-menu-item-content__icon) {
  margin-right: 10px !important;
  font-size: 17px;
}

.app-sidebar-menu :deep(.n-menu-item-content-header),
.app-sidebar-menu :deep(.n-menu-item-content-header a) {
  color: inherit;
}

.app-sidebar-menu :deep(.n-menu-item-content:not(.n-menu-item-content--selected):hover) {
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface-3) !important;
}

.app-sidebar-menu :deep(.n-menu-item-content--selected) {
  color: var(--zhimesh-primary) !important;
  background: var(--zhimesh-primary-soft) !important;
  font-weight: 500;
}

.app-sidebar-menu :deep(.n-menu-item-content--selected .n-menu-item-content-header),
.app-sidebar-menu :deep(.n-menu-item-content--selected .n-menu-item-content-header a),
.app-sidebar-menu :deep(.n-menu-item-content--selected .n-menu-item-content__icon) {
  color: var(--zhimesh-primary) !important;
}

.app-sidebar-menu :deep(.n-menu-item-content--selected::before) {
  background: transparent !important;
}

@media (max-width: 767px) {
  .app-sidebar--compact .app-sidebar-menu {
    display: grid;
    width: 100%;
    min-width: 0;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    padding: 4px 3px;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item) {
    min-width: 0;
    margin: 0;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item-content) {
    display: flex;
    height: 58px;
    padding: 6px 2px !important;
    justify-content: center;
    flex-direction: column;
    gap: 3px;
    border-radius: 11px;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item-content__icon) {
    margin: 0 !important;
    font-size: 20px;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item-content-header) {
    width: 100%;
    overflow: hidden;
    font-size: 10px;
    font-weight: 500;
    line-height: 1.15;
    text-align: center;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}
</style>
