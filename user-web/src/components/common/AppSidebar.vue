<script setup lang="ts">
import type { MenuOption } from 'naive-ui'
import { NMenu } from 'naive-ui'
import { computed, h, inject, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import SiderAccountBar from './SiderAccountBar.vue'
import SvgIcon from './SvgIcon/index.vue'
import brandLogo from '@/assets/zhimesh-logo.svg'
import { t } from '@/locales'
import { useChatStore, useKbStore, useWfStore } from '@/store'

interface Props {
  /** Mobile bottom navigation bar mode */
  compact?: boolean
  /** Whether to show collapse toggle button */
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

const route = useRoute()
const router = useRouter()
const chatStore = useChatStore()
const kbStore = useKbStore()
const wfStore = useWfStore()

const openPromptStore = inject<() => void>('openPromptStore', () => {})

const defaultAction = computed(() => {
  const name = route.name as string
  if (name === 'KnowledgeBaseManage' || name === 'KnowledgeBaseManageDetail') {
    return {
      icon: 'ri:book-open-line',
      label: t('menu.knowledgeBase'),
      run: () => router.push({ name: 'QADetail', params: { kbUuid: kbStore.activeKbUuid } }),
    }
  }
  if (name === 'TeamManage') {
    return {
      icon: 'ri:folder-settings-line',
      label: t('chat.knowledgeBaseManage'),
      run: () => router.push({ name: 'KnowledgeBaseManage' }),
    }
  }
  return {
    icon: 'ri:chat-new-line',
    label: t('chat.newConversation'),
    run: () => emit('newChat'),
  }
})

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

function renderIcon(icon: string) {
  return () => h(SvgIcon, { icon })
}

const menuOptions = computed<MenuOption[]>(() => [
  {
    key: 'menu-chat',
    icon: renderIcon('ri:chat-3-line'),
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
    icon: renderIcon('ri:book-2-line'),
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
    icon: renderIcon('ri:apps-2-line'),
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
    icon: renderIcon('ri:tools-line'),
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
          <img :src="brandLogo" alt="知脉 ZhiMesh">
        </span>
        <span class="app-sidebar-brand-name">知脉 <small>ZhiMesh</small></span>
        <button
          v-if="collapsible"
          class="app-sidebar-collapse"
          type="button"
          :aria-label="t('common.collapseSidebar')"
          :title="t('common.collapseSidebar')"
          @click="emit('collapse')"
        >
          <SvgIcon icon="ri:side-bar-line" />
        </button>
      </div>
      <div class="app-sidebar-action">
        <slot name="action">
          <button type="button" class="sidebar-new-chat-btn" @click="defaultAction.run">
            <SvgIcon :icon="defaultAction.icon" />
            <span>{{ defaultAction.label }}</span>
          </button>
        </slot>
      </div>
    </template>
    <NMenu v-model:value="activeKey" class="primary-menu app-sidebar-menu" :options="menuOptions" />
    <template v-if="!compact">
      <div class="app-sidebar-divider" aria-hidden="true" />
      <div class="app-sidebar-body">
        <slot />
      </div>
      <div class="app-sidebar-footer-group">
        <slot name="footer" />
        <div class="app-sidebar-utility">
          <button type="button" class="app-sidebar-action-row" @click="openPromptStore">
            <SvgIcon icon="ri:book-marked-line" />
            <span>{{ t('store.siderButton') }}</span>
          </button>
        </div>
        <SiderAccountBar />
      </div>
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
  gap: 10px;
  height: 52px;
  padding: 0 12px 0 14px;
  flex: none;
}

.app-sidebar-brand-mark {
  display: grid;
  width: 26px;
  height: 26px;
  flex: none;
  place-items: center;
  overflow: hidden;
  border-radius: 7px;
}

.app-sidebar-brand-mark img {
  width: 26px;
  height: 26px;
  display: block;
}

.app-sidebar-brand-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  color: var(--zhimesh-text);
  font-size: 14.5px;
  font-weight: 600;
  letter-spacing: -0.015em;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-sidebar-brand-name small {
  margin-left: 3px;
  color: var(--zhimesh-text-3);
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0;
}

.app-sidebar-collapse {
  display: grid;
  width: 28px;
  height: 28px;
  flex: none;
  padding: 0;
  place-items: center;
  border: 0;
  border-radius: 7px;
  color: var(--zhimesh-text-3);
  background: transparent;
  font-size: 17px;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.app-sidebar-collapse:hover,
.app-sidebar-collapse:focus-visible {
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface-3);
  outline: none;
}

.app-sidebar-action {
  padding: 2px 12px 10px;
  flex: none;
}

.app-sidebar-menu {
  flex: none;
  padding: 0 10px;
}

.app-sidebar-divider {
  height: 1px;
  margin: 10px 14px 4px;
  background: var(--zhimesh-border);
  flex: none;
}

.app-sidebar-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}

.app-sidebar-footer-group {
  flex: none;
  display: flex;
  flex-direction: column;
}

.app-sidebar-utility {
  padding: 4px 10px 6px;
}

.app-sidebar-action-row {
  display: flex;
  width: 100%;
  height: 34px;
  align-items: center;
  gap: 9px;
  padding: 0 10px;
  border: 0;
  border-radius: 8px;
  color: var(--zhimesh-text-2);
  background: transparent;
  font: inherit;
  font-size: 13.5px;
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
  font-size: 16px;
  color: var(--zhimesh-text-3);
}

.app-sidebar-action-row:hover :deep(.iconify) {
  color: var(--zhimesh-text-2);
}

.app-sidebar-menu :deep(.n-menu-item) {
  margin-bottom: 2px;
}

.app-sidebar-menu :deep(.n-menu-item-content) {
  height: 34px;
  padding: 0 10px !important;
  border-radius: 8px;
  color: var(--zhimesh-text-2);
  font-size: 13.5px;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.app-sidebar-menu :deep(.n-menu-item-content__icon) {
  margin-right: 9px !important;
  font-size: 16px;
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
    padding: 4px 6px;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item) {
    min-width: 0;
    margin: 0;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item-content) {
    display: flex;
    height: 54px;
    padding: 5px 2px !important;
    justify-content: center;
    flex-direction: column;
    gap: 3px;
    border-radius: 10px;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item-content__icon) {
    margin: 0 !important;
    font-size: 19px;
  }

  .app-sidebar--compact .app-sidebar-menu :deep(.n-menu-item-content-header) {
    width: 100%;
    overflow: hidden;
    font-size: 11px;
    font-weight: 500;
    line-height: 1.15;
    text-align: center;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}
</style>
