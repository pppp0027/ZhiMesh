<template>
  <div class="flex flex-col justify-center page-container">
    <div class="text-center">
      <img src="~@/assets/images/exception/500.svg" alt="" />
    </div>
    <div class="text-center">
      <h1 class="text-base text-gray-500">{{ t('exception.serverError') }}</h1>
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
  .page-container {
    width: 100%;
    border: 1px solid var(--zhimesh-border);
    border-radius: 10px;
    background: var(--zhimesh-surface);
    padding: 50px 0;
    height: 100vh;

    .text-center {
      h1 {
        color: var(--zhimesh-text);
        padding: 20px 0;
      }
    }

    img {
      width: min(320px, 80vw);
      margin: 0 auto;
    }
  }
</style>
