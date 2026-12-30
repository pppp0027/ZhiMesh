<template>
  <div class="view-account">
    <section class="view-account-context" aria-label="ZhiMesh 能力说明">
      <div class="context-brand">
        <img :src="websiteConfig.logo" alt="ZhiMesh logo" />
        <div><strong>ZhiMesh</strong><span>管理控制台</span></div>
      </div>
      <h1>模型、知识与工具，从这里接入。</h1>
      <p>在一处配置权限、用量与运行状态。</p>

      <div class="context-network" aria-label="管理范围">
        <div class="context-node">
          <span><n-icon><HardwareChipOutline /></n-icon></span>
          <div><strong>模型能力</strong><small>平台、模型与额度</small></div>
        </div>
        <i aria-hidden="true"></i>
        <div class="context-node">
          <span><n-icon><LibraryOutline /></n-icon></span>
          <div><strong>知识资源</strong><small>知识库与可追溯内容</small></div>
        </div>
        <i aria-hidden="true"></i>
        <div class="context-node">
          <span><n-icon><ExtensionPuzzleOutline /></n-icon></span>
          <div><strong>执行工具</strong><small>工作流与 MCP 服务</small></div>
        </div>
        <i aria-hidden="true"></i>
        <div class="context-node">
          <span><n-icon><ShieldCheckmarkOutline /></n-icon></span>
          <div><strong>运行治理</strong><small>用户、配额与系统状态</small></div>
        </div>
      </div>
    </section>
    <div class="view-account-container">
      <div class="view-account-top">
        <div class="view-account-top-logo">
          <img :src="websiteConfig.loginImage" alt="ZhiMesh logo" />
        </div>
        <h2>登录控制台</h2>
        <p>使用管理员账号继续</p>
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
      <n-icon size="18" color="var(--zhimesh-muted)">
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
      <n-icon size="18" color="var(--zhimesh-muted)">
                  <LockClosedOutline />
                </n-icon>
              </template>
            </n-input>
          </n-form-item>
          <n-form-item v-if="loginCaptchaId" :label="t('login.captchaLabel')">
            <n-input
              v-model:value="loginCaptchaCode"
              style="flex: 1; height: 40px"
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
          </n-form-item>
          <!-- <n-form-item class="default-color">
            <div class="flex justify-between">
              <div class="flex-initial">
                <n-checkbox v-model:checked="autoLogin">自动登录</n-checkbox>
              </div>
              <div class="flex-initial order-last">
                <a href="javascript:">忘记密码</a>
              </div>
            </div>
          </n-form-item> -->
          <n-form-item>
            <n-button type="primary" attr-type="submit" size="large" :loading="loading" block>
              {{ t('login.title') }}
            </n-button>
          </n-form-item>
          <n-form-item class="default-color">
            <div class="flex-initial" style="margin-left: auto">
              <a class="user-workspace-link" href="/" target="_blank" rel="noopener noreferrer">{{
                t('login.goToSite')
              }}</a>
            </div>
          </n-form-item>
        </n-form>
      </div>
    </div>
  </div>
</template>

