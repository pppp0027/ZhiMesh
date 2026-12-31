<script setup lang='ts'>
import { v4 as uuidv4 } from 'uuid'
import { computed, ref } from 'vue'
import { NButton, NIcon, NInput, NModal, NTabPane, NTabs, NTag, useMessage } from 'naive-ui'
import { AlertCircleOutline, CheckmarkCircle } from '@vicons/ionicons5'
import { SvgIcon } from '@/components/common'
import api from '@/api'
import { t } from '@/locales'
import { useAppStore, useAuthStore, useUserStore } from '@/store'
import brandLogo from '@/assets/zhimesh-logo.svg'

interface LoginResp {
  token: string
  name: string
  email: string
  uuid: string
  avatar: string
  locale: string
  captchaId?: string
}

interface RegisterResp {
  autoLogin: boolean
  message: string
  login?: LoginResp
}

const authStore = useAuthStore()
const userStore = useUserStore()
const appStore = useAppStore()
const ms = useMessage()
const loading = ref(false)
const email = ref('')
const password = ref('')
const loginCaptchaId = ref('')
const loginCaptchaCode = ref('')
const registerCaptchaId = ref(uuidv4().replace(/-/g, ''))
const registerCaptchaCode = ref('')
const loginCaptchaTimestamp = ref(Date.now())
const registerCaptchaTimestamp = ref(Date.now())
const activeTab = ref<'login' | 'register'>('login')
const forgotPasswordMode = ref(false)
const confirmPassword = ref('')
const disabled = computed(() => !email.value.trim() || !password.value.trim() || loading.value)
const registerDisabled = computed(() => {
  const mail = email.value.trim()
  return loading.value
    || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(mail)
    || password.value.length < 8
    || password.value !== confirmPassword.value
})
const registerReturnSuccess = ref<boolean>(false)
const registerReturnMsg = ref<string>('')
const resetPasswordReturnMsg = ref<string>('')
const resetPasswordSuccess = ref<boolean>(false)

function handlePress(event: KeyboardEvent) {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    handleLogin()
  }
}

const confirmPasswordStatus = computed(() => {
  if (!password.value || !confirmPassword.value)
    return undefined
  return password.value !== confirmPassword.value ? 'error' : 'success'
})

function refreshRegisterCaptcha(clearFeedback = true) {
  registerCaptchaCode.value = ''
  registerCaptchaId.value = uuidv4().replace(/-/g, '')
  registerCaptchaTimestamp.value = Date.now()
  if (clearFeedback) {
    registerReturnSuccess.value = false
    registerReturnMsg.value = ''
  }
}

function refreshLoginCaptcha() {
  loginCaptchaCode.value = ''
  loginCaptchaTimestamp.value = Date.now()
}

async function handleLogin() {
  const name = email.value.trim()
  const pwd = password.value.trim()
  if (!name || !pwd) {
    ms.error(t('common.emailOrPasswordEmpty'))
    return
  }

  if (loginCaptchaId.value && !loginCaptchaCode.value) {
    ms.error(t('common.pleaseInputCaptcha'))
    return
  }
  try {
    loading.value = true
    const result = await api.login<LoginResp>(email.value, pwd, loginCaptchaId.value, loginCaptchaCode.value)
    await authStore.setToken(result.data.token)
    userStore.replaceUserInfo(result.data)
    appStore.applyUserLocale(result.data.locale)
    ms.success(t('common.success'))
  } catch (error: any) {
    console.error('login error', error)
    ms.error(error.message ?? t('common.wrong'))
    if (error.data?.captchaId)
      loginCaptchaId.value = error.data.captchaId
    password.value = ''
  } finally {
    loading.value = false
  }
}

async function handleRegister() {
  const mail = email.value.trim()
  const pwd = password.value.trim()
  const confirmPwd = confirmPassword.value.trim()

  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(mail)) {
    ms.error('请输入有效的邮箱地址')
    return
  }
  if (pwd.length < 8) {
    ms.error('密码至少需要 8 位')
    return
  }
  if (!confirmPwd || pwd !== confirmPwd) {
    ms.error(t('common.passwordNotMatch'))
    return
  }
  const captchaCode = registerCaptchaCode.value.trim()
  if (!/^[a-zA-Z0-9]{4,6}$/.test(captchaCode)) {
    ms.error(t('common.pleaseInputCaptcha'))
    return
  }

  try {
    loading.value = true
    const result = await api.register<RegisterResp>(mail, pwd, registerCaptchaId.value, captchaCode)
    const autoLogin = result.data.autoLogin && Boolean(result.data.login?.token)
    registerReturnSuccess.value = true
    registerReturnMsg.value = autoLogin ? '注册成功，已自动登录' : '注册成功，请查收激活邮件完成激活'
    ms.success(registerReturnMsg.value)
    if (autoLogin && result.data.login) {
      await authStore.setToken(result.data.login.token)
      userStore.replaceUserInfo(result.data.login)
      appStore.applyUserLocale(result.data.login.locale)
    }
  } catch (error: any) {
    ms.error(error.message ?? t('common.wrong'))
    registerReturnMsg.value = error.message ?? t('common.wrong')
    registerReturnSuccess.value = false
    refreshRegisterCaptcha(false)
  } finally {
    loading.value = false
  }
}

