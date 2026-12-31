<script lang="ts" setup>
import { NButton } from 'naive-ui'
import { useRouter } from 'vue-router'
import { SvgIcon } from '@/components/common'

const router = useRouter()

function goHome() {
  router.push('/')
}
</script>

<template>
  <div class="exception-page">
    <div class="exception-panel">
      <span class="exception-code">404</span>
      <h1>页面未找到</h1>
      <p>你访问的页面可能已移动、删除或链接有误，请返回工作台继续操作。</p>
      <NButton type="primary" size="large" @click="goHome">
        <template #icon>
          <SvgIcon icon="ri:arrow-left-line" />
        </template>
        返回首页
      </NButton>
    </div>
  </div>
</template>

<style scoped>
.exception-page {
  display: flex;
  height: 100%;
  padding: 24px;
  align-items: center;
  justify-content: center;
  background: var(--zhimesh-page-bg);
}

.exception-panel {
  display: flex;
  max-width: 400px;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.exception-code {
  color: var(--zhimesh-primary);
  font-family: var(--zhimesh-font-mono);
  font-size: 52px;
  font-weight: 600;
  line-height: 1;
  letter-spacing: -0.04em;
}

.exception-panel h1 {
  margin: 16px 0 8px;
  color: var(--zhimesh-text);
  font-size: 20px;
  font-weight: 600;
  letter-spacing: -0.015em;
}

.exception-panel p {
  margin: 0 0 24px;
  color: var(--zhimesh-text-2);
  font-size: 14px;
  line-height: 1.65;
}
</style>
