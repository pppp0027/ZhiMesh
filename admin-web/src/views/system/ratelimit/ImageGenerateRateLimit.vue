<template>
  <div class="ratelimit-form-wrap">
    <n-form ref="formRef" :model="formValue" :rules="rules" label-placement="top">
      <n-form-item :label="t('system.imageGenerateCount')" path="times">
        <n-input-number v-model:value="formValue.times" :min="0" class="w-full" />
      </n-form-item>

      <n-form-item :label="t('system.timeWindowMinutes')" path="minutes">
        <n-input-number v-model:value="formValue.minutes" :min="0" class="w-full" />
      </n-form-item>

      <n-button type="primary" :loading="saving" @click="formSubmit">
        {{ t('system.updateImageRateLimit') }}
      </n-button>
    </n-form>
  </div>
</template>

<script lang="ts" setup>
  import { reactive, watch, ref } from 'vue'
  import { useMessage } from 'naive-ui'
  import { RateLimitConfig } from '/#/sysConfig'
  import api from '@/api/sysConfig.js'
  import { t } from '@/locales'

  const rules = {}
  interface Props {
    ratelimit: RateLimitConfig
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
    times: 0,
    minutes: 0,
  })

  watch(
    () => [props.ratelimit.times, props.ratelimit.minutes],
    ([times, minutes]) => {
      formValue.times = times
      formValue.minutes = minutes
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
        await api.edit({
          name: 'request_image_rate_limit',
          value: JSON.stringify({ times: formValue.times, minutes: formValue.minutes }),
        })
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
  .ratelimit-form-wrap {
    max-width: 440px;
  }
</style>
