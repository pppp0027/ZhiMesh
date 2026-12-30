import { BasicColumn } from '@/components/Table'
import { useI18n } from '@/locales'
import { h } from 'vue'
import { renderStatusTag } from '@/utils'

export interface AiPlatformData {
  id: string
  name: string
  title: string
  baseUrl: string
  apiKey: string
  isProxyEnable: boolean
  isOpenaiApiCompatible: boolean
  createTime: string
  updateTime: string
}

export function getColumns(): BasicColumn<AiPlatformData>[] {
  const { t } = useI18n()
  return [
    {
      title: t('model.platformColumn'),
      key: 'platform',
      width: 190,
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
      width: 120,
      render(row) {
        return renderStatusTag(row.apiKey ? t('constants.configured') : t('constants.notConfigured'), row.apiKey ? 'success' : 'warning')
      },
    },
    {
      title: t('model.protocolColumn'),
      key: 'protocol',
      width: 130,
      render(row) {
        return renderStatusTag(row.isOpenaiApiCompatible ? t('model.openaiProtocol') : t('model.nativeProtocol'), 'info')
      },
    },
    { title: t('columns.updateTime'), key: 'updateTime', width: 150 },
  ]
}
