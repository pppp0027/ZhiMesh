import { BasicColumn } from '@/components/Table'
import { useI18n } from '@/locales'
import { AiModelData } from '/#/aiModel'
import { h } from 'vue'

export function getColumns(): BasicColumn<AiModelData>[] {
  const { t } = useI18n()
  return [
    {
      title: t('model.modelColumn'),
      key: 'model',
      width: 204,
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
      title: t('model.typePlatformColumn'),
      key: 'typePlatform',
      width: 120,
      render(row) {
        return h('div', { class: 'model-cell' }, [h('strong', row.type), h('small', row.platform)])
      },
    },
    {
      title: t('model.capabilityColumn'),
      key: 'capabilities',
      width: 228,
      render(row) {
        const labels: string[] = []
        const caps = row.capabilities
        if (row.type === 'chat') {
          if (caps?.inputModalities?.includes('image')) labels.push(t('model.imageUnderstanding'))
          if (caps?.thinking?.mode && caps.thinking.mode !== 'NONE') {
            const effort = caps.thinking.defaultEffort || 'none'
            labels.push(
              `${t('model.deepThinkingCapability')}(${
                caps.thinking.mode === 'ALWAYS_ON' ? t('model.thinkingAlwaysShort') : effort
              })`
            )
          }
          if (caps?.toolCalling) labels.push(t('model.toolCallingCapability'))
          if (caps?.webSearch) labels.push(t('model.webSearchCapability'))
          if (caps?.structuredOutput?.length) labels.push('JSON')
          if (caps?.contextWindow && caps.contextWindow > 0) {
            labels.push(`${Math.round(caps.contextWindow / 1000)}K`)
          }
          if (!labels.length) labels.push(t('model.textConversation'))
        } else if (row.type === 'embedding') {
          if (row.spec?.dimension) labels.push(`dim ${row.spec.dimension}`)
          if (caps?.contextWindow) labels.push(`${caps.contextWindow} tok`)
          if (!labels.length) labels.push(t('constants.embedding'))
        } else if (row.type === 'image_gen') {
          if (Array.isArray(row.spec?.sizes) && row.spec.sizes.length) {
            labels.push(`${row.spec.sizes.length} ${t('model.imageSizesUnit')}`)
          }
          if (!labels.length) labels.push(t('constants.imageGen'))
        } else {
          labels.push(row.type || '-')
        }
        return h(
          'div',
          { class: 'capability-tags' },
          labels.map((label) => h('span', { class: 'capability-tag' }, label))
        )
      },
    },
    {
      title: t('model.runtimeColumn'),
      key: 'runtime',
      width: 124,
      render(row) {
        const children = [
          h(
            'span',
            { class: `status-tag ${row.isEnable ? 'is-success' : 'is-neutral'}` },
            row.isEnable ? t('common.enable') : t('common.disable')
          ),
        ]
        if (row.source === 'GATEWAY_SYNC') {
          children.push(h('small', t('model.sourceGatewaySync')))
        }
        return h('div', { class: 'runtime-state' }, children)
      },
    },
    {
      title: t('model.billingPolicyColumn'),
      key: 'billing',
      width: 104,
      render(row) {
        return h(
          'span',
          { class: `status-tag ${row.isFree ? 'is-info' : 'is-neutral'}` },
          row.isFree ? t('model.freeModel') : t('model.paidModel')
        )
      },
    },
    {
      title: t('model.sortOrderColumn'),
      key: 'sortOrder',
      width: 82,
      className: 'zhimesh-num-cell',
    },
    {
      title: t('columns.updateTime'),
      key: 'updateTime',
      width: 162,
      className: 'zhimesh-num-cell',
    },
  ]
}
