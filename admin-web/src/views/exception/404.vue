<template>
  <div class="exception-stage">
    <div class="exception-card">
      <div class="exception-code">404</div>
      <h1>{{ t('exception.notFound') }}</h1>
      <p>请求的控制台页面不存在或已迁移，请通过左侧菜单或返回首页继续操作。</p>
      <n-button type="primary" @click="goHome">{{ t('common.backToHome') }}</n-button>
    </div>
  </div>
</template>

<script lang="ts" setup>
  import { useRouter } from 'vue-router'
  import { t } from '@/locales'
  const router = useRouter()
  function goHome() {
    router.push('/')
  }
</script>

<style lang="less" scoped>
  .exception-stage {
    display: flex;
    min-height: calc(100vh - 140px);
    align-items: center;
    justify-content: center;
    padding: 32px 16px;
  }

  .exception-card {
    max-width: 420px;
    padding: 40px 36px;
    border: 1px solid var(--zhimesh-border);
    border-radius: 16px;
    background: var(--zhimesh-surface);
    text-align: center;
  }

  .exception-code {
    color: var(--zhimesh-text-3);
    font-family: var(--zhimesh-mono);
    font-size: 40px;
    font-weight: 600;
    letter-spacing: -0.04em;
    line-height: 1.1;
  }

  h1 {
    margin: 14px 0 8px;
    color: var(--zhimesh-text);
    font-size: 18px;
    font-weight: 600;
  }

  p {
    margin: 0 0 24px;
    color: var(--zhimesh-text-2);
    font-size: 13.5px;
    line-height: 1.65;
  }
</style>
