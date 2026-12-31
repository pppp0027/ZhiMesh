<script setup lang='ts'>
import { onMounted, onUnmounted, ref } from 'vue'
import { NButton, NResult } from 'naive-ui'
import { useRoute, useRouter } from 'vue-router'

const router = useRouter()
const route = useRoute()
const activeUserSuccess = ref<boolean>(true)
const activeUserMsg = ref<string>('')
const countdown = ref<number>(5)

const active = route.query.active as string
if (active === 'success') {
  activeUserSuccess.value = true
  activeUserMsg.value = (route.query.msg as string) || '账号已激活'
} else if (active === 'fail') {
  activeUserSuccess.value = false
  const failMsg = route.query.msg as string
  activeUserMsg.value = failMsg || '激活失败，请重试'
}

let intervalId: ReturnType<typeof setInterval> | undefined

function goHome() {
  if (intervalId) {
    clearInterval(intervalId)
    intervalId = undefined
  }
  router.push('/').catch(error => console.error('activation redirect failed', error))
}

onMounted(() => {
  intervalId = setInterval(() => {
    if (countdown.value < 1)
      goHome()
    else
      countdown.value--
  }, 1000)
})

onUnmounted(() => {
  if (intervalId)
    clearInterval(intervalId)
  intervalId = undefined
})
</script>

<template>
  <div class="active-page">
    <div class="active-card">
      <NResult
        :status="activeUserSuccess ? 'success' : 'error'"
        :title="activeUserSuccess ? '激活成功' : '激活失败'"
        :description="`${activeUserMsg}（${countdown} 秒后自动跳转）`"
      >
        <template #footer>
          <NButton type="primary" @click="goHome">
            返回首页
          </NButton>
        </template>
      </NResult>
    </div>
  </div>
</template>

<style scoped>
.active-page {
  display: flex;
  min-height: 100%;
  padding: 24px;
  align-items: center;
  justify-content: center;
  background: var(--zhimesh-page-bg);
}

.active-card {
  width: min(440px, 100%);
  padding: 36px 28px;
  border: 1px solid var(--zhimesh-border);
  border-radius: var(--zhimesh-radius-lg);
  background: var(--zhimesh-surface);
}
</style>
