<template>
  <div class="quota-form-wrap">
    <n-form ref="formRef" :model="formValue" :rules="rules" label-placement="top">
      <n-form-item :label="t('system.dailyMaxQuestions')" path="daily">
        <n-input-number v-model:value="formValue.daily" :min="0" class="w-full" />
      </n-form-item>

      <n-form-item :label="t('system.monthlyMaxQuestions')" path="monthly">
        <n-input-number v-model:value="formValue.monthly" :min="0" class="w-full" />
      </n-form-item>

      <n-button type="primary" :loading="saving" @click="formSubmit">
        {{ t('system.updateQuestionLimit') }}
      </n-button>
    </n-form>
  </div>
</template>

<script lang="ts" setup>
  import { reactive, watch, ref } from 'vue'
  import { useMessage } from 'naive-ui'
  import { QuotaConfig } from '/#/sysConfig'
  import api from '@/api/sysConfig.js'
  import { t } from '@/locales'

  const rules = {}
  interface Props {
    quota: QuotaConfig
  }
  interface Emit {
    (e: 'reloadConfig'): void
  }
  const props = defineProps<Props>()
  const emit = defineEmits<Emit>()
  const formRef: any = ref(null)
  const saving = ref(false)
  const message = useMessage()
  const formValue = reactive({
    daily: 0,
    monthly: 0,
  })

  watch(
    () => [props.quota.daily, props.quota.monthly],
    ([daily, monthly]) => {
      formValue.daily = daily
      formValue.monthly = monthly
    },
    { immediate: true }
  )

  function formSubmit() {
    if (saving.value) return
    formRef.value.validate(async (errors) => {
      if (errors) {
        message.error(t('common.fillCompleteInfo'))
        return
      }
      saving.value = true
      try {
        await api.edit({ name: 'quota_by_qa_ask_daily', value: formValue.daily })
        await api.edit({ name: 'quota_by_qa_item_monthly', value: formValue.monthly })
        emit('reloadConfig')
        message.success(t('common.updateSuccess'))
      } catch {
        message.error(t('common.updateFailed'))
      } finally {
        saving.value = false
      }
    })
  }
</script>

<style lang="less" scoped>
  .quota-form-wrap {
    max-width: 440px;
  }
</style>
