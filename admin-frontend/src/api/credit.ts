import { http } from './http'
import type { CreditEventRow, RecalcResult } from '@/types/reviews'

/**
 * 信用中心接口。
 *
 * 授予加分不接受任何金额字段——履约分的后果只有接单上限、发布额度、曝光与陪审资格，
 * 一旦允许传钱，它就变成平台对学生的罚款权，那是合规红线。
 */

export async function fetchCreditEvents(userId: number, signal?: AbortSignal): Promise<CreditEventRow[]> {
  return http.get<CreditEventRow[]>(`/api/admin/credit/users/${userId}/events`, undefined, { signal })
}

export async function recalcCredit(userIds?: number[]): Promise<RecalcResult> {
  return http.post<RecalcResult>('/api/admin/credit/recalc', { userIds: userIds ?? [] })
}

export async function grantTrainingBonus(userId: number, note: string): Promise<number> {
  return http.post<number>(`/api/admin/credit/${userId}/grant`, { type: 'TRAINING', note })
}
