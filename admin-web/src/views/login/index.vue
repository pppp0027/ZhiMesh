<template>
  <div class="view-account">
    <section class="view-account-context" aria-label="ZhiMesh 管理控制台说明">
      <div class="context-brand">
        <img :src="websiteConfig.logo" alt="ZhiMesh logo" />
        <div class="context-brand-copy">
          <strong>知脉 · ZhiMesh</strong>
          <span>管理控制台</span>
        </div>
      </div>

      <h1>模型、知识与工具，<br />在此统一治理。</h1>
      <p>面向团队与企业管理者的极简运维工作台，集中配置模型能力、知识资产、MCP 工具与配额策略。</p>

      <div class="context-network" aria-label="管理范围">
        <div class="context-node">
          <span><n-icon size="16"><HardwareChipOutline /></n-icon></span>
          <div><strong>模型与平台</strong><small>接入渠道、协议与启停控制</small></div>
        </div>
        <div class="context-node">
          <span><n-icon size="16"><LibraryOutline /></n-icon></span>
          <div><strong>知识资产</strong><small>知识库归属、文档向量与图谱索引</small></div>
        </div>
        <div class="context-node">
          <span><n-icon size="16"><ExtensionPuzzleOutline /></n-icon></span>
          <div><strong>工具与流程</strong><small>MCP 服务协议与工作流基础组件</small></div>
        </div>
        <div class="context-node">
          <span><n-icon size="16"><ShieldCheckmarkOutline /></n-icon></span>
          <div><strong>账号与配额</strong><small>权限、用量限流与对象存储配置</small></div>
        </div>
      </div>
    </section>

    <main class="view-account-stage">
      <button
        type="button"
        class="login-theme-toggle"
        :aria-label="isDark ? '切换为浅色主题' : '切换为深色主题'"
        @click="toggleTheme"
      >
        <n-icon size="17">
          <SunnyOutline v-if="isDark" />
          <MoonOutline v-else />
        </n-icon>
      </button>

      <div class="view-account-container">
        <div class="view-account-top">
          <div class="view-account-top-logo">
            <img :src="websiteConfig.loginImage" alt="ZhiMesh logo" />
          </div>
          <h2>登录管理控制台</h2>
          <p>使用管理员邮箱账号继续</p>
        </div>

        <div class="view-account-form">
          <n-form
            ref="formRef"
            label-placement="top"
            size="large"
            :model="formInline"
            :rules="rules"
            @submit.prevent="handleSubmit"
          >
            <n-form-item path="email" :label="t('login.emailLabel')">
              <n-input
                v-model:value="formInline.email"
                :placeholder="t('login.emailPlaceholder')"
                :input-props="{ autocomplete: 'email' }"
              >
                <template #prefix>
                  <n-icon size="16" color="var(--zhimesh-text-3)">
                    <PersonOutline />
                  </n-icon>
                </template>
              </n-input>
            </n-form-item>

            <n-form-item path="password" :label="t('login.passwordLabel')">
              <n-input
                v-model:value="formInline.password"
                type="password"
                showPasswordOn="click"
                :placeholder="t('login.passwordPlaceholder')"
                :input-props="{ autocomplete: 'current-password' }"
              >
                <template #prefix>
                  <n-icon size="16" color="var(--zhimesh-text-3)">
                    <LockClosedOutline />
                  </n-icon>
                </template>
              </n-input>
            </n-form-item>

            <n-form-item v-if="loginCaptchaId" :label="t('login.captchaLabel')">
              <div class="captcha-row">
                <n-input
                  v-model:value="loginCaptchaCode"
                  :placeholder="t('login.captchaPlaceholder')"
                />
                <button
                  type="button"
                  class="captcha-refresh"
                  :aria-label="t('login.captchaLabel')"
                  @click="captchaTimestamp = new Date().getTime()"
                >
                  <img
                    :src="`/api/auth/login/captcha?captchaId=${loginCaptchaId}&t_${captchaTimestamp}`"
                    :alt="t('login.captchaLabel')"
                  />
                </button>
              </div>
            </n-form-item>

            <n-form-item class="submit-item">
              <n-button type="primary" attr-type="submit" size="large" :loading="loading" block>
                {{ t('login.title') }}
              </n-button>
            </n-form-item>

            <div class="login-footer-row">
              <a class="user-workspace-link" href="/" target="_blank" rel="noopener noreferrer">
                <span>{{ t('login.goToSite') }}</span>
                <n-icon size="14" aria-hidden="true"><ArrowForwardOutline /></n-icon>
              </a>
            </div>
          </n-form>
        </div>
      </div>
    </main>
  </div>
