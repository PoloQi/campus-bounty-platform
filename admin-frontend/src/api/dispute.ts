import { http } from './http'
import type {
  CaseView,
  DisputeCase,
  RelationWarning,
  Verdict,
  VerdictStats,
} from '@/types/dispute'

/**
 * 管理端争议接口。
 *
 * 三个和后端对齐的硬规则（都是 HTTP 200 + code 40000）：
 *   1. 复核人不能是裁决人 —— 同一个人点"复核"会被拒；
 *   2. 小法庭裁决单不能改金额，只能驳回重审；
 *   3. 执行只认 APPROVED 状态，未复核的单点"执行"直接失败。
 */

/** GET /api/admin/cases —— 待处理：升级 / 待复核 / 待受理 */
export async function fetchPendingCases(signal?: AbortSignal): Promise<DisputeCase[]> {
  return http.get<DisputeCase[]>('/api/admin/cases', undefined, { signal })
}

/** GET /api/admin/cases/{id} */
export async function fetchCase(id: number, signal?: AbortSignal): Promise<CaseView> {
  return http.get<CaseView>(`/api/admin/cases/${id}`, undefined, { signal })
}

/** GET /api/admin/cases/{id}/verdicts —— 含已被驳回的历史单 */
export async function fetchVerdicts(id: number, signal?: AbortSignal): Promise<Verdict[]> {
  return http.get<Verdict[]>(`/api/admin/cases/${id}/verdicts`, undefined, { signal })
}

/** GET /api/admin/cases/{id}/relations —— 关联预警，只给任务号与原因 */
export async function fetchRelations(id: number, signal?: AbortSignal): Promise<RelationWarning> {
  return http.get<RelationWarning>(`/api/admin/cases/${id}/relations`, undefined, { signal })
}

/**
 * POST /api/admin/cases/{id}/assign-jury
 * 返回实际抽到的人数；少于 3 人时后端会把案件升级到 L3 并返回该人数。
 */
export async function assignJury(id: number): Promise<number> {
  return http.post<number>(`/api/admin/cases/${id}/assign-jury`)
}

export interface VerdictBody {
  releaseAmount: number
  refundAmount: number
  reasonCode: string
  comment: string
}

/** 放款 + 退款必须等于订单金额，否则后端拒绝 */
export async function createVerdict(caseId: number, body: VerdictBody): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/cases/${caseId}/verdict`, body)
}

export async function reviewVerdict(verdictId: number): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/verdicts/${verdictId}/review`)
}

export async function rejectVerdict(verdictId: number, reason: string): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/verdicts/${verdictId}/reject`, { reason })
}

export async function executeVerdict(verdictId: number): Promise<Verdict> {
  return http.post<Verdict>(`/api/admin/verdicts/${verdictId}/execute`)
}

/** GET /api/admin/verdicts/stats —— 裁决质量看板 */
export async function fetchVerdictStats(signal?: AbortSignal): Promise<VerdictStats> {
  return http.get<VerdictStats>('/api/admin/verdicts/stats', undefined, { signal })
}
