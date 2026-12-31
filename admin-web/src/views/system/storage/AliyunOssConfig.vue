<template>
  <div class="oss-config-panel">
    <n-form
      ref="formRef"
      :model="formValue"
      :rules="rules"
      label-placement="top"
      class="oss-config-form"
    >
      <n-form-item :label="t('system.accessKeyId')" path="access_key_id">
        <n-input
          v-model:value="formValue.access_key_id"
          :input-props="{ autocomplete: 'off' }"
        />
      </n-form-item>

      <n-form-item :label="t('system.accessKeySecret')" path="access_key_secret">
        <n-input
          v-model:value="formValue.access_key_secret"
          type="password"
          show-password-on="click"
          :input-props="{ autocomplete: 'new-password' }"
        />
      </n-form-item>

      <n-form-item :label="t('system.bucketName')" path="bucket_name">
        <n-input v-model:value="formValue.bucket_name" />
      </n-form-item>

      <n-form-item :label="t('system.endpoint')" path="endpoint">
        <n-input v-model:value="formValue.endpoint" />
      </n-form-item>

      <div class="oss-config-actions">
        <n-button type="primary" :loading="saving" :disabled="activating" @click="formSubmit">
          {{ t('system.saveOssConfig') }}
        </n-button>
        <n-button :loading="activating" :disabled="saving" @click="activeSetting">
          {{ t('system.useThisStorage') }}
        </n-button>
      </div>
    </n-form>
  </div>
</template>

<script lang="ts" setup>
  import { onMounted, ref } from 'vue'
  import { useMessage } from 'naive-ui'
  import { AliyunOssConfig } from '/#/sysConfig'
  import api from '@/api/sysConfig.js'
  import { t } from '@/locales'

  interface Emit {
    (e: 'reload'): void
  }
  const emit = defineEmits<Emit>()
  const saving = ref(false)
  const activating = ref(false)
  const rules = {}
  const formRef: any = ref(null)
  const message = useMessage()
  const formValue = ref<AliyunOssConfig>({
    access_key_id: '',
    access_key_secret: '',
    bucket_name: '',
    endpoint: '',
  })

  async function loadData() {
    try {
      const { data: records } = await api.search({ keyword: 'storage_location_ali_oss' }, 1, 10)
      ;(records || []).forEach((element) => {
        if (element.name === 'storage_location_ali_oss' && element.value) {
          formValue.value = JSON.parse(element.value)
        }
      })
    } catch {
      // Keep default empty state if OSS config has not been initialized yet.
    }
  }

  function formSubmit() {
    if (saving.value) return
    formRef.value.validate(async (errors) => {
      if (errors) {
        message.error(t('common.fillCompleteInfo'))
        return
      }
      saving.value = true
      try {
        await api.edit({ name: 'storage_location_ali_oss', value: JSON.stringify(formValue.value) })
        await loadData()
        message.success(t('common.updateSuccess'))
      } catch {
        message.error(t('common.updateFailed'))
      } finally {
        saving.value = false
      }
    })
  }

  function activeSetting() {
    if (activating.value) return
    formRef.value.validate(async (errors) => {
      if (errors) {
        message.error(t('system.settingFailed'))
        return
      }
      activating.value = true
      try {
        await api.edit({ name: 'storage_location', value: '2' })
        message.success(t('system.aliyunOssSuccess'))
        emit('reload')
      } catch {
        message.error(t('system.settingFailed'))
      } finally {
        activating.value = false
      }
    })
  }

  onMounted(() => {
    void loadData()
  })
</script>

<style lang="less" scoped>
  .oss-config-panel {
    max-width: 520px;
  }

  .oss-config-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    margin-top: 8px;
  }
</style>
