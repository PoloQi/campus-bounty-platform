/**
 * 服务者审核接口。契约以 AdminServiceProviderController 为准。
 *
 * 四个动作四个端点，不是一个 /review 带 action：
 * 每个动作的前置条件不同（只有待审能驳回、只有已通过能暂停），
 * 拆开之后「这个状态该点哪个按钮」由接口本身回答。
 */
import { http } from './http'
import type { Paged } from '@/types/api'
import type { ProviderAdminRow, ProviderPageRaw } from '@/types/providers'
import type { ProviderQuery } from '@/types/query'

export interface ProviderListResult extends Paged<ProviderAdminRow> {
  pendingCount: number
}

export async function fetchProviders(
  query: ProviderQuery,
  signal?: AbortSignal,
): Promise<ProviderListResult> {
  const raw = await http.get<ProviderPageRaw>('/api/admin/service-providers', query, { signal })
  return {
    items: raw?.items ?? [],
    page: raw?.page ?? 0,
    hasNext: Boolean(raw?.hasNext),
    pendingCount: raw?.pendingCount ?? 0,
  }
}

export async function approveProvider(id: number, comment?: string): Promise<ProviderAdminRow> {
  return http.post<ProviderAdminRow>(`/api/admin/service-providers/${id}/approve`, { comment: comment ?? '' })
}

export async function rejectProvider(id: number, comment: string): Promise<ProviderAdminRow> {
  return http.post<ProviderAdminRow>(`/api/admin/service-providers/${id}/reject`, { comment })
}

export async function suspendProvider(id: number, comment?: string): Promise<ProviderAdminRow> {
  return http.post<ProviderAdminRow>(`/api/admin/service-providers/${id}/suspend`, { comment: comment ?? '' })
}

export async function reinstateProvider(id: number, comment?: string): Promise<ProviderAdminRow> {
  return http.post<ProviderAdminRow>(`/api/admin/service-providers/${id}/reinstate`, { comment: comment ?? '' })
}
