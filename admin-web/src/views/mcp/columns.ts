import { BasicColumn } from '@/components/Table'
import { renderStatusTag, renderYesNoTag } from '@/utils'
import { useI18n } from '@/locales'
import { McpInfo } from '/#/mcp'

export function getColumns(): BasicColumn<McpInfo>[] {
  const { t } = useI18n()
  return [
    {
      title: 'id',
      key: 'id',
      width: 72,
    },
    {
      title: t('columns.title'),
      key: 'title',
      width: 184,
      ellipsis: { tooltip: true },
    },
    {
      title: t('mcp.transportType'),
      key: 'transportType',
      width: 156,
      render(row) {
        const types: Record<string, string> = {
          sse: t('constants.sse'),
          streamable_http: t('constants.streamableHttp'),
          stdio: t('constants.stdio'),
        }
        return renderStatusTag(types[row.transportType] || row.transportType, 'info')
      },
    },
    {
      title: t('mcp.installType'),
      key: 'installType',
      width: 96,
      render(row) {
        const types: Record<string, string> = {
          docker: t('constants.docker'),
          local: t('constants.local'),
          remote: t('constants.remote'),
          wasm: t('constants.wasm'),
        }
        return renderStatusTag(types[row.installType] || row.installType)
      },
    },
    {
      title: t('columns.isEnable'),
      key: 'isEnable',
      width: 88,
      render(row) {
        return renderYesNoTag(row.isEnable, t('common.yes'), t('common.no'))
      },
    },
    {
      title: t('columns.createTime'),
      key: 'createTime',
      width: 172,
    },
    {
      title: t('columns.updateTime'),
      key: 'updateTime',
      width: 172,
    },
  ]
}
