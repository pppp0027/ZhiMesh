import { BasicColumn } from '@/components/Table'
import { useI18n } from '@/locales'
import { h } from 'vue'
import { renderStatusTag } from '@/utils'
import type { ModelPlatformConfig } from '/#/aiModel'

export interface AiPlatformData {
  id: string | number
  name: string
  title: string
  baseUrl: string
  hasApiKey?: boolean
  apiKeyMasked?: string
  isEnable: boolean
  isProxyEnable: boolean
  config?: ModelPlatformConfig
  remark?: string
  createTime: string
  updateTime: string
}

export function getColumns(): BasicColumn<AiPlatformData>[] {
  const { t } = useI18n()
  return [
    {
      title: t('model.platformColumn'),
      key: 'platform',
      width: 200,
      render(row) {
        return h('div', { class: 'model-cell has-logo' }, [
          h(
            'span',
            { class: 'model-logo', 'aria-hidden': 'true' },
            (row.title || row.name || '?').trim().charAt(0).toUpperCase()
          ),
          h('div', { class: 'model-copy' }, [
            h('strong', row.title || row.name),
            h('small', row.name),
          ]),
        ])
      },
    },
    {
      title: t('columns.baseUrl'),
      key: 'baseUrl',
    },
    {
      title: t('model.credentialStatusColumn'),
      key: 'credentialStatus',
      width: 170,
      render(row) {
        if (row.hasApiKey) {
          return renderStatusTag(row.apiKeyMasked || t('constants.configured'), 'success')
        }
        return renderStatusTag(t('constants.notConfigured'), 'warning')
      },
    },
    {
      title: t('common.status'),
      key: 'isEnable',
      width: 110,
      render(row) {
        return renderStatusTag(
          row.isEnable !== false ? t('common.enable') : t('common.disable'),
          row.isEnable !== false ? 'success' : 'default'
        )
      },
    },
    { title: t('columns.updateTime'), key: 'updateTime', width: 160 },
  ]
}
