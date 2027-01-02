import { http } from '@/utils/http/axios'

export interface GatewayConnectionTestResp {
  success: boolean
  httpStatus: number
  latencyMs: number
  modelCount: number
  message: string
}

export interface GatewayModelChangeItem {
  modelId?: number | string | null
  name: string
  title?: string
  type?: string
  detail?: string
}

export interface GatewayModelSyncResp {
  dryRun: boolean
  remoteCount: number
  added: GatewayModelChangeItem[]
  updated: GatewayModelChangeItem[]
  missingInGateway: GatewayModelChangeItem[]
  unchangedCount: number
}

function search(data, params: { current: number; size: number }) {
  return http.request({
    url: `/admin/model-platform/search?currentPage=${params.current}&pageSize=${params.size}`,
    method: 'post',
    data,
  })
}

function addOne(data) {
  return http.request({
    url: '/admin/model-platform/add',
    method: 'post',
    data,
  })
}

function edit(data) {
  return http.request({
    url: '/admin/model-platform/edit',
    method: 'post',
    data,
  })
}

function deleteOne(id: number | string) {
  return http.request({
    url: `/admin/model-platform/del/${id}`,
    method: 'POST',
  })
}

function testConnection(id: number | string) {
  return http.request<{ data: GatewayConnectionTestResp; success?: boolean }>({
    url: `/admin/model-platform/${id}/test`,
    method: 'post',
  })
}

function syncModels(id: number | string, dryRun = true) {
  return http.request<{ data: GatewayModelSyncResp; success?: boolean }>({
    url: `/admin/model-platform/${id}/sync-models`,
    method: 'post',
    data: { dryRun },
  })
}

export default {
  addOne,
  edit,
  search,
  deleteOne,
  testConnection,
  syncModels,
}
