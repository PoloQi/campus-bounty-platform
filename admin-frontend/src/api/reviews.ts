import { http } from './http'
import type { AdminReviewRow, AppealResult, Page, ReviewAppeal, ReviewStats } from '@/types/reviews'

/**
 * 评价治理接口。
 *
 * 待审评价与待处理申诉是两个端点而不是一个合并列表：两者的字段集几乎不重叠，
 * 硬并成一个表格只会让治理台出现一整列空白，也说不清「这一行到底是什么」。
 */

export async function fetchRiskyReviews(signal?: AbortSignal): Promise<AdminReviewRow[]> {
  return http.get<AdminReviewRow[]>('/api/admin/reviews/risky', undefined, { signal })
}

export async function fetchPendingAppeals(page = 0, signal?: AbortSignal): Promise<Page<ReviewAppeal>> {
  return http.get<Page<ReviewAppeal>>('/api/admin/reviews/pending', { page }, { signal })
}

export interface HandleAppealBody {
  result: AppealResult
  comment?: string
}

export async function handleAppeal(
  appealId: number,
  body: HandleAppealBody,
): Promise<number> {
  return http.post<number>(`/api/admin/reviews/${appealId}/handle`, body)
}

export async function fetchReviewStats(signal?: AbortSignal): Promise<ReviewStats> {
  return http.get<ReviewStats>('/api/admin/reviews/stats', undefined, { signal })
}
