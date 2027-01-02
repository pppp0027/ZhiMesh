import { h } from 'vue'
import { NAvatar } from 'naive-ui'
import { BasicColumn } from '@/components/Table'
import { useI18n } from '@/locales'
import { getAvatarPoolUrl, resolveUserAvatarUrl } from '@/utils/avatar'
import { renderStatusTag } from '@/utils'

export interface UserData {
  id: string
  uuid: string
  name: string
  email: string
  avatar: string
  userStatus: string
  activeTime: string
  createTime: string
  updateTime: string
  isAdmin: boolean
}

export function getColumns(): BasicColumn<UserData>[] {
  const { t } = useI18n()
  return [
    {
      title: 'id',
      key: 'id',
      width: 64,
    },
    {
      title: 'uuid',
      key: 'uuid',
      width: 132,
      ellipsis: { tooltip: true },
    },
    {
      title: t('columns.name'),
      key: 'name',
      width: 112,
      ellipsis: { tooltip: true },
    },
    {
      title: t('columns.email'),
      key: 'email',
      width: 224,
      ellipsis: { tooltip: true },
    },
    {
      title: t('columns.avatar'),
      key: 'avatar',
      width: 68,
      render(row) {
        const seed = row.uuid || row.name || row.email || String(row.id || '')
        const alt = `${row.name || '用户'}的头像`
        return h(NAvatar, {
          size: 32,
          round: true,
          objectFit: 'cover',
          src: resolveUserAvatarUrl(row.avatar || '', seed),
          fallbackSrc: getAvatarPoolUrl(seed),
          imgProps: { alt },
          'aria-label': alt,
        })
      },
    },
    {
      title: t('columns.userStatus'),
      key: 'userStatus',
      width: 96,
      render(row) {
        if (row.userStatus === 'NORMAL') {
          return renderStatusTag(t('columns.statusNormal'), 'success')
        } else if (row.userStatus === 'WAIT_CONFIRM') {
          return renderStatusTag(t('columns.statusPending'), 'warning')
        }
        return renderStatusTag(t('columns.statusDisabled'), 'error')
      },
    },
    {
      title: t('columns.activeTime'),
      key: 'activeTime',
      width: 176,
    },
    {
      title: t('columns.createTime'),
      key: 'createTime',
      width: 176,
    },
    {
      title: t('columns.updateTime'),
      key: 'updateTime',
      width: 176,
    },
    {
      title: t('columns.isAdmin'),
      key: 'isAdmin',
      width: 96,
      render(row) {
        return renderStatusTag(row.isAdmin ? t('common.yes') : t('common.no'), row.isAdmin ? 'info' : 'default')
      },
    },
  ]
}