async function handleForgotPassword() {
  const name = email.value.trim()
  if (!name)
    return

  try {
    loading.value = true
    const result = await api.passwordFind(name)
    resetPasswordSuccess.value = true
    resetPasswordReturnMsg.value = result.data as string
    ms.success(result.data as string)
  } catch (error: any) {
    resetPasswordSuccess.value = false
    resetPasswordReturnMsg.value = error.message ?? t('common.wrong')
    ms.error(error.message ?? t('common.wrong'))
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <NModal v-model:show="authStore.showLoginModal" class="auth-modal" style="width: min(440px, calc(100vw - 32px))">
    <div class="auth-card">
      <button
        type="button"
        class="auth-close-btn"
        :aria-label="t('common.cancel')"
        @click="authStore.setLoginView(false)"
      >
        <SvgIcon icon="ri:close-line" />
      </button>
      <header class="auth-brand">
        <img :src="brandLogo" alt="ZhiMesh logo">
        <div>
          <h2 class="auth-brand-title">知脉 · ZhiMesh</h2>
          <p class="auth-brand-desc">{{ appStore.language === 'en-US' ? 'Sign in with email to sync characters, knowledge bases, and threads' : '使用邮箱登录以同步角色、知识库与会话记录' }}</p>
        </div>
      </header>

      <template v-if="forgotPasswordMode">
        <div class="auth-subhead">
          <h3>{{ t('common.findMyPassword') }}</h3>
          <NButton text type="primary" size="small" @click="forgotPasswordMode = false">
            {{ t('common.login') }}
          </NButton>
        </div>
        <div class="auth-form">
          <label class="auth-field">
            <span>{{ t('common.email') }}</span>
            <NInput
              v-model:value="email"
              type="text"
              size="large"
              placeholder="name@example.com"
              :input-props="{ autocomplete: 'email' }"
            />
          </label>
          <NTag v-if="resetPasswordReturnMsg" :type="resetPasswordSuccess ? 'success' : 'error'" :bordered="false" class="auth-feedback">
            <template #icon>
              <NIcon :component="resetPasswordSuccess ? CheckmarkCircle : AlertCircleOutline" />
            </template>
            {{ resetPasswordReturnMsg }}
          </NTag>
          <NButton type="primary" size="large" block :disabled="!email.trim()" :loading="loading" @click="handleForgotPassword">
            {{ t('common.resetPassword') }}
          </NButton>
        </div>
      </template>

      <NTabs v-else v-model:value="activeTab" type="segment" animated class="auth-tabs">
        <NTabPane name="login" :tab="t('common.login')">
          <div class="auth-form">
            <label class="auth-field">
              <span>{{ t('common.email') }}</span>
              <NInput
                v-model:value="email"
                type="text"
                size="large"
                placeholder="name@example.com"
                :input-props="{ autocomplete: 'email' }"
              />
            </label>
            <label class="auth-field">
              <div class="auth-field-row">
                <span>{{ t('common.password') }}</span>
                <NButton text type="primary" size="tiny" @click="forgotPasswordMode = true">
                  {{ t('common.forgotPassword') }}
                </NButton>
              </div>
              <NInput
                v-model:value="password"
                type="password"
                size="large"
                show-password-on="click"
                :placeholder="appStore.language === 'en-US' ? 'Enter your password' : '请输入登录密码'"
                :input-props="{ autocomplete: 'current-password' }"
                @keypress="handlePress"
              />
            </label>
            <label v-if="loginCaptchaId" class="auth-field">
              <span>{{ t('common.captcha') }}</span>
              <div class="captcha-row">
                <NInput
                  v-model:value="loginCaptchaCode"
                  size="large"
                  :placeholder="appStore.language === 'en-US' ? 'Enter verification code' : '请输入图形验证码'"
                  :input-props="{ autocomplete: 'off' }"
                />
                <button
                  type="button"
                  class="captcha-refresh"
                  :title="t('common.captcha')"
                  :aria-label="t('common.captcha')"
                  @click="refreshLoginCaptcha"
                >
                  <img
                    :src="`/api/auth/login/captcha?captchaId=${loginCaptchaId}&t_${loginCaptchaTimestamp}`"
                    :alt="t('common.captcha')"
                  >
                </button>
              </div>
            </label>
            <NButton type="primary" size="large" block :disabled="disabled" :loading="loading" @click="handleLogin">
              {{ t('common.login') }}
            </NButton>
          </div>
        </NTabPane>

        <NTabPane name="register" :tab="t('common.register')">
          <div class="auth-form">
            <label class="auth-field">
              <span>{{ t('common.email') }}</span>
              <NInput
                v-model:value="email"
                type="text"
                size="large"
                placeholder="name@example.com"
                :input-props="{ autocomplete: 'email' }"
              />
            </label>
            <label class="auth-field">
              <span>{{ t('common.password') }}</span>
              <NInput
                v-model:value="password"
                type="password"
                size="large"
                show-password-on="click"
                :placeholder="appStore.language === 'en-US' ? 'At least 8 characters' : '请输入至少 8 位密码'"
                :input-props="{ autocomplete: 'new-password' }"
              />
            </label>
            <label class="auth-field">
              <span>{{ t('common.confirmPassword') }}</span>
              <NInput
                v-model:value="confirmPassword"
                type="password"
                size="large"
                show-password-on="click"
                :placeholder="appStore.language === 'en-US' ? 'Re-enter your password' : '请再次输入密码'"
                :status="confirmPasswordStatus"
                :input-props="{ autocomplete: 'new-password' }"
              />
            </label>
            <label v-if="registerCaptchaId" class="auth-field">
              <span>{{ t('common.captcha') }}</span>
              <div class="captcha-row">
                <NInput
                  v-model:value="registerCaptchaCode"
                  size="large"
                  :placeholder="appStore.language === 'en-US' ? 'Enter verification code' : '请输入图形验证码'"
                  :input-props="{ maxlength: 6, autocomplete: 'off' }"
                />
                <button
                  type="button"
                  class="captcha-refresh"
                  :title="t('common.captcha')"
                  :aria-label="t('common.captcha')"
                  @click="refreshRegisterCaptcha()"
                >
                  <img
                    :src="`/api/auth/register/captcha?captchaId=${registerCaptchaId}&_t=${registerCaptchaTimestamp}`"
                    :alt="t('common.captcha')"
                  >
                </button>
              </div>
            </label>
            <NTag v-if="registerReturnMsg" :type="registerReturnSuccess ? 'success' : 'error'" :bordered="false" class="auth-feedback">
              <template #icon>
                <NIcon :component="registerReturnSuccess ? CheckmarkCircle : AlertCircleOutline" />
              </template>
              {{ registerReturnMsg }}
            </NTag>
            <NButton
              type="primary"
              size="large"
              block
              :disabled="registerDisabled"
              :loading="loading"
              @click="handleRegister"
            >
              {{ t('common.register') }}
            </NButton>
          </div>
        </NTabPane>
      </NTabs>
    </div>
  </NModal>
</template>

<style scoped>
.auth-card {
  position: relative;
  padding: 28px 28px 26px;
  color: var(--zhimesh-text);
  background: var(--zhimesh-surface);
}

.auth-close-btn {
  position: absolute;
  top: 14px;
  right: 14px;
  display: grid;
  width: 32px;
  height: 32px;
  padding: 0;
  place-items: center;
  border: 0;
  border-radius: 8px;
  color: var(--zhimesh-text-3);
  background: transparent;
  font-size: 18px;
  cursor: pointer;
  transition: color 0.15s ease, background-color 0.15s ease;
}

.auth-close-btn:hover,
.auth-close-btn:focus-visible {
  color: var(--zhimesh-text);
  background: var(--zhimesh-hover);
  outline: none;
}

.auth-brand {
  display: flex;
  align-items: center;
  gap: 12px;
  padding-right: 32px;
  margin-bottom: 20px;
}

.auth-brand img {
  width: 36px;
  height: 36px;
  border-radius: 9px;
}

.auth-brand-title {
  margin: 0;
  color: var(--zhimesh-text);
  font-size: 18px;
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: 1.3;
}

.auth-brand-desc {
  margin: 3px 0 0;
  color: var(--zhimesh-text-3);
  font-size: 13px;
}

.auth-subhead {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--zhimesh-border);
}

.auth-subhead h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.auth-tabs :deep(.n-tabs-rail) {
  padding: 3px;
  border-radius: 10px;
}

.auth-tabs :deep(.n-tabs-tab) {
  height: 34px;
  font-size: 13.5px;
  font-weight: 500;
}

.auth-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding-top: 16px;
}

.auth-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.auth-field > span,
.auth-field-row > span {
  color: var(--zhimesh-text-2);
  font-size: 13px;
  font-weight: 500;
}

.auth-field-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.captcha-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.captcha-row :deep(.n-input) {
  flex: 1;
  min-width: 0;
}

.captcha-refresh {
  flex: 0 0 132px;
  height: 40px;
  padding: 0;
  overflow: hidden;
  line-height: 0;
  cursor: pointer;
  background: var(--zhimesh-surface-2);
  border: 1px solid var(--zhimesh-border);
  border-radius: 8px;
}

.captcha-refresh:focus-visible {
  outline: 2px solid var(--zhimesh-primary);
  outline-offset: 2px;
}

.captcha-refresh img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: fill;
}

.auth-feedback {
  width: 100%;
  height: auto;
  padding: 6px 10px;
  white-space: normal;
}
</style>
