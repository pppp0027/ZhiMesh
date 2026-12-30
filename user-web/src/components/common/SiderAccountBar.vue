<script setup lang="ts">
import { inject } from 'vue'
import SvgIcon from './SvgIcon/index.vue'
import UserAvatar from './UserAvatar/index.vue'
import { useAuthStore } from '@/store'
import { t } from '@/locales'

type SettingsSection = 'General' | 'Quota' | 'ModifyPassword'
type SettingsMode = 'all' | 'profile' | 'account'

const authStore = useAuthStore()
const openAppSettings = inject<(section?: SettingsSection, mode?: SettingsMode) => void>('openAppSettings', () => {})

function openAccount() {
  if (!authStore.token) {
    authStore.setLoginView(true)
    return
  }
  openAppSettings('General', 'profile')
}

function openSettings() {
  openAppSettings('Quota', 'account')
}
</script>

<template>
  <footer class="sider-account-bar" :aria-label="t('setting.accountActions')">
    <button
      type="button"
      class="sider-account-profile"
      :aria-label="authStore.token ? t('setting.viewAccount') : t('common.login')"
      @click="openAccount"
    >
      <UserAvatar v-if="authStore.token" class="sider-account-user" />
      <span v-else class="sider-account-login">
        <span class="sider-account-login-icon"><SvgIcon icon="ri:user-3-line" /></span>
        <span>
          <strong>{{ t('common.login') }}</strong>
          <small>{{ t('setting.loginToManageAccount') }}</small>
        </span>
      </span>
      <SvgIcon class="sider-account-chevron" icon="ri:arrow-right-s-line" />
    </button>

    <button
      v-if="authStore.token"
      type="button"
      class="sider-account-settings"
      :aria-label="t('setting.openSettings')"
      :title="t('setting.setting')"
      @click="openSettings"
    >
      <SvgIcon icon="ri:settings-3-line" />
    </button>
  </footer>
</template>

<style scoped>
/* 原型 side-user：顶边框、12px 16px 内边距、32px 头像、姓名 13.5/500 + 副行 12 弱字 */
.sider-account-bar {
  display: flex;
  flex: none;
  min-width: 0;
  padding: 12px 16px max(12px, env(safe-area-inset-bottom));
  align-items: center;
  gap: 10px;
  border-top: 1px solid var(--zhimesh-border);
  background: transparent;
}

.sider-account-profile,
.sider-account-settings {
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
  padding: 0;
  align-items: center;
  gap: 10px;
  border-radius: 8px;
  text-align: left;
}

.sider-account-profile:hover,
.sider-account-profile:focus-visible,
.sider-account-settings:hover,
.sider-account-settings:focus-visible {
  color: var(--zhimesh-text);
  outline: none;
}

.sider-account-settings:hover,
.sider-account-settings:focus-visible {
  background: var(--zhimesh-surface-3);
}

.sider-account-user {
  min-width: 0;
  flex: 1;
}

.sider-account-user :deep(.w-10) {
  width: 32px;
  height: 32px;
}

.sider-account-user :deep(h2) {
  margin: 0;
  color: var(--zhimesh-text);
  font-size: 13.5px;
  font-weight: 500;
  line-height: 1.4;
}

.sider-account-user :deep(p) {
  margin: 0;
  color: var(--zhimesh-text-3);
  font-size: 12px;
  line-height: 1.4;
}

.sider-account-login {
  display: flex;
  min-width: 0;
  flex: 1;
  align-items: center;
  gap: 10px;
}

.sider-account-login > span:last-child {
  display: flex;
  min-width: 0;
  flex-direction: column;
}

.sider-account-login strong {
  font-size: 13.5px;
  font-weight: 500;
  line-height: 1.4;
}

.sider-account-login small {
  overflow: hidden;
  color: var(--zhimesh-text-3);
  font-size: 12px;
  line-height: 1.4;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sider-account-login-icon {
  display: grid;
  width: 32px;
  height: 32px;
  flex: 0 0 32px;
  place-items: center;
  border-radius: 50%;
  color: var(--zhimesh-primary);
  background: var(--zhimesh-primary-soft);
  font-size: 17px;
}

.sider-account-chevron {
  display: none;
}

.sider-account-settings {
  display: grid;
  width: 30px;
  height: 30px;
  flex: 0 0 30px;
  place-items: center;
  border-radius: 8px;
  color: var(--zhimesh-text-3);
  font-size: 17px;
}

@media (max-width: 767px) {
  .sider-account-profile {
    min-height: 44px;
  }

  .sider-account-settings {
    width: 44px;
    height: 44px;
    flex-basis: 44px;
  }
}
</style>
