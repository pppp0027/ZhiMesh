<template>
  <div>
    <header class="zhimesh-page-head">
      <div>
        <h1>{{ t('route.storageConfig') }}</h1>
        <p>{{ t('layout.pageDesc.storageConfig') }}</p>
      </div>
    </header>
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
            <template #header>
              <span class="storage-option-head">
                <span>{{ item.name }}</span>
                <n-tag
                  v-if="selectedStorageLocation === item.key"
                  size="small"
                  type="success"
                  :bordered="false"
                >
                  {{ t('system.storageActive') }}
                </n-tag>
              </span>
            </template>
            <template #description>{{ item.desc }}</template>
          </n-thing>
        </n-card>
      </n-grid-item>
      <n-grid-item span="1 m:18">
        <n-card :bordered="false" size="small" :title="typeTitle" class="proCard">
          <template #header-extra>
            <n-tag
              v-if="selectedStorageLocation === type"
              size="small"
              type="success"
              :bordered="false"
            >
              {{ t('system.storageActive') }}
            </n-tag>
          </template>
          <LocalConfig v-if="type === 1" @reload="loadData" />
          <AliyunOssConfig v-if="type === 2" @reload="loadData" />
        </n-card>
      </n-grid-item>
    </n-grid>
  </div>
</template>

<style lang="less" scoped>
  .storage-option-head {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
</style>

<script lang="ts" setup>
  import { onMounted, ref, computed } from 'vue'
  import LocalConfig from './LocalConfig.vue'
  import AliyunOssConfig from './AliyunOssConfig.vue'
  import api from '@/api/sysConfig.js'
  import { t } from '@/locales'

  const typeTabList = computed(() => [
    {
      name: t('system.localStorage'),
      desc: t('system.localStorageDesc'),
      key: 1,
    },
    {
      name: t('system.aliyunOss'),
      desc: t('system.aliyunOssDesc'),
      key: 2,
    },
  ])

  const selectedStorageLocation = ref<number>(1)
  const type = ref<number>(1)
  const typeTitle = computed(
    () => typeTabList.value.find((item) => item.key === type.value)?.name || ''
  )

  function switchType(e) {
    type.value = e.key
  }

  async function loadData() {
    const { data: records } = await api.search({ names: ['storage_location'] }, 1, 10)
    if (!records || records.length === 0) return
    selectedStorageLocation.value = parseInt(records[0].value)
  }

  onMounted(() => {
    void loadData()
  })
</script>
