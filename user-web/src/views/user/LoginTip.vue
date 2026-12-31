<script setup lang='ts'>
import { NButton } from 'naive-ui'
import { useAppStore, useAuthStore } from '@/store'
import { t } from '@/locales'
import brandLogo from '@/assets/zhimesh-logo.svg'

const authStore = useAuthStore()
const appStore = useAppStore()
</script>

<template>
  <div class="login-tip" role="status">
    <img
      class="login-tip-mark"
      :src="brandLogo"
      alt=""
      width="36"
      height="36"
      aria-hidden="true"
      draggable="false"
    >
    <div class="login-tip-copy">
      <strong>{{ t('common.login') }}</strong>
      <span>{{ appStore.language === 'en-US' ? 'Sign in to start chatting and save your workspace history' : '登录后即可发起对话并保存工作区记录' }}</span>
    </div>
    <NButton type="primary" size="small" class="login-tip-btn" @click="authStore.setLoginView(true)">
      {{ t('common.clickToLogin') }}
    </NButton>
  </div>
</template>

<style scoped lang="less">
.login-tip {
  display: flex;
  flex-wrap: wrap;
  width: min(460px, 100%);
  margin: 28px auto;
  padding: 18px 20px;
  align-items: center;
  gap: 14px;
  border: 1px solid var(--zhimesh-border);
  border-radius: var(--zhimesh-radius-md);
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface);
}

.login-tip-mark {
  display: block;
  width: 36px;
  height: 36px;
  flex: none;
  border-radius: 9px;
}

.login-tip-copy {
  display: flex;
  min-width: 120px;
  flex: 1;
  flex-direction: column;
  gap: 2px;
}

.login-tip-copy strong {
  color: var(--zhimesh-text);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.35;
}

.login-tip-copy span {
  color: var(--zhimesh-text-3);
  font-size: 12.5px;
  line-height: 1.45;
}

.login-tip-btn {
  flex: none;
}

:deep(.kb-sider-login) .login-tip,
.kb-sider-login .login-tip {
  margin: 8px 0;
  padding: 14px;
  flex-direction: column;
  align-items: flex-start;
  gap: 10px;
}

.kb-sider-login .login-tip-btn {
  width: 100%;
}
</style>
