import { t } from '@/locales'

export function getDefaultModelPlatforms(): Array<{ label: string; value: string | number }> {
  return []
}

export function getModelTypes() {
  return [
    {
      label: t('constants.chat'),
      value: 'chat',
    },
    {
      label: t('constants.embedding'),
      value: 'embedding',
    },
    {
      label: t('constants.rerank'),
      value: 'rerank',
    },
    {
      label: t('constants.imageGen'),
      value: 'image_gen',
    },
  ]
}

export function getModelInputModalities() {
  return [
    {
      label: t('constants.text'),
      value: 'text',
    },
    {
      label: t('constants.image'),
      value: 'image',
    },
  ]
}

export function getModelStructuredOutputs() {
  return [
    {
      label: 'JSON Object',
      value: 'json_object',
    },
    {
      label: 'JSON Schema',
      value: 'json_schema',
    },
  ]
}

export function getThinkingModes() {
  return [
    {
      label: t('model.thinkingModeNone'),
      value: 'NONE',
    },
    {
      label: t('model.thinkingModeOptional'),
      value: 'OPTIONAL',
    },
    {
      label: t('model.thinkingModeAlwaysOn'),
      value: 'ALWAYS_ON',
    },
  ]
}

export function getActiveReasoningEfforts() {
  return [
    {
      label: t('model.effortLow'),
      value: 'low',
    },
    {
      label: t('model.effortMedium'),
      value: 'medium',
    },
    {
      label: t('model.effortHigh'),
      value: 'high',
    },
  ]
}

export function getMcpTransportType() {
  return [
    {
      label: t('constants.sse'),
      value: 'sse',
    },
    {
      label: t('constants.streamableHttp'),
      value: 'streamable_http',
    },
    {
      label: t('constants.stdio'),
      value: 'stdio',
    },
  ]
}

export function getMcpInstallType() {
  return [
    {
      label: t('constants.docker'),
      value: 'docker',
    },
    {
      label: t('constants.local'),
      value: 'local',
    },
    {
      label: t('constants.remote'),
      value: 'remote',
    },
    {
      label: t('constants.wasm'),
      value: 'wasm',
    },
  ]
}

export function getYesNo() {
  return [
    {
      label: t('constants.yes'),
      value: true,
    },
    {
      label: t('constants.no'),
      value: false,
    },
  ]
}