</template>

<script lang="ts" setup>
  import { computed, reactive, ref } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import { useUserStore } from '@/store/modules/user'
  import { useDesignSettingStore } from '@/store/modules/designSetting'
  import { useMessage } from 'naive-ui'
  import { t } from '@/locales'
  import {
    ArrowForwardOutline,
    ExtensionPuzzleOutline,
    HardwareChipOutline,
    LibraryOutline,
    LockClosedOutline,
    MoonOutline,
    PersonOutline,
    ShieldCheckmarkOutline,
    SunnyOutline,
  } from '@vicons/ionicons5'
  import { websiteConfig } from '@/config/website.config'

  interface FormState {
    email: string
    password: string
    captchaId?: string
    captchaCode?: string
  }

  const loginCaptchaId = ref('')
  const loginCaptchaCode = ref('')
  const captchaTimestamp = ref(new Date().getTime())
  const formRef = ref()
  const message = useMessage()
  const loading = ref(false)
  const formInline = reactive({
    email: '',
    password: '',
    captchaId: '',
    captchaCode: '',
    isCaptcha: true,
  })

  const rules = {
    email: { required: true, message: () => t('login.emailRequired'), trigger: 'blur' },
    password: { required: true, message: () => t('login.passwordRequired'), trigger: 'blur' },
  }

  const userStore = useUserStore()
  const designStore = useDesignSettingStore()
  const isDark = computed(() => designStore.darkTheme)
  const toggleTheme = () => designStore.toggleDarkTheme()

  const router = useRouter()
  const route = useRoute()

  function getSafeRedirectPath() {
    const redirect = route.query?.redirect
    if (typeof redirect !== 'string') return '/'
    try {
      const decoded = decodeURIComponent(redirect)
      return decoded.startsWith('/') && !decoded.startsWith('//') ? decoded : '/'
    } catch (error) {
      console.warn('Invalid login redirect ignored', error)
      return '/'
    }
  }

  const handleSubmit = (e) => {
    e.preventDefault()
    if (loginCaptchaId.value && !loginCaptchaCode.value) {
      message.error(t('login.captchaRequired'))
      return
    }
    formRef.value.validate(async (errors) => {
      if (!errors) {
        const { email, password } = formInline
        message.loading(t('login.loggingIn'))
        loading.value = true
        const params: FormState = {
          email,
          password,
          captchaId: loginCaptchaId.value,
          captchaCode: loginCaptchaCode.value,
        }
        try {
          const { success, message: msg, data } = await userStore.login(params)
          message.destroyAll()
          if (success) {
            message.success(t('login.loginSuccess'))
            router.replace(getSafeRedirectPath())
          } else if (data?.captchaId) {
            loginCaptchaId.value = data.captchaId
          } else {
            message.error(msg || t('login.loginFailed'))
          }
        } catch (error) {
          message.destroyAll()
          console.error('Login request failed', error)
          if (!(error as { isAxiosError?: boolean })?.isAxiosError)
            message.error(t('login.loginFailed'))
        } finally {
          loading.value = false
        }
      } else {
        message.error(t('login.fillCompleteInfo'))
      }
    })
  }
</script>

