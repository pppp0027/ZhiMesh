import '@fontsource/inter/400.css'
import '@fontsource/inter/500.css'
import '@fontsource/inter/600.css'
import '@fontsource/jetbrains-mono/400.css'
import '@fontsource/jetbrains-mono/500.css'
import '@fontsource/jetbrains-mono/600.css'
import './styles/tailwind.css'
import './styles/index.less'
import { createApp } from 'vue'
import { setupNaiveDiscreteApi, setupNaive, setupDirectives } from '@/plugins'
import App from './App.vue'
import router, { setupRouter } from './router'
import { setupStore } from './store'
import { setupI18n } from './locales'

async function bootstrap() {
  const app = createApp(App)

  // 挂载状态管理
  setupStore(app)

  // 注册全局常用的 naive-ui 组件
  setupNaive(app)

  // 挂载 naive-ui 脱离上下文的 Api
  setupNaiveDiscreteApi()

  // 注册全局自定义指令，如：v-permission权限指令
  setupDirectives(app)

  // 挂载国际化
  setupI18n(app)

  // 挂载路由
  setupRouter(app)

  // 路由准备就绪后挂载 APP 实例
  await router.isReady()

  // https://www.naiveui.com/en-US/os-theme/docs/style-conflict#About-Tailwind's-Preflight-Style-Override
  const meta = document.createElement('meta')
  meta.name = 'naive-ui-style'
  document.head.appendChild(meta)

  app.mount('#app', true)
}

void bootstrap()