<script lang="ts" setup>
  import { reactive, ref } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import { useUserStore } from '@/store/modules/user'
  import { useMessage } from 'naive-ui'
  import { t } from '@/locales'
  import {
    ExtensionPuzzleOutline,
    HardwareChipOutline,
    LibraryOutline,
    LockClosedOutline,
    PersonOutline,
    ShieldCheckmarkOutline,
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
  // const autoLogin = ref(false);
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
            // 显示验证码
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
    background: var(--zhimesh-bg-admin);

    /* 左侧深蓝灰品牌栏（与管理端侧边栏同色 #16222e） */
    &-context {
      display: flex;
      width: min(460px, 40vw);
      flex: none;
      flex-direction: column;
      justify-content: center;
      padding: 48px 52px;
      color: #e8eef4;
      background: var(--zhimesh-admin-side);

      .context-brand {
        display: flex;
        margin-bottom: 34px;
        align-items: center;
        gap: 12px;

        img {
          width: 34px;
          height: 34px;
        }

        strong,
        span {
          display: block;
        }

        strong {
          font-size: 16px;
          font-weight: 600;
          letter-spacing: -0.01em;
        }

        span {
          margin-top: 2px;
          color: #6d8093;
          font-size: 11.5px;
        }
      }

      h1 {
        margin: 0;
        max-width: 12ch;
        font-size: clamp(26px, 2.6vw, 32px);
        font-weight: 600;
        letter-spacing: -0.02em;
        line-height: 1.35;
      }

      > p {
        max-width: 31ch;
        margin: 12px 0 0;
        color: #9fb0c0;
        font-size: 14px;
        line-height: 1.7;
      }
    }

    &-container {
      z-index: 1;
      flex: none;
      align-self: center;
      box-sizing: border-box;
      width: min(400px, calc(100% - 48px));
      padding: 36px 36px 24px;
      min-width: 0;
      margin: 32px auto;
      border: 1px solid var(--zhimesh-border);
      border-radius: 14px;
      background: var(--zhimesh-surface);
      box-shadow: none;
    }

    &-top {
      padding: 0 0 24px;
      text-align: left;

      &-logo img {
        width: 36px;
        height: 36px;
      }

      h2 {
        margin: 14px 0 4px;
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

      &-desc {
        font-size: 14px;
        color: var(--zhimesh-muted);
        letter-spacing: 0.02em;
      }
    }

    &-other {
      width: 100%;
    }

    .default-color {
      color: var(--zhimesh-muted);

      .ant-checkbox-wrapper {
        color: var(--zhimesh-muted);
      }
    }

    .user-workspace-link {
      color: var(--zhimesh-primary);
      font-size: 14px;
      font-weight: 500;
      text-decoration: none;
      text-underline-offset: 4px;
      transition: color 0.15s ease, text-decoration-color 0.15s ease;

      &:hover {
        color: var(--zhimesh-accent);
        text-decoration: underline;
      }
    }

    .captcha-refresh {
      flex: 0 0 132px;
      height: 40px;
      margin-left: 10px;
      padding: 0;
      overflow: hidden;
      border: 1px solid var(--zhimesh-border);
      border-radius: 6px;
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

  .context-network {
    display: grid;
    margin-top: 38px;
    grid-template-columns: 1fr;
  }

  .context-node {
    display: flex;
    align-items: center;
    gap: 13px;
  }

  .context-node > span {
    display: grid;
    width: 36px;
    height: 36px;
    flex: none;
    place-items: center;
    border: 1px solid rgba(255, 255, 255, 0.1);
    border-radius: 9px;
    color: #9fc0dd;
    background: rgba(47, 93, 138, 0.35);
  }

  .context-node strong,
  .context-node small {
    display: block;
  }

  .context-node strong {
    color: #dbe5ee;
    font-size: 14px;
    font-weight: 500;
  }

  .context-node small {
    margin-top: 2px;
    color: #6d8093;
    font-size: 12px;
  }

  .context-network > i {
    position: relative;
    width: 1px;
    height: 18px;
    margin-left: 19px;
    overflow: hidden;
    background: rgba(255, 255, 255, 0.1);
  }

  .context-network > i::after {
    position: absolute;
    inset: 0;
    background: #2f5d8a;
    content: '';
    transform: scaleY(1);
    transform-origin: center top;
  }

  @media (prefers-reduced-motion: no-preference) {
    .context-network > i::after {
      animation: login-network-connect 420ms cubic-bezier(0.16, 1, 0.3, 1) both;
    }

    .context-network > i:nth-of-type(2)::after { animation-delay: 170ms; }
    .context-network > i:nth-of-type(3)::after { animation-delay: 340ms; }

    .context-node > span {
      animation: login-network-node 320ms cubic-bezier(0.16, 1, 0.3, 1) both;
    }

    .context-node:nth-of-type(2) > span { animation-delay: 140ms; }
    .context-node:nth-of-type(3) > span { animation-delay: 300ms; }
    .context-node:nth-of-type(4) > span { animation-delay: 460ms; }

    .view-account-container {
      animation: login-panel-enter 480ms cubic-bezier(0.16, 1, 0.3, 1) both;
    }
  }

  @keyframes login-network-connect {
    from { opacity: 0.35; transform: scaleY(0); }
    to { opacity: 1; transform: scaleY(1); }
  }

  @keyframes login-network-node {
    from { opacity: 0.35; clip-path: inset(0 100% 0 0); }
    to { opacity: 1; clip-path: inset(0 0 0 0); }
  }

  @keyframes login-panel-enter {
    from { opacity: 0; transform: translate3d(12px, 0, 0); }
    to { opacity: 1; transform: translate3d(0, 0, 0); }
  }

  @media (min-width: 768px) {
    .page-account-container {
      padding: 32px 0 24px 0;
    }
  }

  @media (max-width: 820px) {
    .view-account {
      flex-direction: column;

      &-context {
        width: 100%;
        padding: 28px 24px 24px;

        h1 {
          max-width: 18ch;
          font-size: 24px;
        }

        > p {
          margin-top: 8px;
        }
      }

      &-container {
        width: calc(100% - 32px);
        margin: 24px auto;
        padding: 28px 24px 20px;
      }
    }

    .context-brand {
      margin-bottom: 18px !important;
    }

    .context-network {
      display: none;
    }
  }
</style>