<style lang="less" scoped>
  .view-account {
    display: flex;
    flex-direction: row;
    box-sizing: border-box;
    width: 100%;
    min-height: 100vh;
    min-height: 100dvh;
    overflow-y: auto;
    position: relative;
    align-items: stretch;
    background: var(--zhimesh-page-bg);

    &-context {
      display: flex;
      width: min(468px, 40vw);
      flex: none;
      flex-direction: column;
      justify-content: center;
      padding: 48px 52px;
      border-right: 1px solid var(--zhimesh-border);
      background: var(--zhimesh-admin-side);

      .context-brand {
        display: flex;
        margin-bottom: 36px;
        align-items: center;
        gap: 12px;

        img {
          width: 32px;
          height: 32px;
          display: block;
        }

        &-copy {
          display: flex;
          flex-direction: column;
        }

        strong {
          color: var(--zhimesh-text);
          font-size: 15px;
          font-weight: 600;
          letter-spacing: -0.015em;
          line-height: 1.3;
        }

        span {
          margin-top: 2px;
          color: var(--zhimesh-text-3);
          font-size: 12px;
        }
      }

      h1 {
        margin: 0;
        color: var(--zhimesh-text);
        font-size: 28px;
        font-weight: 600;
        letter-spacing: -0.025em;
        line-height: 1.32;
      }

      > p {
        max-width: 36ch;
        margin: 12px 0 0;
        color: var(--zhimesh-text-2);
        font-size: 13.5px;
        line-height: 1.65;
      }
    }

    &-stage {
      position: relative;
      display: flex;
      flex: 1;
      min-width: 0;
      align-items: center;
      justify-content: center;
      padding: 32px 24px;
      background: var(--zhimesh-page-bg);
    }

    &-container {
      z-index: 1;
      box-sizing: border-box;
      width: min(400px, 100%);
      padding: 36px 34px 28px;
      min-width: 0;
      border: 1px solid var(--zhimesh-border);
      border-radius: 16px;
      background: var(--zhimesh-surface);
      box-shadow: var(--zhimesh-shadow-light);
    }

    &-top {
      padding: 0 0 24px;
      text-align: left;

      &-logo img {
        width: 34px;
        height: 34px;
        display: block;
      }

      h2 {
        margin: 16px 0 4px;
        color: var(--zhimesh-text);
        font-size: 20px;
        font-weight: 600;
        line-height: 1.35;
        letter-spacing: -0.02em;
      }

      p {
        margin: 0;
        color: var(--zhimesh-text-3);
        font-size: 13px;
      }
    }

    .submit-item {
      margin-top: 4px;
      margin-bottom: 12px;
    }

    .login-footer-row {
      display: flex;
      justify-content: flex-end;
    }

    .user-workspace-link {
      display: inline-flex;
      align-items: center;
      gap: 5px;
      color: var(--zhimesh-text-2);
      font-size: 13px;
      font-weight: 500;
      text-decoration: none;
      text-underline-offset: 4px;
      transition: color 0.15s ease;

      &:hover {
        color: var(--zhimesh-text);
        text-decoration: underline;
      }
    }

    .captcha-row {
      display: flex;
      width: 100%;
      align-items: center;
      gap: 10px;
    }

    .captcha-refresh {
      flex: 0 0 128px;
      height: 40px;
      padding: 0;
      overflow: hidden;
      border: 1px solid var(--zhimesh-border);
      border-radius: 8px;
      background: var(--zhimesh-surface);
      cursor: pointer;

      img {
        display: block;
        width: 100%;
        height: 100%;
        object-fit: fill;
      }
    }
  }

  .login-theme-toggle {
    position: absolute;
    top: 20px;
    right: 24px;
    display: inline-flex;
    width: 34px;
    height: 34px;
    align-items: center;
    justify-content: center;
    border: 1px solid var(--zhimesh-border);
    border-radius: 8px;
    color: var(--zhimesh-text-2);
    background: var(--zhimesh-surface);
    cursor: pointer;
    transition: color 0.15s ease, border-color 0.15s ease, background-color 0.15s ease;

    &:hover {
      color: var(--zhimesh-text);
      border-color: var(--zhimesh-border-strong);
      background: var(--zhimesh-hover);
    }
  }

  .context-network {
    display: grid;
    margin-top: 34px;
    gap: 14px;
    padding-top: 28px;
    border-top: 1px solid var(--zhimesh-border);
  }

  .context-node {
    display: flex;
    align-items: center;
    gap: 13px;
  }

  .context-node > span {
    display: grid;
    width: 34px;
    height: 34px;
    flex: none;
    place-items: center;
    border: 1px solid var(--zhimesh-border);
    border-radius: 8px;
    color: var(--zhimesh-text);
    background: var(--zhimesh-surface);
  }

  .context-node strong,
  .context-node small {
    display: block;
  }

  .context-node strong {
    color: var(--zhimesh-text);
    font-size: 13.5px;
    font-weight: 500;
    line-height: 1.35;
  }

  .context-node small {
    margin-top: 2px;
    color: var(--zhimesh-text-3);
    font-size: 12px;
  }

  @media (max-width: 860px) {
    .view-account {
      flex-direction: column;

      &-context {
        width: 100%;
        padding: 28px 24px 24px;
        border-right: 0;
        border-bottom: 1px solid var(--zhimesh-border);

        h1 {
          font-size: 22px;
        }

        > p {
          margin-top: 8px;
        }
      }

      &-stage {
        padding: 24px 16px 32px;
      }

      &-container {
        padding: 28px 24px 22px;
      }
    }

    .context-brand {
      margin-bottom: 16px !important;
    }

    .context-network {
      display: none;
    }

    .login-theme-toggle {
      top: 16px;
      right: 16px;
    }
  }
</style>
