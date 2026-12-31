<script setup lang="ts">
import { computed, inject } from 'vue'
import { useOsTheme } from 'naive-ui'
import SvgIcon from './SvgIcon/index.vue'
import UserAvatar from './UserAvatar/index.vue'
import { useAppStore, useAuthStore } from '@/store'
import { t } from '@/locales'

type SettingsSection = 'General' | 'Quota' | 'ModifyPassword'
type SettingsMode = 'all' | 'profile' | 'account'

const appStore = useAppStore()
const authStore = useAuthStore()
const osTheme = useOsTheme()
const openAppSettings = inject<(section?: SettingsSection, mode?: SettingsMode) => void>('openAppSettings', () => {})

const isDark = computed(() => {
  if (appStore.theme === 'auto')
    return osTheme.value === 'dark'
  return appStore.theme === 'dark'
})

function toggleTheme() {
  appStore.setTheme(isDark.value ? 'light' : 'dark')
}

function openAccount() {
  if (!authStore.token) {
    authStore.setLoginView(true)
    return
  }
  openAppSettings('General', 'all')
}
</script>

<template>
  <footer class="sider-account-bar" :aria-label="t('setting.accountActions')">
    <button
      type="button"
      class="sider-account-profile"
      :aria-label="authStore.token ? t('setting.openSettings') : t('common.login')"
      :title="authStore.token ? t('setting.setting') : t('common.login')"
      @click="openAccount"
    >
      <template v-if="authStore.token">
        <UserAvatar class="sider-account-user" />
        <span class="sider-account-settings-hint" aria-hidden="true">
          <SvgIcon icon="ri:settings-3-line" />
        </span>
      </template>
      <span v-else class="sider-account-login">
        <span class="sider-account-login-icon"><SvgIcon icon="ri:user-3-line" /></span>
        <span>
          <strong>{{ t('common.login') }}</strong>
          <small>{{ t('common.clickToLogin') }}</small>
        </span>
      </span>
    </button>

    <div class="sider-account-controls">
      <button
        type="button"
        class="sider-account-icon-btn"
        :aria-label="isDark ? t('setting.themeLight') : t('setting.themeDark')"
        :title="isDark ? t('setting.themeLight') : t('setting.themeDark')"
        @click="toggleTheme"
      >
        <SvgIcon :icon="isDark ? 'ri:sun-line' : 'ri:moon-line'" />
      </button>
    </div>
  </footer>
</template>

<style scoped>
.sider-account-bar {
  display: flex;
  flex: none;
  min-width: 0;
  padding: 10px 10px max(10px, env(safe-area-inset-bottom));
  align-items: center;
  gap: 6px;
  border-top: 1px solid var(--zhimesh-border);
  background: transparent;
}

.sider-account-profile,
.sider-account-icon-btn {
  border: 0;
  color: var(--zhimesh-text);
  background: transparent;
  font: inherit;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.sider-account-profile {
  display: flex;
  min-width: 0;
  flex: 1;
  padding: 4px 6px;
  align-items: center;
  gap: 9px;
  border-radius: 8px;
  text-align: left;
}

.sider-account-profile:hover,
.sider-account-profile:focus-visible {
  background: var(--zhimesh-surface-3);
  outline: none;
}

.sider-account-user {
  min-width: 0;
  flex: 1;
}

.sider-account-settings-hint {
  display: grid;
  width: 24px;
  height: 24px;
  flex: none;
  place-items: center;
  color: var(--zhimesh-text-3);
  font-size: 15px;
  opacity: 0.72;
  transition: opacity 0.15s ease, color 0.15s ease;
}

.sider-account-profile:hover .sider-account-settings-hint {
  opacity: 1;
  color: var(--zhimesh-text-2);
}

.sider-account-user :deep(.w-10) {
  width: 30px;
  height: 30px;
}

.sider-account-user :deep(h2) {
  margin: 0;
  color: var(--zhimesh-text);
  font-size: 13.5px;
  font-weight: 500;
  line-height: 1.35;
}

.sider-account-user :deep(p) {
  margin: 0;
  color: var(--zhimesh-text-3);
  font-size: 11.5px;
  line-height: 1.35;
}

.sider-account-login {
  display: flex;
  min-width: 0;
  flex: 1;
  align-items: center;
  gap: 9px;
}

.sider-account-login > span:last-child {
  display: flex;
  min-width: 0;
  flex-direction: column;
}

.sider-account-login strong {
  color: var(--zhimesh-text);
  font-size: 13.5px;
  font-weight: 500;
  line-height: 1.35;
}

.sider-account-login small {
  overflow: hidden;
  color: var(--zhimesh-text-3);
  font-size: 11.5px;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sider-account-login-icon {
  display: grid;
  width: 30px;
  height: 30px;
  flex: 0 0 30px;
  place-items: center;
  border-radius: 50%;
  color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft);
  font-size: 16px;
}

.sider-account-controls {
  display: flex;
  flex: none;
  align-items: center;
  gap: 2px;
}

.sider-account-icon-btn {
  display: grid;
  width: 30px;
  height: 30px;
  flex: 0 0 30px;
  place-items: center;
  border-radius: 8px;
  color: var(--zhimesh-text-3);
  font-size: 16px;
}

.sider-account-icon-btn:hover,
.sider-account-icon-btn:focus-visible {
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface-3);
  outline: none;
}

@media (max-width: 767px) {
  .sider-account-profile {
    min-height: 44px;
  }

  .sider-account-icon-btn {
    width: 40px;
    height: 40px;
    flex-basis: 40px;
  }
}
</style>
