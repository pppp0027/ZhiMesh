<template>
  <div>
    <header class="zhimesh-page-head">
      <div>
        <h1>{{ t('route.rateLimit') }}</h1>
        <p>{{ t('layout.pageDesc.rateLimit') }}</p>
      </div>
    </header>
    <n-alert class="system-tip" :title="t('common.tip')" type="info" :bordered="true" closable>
      {{ t('system.configEffectTip') }}
    </n-alert>
    <n-grid cols="1 m:24" responsive="screen" :x-gap="16" :y-gap="16">
      <n-grid-item span="1 m:6">
        <n-card :bordered="false" size="small" class="proCard">
          <n-thing
            class="thing-cell"
            v-for="item in typeTabList"
            :key="item.key"
            :class="{ 'thing-cell-on': type === item.key }"
            @click="switchType(item)"
          >
            <template #header>{{ item.name }}</template>
            <template #description>{{ item.desc }}</template>
          </n-thing>
        </n-card>
      </n-grid-item>
      <n-grid-item span="1 m:18">
        <n-card :bordered="false" size="small" :title="typeTitle" class="proCard">
          <TextRequestRateLimit
            v-if="type === 1"
            :ratelimit="textConfig"
            @reload-config="reloadConfig"
          />
          <ImageGenerateRateLimit
            v-if="type === 2"
            :ratelimit="imageConfig"
            @reload-config="reloadConfig"
          />
        </n-card>
      </n-grid-item>
    </n-grid>
  </div>
</template>

<script lang="ts" setup>
  import { ref, onMounted, reactive, computed } from 'vue'
  import TextRequestRateLimit from './TextRequestRateLimit.vue'
  import ImageGenerateRateLimit from './ImageGenerateRateLimit.vue'
  import api from '@/api/sysConfig.js'
  import { t } from '@/locales'

  const typeTabList = computed(() => [
    {
      name: t('system.textRequest'),
      desc: t('system.textRequestDesc'),
      key: 1,
    },
    {
      name: t('system.imageGenerate'),
      desc: t('system.imageGenerateDesc'),
      key: 2,
    },
  ])

  const type = ref(1)
  const typeTitle = computed(
    () => typeTabList.value.find((item) => item.key === type.value)?.name || ''
  )
  const textConfig = reactive({
    times: 0,
    minutes: 0,
  })
  const imageConfig = reactive({
    times: 0,
    minutes: 0,
  })

  function switchType(e) {
    type.value = e.key
  }

  async function reloadConfig() {
    const resp = await api.search({ keyword: 'rate_limit' }, 1, 100)
    const records = resp?.records || resp?.data?.records || resp?.data || []
    records.forEach((element) => {
      if (!element.value) return
      if (element.name === 'request_text_rate_limit') {
        const jsonVal = JSON.parse(element.value)
        textConfig.times = jsonVal.times
        textConfig.minutes = jsonVal.minutes
      } else if (element.name === 'request_image_rate_limit') {
        const jsonVal = JSON.parse(element.value)
        imageConfig.times = jsonVal.times
        imageConfig.minutes = jsonVal.minutes
      }
    })
  }

  onMounted(() => {
    void reloadConfig()
  })
</script>
