<template>
  <div>
    <header class="zhimesh-page-head">
      <div>
        <h1>{{ t('route.quotaConfig') }}</h1>
        <p>{{ t('layout.pageDesc.quotaConfig') }}</p>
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
          <TokenSetting v-if="type === 1" :quota="tokenQuota" @reload-config="reloadConfig" />
          <RequestSetting v-if="type === 2" :quota="requestQuota" @reload-config="reloadConfig" />
          <ImageGenerateSetting
            v-if="type === 3"
            :quota="imageGenerateQuota"
            @reload-config="reloadConfig"
          />
          <KnowledgeBaseSetting v-if="type === 4" :quota="qaQuota" @reload-config="reloadConfig" />
        </n-card>
      </n-grid-item>
    </n-grid>
  </div>
</template>

<script lang="ts" setup>
  import { ref, onMounted, reactive, computed } from 'vue'
  import TokenSetting from './TokenSetting.vue'
  import ImageGenerateSetting from './ImageGenerateSetting.vue'
  import RequestSetting from './RequestSetting.vue'
  import KnowledgeBaseSetting from './KnowledgeBaseSetting.vue'
  import api from '@/api/sysConfig.js'
  import { QuotaConfig } from '/#/sysConfig'
  import { t } from '@/locales'

  const typeTabList = computed(() => [
    {
      name: t('system.tokenQuota'),
      desc: t('system.tokenQuotaDesc'),
      key: 1,
    },
    {
      name: t('system.requestQuota'),
      desc: t('system.requestQuotaDesc'),
      key: 2,
    },
    {
      name: t('system.imageQuota'),
      desc: t('system.imageQuotaDesc'),
      key: 3,
    },
    {
      name: t('system.chatQuota'),
      desc: t('system.chatQuotaDesc'),
      key: 4,
    },
  ])

  const type = ref(1)
  const typeTitle = computed(
    () => typeTabList.value.find((item) => item.key === type.value)?.name || ''
  )
  const tokenQuota = ref<QuotaConfig>({
    daily: 0,
    monthly: 0,
  })
  const imageGenerateQuota = reactive({
    daily: 0,
    monthly: 0,
  })
  const requestQuota = reactive({
    daily: 0,
    monthly: 0,
  })
  const qaQuota = reactive({
    daily: 0,
    monthly: 0,
  })

  function switchType(e) {
    type.value = e.key
  }

  async function reloadConfig() {
    const resp = await api.search({ keyword: 'quota_by' }, 1, 100)
    const records = resp?.records || resp?.data?.records || resp?.data || []
    records.forEach((element) => {
      const val = parseInt(element.value)
      if (Number.isNaN(val)) return
      if (element.name === 'quota_by_token_daily') {
        tokenQuota.value.daily = val
      } else if (element.name === 'quota_by_token_monthly') {
        tokenQuota.value.monthly = val
      } else if (element.name === 'quota_by_request_daily') {
        requestQuota.daily = val
      } else if (element.name === 'quota_by_request_monthly') {
        requestQuota.monthly = val
      } else if (element.name === 'quota_by_image_daily') {
        imageGenerateQuota.daily = val
      } else if (element.name === 'quota_by_image_monthly') {
        imageGenerateQuota.monthly = val
      } else if (element.name === 'quota_by_qa_ask_daily') {
        qaQuota.daily = val
      } else if (element.name === 'quota_by_qa_item_monthly') {
        qaQuota.monthly = val
      }
    })
  }

  onMounted(() => {
    void reloadConfig()
  })
</script>
